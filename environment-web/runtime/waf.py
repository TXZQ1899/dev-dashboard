"""Alibaba Cloud WAF 2.0 read-only CNAME configuration collection."""
from datetime import datetime, timezone

from aliyun_openapi import RpcClient
from export_devops import ExportError


def domain_names(client, params):
    names, total, page = [], None, 1
    while True:
        data = client.call('DescribeDomainList', {**params, 'PageNumber': page, 'PageSize': 50})
        batch, count = data.get('DomainNames'), data.get('TotalCount')
        if not isinstance(batch, list) or type(count) is not int or count < 0:
            raise ExportError('WAF 域名清单或总数缺失')
        if total is not None and total != count:
            raise ExportError('WAF 域名分页期间总数变化')
        total = count
        for item in batch:
            if not isinstance(item, str) or not item.strip().rstrip('.'):
                raise ExportError('WAF 域名清单包含无效域名')
            names.append(item.strip().lower().rstrip('.'))
        if len(names) > total or len(set(names)) != len(names):
            raise ExportError('WAF 域名清单不完整或重复')
        if len(names) == total:
            return names
        if not batch:
            raise ExportError('WAF 域名分页提前结束')
        page += 1


def collect_waf_ak(key, secret, out, client_factory=RpcClient):
    # WAF instances are scoped to mainland / overseas, not ECS regions. This
    # first collector explicitly covers the mainland default resource group.
    client = client_factory(key, secret, 'wafopenapi.cn-hangzhou.aliyuncs.com', '2019-09-10')
    params = {'RegionId': 'cn-hangzhou'}
    info = client.call('DescribeInstanceInfo', params).get('InstanceInfo')
    if not isinstance(info, dict):
        raise ExportError('WAF 实例信息缺失')
    instance = info.get('InstanceId')
    if not instance and info.get('PayType') != 0:
        raise ExportError('WAF 实例 ID 缺失，无法确认未开通')
    domains = []
    if instance:
        params['InstanceId'] = instance
        names = domain_names(client, params)
        for name in names:
            config = client.call('DescribeDomain', {**params, 'Domain': name}).get('Domain')
            if not isinstance(config, dict) or not config.get('AccessType'):
                raise ExportError('WAF 域名详情不完整')
            # Do not persist arbitrary response fields such as custom headers.
            fields = ('AccessType', 'Cname', 'SourceIps', 'HttpPort', 'HttpsPort',
                      'HttpToUserIp', 'HttpsRedirect', 'Version', 'ResourceGroupId')
            domains.append({'id': name, 'domain': name, 'instanceId': instance,
                            **{field: config[field] for field in fields if field in config}})
        if sorted(names) != sorted(domain_names(client, params)):
            raise ExportError('WAF 域名清单在采集期间变化')
    return {'available': True, 'complete': True, 'collectedAt': datetime.now(timezone.utc).isoformat(),
            'apiVersion': '2019-09-10', 'coverage': 'waf2-mainland-default-resource-group',
            'instanceId': instance or '', 'instanceStatus': info.get('Status'), 'instances': domains}
