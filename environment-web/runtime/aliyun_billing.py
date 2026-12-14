"""Monthly product ranking and current ECS IP lookup, run inside Application Atlas."""
import argparse
from collections import defaultdict
from datetime import datetime, timezone
from decimal import Decimal
import json
from pathlib import Path
import re
import tempfile

from aliyun_openapi import RpcClient
from aliyun_tenants import select


def totals(rows, field):
    result = defaultdict(Decimal)
    for row in rows:
        if row['Currency'] != 'CNY':
            raise ValueError('非人民币账单不能合并')
        result[row[field]] += Decimal(str(row['PretaxAmount']))
    return dict(result)


def details(client, month, code):
    token = None
    seen = set()
    rows = []
    while True:
        response = client.call('DescribeInstanceBill', dict(
            BillingCycle=month, Granularity='MONTHLY', ProductCode=code,
            MaxResults=300, NextToken=token))
        data = response['Data']
        if data['BillingCycle'] != month or any(i['ProductCode'] != code for i in data['Items']):
            raise ValueError('账期或产品不一致')
        rows.extend(data['Items'])
        token = data.get('NextToken')
        if not token:
            if len(rows) != int(data['TotalCount']):
                raise ValueError('实例账单不完整')
            return rows
        if token in seen:
            raise ValueError('分页游标重复')
        seen.add(token)


def collect(root, tenant, month, ecs_only):
    saved = json.loads((root/'secrets/cookies.json').read_text())
    config, = select(saved, tenant_id=tenant)
    auth = config['auth']
    if auth['mode'] != 'accesskey':
        raise ValueError('账单接口需要 AccessKey')
    client = RpcClient(auth['accessKeyId'], auth['accessKeySecret'],
                       'business.aliyuncs.com', '2017-12-14')
    data = client.call('QueryBillOverview', {'BillingCycle': month})['Data']
    if data['BillingCycle'] != month or str(data['AccountID']) != str(config['accountId']):
        raise ValueError('账期或账号不一致')
    overview = data['Items']['Item']
    products = totals(overview, 'ProductName')
    top = sorted(products, key=products.get, reverse=True)[:10]
    codes = {'ecs'}
    if not ecs_only:
        codes.update(i['ProductCode'] for i in overview if i['ProductName'] in top)
    rows = []
    for code in sorted(codes):
        rows.extend(details(client, month, code))
    actual = totals(rows, 'ProductCode')
    expected = totals(overview, 'ProductCode')
    delta = {k: actual.get(k, 0) - expected.get(k, 0) for k in codes}
    report = dict(month=month, tenant=tenant, account=str(config['accountId']),
                  collectedAt=datetime.now(timezone.utc).isoformat(), overview=overview,
                  top=[(k, products[k]) for k in top], codes=sorted(codes),
                  differences=delta, rows=rows)
    folder = root/'billing'/tenant/month
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile('w', dir=folder, delete=False) as out:
        json.dump(report, out, ensure_ascii=False, default=str)
    target = folder/('ecs.json' if ecs_only else 'top.json')
    Path(out.name).replace(target)
    print(month, len(rows), '差额', {k:str(v) for k,v in delta.items() if v})
    if not ecs_only:
        print(report['top'], sum(products.values()))


def lookup(instances, ip, report):
    candidates = [i for i in instances if i['tenantId'] == report['tenant']
                  and ip in i['privateIps'] + i['publicIps']]
    if len(candidates) != 1:
        return dict(status='AMBIGUOUS' if candidates else 'UNKNOWN')
    instance = candidates[0]
    rows = [r for r in report['rows'] if r['ProductCode'] == 'ecs'
            and r['InstanceID'] == instance['id']
            and str(r['OwnerID']) == str(instance['accountId']) == report['account']]
    return dict(status='EXACT' if rows else 'UNKNOWN', instance=instance['id'],
                observedAt=instance['observedAt'], lines=len(rows),
                CNY=totals(rows, 'InstanceID').get(instance['id']),
                difference=report['differences']['ecs'], collectedAt=report['collectedAt'])


def database_candidates(records, report):
    # DMS registration does not establish resource ownership.
    ids = {row['InstanceID'] for row in report['rows']
           if row['ProductCode'] in {'rds', 'redisa', 'dds', 'polardb'} and row['InstanceID']}
    return [dict(resourceKey=item['resourceKey'], cloudInstanceId=item.get('cloudInstanceId'),
                 status='INFERRED' if item.get('cloudInstanceId') in ids else 'UNKNOWN')
            for item in records]


def rds_links(root, records, report):
    saved = json.loads((root/'secrets/cookies.json').read_text())
    config, = select(saved, tenant_id=report['tenant'])
    auth = config['auth']
    if str(config['accountId']) != report['account'] or auth['mode'] != 'accesskey':
        raise ValueError('账号不一致')
    client = RpcClient(auth['accessKeyId'], auth['accessKeySecret'], 'rds.aliyuncs.com', '2014-08-15')
    bills = [r for r in report['rows'] if r['ProductCode'] == 'rds'
             and str(r['OwnerID']) == report['account']]
    amounts = totals(bills, 'InstanceID')
    endpoints = defaultdict(set)
    for instance in sorted(amounts):
        if not re.fullmatch('rm-[a-z0-9]+', instance):
            continue
        data = client.call('DescribeDBInstanceNetInfo', {'DBInstanceId': instance})
        for row in data['DBInstanceNetInfos']['DBInstanceNetInfo']:
            if row.get('ConnectionString') and row.get('Port'):
                endpoints[row['ConnectionString'].lower(), str(row['Port'])].add(instance)
    links = []
    for record in records:
        if record['tenantId'] != report['tenant']:
            continue
        ids = endpoints.get((record['host'].lower(), str(record['port'])), set())
        if record.get('cloudInstanceId') and ids:
            ids = ids | {record['cloudInstanceId']}
        links.append(dict(resourceKey=record['resourceKey'], ids=sorted(ids),
                          status='INFERRED' if len(ids)==1 else 'AMBIGUOUS' if ids else 'UNKNOWN'))
    matched = {i['ids'][0] for i in links if i['status']=='INFERRED'}
    result = dict(links=links, amounts={k:str(amounts[k]) for k in matched},
                  collectedAt=datetime.now(timezone.utc).isoformat(), billTime=report['collectedAt'],
                  endpoints=[[h,p,sorted(ids)] for (h,p),ids in endpoints.items()])
    folder = root/'billing'/report['tenant']/report['month']
    with tempfile.NamedTemporaryFile('w', dir=folder, delete=False) as out:
        json.dump(result, out, ensure_ascii=False)
    Path(out.name).replace(folder/'rds-links.json')
    print(len(links), sum(i['status']=='INFERRED' for i in links), len(matched), sum(amounts[k] for k in matched))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('tenant')
    parser.add_argument('period')
    parser.add_argument('--root', type=Path, default=Path('/data'))
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--collect', action='store_true')
    group.add_argument('--ecs-only', action='store_true')
    group.add_argument('--ip')
    group.add_argument('--link-rds', action='store_true')
    group.add_argument('--dms', action='store_true')
    args = parser.parse_args()
    if not re.fullmatch(r'[\w-]+', args.tenant) or not re.fullmatch(r'\d{4}(-(?:0[1-9]|1[012]))?', args.period):
        parser.error('需要租户 ID 和 YYYY-MM 或 YYYY')
    if args.dms or args.link_rds:
        if len(args.period) != 7:
            parser.error('DMS 查询需要 YYYY-MM')
        version = json.loads((args.root/'current.json').read_text())['id']
        records = json.loads((args.root/'versions'/version/'dms-snapshot.json').read_text())['instances']
        report = json.loads((args.root/'billing'/args.tenant/args.period/'top.json').read_text())
        if args.link_rds:
            return rds_links(args.root, records, report)
        print(json.dumps(database_candidates(records, report), ensure_ascii=False))
        return
    if not args.ip:
        if len(args.period) != 7:
            parser.error('采集需要 YYYY-MM')
        collect(args.root, args.tenant, args.period, args.ecs_only)
        return
    version = json.loads((args.root/'current.json').read_text())['id']
    instances = json.loads((args.root/'versions'/version/'ecs-snapshot.json').read_text())['instances']
    months = [args.period] if len(args.period)==7 else [f'{args.period}-{n:02}' for n in range(1,13)]
    amounts = []
    for month in months:
        folder = args.root/'billing'/args.tenant/month
        reports = [json.loads(f.read_text()) for f in (folder/'top.json', folder/'ecs.json') if f.exists()]
        if not reports:
            print(month, '未采集')
            continue
        result = lookup(instances, args.ip, max(reports, key=lambda r:r['collectedAt']))
        print(month, json.dumps(result, default=str))
        if result.get('CNY') is not None:
            amounts.append(result['CNY'])
    if amounts:
        print('匹配月份', len(amounts), '合计 CNY', sum(amounts))


if __name__ == '__main__':
    main()
