"""Local-only Settings API, persistent versions, and transactional web activation."""
import gzip
import hashlib
import hmac
import http.client
import ipaddress
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
import time
import uuid
from copy import deepcopy
from datetime import datetime
from functools import lru_cache
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit, parse_qs, quote
from zoneinfo import ZoneInfo
try:
    import aliyun_tenants as tenancy
except ModuleNotFoundError:
    from runtime import aliyun_tenants as tenancy

try:
    from deployment_catalog import Catalog, CatalogError, CatalogInputError, SUPPORTED_ENVIRONMENTS as ENVIRONMENTS_CATALOG
except ModuleNotFoundError:
    from runtime.deployment_catalog import Catalog, CatalogError, CatalogInputError, SUPPORTED_ENVIRONMENTS as ENVIRONMENTS_CATALOG

try:
    from topology_worker import TopologyWorker
    from snapshot_views import jumpserver_view
except ModuleNotFoundError:
    from runtime.topology_worker import TopologyWorker
    from runtime.snapshot_views import jumpserver_view

try:
    import nginx_route_modify as route_modify
except ModuleNotFoundError:
    from runtime import nginx_route_modify as route_modify

DATA = Path(os.environ.get('ENVSCOPE_DATA', '/data'))
NGINX_PREVIEW_KEY = os.urandom(32)
APP = Path(os.environ.get('ENVSCOPE_APP', '/app'))
ALLOWED_HOSTS = tuple(h for h in os.environ.get('ENVSCOPE_ALLOWED_HOSTS', '').replace(' ', '').split(',') if h)
FILES = ('snapshot.json', 'repositories.json', 'jumpserver-snapshot.json', 'ecs-snapshot.json')
OPTIONAL_FILES = ('clb-snapshot.json', 'nat-snapshot.json', 'server-specs.json', 'dms-snapshot.json', 'cloud-dns-snapshot.json', 'waf-snapshot.json')
EMPTY_CLB = {'collectedAt': None, 'instances': [], 'available': False}
EMPTY_NAT = {'collectedAt': None, 'gateways': [], 'available': False, 'region': 'cn-shanghai'}
EMPTY_SPECS = {'collectedAt': None, 'specs': [], 'available': False}
EMPTY_DNS = {'schemaVersion': 2, 'collectedAt': None, 'zones': [], 'tenants': [], 'available': False}
EMPTY_WAF = {'schemaVersion': 2, 'collectedAt': None, 'instances': [], 'tenants': [], 'available': False}
EMPTY_DMS = {'collectedAt': None, 'instances': [], 'available': False}
OPTIONAL_DEFAULTS = {'clb-snapshot.json': EMPTY_CLB, 'nat-snapshot.json': EMPTY_NAT,
                     'server-specs.json': EMPTY_SPECS, 'dms-snapshot.json': EMPTY_DMS, 'cloud-dns-snapshot.json': EMPTY_DNS, 'waf-snapshot.json': EMPTY_WAF}
TOPOLOGY_DYNAMIC_FILES = FILES + OPTIONAL_FILES
TOPOLOGY_STATIC_FILES = ('dns-snapshot.json', 'eip-snapshot.json')
JUMPSERVER_VIEWS = ('jumpserver-assets.json', 'jumpserver-routes.json')
NGINX_EXPORT_FILES = {
    'nginx-routes-full.csv': 'text/csv; charset=utf-8',
    'nginx-applications.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
}
PATH_KINDS = ('domain', 'application', 'host')
PATH_NODE_TYPES = ('DOMAIN','WAF','WAF_ORIGIN','EIP','NAT_GATEWAY','DNAT_RULE','CLB','CLB_LISTENER','SERVER_GROUP','HOST','ENDPOINT','NGINX_ROUTE','UPSTREAM','APPLICATION','DEPLOYMENT','REPOSITORY')
PATH_ENVIRONMENTS = ('PRODUCT','TEST','SIMULATION','GLOBAL','UNKNOWN')
REQUEST_ENVIRONMENTS = ('PRODUCT','TEST','SIMULATION')
# Single-source sync kinds that may run concurrently with a primary job, mapped
# to the display names used by collect.py's parallel_collect() source states.
SOURCE_LABELS = {'ecs':'ECS','clb':'CLB','nat':'NAT','dms':'DMS','cloud-dns':'CLOUD-DNS','waf':'WAF','jumpserver':'JumpServer',
                 'codeup':'Codeup','devops':'DevOps'}
TZ = ZoneInfo('Asia/Shanghai')


def now(): return datetime.now(TZ).isoformat(timespec='seconds')


def read(path, default=None):
    try: return json.loads(path.read_text())
    except FileNotFoundError: return default


def add_dms_instance_ips(instances):
    """Attach only IPs from the same recorded DMS source and snapshot version."""
    snapshots = {}
    for instance in instances:
        attrs = instance.get('attributes') or {}
        version = instance.pop('observationVersion', None)
        if attrs.get('mode') != 'MANAGED' or not isinstance(version, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', version):
            continue
        if version not in snapshots:
            snapshots[version] = read(DATA/'versions'/version/'dms-snapshot.json', EMPTY_DMS)
        keys = {(r.get('resourceKey'), r.get('实例地址'), r.get('cloudInstanceId')) for r in attrs.get('sourceRecords', []) if r.get('resourceKey') and r.get('实例地址') and r.get('cloudInstanceId')}
        ips = set()
        for record in snapshots[version].get('instances', []):
            if (record.get('resourceKey'), record.get('实例地址'), record.get('cloudInstanceId')) not in keys:
                continue
            try:
                ips.add(str(ipaddress.ip_address(record.get('实例IP', ''))))
            except (ValueError, TypeError):
                pass
        instance['dmsIps'] = sorted(ips)


def write(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(path.suffix + '.tmp')
    temp.write_text(json.dumps(value, ensure_ascii=False, indent=2))
    temp.chmod(0o600)
    os.replace(temp, path)


def credentials():
    value = read(DATA/'secrets/cookies.json', {})
    if 'aliyun' not in value and 'codeup' in value:
        value['aliyun'] = value['codeup']
    value.pop('codeup', None)
    tenancy.normalize(value)
    return value


def aliyun_mode(saved):
    mode = (saved.get('aliyun_auth_mode') or {}).get('value') or 'cookie'
    return mode if mode in ('cookie', 'accesskey') else 'cookie'


def aliyun_configured(saved):
    """Cookie and AccessKey are two independent credential paths."""
    if aliyun_mode(saved) == 'accesskey':
        return bool((saved.get('aliyun_accesskey_id') or {}).get('value') and
                    (saved.get('aliyun_accesskey_secret') or {}).get('value'))
    return bool((saved.get('aliyun') or {}).get('value'))


def bounded_int(params, key, default, minimum, maximum):
    values = params.get(key) or []
    if not values: return default
    try: value = int(values[0])
    except (TypeError, ValueError): raise ValueError(f'{key} 必须是整数')
    if not minimum <= value <= maximum: raise ValueError(f'{key} 必须在 {minimum}-{maximum} 之间')
    return value


def waf_domain_count(folder):
    """Return the count only for a readable, available WAF snapshot."""
    try:
        snapshot = read(folder/'waf-snapshot.json', {})
    except (OSError, ValueError):
        return None
    if not isinstance(snapshot, dict) or snapshot.get('available') is not True:
        return None
    rows = snapshot.get('instances')
    return len(rows) if isinstance(rows, list) else None


def validate(folder):
    data = {name: read(folder / name) for name in FILES}
    inventory, repos, jump = [data[name] for name in FILES[:3]]
    if not inventory or not inventory.get('apps') or not repos or not repos.get('repos'):
        raise ValueError('缺少完整的应用或代码库数据')
    if not jump or not jump.get('assets') or not jump.get('groups') or not data[FILES[3]]:
        raise ValueError('缺少完整的资源数据')
    for rows in (inventory['apps'], repos['repos'], jump['assets'], jump['groups']):
        if len({r['id'] for r in rows}) != len(rows): raise ValueError('存在重复 ID')
    ids = {a['id'] for a in jump['assets']}
    if {i for g in jump['groups'] for i in g['assetIds']} != ids:
        raise ValueError('分组与资产不一致')
    clb = read(folder/'clb-snapshot.json', EMPTY_CLB)
    for source in tenancy.CLOUD_SOURCES:
        snapshot = read(folder/f'{source}-snapshot.json', {})
        planned = read(folder/'version.json', {}).get('cloudPlan', [])
        if any(source in t['sources'] for t in planned) and snapshot.get('schemaVersion') != 2:
            raise ValueError(f'{source.upper()} 未生成本次多租户快照')
        field = 'zones' if source == 'cloud-dns' else 'gateways' if source == 'nat' else 'instances'
        if source == 'ecs' or snapshot.get('available'):
            rows = snapshot.get(field, [])
            keys = [(r.get('tenantId', tenancy.LEGACY_TENANT), r.get('region', ''),
                     (r.get('visibility'), r.get('id')) if source == 'cloud-dns' else r.get('id') if source != 'dms' else r.get('实例地址')) for r in rows]
            if len(keys) != len(set(keys)): raise ValueError(f'{source.upper()} 存在重复资源')
        if snapshot.get('schemaVersion') == 2 and (snapshot.get('available') or any(source in t['sources'] for t in planned)):
            scopes = snapshot.get('tenants', [])
            if not scopes or any(s.get('complete') is not True for s in scopes):
                raise ValueError(f'{source.upper()} 租户采集范围不完整')
            expected = {(t['tenantId'], region) for t in planned if source in t['sources']
                        for region in ([''] if source in ('dms', 'cloud-dns', 'waf') else t['regions'])}
            actual = {(s['tenantId'], s.get('region', '')) for s in scopes}
            if not expected.issubset(actual): raise ValueError(f'{source.upper()} 缺少计划中的租户数据')
            for row in snapshot.get(field, []):
                scope_key = (row.get('tenantId'), '' if source in ('dms', 'cloud-dns', 'waf') else row.get('region', ''))
                if scope_key not in actual or not row.get('resourceKey'):
                    raise ValueError(f'{source.upper()} 资源缺少租户来源身份')
            for tenant in planned:
                if source not in tenant['sources']: continue
                own = [s for s in scopes if s['tenantId'] == tenant['tenantId']]
                if any(s.get('credentialVersion') != tenant['credentialVersion'] for s in own):
                    raise ValueError(f'{source.upper()} 采集凭据版本与计划不一致')
    if clb.get('available'):
        rows = clb['instances']
        if len({(r.get('tenantId',''),r.get('region',''),r['id']) for r in rows}) != len(rows): raise ValueError('CLB 存在重复 ID')
    nat = read(folder/'nat-snapshot.json', EMPTY_NAT)
    if nat.get('available'):
        gateways = nat.get('gateways')
        if not isinstance(gateways, list) or len({(g.get('tenantId',''),g.get('region',''),g['id']) for g in gateways}) != len(gateways):
            raise ValueError('NAT 网关清单缺失或 ID 重复')
        for gateway in gateways:
            entries = gateway.get('entries')
            if not isinstance(entries, list) or len({e['id'] for e in entries}) != len(entries):
                raise ValueError('DNAT 清单缺失或 ID 重复')
            if any(not all(str(e.get(k, '')).strip() for k in ('id','tableId','externalIp','externalPort','internalIp','internalPort','protocol','status')) for e in entries):
                raise ValueError('DNAT 条目字段不完整')
    dms = read(folder/'dms-snapshot.json', EMPTY_DMS)
    if dms.get('available'):
        rows = dms['instances']
        if len({(r.get('tenantId',''),r.get('dmsTenantId',''),r.get('实例地址')) for r in rows}) != len(rows):
            raise ValueError('DMS 实例存在重复的记录')
    cloud_dns = read(folder/'cloud-dns-snapshot.json', EMPTY_DNS)
    if cloud_dns.get('available'):
        for zone in cloud_dns.get('zones', []):
            records = zone.get('records')
            if (zone.get('visibility') not in ('public', 'private') or not isinstance(records, list)
                    or zone.get('recordCount') != len(records) or not zone.get('name')):
                raise ValueError('DNS 域名或记录清单不完整')
            keys = [r.get('resourceKey') for r in records]
            if any(not key for key in keys) or len(set(keys)) != len(keys):
                raise ValueError('DNS 解析记录身份缺失或重复')
            if any(r.get('tenantId') != zone.get('tenantId') or r.get('zoneId') != zone.get('id')
                   or r.get('visibility') != zone.get('visibility') for r in records):
                raise ValueError('DNS 解析记录与域名范围不一致')
    return {'applications': len(inventory['apps']), 'repositories': len(repos['repos']), 'servers': len(ids),
            'ecs': len(data[FILES[3]].get('instances', [])), 'clb': len(clb['instances']) if clb.get('available') else None,
            'dms': len(dms['instances']) if dms.get('available') else None,
            'wafDomains': waf_domain_count(folder),
            'dnsZones': len(cloud_dns['zones']) if cloud_dns.get('available') else None,
            'dnsRecords': sum(z['recordCount'] for z in cloud_dns['zones']) if cloud_dns.get('available') else None,
            'nat': len(nat['gateways']) if nat.get('available') else None,
            'dnat': sum(len(g['entries']) for g in nat['gateways']) if nat.get('available') else None}


class Service:
    def __init__(self):
        os.umask(0o077)
        DATA.mkdir(parents=True, exist_ok=True)
        (DATA / 'versions').mkdir(exist_ok=True)
        if (DATA/'secrets/cookies.json').exists(): write(DATA/'secrets/cookies.json', credentials())
        self.lock = threading.RLock()
        self.topology_worker = TopologyWorker()
        self.topology_build_lock = threading.Lock()
        try: from kong_log_scheduled_sync import Scheduler as KongLogScheduler
        except ModuleNotFoundError: from runtime.kong_log_scheduled_sync import Scheduler as KongLogScheduler
        self.kong_log_scheduler = KongLogScheduler(DATA)
        try: from kong_config_schedule import Scheduler as KongConfigScheduler
        except ModuleNotFoundError: from runtime.kong_config_schedule import Scheduler as KongConfigScheduler
        self.kong_config_scheduler = KongConfigScheduler(DATA)
        self.nginx_export_job = None
        self.git_check_job = {'status': 'idle'}
        self.collection_inputs = {}
        self.catalog_store = Catalog.from_environment()
        self.catalog_lock = threading.Lock()
        self.environment_check_job = read(DATA/'checks/environment-latest.json')
        if self.environment_check_job and self.environment_check_job.get('status') == 'running':
            for item in self.environment_check_job.get('items', []):
                if item.get('status') in ('running', 'pending'):
                    item.update(status='failed', reason='容器重启，巡检未完成')
            for node in self.environment_check_job.get('nodes', []):
                if node.get('status') in ('running', 'pending'):
                    node.update(status='unknown', reason='容器重启，TCP 检查未完成')
            self.environment_check_job.update(status='failed', finishedAt=now(), error='容器重启，巡检已中断')
            write(DATA/'checks/environment-latest.json', self.environment_check_job)
            write(DATA/'checks'/self.environment_check_job['id']/'environment-job.json', self.environment_check_job)
        try:
            self.catalog_process_cache = read(DATA/'catalog-process-observations.json', {})
        except (OSError, ValueError):
            self.catalog_process_cache = {}
        self.config_sync_job = read(DATA/'application-config-job.json', {'status':'idle'})
        if self.config_sync_job.get('status') in ('queued', 'running'):
            self.config_sync_job.update(status='failed', finishedAt=now(), error='容器重启，同步已中断；可手动重试')
            write(DATA/'application-config-job.json', self.config_sync_job)
        self.config_single_job = read(DATA/'application-config-single-job.json', {'status':'idle'})
        if self.config_single_job.get('status') in ('queued', 'running'):
            self.config_single_job.update(status='failed', finishedAt=now(), error='容器重启，单应用同步已中断；可手动重试')
            write(DATA/'application-config-single-job.json', self.config_single_job)
        self.catalog_job = read(DATA/'catalog-job.json', {'status': 'idle'})
        if self.catalog_job.get('status') in ('queued', 'running'):
            self.catalog_job = {'status': 'failed', 'finishedAt': now(), 'error': '容器重启，目录导入已中断；将重新读取当前快照'}
            write(DATA/'catalog-job.json', self.catalog_job)
        self.backend = None
        self.check_cancel = threading.Event()
        self.files_lock = threading.Lock()
        self.archive_cancel = threading.Event()
        self.archive_job = None
        for archived in (DATA/'checks').glob('*/archive.json'):
            job = read(archived, {})
            if job.get('status') == 'running':
                job.update(status='failed', phase='容器重启，日志下载已中断')
                write(archived, job)
            partial = archived.with_name('logs.part')
            partial.unlink(missing_ok=True)
        self.check_job = read(DATA/'checks/latest.json')
        if self.check_job and self.check_job.get('status') == 'running':
            self.update_application_check_progress(self.check_job['id'], '容器重启，核验任务已中断', stage='failed')
            for activity in self.check_job.get('activities', []):
                if activity['stage'] not in ('complete', 'partial', 'failed', 'cancelled'):
                    activity.update(stage='failed', phase='容器重启，采集已中断', updatedAt=now())
            self.check_job.update(status='failed', phase='容器重启，核验任务已中断', finishedAt=now())
            write(DATA/'checks/latest.json', self.check_job)
            write(DATA/'checks'/self.check_job['id']/'job.json', self.check_job)
        self.jvm_cancel = threading.Event()
        self.devops_jvm_lock = threading.Lock()
        self.nginx_change_locks = {}
        self.jvm_job = read(DATA/'jvm/latest.json')
        if self.jvm_job and self.jvm_job.get('status') == 'running':
            self.jvm_job.update(status='failed', phase='容器重启，JVM 堆分析已中断', finishedAt=now())
            write(DATA/'jvm/latest.json', self.jvm_job)
            write(DATA/'jvm'/self.jvm_job['id']/'job.json', self.jvm_job)
        self.job = read(DATA / 'job.json')
        if self.job and self.job.get('status') == 'running':
            self.job.update(status='failed', phase='容器重启，任务已中断；当前版本保持不变', finishedAt=now())
            write(DATA / 'job.json', self.job)
            folder = DATA / 'versions' / self.job['id']
            report = read(folder / 'version.json')
            if report and report.get('status') == 'collecting':
                report.update(status='failed', error='容器重启，采集未完成')
                write(folder / 'version.json', report)
        # Concurrent single-source retries run alongside the primary job and are
        # persisted separately so the primary job.json stays untouched.
        self.extra_jobs = read(DATA / 'extra-jobs.json', [])
        # A restart may follow a retry that already recovered every failed source;
        # clear the stale failed-sync banner before the UI reads it.
        self._reconcile_recovered_failure()
        if self.extra_jobs:
            restored = False
            for job in self.extra_jobs:
                if job.get('status') != 'running': continue
                job.update(status='failed', phase='容器重启，任务已中断；当前版本保持不变', finishedAt=now())
                report = read(DATA / 'versions' / job['id'] / 'version.json')
                if report and report.get('status') == 'collecting':
                    report.update(status='failed', error='容器重启，采集未完成')
                    write(DATA / 'versions' / job['id'] / 'version.json', report)
                restored = True
            if restored: write(DATA / 'extra-jobs.json', self.extra_jobs)
        digest = hashlib.sha256(b''.join((APP/'lib'/f).read_bytes() for f in FILES)).hexdigest()[:16]
        seed = 'initial-' + digest
        if not (DATA/'versions'/seed).exists():
            folder = DATA/'versions'/seed; folder.mkdir()
            for f in FILES: shutil.copyfile(APP/'lib'/f, folder/f)
            for f in OPTIONAL_FILES: write(folder/f, OPTIONAL_DEFAULTS[f])
            write(folder/'version.json', {'id':seed,'createdAt':now(),'status':'ready','kind':'initial',
                  'note':'首次导入的现有快照；各来源采集时间不同','counts':validate(folder)})
        if not read(DATA/'current.json'): write(DATA/'current.json', {'id':seed,'activatedAt':now()})
        if not read(DATA/'schedule.json'):
            write(DATA/'schedule.json', {'enabled':False,'time':'18:00','lastDate':None})
        self._reconcile_tenant_alerts()

    def catalog_context(self):
        """Pin a completed active snapshot; never consume a collecting directory."""
        with self.lock:
            current = read(DATA/'current.json', {})
            identifier = current.get('id')
            if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
                raise CatalogInputError('当前应用版本无效')
            folder = DATA/'versions'/identifier
            report = read(folder/'version.json', {})
            if report.get('status') != 'ready':
                raise CatalogError('当前版本仍在完成激活，请稍后更新部署单元')
            return identifier, (folder/'snapshot.json').read_bytes()

    def config_sync_access(self):
        from application_config_sync import CodeupAccess
        saved = credentials()
        key_id = tenancy.value(saved, 'aliyun_accesskey_id')
        secret = tenancy.value(saved, 'aliyun_accesskey_secret')
        organization = tenancy.value(saved, 'codeup_organization_id')
        if not key_id or not secret or not organization:
            raise ValueError('请在设置的阿里云租户管理中配置 Codeup 的 AccessKey 和云效企业 ID')
        return CodeupAccess(key_id, secret, organization)

    def start_config_sync(self, payload=None):
        with self.lock:
            payload = payload or {}
            resume = payload.get('resume', False)
            if not isinstance(resume, bool): raise ValueError('resume 必须是布尔值')
            retry_failed = payload.get('retryFailed', False)
            if not isinstance(retry_failed, bool) or (resume and retry_failed): raise ValueError('重试模式无效')
            if self.config_sync_job.get('status') in ('queued', 'running'):
                raise ValueError('应用配置同步正在进行')
            if getattr(self, 'config_single_job', {}).get('status') in ('queued', 'running'):
                raise ValueError('单应用配置同步正在进行')
            access = self.config_sync_access()
            version, raw = self.catalog_context()
            snapshot = json.loads(raw)
            repos = read(DATA/'versions'/version/'repositories.json', {})
            if not isinstance(snapshot.get('apps'), list) or not isinstance(repos.get('repos'), list):
                raise ValueError('当前版本缺少应用或仓库清单')
            previous = self.config_sync_job
            retained = []
            scope_ids = None
            from application_config_exclusions import read_exclusions
            excluded_ids = [item['appId'] for item in read_exclusions(DATA)]
            if retry_failed:
                old = previous.get('results')
                progress = previous.get('progress') or {}
                if (not isinstance(old, list) or not isinstance(progress.get('total'), int) or
                        progress.get('completed') != len(old) or any(not isinstance(r, dict) or not isinstance(r.get('appId'), str) or
                        not re.fullmatch(r'\d+', r['appId']) or r.get('status') not in ('ready','partial','failed','skipped') for r in old)):
                    raise ValueError('上次同步结果无效，无法重试')
                old_ids = [r['appId'] for r in old]
                if len(set(old_ids)) != len(old_ids): raise ValueError('上次同步结果存在重复应用')
                scope_ids = previous.get('scopeAppIds')
                if scope_ids is None and len(old) == progress['total']:
                    scope_ids = old_ids
                elif scope_ids is None:
                    raise ValueError('上次任务未记录完整范围，无法安全确定未处理的应用；请先从中断处继续')
                if (not isinstance(scope_ids, list) or any(not isinstance(x,str) or not re.fullmatch(r'\d+',x) for x in scope_ids) or
                        len(set(scope_ids)) != len(scope_ids) or len(scope_ids) != progress['total'] or not set(old_ids).issubset(scope_ids)):
                    raise ValueError('上次任务范围已变化，无法安全重试')
                by_id = {r['appId']:r for r in old}
                excluded_set = set(excluded_ids)
                retained = []
                for app_id in scope_ids:
                    old_result = by_id.get(app_id)
                    if old_result and old_result['status'] == 'ready': retained.append(old_result)
                    elif app_id in excluded_set:
                        retained.append({'appId':app_id, 'name':old_result.get('name','') if old_result else '', 'status':'skipped',
                                         'reason':'用户标记为不用同步', 'skipReason':'USER_EXCLUDED', 'snapshotVersion':version})
                if len(retained) == len(scope_ids): raise ValueError('上次任务没有需要重试的应用')
            if resume:
                if previous.get('status') != 'failed' or previous.get('version') != version:
                    raise ValueError('只能继续同一快照中已中断的配置同步')
                retries = payload.get('retryAppIds', [])
                if (not isinstance(retries,list) or len(retries)>361 or
                        any(not isinstance(x,str) or not re.fullmatch(r'\d+',x) for x in retries)):
                    raise ValueError('待重试应用 ID 无效')
                old = previous.get('results')
                if not isinstance(old,list): raise ValueError('上次同步结果无效')
                from application_config_sync import catalog_app_ids
                scope_ids = previous.get('scopeAppIds')
                if scope_ids is not None and (not isinstance(scope_ids, list) or any(not isinstance(x,str) or not re.fullmatch(r'\d+',x) for x in scope_ids) or len(set(scope_ids)) != len(scope_ids)):
                    raise ValueError('续传任务范围无效')
                current_ids = set(scope_ids) if scope_ids is not None else set(catalog_app_ids(self.catalog_store))
                excluded_ids = previous.get('excludedIds', excluded_ids)
                if not isinstance(excluded_ids, list) or any(not isinstance(x,str) or not re.fullmatch(r'\d+',x) for x in excluded_ids): raise ValueError('续传任务排除清单无效')
                old_ids = [r.get('appId') for r in old if isinstance(r,dict)]
                if (len(old_ids) != len(old) or any(not isinstance(x,str) for x in old_ids) or len(set(old_ids)) != len(old_ids) or
                        not set(old_ids).issubset(current_ids) or not set(retries).issubset(set(old_ids)) or
                        any(r.get('status') not in ('ready','partial','failed','skipped') for r in old) or
                        (previous.get('progress') and previous['progress'].get('total') != len(current_ids))):
                    raise ValueError('目录或历史结果已变化，不能安全续传，请重新同步')
                retained = [r for r in old if r['appId'] not in set(retries)]
            if not resume and not retry_failed:
                from application_config_sync import catalog_app_ids
                scope_ids = catalog_app_ids(self.catalog_store)
            self.config_sync_job = {'status':'queued','startedAt':previous.get('startedAt') if resume else now(),
                                    'version':version,'results':retained,'excludedIds':excluded_ids}
            if retry_failed or (resume and previous.get('mode') == 'retry'): self.config_sync_job['mode'] = 'retry'
            if scope_ids is not None: self.config_sync_job['scopeAppIds'] = scope_ids
            if not resume:
                try:
                    from application_config_log import reset
                    reset(DATA)
                except OSError:
                    self.config_sync_job['logError'] = '详细日志不可用，请检查数据卷'
            self.config_log('task_start', status='resume' if resume else 'retry' if retry_failed else 'start')
            if resume or retry_failed:
                self.config_sync_job['resumedAt'] = now()
                self.config_sync_job['progress'] = {'total':len(scope_ids) if scope_ids is not None else len(current_ids),'completed':len(retained),
                    **{status:sum(r['status']==status for r in retained) for status in ('ready','partial','failed','skipped')}}
            elif scope_ids is not None:
                self.config_sync_job['progress'] = {'total':len(scope_ids),'completed':0, 'ready':0, 'partial':0, 'failed':0, 'skipped':0}
            write(DATA/'application-config-job.json', self.config_sync_job)
            threading.Thread(target=self._run_config_sync, args=(version,snapshot['apps'],repos['repos'],access,retained,scope_ids,excluded_ids), daemon=True, name='application-config-sync').start()
            return {'job':dict(self.config_sync_job)}

    def config_log(self, event, **values):
        try:
            from application_config_log import append
            append(DATA, event, **values)
        except OSError:
            self.config_sync_job['logError'] = '详细日志写入失败，请检查数据卷'

    def config_trace(self, event, **values):
        with self.lock:
            self.config_log(event, **values)
            try:
                from application_config_log import append_unreachable
                append_unreachable(DATA, {'event':event, **values})
            except OSError:
                self.config_sync_job['logError'] = '详细日志写入失败，请检查数据卷'

    def config_exclusions(self):
        from application_config_exclusions import read_exclusions
        with self.lock: return {'applications':read_exclusions(DATA)}

    def update_config_exclusions(self, payload):
        from application_config_exclusions import update_exclusions
        with self.lock:
            items = update_exclusions(DATA, self.config_sync_job.get('results', []), payload.get('appIds'), payload.get('excluded'), write)
            return {'applications':items}

    def start_single_config_sync(self, payload):
        from application_config_sync import catalog_app_ids
        app_id = payload.get('appId')
        if not isinstance(app_id, str) or not re.fullmatch(r'[0-9]+', app_id): raise ValueError('应用 ID 无效')
        with self.lock:
            if self.config_sync_job.get('status') in ('queued', 'running') or self.config_single_job.get('status') in ('queued', 'running'):
                raise ValueError('应用配置同步正在进行，请稍后重试')
            access = self.config_sync_access()
            version, raw = self.catalog_context()
            snapshot = json.loads(raw)
            repos = read(DATA/'versions'/version/'repositories.json', {})
            apps = snapshot.get('apps')
            if not isinstance(apps, list) or not isinstance(repos.get('repos'), list): raise ValueError('当前版本缺少应用或仓库清单')
            if app_id not in catalog_app_ids(self.catalog_store) or sum(str(a.get('id')) == app_id for a in apps) != 1:
                raise ValueError('应用不在当前快照和部署目录中，无法刷新')
            self.config_single_job = {'id':uuid.uuid4().hex, 'status':'queued', 'appId':app_id, 'version':version, 'startedAt':now()}
            write(DATA/'application-config-single-job.json', self.config_single_job)
            threading.Thread(target=self._run_single_config_sync, args=(app_id,version,apps,repos['repos'],access), daemon=True, name='application-config-single').start()
            return {'job':dict(self.config_single_job)}

    def _run_single_config_sync(self, app_id, version, apps, repos, access):
        from application_config_sync import CodeupAuthenticationError, run
        def activity(current):
            with self.lock:
                self.config_single_job.update(status='running', current=current)
                write(DATA/'application-config-single-job.json', self.config_single_job)
        def update(_counts, result):
            with self.lock:
                self.config_single_job['result'] = result
                write(DATA/'application-config-single-job.json', self.config_single_job)
        activity.trace = self.config_trace
        try:
            run(DATA, self.catalog_store, version, apps, repos, access, update, activity, app_ids=[app_id])
            with self.lock:
                result = self.config_single_job.get('result', {})
                status = result.get('status') if result.get('status') in ('ready','partial','failed','skipped') else 'failed'
                self.config_single_job.update(status=status, finishedAt=now(), current=None)
                write(DATA/'application-config-single-job.json', self.config_single_job)
        except Exception as exc:
            with self.lock:
                error = str(exc) if isinstance(exc, (CodeupAuthenticationError, ValueError)) else '单应用同步中断，请检查数据库、数据卷和凭据后重试'
                self.config_single_job.update(status='failed', finishedAt=now(), current=None, error=error)
                write(DATA/'application-config-single-job.json', self.config_single_job)

    def _run_config_sync(self, version, apps, repos, access, previous_results=None, scope_ids=None, excluded_ids=None):
        from application_config_sync import CodeupAuthenticationError, run
        last_activity_write = 0.0
        app_started = None
        def activity(current):
            nonlocal last_activity_write, app_started
            with self.lock:
                previous = self.config_sync_job.get('current') or {}
                if previous.get('appId') != current.get('appId'): app_started = time.monotonic()
                if previous.get('appId') != current.get('appId') or previous.get('phase') != current.get('phase'):
                    self.config_log('phase', **current)
                self.config_sync_job['current'] = current
                stamp = time.monotonic()
                if (stamp - last_activity_write >= 1 or previous.get('appId') != current.get('appId')
                        or previous.get('phase') != current.get('phase')):
                    write(DATA/'application-config-job.json', self.config_sync_job)
                    last_activity_write = stamp
        def trace(event, **values):
            self.config_trace(event, **values)
        activity.trace = trace
        def update(counts, result):
            # Job metadata contains no configuration content or credentials.
            with self.lock:
                self.config_log('app_finish', appId=result.get('appId',''), name=result.get('name',''), status=result.get('status',''),
                                elapsedMs=int((time.monotonic()-app_started)*1000) if app_started is not None else 0,
                                completed=counts['completed'], total=counts['total'])
                self.config_sync_job.update(status='running', progress=counts)
                self.config_sync_job['results'].append(result)
                write(DATA/'application-config-job.json', self.config_sync_job)
        try:
            with self.lock:
                self.config_sync_job['status'] = 'running'
                write(DATA/'application-config-job.json', self.config_sync_job)
            options = {}
            if scope_ids is not None: options['scope_ids'] = scope_ids
            if excluded_ids: options['excluded_ids'] = excluded_ids
            counts = run(DATA, self.catalog_store, version, apps, repos, access, update, activity, previous_results, **options)
            with self.lock:
                status = 'failed' if counts['failed'] and not (counts['ready'] or counts['partial']) else 'partial' if counts['failed'] or counts['partial'] else 'ready'
                self.config_log('task_finish', status=status, completed=counts.get('completed', 0), total=counts.get('total', 0))
                self.config_sync_job.update(status=status, finishedAt=now(), progress=counts, current=None)
                write(DATA/'application-config-job.json', self.config_sync_job)
        except CodeupAuthenticationError as exc:
            with self.lock:
                self.config_log('task_error', status='authentication')
                self.config_sync_job.update(status='failed', finishedAt=now(), error=str(exc))
                write(DATA/'application-config-job.json', self.config_sync_job)
        except Exception:
            with self.lock:
                self.config_log('task_error', status='interrupted')
                self.config_sync_job.update(status='failed', finishedAt=now(), error='应用配置同步中断，请检查数据库、数据卷和凭据后重试')
                write(DATA/'application-config-job.json', self.config_sync_job)

    def catalog_sync_once(self, force_process_refresh=False):
        if not self.catalog_lock.acquire(blocking=False):
            return dict(self.catalog_job)
        try:
            self.catalog_job = {'status': 'running', 'startedAt': now()}
            write(DATA/'catalog-job.json', self.catalog_job)
            identifier, raw = self.catalog_context()
            expected_hash = hashlib.sha256(raw).hexdigest()
            def still_current():
                try:
                    current_id, current_raw = self.catalog_context()
                    return current_id == identifier and hashlib.sha256(current_raw).hexdigest() == expected_hash
                except (CatalogError, OSError):
                    return False
            result = self.catalog_store.import_snapshot(raw, identifier, f'versions/{identifier}/snapshot.json', can_apply=still_current)
            if not result.get('unchanged'):
                self.catalog_store.clear_category_cache()
            cache = getattr(self, 'catalog_process_cache', {})
            if not result.get('historical') and (force_process_refresh or cache.get('version') != identifier or
                    cache.get('snapshotSha256') != expected_hash or cache.get('runId') != result.get('id')):
                from catalog_processes import build_process_observations, process_evidence_digest
                jump_path = DATA/'versions'/identifier/'jumpserver-snapshot.json'
                with jump_path.open('rb') as source:
                    jump_hash = hashlib.file_digest(source, 'sha256').hexdigest()
                assets = None
                process_hash = cache.get('processSha256')
                if cache.get('jumpserverSha256') != jump_hash or not process_hash:
                    assets = read(jump_path, {}).get('assets', [])
                    process_hash = process_evidence_digest(assets)
                reusable = (not force_process_refresh and cache.get('runId') == result.get('id')
                            and cache.get('snapshotSha256') == expected_hash and cache.get('processSha256') == process_hash
                            and cache.get('ruleVersion') == 1 and isinstance(cache.get('observations'), dict))
                if reusable:
                    cache = {**cache, 'version': identifier, 'jumpserverSha256': jump_hash}
                else:
                    inputs = self.catalog_store.application_process_inputs()
                    if inputs['snapshotSha256'] != expected_hash or inputs['runId'] != result.get('id'):
                        raise CatalogError('部署目录已变化，请重新更新进程观察')
                    if assets is None:
                        assets = read(jump_path, {}).get('assets', [])
                    observations = build_process_observations(inputs['rows'], json.loads(raw).get('apps', []), assets)
                    cache = {'version': identifier, 'snapshotSha256': expected_hash, 'runId': inputs['runId'],
                             'jumpserverSha256': jump_hash, 'processSha256': process_hash, 'ruleVersion': 1,
                             'observations': observations, 'refreshedAt': now()}
                if not still_current():
                    raise CatalogError('更新期间快照已切换，本批进程观察未发布')
                write(DATA/'catalog-process-observations.json', cache)
                self.catalog_process_cache = cache
            self.catalog_job = {'status': 'ready', 'finishedAt': now(), 'result': result}
        except CatalogError as exc:
            self.catalog_job = {'status': 'failed', 'finishedAt': now(), 'error': str(exc)}
        except Exception:
            self.catalog_job = {'status': 'failed', 'finishedAt': now(),
                                'error': '部署单元导入未完成，请检查 MySQL 配置和当前快照后重试'}
        finally:
            try:
                write(DATA/'catalog-job.json', self.catalog_job)
            except OSError:
                pass  # Database transaction and the original collection remain independent.
            self.catalog_lock.release()
        return dict(self.catalog_job)

    def start_catalog_sync(self):
        if not self.catalog_store.configured:
            raise CatalogError('部署单元数据库未配置，请通过 Compose 启动 MySQL 或配置 ENVSCOPE_DB_HOST')
        if not self.catalog_lock.locked():
            self.catalog_job = {'status': 'queued'}
            threading.Thread(target=self.catalog_sync_once, args=(True,), daemon=True, name='catalog-import').start()
        return {'job': dict(self.catalog_job)}

    def catalog_loop(self):
        # Independent post-collection consumer: database failure cannot fail a sync.
        while True:
            self.catalog_sync_once()
            time.sleep(30)

    def catalog_query(self, params):
        query = params.get('q', [''])[0].strip()
        if len(query) > 200:
            raise CatalogInputError('搜索内容不能超过 200 个字符')
        presence = params.get('presence', ['present'])[0]
        environment = params.get('environment', [None])[0]
        unit_id = params.get('unitId', [None])[0]
        category = params.get('category', [None])[0]
        business = params.get('business', [None])[0]
        if business not in (None, 'group', 'travel', 'other'):
            raise CatalogInputError('业务分类无效')
        if category is not None and (not category or len(category) > 100):
            raise CatalogInputError('部署单元类型无效')
        if presence not in ('present', 'all') or environment not in (None, *ENVIRONMENTS_CATALOG):
            raise CatalogInputError('部署单元筛选条件无效')
        if unit_id and not re.fullmatch(r'[0-9a-f-]{36}', unit_id):
            raise CatalogInputError('部署单元 ID 无效')
        result = self.catalog_store.read(query=query, page=bounded_int(params, 'page', 1, 1, 1000000),
            page_size=bounded_int(params, 'pageSize', 20, 1, 100), presence=presence,
            unit_id=unit_id, environment=environment, category=category, business=business)
        identifier, raw = self.catalog_context()
        if unit_id:
            add_dms_instance_ips(result.get('instances', []))
        current_snapshot = json.loads(raw)
        current_hash = hashlib.sha256(raw).hexdigest()
        if unit_id and result.get('unitType') == 'APPLICATION':
            cache = getattr(self, 'catalog_process_cache', {})
            valid = cache.get('version') == identifier and cache.get('snapshotSha256') == current_hash and bool(result['source'] and result['source']['snapshotSha256'] == current_hash and result['source'].get('runId') == cache.get('runId'))
            for instance in result.get('instances', []):
                instance['processObservation'] = (cache.get('observations', {}).get(instance['id']) if valid and instance.get('presenceStatus') == 'PRESENT' else None) or {'status': 'UNKNOWN', 'reason': '进程观察尚未更新，请从当前快照创建或更新'}
        result['activeSnapshot'] = {'version': identifier, 'collectedAt': current_snapshot.get('collectedAt'),
                                    'matchesCatalog': bool(result['source'] and result['source']['snapshotSha256'] == current_hash)}
        result['job'] = dict(self.catalog_job)
        return result

    def catalog_application_domains(self):
        result = self.catalog_store.application_domains()
        _, raw = self.catalog_context()
        result['matchesCatalog'] = result.pop('snapshotSha256') == hashlib.sha256(raw).hexdigest()
        return result

    def catalog_server_business(self):
        result = self.catalog_store.server_business_evidence()
        identifier, raw = self.catalog_context()
        result['matchesCatalog'] = result.pop('snapshotSha256') == hashlib.sha256(raw).hexdigest()
        result['snapshotVersion'] = identifier
        result['ecsFetchedAt'] = read(DATA/'versions'/identifier/'ecs-snapshot.json', {}).get('fetchedAt')
        return result

    def version(self, identifier):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效版本')
        folder = DATA/'versions'/identifier
        report = read(folder/'version.json')
        if not report or report['status'] != 'ready': raise ValueError('只能切换到完整版本')
        validate(folder)
        return folder

    def runtime_snapshot_folder(self, identifier):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效版本')
        folder = DATA/'versions'/identifier
        if read(folder/'version.json', {}).get('status') != 'ready':
            raise ValueError('数据版本不可用')
        return folder

    @staticmethod
    @lru_cache(maxsize=4)
    def runtime_inventory_date(folder):
        return read(folder/'snapshot.json', {}).get('collectedAt')

    def runtime_snapshot_manifest(self):
        identifier = read(DATA/'current.json', {}).get('id')
        folder = self.runtime_snapshot_folder(identifier)
        return {'version': identifier, 'inventoryDate': self.runtime_inventory_date(folder)}

    def runtime_snapshot(self, identifier, name):
        """Serve only frontend inputs, resolved against a single ready version."""
        if name not in FILES + OPTIONAL_FILES + TOPOLOGY_STATIC_FILES + JUMPSERVER_VIEWS:
            raise ValueError('不支持的快照')
        folder = self.runtime_snapshot_folder(identifier)
        if name in JUMPSERVER_VIEWS:
            return jumpserver_view(folder/'jumpserver-snapshot.json', name)
        path = APP/'lib'/name if name in TOPOLOGY_STATIC_FILES else folder/name
        try:
            return path.read_bytes()
        except FileNotFoundError:
            if name not in OPTIONAL_DEFAULTS:
                raise
            return json.dumps(OPTIONAL_DEFAULTS[name]).encode()

    def git_check_state(self):
        with self.lock:
            return {'job': dict(self.git_check_job), 'result': read(DATA/'checks/git-address/latest.json')}

    def start_git_check(self):
        with self.lock:
            if self.git_check_job['status'] == 'running':
                raise ValueError('Git 地址检查正在进行')
            if not aliyun_configured(credentials()):
                raise ValueError('请先在设置中配置阿里云凭据')
            identifier, raw = self.catalog_context()
            snapshot = json.loads(raw)
            saved = credentials()
            self.git_check_job = {'status': 'running', 'startedAt': now(), 'completed': 0, 'total': 0}

            def run():
                from git_address_check import GitCheckAuthenticationError, check_snapshot
                try:
                    def progress(done, total):
                        with self.lock:
                            self.git_check_job.update(completed=done, total=total)
                    results = check_snapshot(snapshot, saved, progress)
                    result = {'version': identifier, 'snapshotCollectedAt': snapshot.get('collectedAt'),
                              'checkedAt': now(), 'apps': results}
                    with self.lock:
                        write(DATA/'checks/git-address/latest.json', result)
                        self.git_check_job.update(status='complete', finishedAt=now())
                except GitCheckAuthenticationError as exc:
                    with self.lock:
                        self.git_check_job.update(status='failed', finishedAt=now(), error=str(exc))
                except Exception:
                    with self.lock:
                        self.git_check_job.update(status='failed', finishedAt=now(), error='检查失败，请核对凭据及网络后重试')
            threading.Thread(target=run, daemon=True).start()
            return dict(self.git_check_job)

    def kong_cache_scope(self, unit_id, gateway=None):
        if not isinstance(unit_id, str) or not re.fullmatch(r'[0-9a-f-]{36}', unit_id): raise ValueError('无效部署单元')
        import sys
        directory = str(APP/'runtime'/'environment_inspection')
        if directory not in sys.path: sys.path.insert(0, directory)
        import kong_scan
        data = self.catalog_store.read(unit_id=unit_id, presence='present')
        units = self.catalog_store.read(query=data.get('unitName') or '', category='Kong', page_size=100).get('units', [])
        if data.get('unitType') != 'MIDDLEWARE' or not any(u.get('id') == unit_id and u.get('appType') == 'Kong' for u in units): raise ValueError('仅 Kong 部署单元支持查看')
        ips = {x.get('ip') for x in data.get('instances', []) if x.get('ip')}
        scopes = [(env, ip) for env, hosts in kong_scan.GATEWAYS.items() for ip in hosts if ip in ips and (gateway is None or ip == gateway)]
        if (gateway is None and len(ips) != 1) or len(scopes) != 1: raise ValueError('此实例无法唯一对应已配置的 Kong 网关')
        return scopes[0]

    def kong_config_view(self, unit_id, gateway):
        if not gateway: raise ValueError('请选择网关实例')
        environment, host = self.kong_cache_scope(unit_id, gateway)
        import kong_scan
        cached = kong_scan.read_cache(environment, host)
        return {'gateway': host, 'environment': environment, 'observedAt': cached.get('observedAt') if cached else None,
                'config': cached.get('config') if cached else None}

    def environment_check_state(self, identifier):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效巡检任务 ID')
        # Job files are atomically replaced by save_environment_check(). Reading
        # them must not wait behind unrelated work holding the service lock.
        job = read(DATA/'checks'/identifier/'environment-job.json')
        if not job: raise ValueError('巡检任务不存在')
        folder = DATA/'checks'/identifier/'inspection'
        report_ready = job.get('status') != 'running' and (folder/'巡检结果.xlsx').is_file() and (folder/'inspection-status.json').is_file()
        if report_ready:
            self.present_environment_check_completion(job)
        return {'job': job, 'reportReady': report_ready}

    @staticmethod
    def present_environment_check_completion(job):
        if job.get('status') != 'partial' or not job.get('results'):
            return

        def completed_row(row):
            if not isinstance(row, list) or len(row) != 3:
                return row
            name, state, note = row
            if name == 'Dubbo' and state == 'UNKNOWN' and note == '非Dubbo 服务':
                return [name, 'COMPLETE', note]
            if state != 'PARTIAL' or name not in ('Nginx', 'Kong网关') or not isinstance(note, str):
                return row
            summary, *limits = note.split('；')
            if name == 'Nginx':
                match = re.fullmatch(r'已分析：Nginx 服务器 [1-9]\d* 台，\d+ 个配置文件', summary)
                if match and limits and re.fullmatch(r'匹配 Location \d+ 个', limits[0]) and (
                    len(limits) == 1 or len(limits) == 2 and re.fullmatch(
                        r'API 监测使用旧版本 .+（生成于 .+），匹配当前端点，可能已过期', limits[1])
                ):
                    return [name, 'COMPLETE', note]
            if name == 'Kong网关':
                match = re.fullmatch(r'查询 [1-9]\d* 个网关(（[0-9., ]+）)?，匹配 \d+ 条(?: upstream target)?', summary)
                if match and (match[1] or limits) and all(re.fullmatch(
                    r'[0-9.]+ 使用 Kong 配置缓存（观察时间 [^）]+），配置可能已变化', limit
                ) for limit in limits):
                    return [name, 'COMPLETE', note]
            return row

        # Older reports counted provenance notices as incomplete. Apply the
        # current completion rules to known summaries without rewriting reports.
        rows = [completed_row(row) for row in job['results']]
        if rows == job['results']:
            return
        job['results'] = rows
        for item in job.get('items', []):
            details = item.get('details') or []
            if len(details) == 1 and not item.get('reason') and item.get('status') in ('partial', 'unknown'):
                row = completed_row(details[0])
                if row != details[0]:
                    item.update(status='complete', details=[row])
        if job.get('items') and all(i.get('status') in ('complete', 'skipped') for i in job['items']) and all(
            isinstance(row, list) and len(row) > 1 and row[1] in ('COMPLETE', 'SKIPPED') for row in rows
        ):
            job['status'] = 'complete'

    def environment_check_history(self, unit_id, environment, before=None, limit=20):
        if not isinstance(unit_id, str) or not re.fullmatch(r'[0-9a-f-]{36}', unit_id) or environment not in REQUEST_ENVIRONMENTS:
            raise ValueError('无效部署单元或环境')
        if before is not None and (not isinstance(before, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', before)):
            raise ValueError('无效历史游标')
        if type(limit) is not int or not 1 <= limit <= 50: raise ValueError('无效历史条数')
        root = DATA/'checks'
        if not root.is_dir(): return {'jobs':[], 'nextCursor':None}
        jobs = []
        for folder in sorted(root.iterdir(), key=lambda p:p.name, reverse=True):
            identifier = folder.name
            if before and identifier >= before: continue
            if not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier) or folder.is_symlink() or not folder.is_dir(): continue
            try:
                job = read(folder/'environment-job.json')
                if not isinstance(job, dict) or job.get('id') != identifier or job.get('unitId') != unit_id or job.get('environment') != environment: continue
                report = folder/'inspection'
                report_ready = job.get('status') != 'running' and (report/'巡检结果.xlsx').is_file() and (report/'inspection-status.json').is_file()
                if report_ready:
                    self.present_environment_check_completion(job)
                jobs.append({'id':identifier, 'startedAt':job.get('startedAt'), 'finishedAt':job.get('finishedAt'),
                    'status':job.get('status'), 'sourceVersion':job.get('sourceVersion'),
                    'selectedItems':job.get('selectedItems') or [x.get('name') for x in job.get('items', []) if isinstance(x, dict) and x.get('status') != 'skipped' and x.get('name') != '生成 Excel 报告'],
                    'reportReady':report_ready})
                if len(jobs) > limit: break
            except (OSError, ValueError, TypeError, AttributeError):
                continue
        return {'jobs':jobs[:limit], 'nextCursor':jobs[limit-1]['id'] if len(jobs) > limit else None}

    def active_environment_check(self, unit_id, environment):
        if not isinstance(unit_id, str) or not re.fullmatch(r'[0-9a-f-]{36}', unit_id) or environment not in REQUEST_ENVIRONMENTS:
            raise ValueError('无效部署单元或环境')
        job = read(DATA/'checks/environment-latest.json')
        if not job or job.get('status') != 'running' or job.get('unitId') != unit_id or job.get('environment') != environment:
            return {'job': None}
        return self.environment_check_state(job.get('id'))

    def require_source_environments(self, unit_id):
        data = self.catalog_store.read(unit_id=unit_id, presence='present')
        if any(row.get('sourceEnvironment', row.get('environment')) != row.get('environment') for row in data.get('instances', [])):
            raise ValueError('实例目录环境与 DevOps 来源环境不一致，暂不能执行巡检或调整 DevOps 配置')

    def environment_check_preview(self, unit_id, environment):
        from application_check import ips
        if not isinstance(unit_id, str) or not re.fullmatch(r'[0-9a-f-]{36}', unit_id) or environment not in REQUEST_ENVIRONMENTS:
            raise ValueError('无效部署单元或环境')
        self.require_source_environments(unit_id)
        data = self.catalog_query({'unitId':[unit_id], 'environment':[environment], 'presence':['present']})
        if data.get('unitType') != 'APPLICATION': raise ValueError('仅应用部署单元支持环境巡检')
        if not data.get('activeSnapshot', {}).get('matchesCatalog'): raise ValueError('目录与当前快照不同，请先更新部署单元')
        rows = data.get('instances', [])
        if not rows: raise ValueError('该环境没有可巡检的部署实例')
        source = data['activeSnapshot']['version']
        snapshot = read(DATA/'versions'/source/'jumpserver-snapshot.json', {})
        targets, nodes = [], []
        for row in rows:
            observation = row.get('processObservation') or {}
            assets = [asset for asset in snapshot.get('assets', []) if row.get('ip') in ips(asset.get('ip'))]
            pid = observation.get('pid')
            processes = [process for process in (assets[0].get('inspection') or {}).get('processes', []) if process.get('pid') == pid] if len(assets) == 1 else []
            valid = observation.get('status') == 'MATCHED' and len(processes) == 1 and bool(observation.get('startedAt')) and processes[0].get('startedAt') == observation.get('startedAt')
            item = {'instanceId':row['id'], 'ip':row.get('ip'), 'pid':pid if valid else None, 'name':'TCP 上下游检测',
                    'status':'pending' if valid else 'unresolved', 'reason':None if valid else observation.get('reason', '进程或资产未能唯一确认')}
            nodes.append(item)
            targets.append({'instanceId':row['id'], 'ip':row.get('ip'), 'assetId':assets[0]['id'] if valid else None,
                            'pid':pid if valid else None, 'startedAt':observation.get('startedAt') if valid else None,
                            'ports':observation.get('ports', []) if valid else [],
                            'reason':None if valid else item['reason']})
        keys = [(target['assetId'], target['pid']) for target in targets if target['assetId']]
        for index, target in enumerate(targets):
            if target['assetId'] and keys.count((target['assetId'], target['pid'])) > 1:
                target.update(assetId=None, pid=None, startedAt=None, ports=[], reason='多个部署实例对应同一进程，关联待确认')
                nodes[index].update(status='unresolved', reason=target['reason'], pid=None)
        return data, targets, nodes

    def start_environment_check(self, payload):
        unit_id, environment = payload.get('unitId'), payload.get('environment')
        if not isinstance(unit_id, str) or not re.fullmatch(r'[0-9a-f-]{36}', unit_id) or environment not in REQUEST_ENVIRONMENTS:
            raise ValueError('无效部署单元或环境')
        with self.lock:
            if self.environment_check_job and self.environment_check_job.get('status') == 'running':
                if self.environment_check_job.get('unitId') == unit_id and self.environment_check_job.get('environment') == environment:
                    return {'job':deepcopy(self.environment_check_job)}
                raise ValueError('已有环境巡检任务正在运行')
            if self.check_job and self.check_job.get('status') == 'running': raise ValueError('请等待当前应用检测完成')
            if self.files_lock.locked() or self.archive_job and self.archive_job.get('status') == 'running': raise ValueError('请等待应用文件读取或下载完成')
            if self.job and self.job.get('status') == 'running' or any(j.get('status') == 'running' for j in self.extra_jobs): raise ValueError('请等待当前采集或版本切换完成')
            data, targets, nodes = self.environment_check_preview(unit_id, environment)
            source = data['activeSnapshot']['version']
            names = ['Nginx', '配置引用', 'Kong网关', 'API 流量', 'DNS', '进程与 JVM', '日志采集与分析', '应用配置与关联组件', 'Dubbo', 'XXL-Job 任务定义', 'TCP 检查']
            selected = payload.get('items')
            duration = payload.get('tcpDuration', 300)
            traffic_days = payload.get('apiTrafficDays', 1)
            if type(traffic_days) is not int or traffic_days not in (1,2,3,7,14,21,30): raise ValueError('无效 API 流量分析范围')
            node_ids = payload.get('tcpNodeIds', [])
            if not isinstance(selected, list) or not selected or any(not isinstance(x, str) or x not in names for x in selected) or len(set(selected)) != len(selected): raise ValueError('请选择有效巡检项目')
            if type(duration) is not int or duration not in (30, 60, 120, 300): raise ValueError('无效 TCP 巡检时长')
            if not isinstance(node_ids, list) or any(not isinstance(x, str) for x in node_ids) or len(set(node_ids)) != len(node_ids) or not set(node_ids).issubset({n['instanceId'] for n in nodes}): raise ValueError('无效 TCP 巡检节点')
            if 'TCP 检查' in selected and not node_ids: raise ValueError('请选择 TCP 巡检节点')
            if 'TCP 检查' not in selected:
                node_ids = []
            for node in nodes:
                if node['instanceId'] not in node_ids: node.update(status='skipped', reason='未选择 TCP 巡检')
            identifier = datetime.now(TZ).strftime('%Y%m%d-%H%M%S-%f')
            app_id = data.get('appId')
            if not app_id: raise ValueError('部署单元没有可确认的来源应用 ID')
            self.environment_check_job = {'id':identifier, 'status':'running', 'unitId':unit_id, 'unitName':data.get('unitName'),
                'appId':str(app_id), 'environment':environment, 'sourceVersion':source, 'startedAt':now(),
                'items':[{'name':name, 'status':'pending' if name in selected else 'skipped'} for name in names] + [{'name':'生成 Excel 报告', 'status':'pending'}], 'selectedItems':selected, 'tcpDuration':duration, 'apiTrafficDays':traffic_days, 'tcpNodeIds':node_ids, 'nodes':nodes, 'events':[]}
            targets_path = DATA/'checks'/identifier/'inspection-targets.json'
            write(targets_path, targets)
            write(DATA/'checks'/identifier/'tcp-targets.json', [t for t in targets if t['instanceId'] in node_ids])
            self.save_environment_check()
            threading.Thread(target=self.work_environment_check, args=(identifier,), daemon=True, name='environment-check').start()
            return {'job':deepcopy(self.environment_check_job)}

    def save_environment_check(self):
        job = self.environment_check_job
        write(DATA/'checks'/job['id']/'environment-job.json', job)
        write(DATA/'checks/environment-latest.json', job)

    @staticmethod
    def environment_check_stage_result(rows):
        if not rows: return 'unknown'
        values = [str(row[1]).upper() for row in rows if len(row) > 1]
        if not values or all(value == 'UNKNOWN' for value in values): return 'unknown'
        if all(value == 'FAILED' for value in values): return 'failed'
        if any(value in ('FAILED', 'UNKNOWN', 'PARTIAL') for value in values): return 'partial'
        return 'complete'

    def work_environment_check(self, identifier):
        import sys
        job = self.environment_check_job
        folder = DATA/'checks'/identifier
        output = folder/'inspection'
        command = [sys.executable, str(APP/'runtime'/'environment_inspection'/'run.py'),
            '--app-id',job['appId'], '--environment',job['environment'], '--version',job['sourceVersion'],
            '--targets',str(folder/'inspection-targets.json'), '--tcp-targets',str(folder/'tcp-targets.json'), '--tcp-duration',str(job['tcpDuration']), '--api-traffic-days',str(job.get('apiTrafficDays', 1)), '--items',json.dumps(job['selectedItems'], ensure_ascii=False), '--output',str(output)]
        groups = {'Nginx 与配置引用': [('Nginx', 'Nginx'), ('配置引用', '配置引用')],
                  '进程与 JVM、日志分析': [('进程与 JVM', '当前进程 '), ('日志采集与分析', '应用日志 ')]}
        try:
            env = dict(os.environ, ENVSCOPE_DATA=str(DATA))
            process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, env=env)
            for line in process.stdout:
                try: event = json.loads(line)
                except ValueError: continue
                with self.lock:
                    job = self.environment_check_job
                    name = event.get('name')
                    entries = groups.get(name, [(name, None)])
                    indexes = [(i, prefix) for selected, prefix in entries for i, item in enumerate(job['items']) if item['name'] == selected and item['status'] != 'skipped']
                    if event.get('event') == 'stage' and indexes:
                        for index, _ in indexes: job['items'][index]['status'] = 'running'
                        job['currentIndex'] = indexes[0][0]
                    elif event.get('event') == 'stage_end' and indexes:
                        for index, prefix in indexes:
                            rows = [row for row in event.get('rows', []) if not prefix or row[0] == prefix or prefix.endswith(' ') and row[0].startswith(prefix)]
                            job['items'][index].update(status=self.environment_check_stage_result(rows), details=rows)
                    elif event.get('event') == 'log':
                        message = str(event.get('message') or '')[:500]
                        job['events'].append({'at':now(), 'item':job.get('currentIndex'), 'message':message})
                        del job['events'][:-200]
                    elif event.get('event') == 'node':
                        node = next((node for node in job['nodes'] if node['instanceId'] == event.get('instanceId')), None)
                        if node is not None and node['status'] != 'unresolved':
                            node.update(status=event.get('status', 'unknown'), reason=event.get('reason'))
                    self.save_environment_check()
            rc = process.wait()
            with self.lock:
                job = self.environment_check_job
                status_path = output/'inspection-status.json'
                if rc or not (output/'巡检结果.xlsx').is_file() or not status_path.is_file():
                    for item in job['items']:
                        if item['status'] in ('running', 'pending'): item.update(status='failed', reason='巡检任务中断')
                    job.update(status='failed', finishedAt=now(), error='巡检任务执行失败，请检查任务日志后重试')
                else:
                    report = read(status_path, {})
                    rows = report.get('status', [])
                    job['items'][-1]['status'] = 'complete'
                    for item in job['items']:
                        if item['status'] in ('running', 'pending'): item.update(status='unknown', reason='该检查未执行')
                    incomplete = any(len(row) > 1 and str(row[1]).upper() in ('FAILED', 'UNKNOWN', 'PARTIAL') for row in rows)
                    job['status'] = 'complete' if not incomplete and all(item['status'] in ('complete', 'skipped') for item in job['items']) else 'partial'
                    job.update(finishedAt=now(), results=rows)
                    if report.get('appName'):
                        job['appName'] = report['appName']
                for node in job['nodes']:
                    if node['status'] in ('running', 'pending'): node.update(status='unknown', reason='TCP 检查未完成')
                self.save_environment_check()
        except Exception:
            with self.lock:
                job = self.environment_check_job
                for item in job['items']:
                    if item['status'] in ('running', 'pending'): item.update(status='failed', reason='巡检执行中断')
                for node in job['nodes']:
                    if node['status'] in ('running', 'pending'): node.update(status='unknown', reason='TCP 检查未完成')
                job.update(status='failed', finishedAt=now(), error='巡检执行中断，请重试')
                self.save_environment_check()

    def environment_check_report(self, identifier):
        state = self.environment_check_state(identifier)
        if not state['reportReady']: raise ValueError('巡检报告尚未生成')
        job = state['job']
        stamp = identifier
        for value in (job.get('finishedAt'), job.get('startedAt')):
            if not isinstance(value, str):
                continue
            try:
                date = datetime.fromisoformat(value)
            except ValueError:
                continue
            date = date.astimezone(TZ) if date.tzinfo else date.replace(tzinfo=TZ)
            stamp = date.strftime('%Y-%m-%d-%H-%M-%S')
            break
        name = re.sub(r'[<>:"/\\|?*\x00-\x1f\x7f]', '_', str(job.get('appName') or job.get('unitName') or ''))
        name = name.strip(' .')[:55].rstrip(' .') or 'inspection'
        filename = f'{name}-{stamp}.xlsx'
        fallback = filename if filename.isascii() else f'inspection-{stamp}.xlsx'
        disposition = f"attachment; filename=\"{fallback}\"; filename*=UTF-8''{quote(filename, safe='')}"
        return DATA/'checks'/identifier/'inspection'/'巡检结果.xlsx', disposition

    def application_check_state(self, identifier=None):
        with self.lock:
            if identifier is None:
                job = self.check_job
            else:
                if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
                    raise ValueError('无效核验任务 ID')
                job = read(DATA/'checks'/identifier/'job.json')
                if not job: raise ValueError('核验任务不存在')
            result = read(DATA/'checks'/job['id']/'report.json') if job else None
            return {'job':deepcopy(job), 'report':result}

    def start_application_check(self, payload):
        with self.lock:
            if self.environment_check_job and self.environment_check_job.get('status') == 'running':
                raise ValueError('请等待环境巡检完成后再开始检测')
            if self.jvm_job and self.jvm_job.get('status') == 'running':
                raise ValueError('请等待 JVM 堆分析完成后再开始检测')
            if self.files_lock.locked():
                raise ValueError('请等待应用文件读取或下载完成后再开始检测')
            if self.archive_job and self.archive_job.get('status') == 'running':
                raise ValueError('请等待日志下载完成后再开始检测')
            if self.check_job and self.check_job.get('status') == 'running':
                raise ValueError('已有应用核验任务正在运行')
            if self.job and self.job.get('status') == 'running' or any(j.get('status') == 'running' for j in self.extra_jobs):
                raise ValueError('请等待当前采集或版本切换完成后再核验')
            saved = credentials()
            if not saved.get('jumpserver', {}).get('value'):
                raise ValueError('请先保存 JumpServer Cookie')
            pid, duration, environment = payload.get('pid'), payload.get('duration', 30), payload.get('environment')
            if type(pid) is not int or not 0 < pid <= 2**31-1: raise ValueError('无效进程 ID')
            if type(duration) is not int or not 10 <= duration <= 300: raise ValueError('观察时间必须为 10–300 秒')
            if environment is not None and environment not in REQUEST_ENVIRONMENTS: raise ValueError('无效部署环境')
            source, folder, snapshot, asset, selected = self.application_process_target(payload)
            identifier = datetime.now(TZ).strftime('%Y%m%d-%H%M%S-%f')
            self.check_cancel = threading.Event()
            self.check_job = {'id':identifier, 'status':'running', 'phase':'正在通过 JumpServer 登录目标服务器',
                'startedAt':now(), 'sourceVersion':source, 'assetId':asset['id'], 'pid':pid,
                'environment':environment, 'duration':duration, 'progress':{}, 'activities':[], 'events':[]}
            self.update_application_check_progress(identifier, self.check_job['phase'],
                stage='login', serverIp=asset.get('ip'))
            threading.Thread(target=self.work_application_check,
                args=(identifier, asset, selected, snapshot, read(folder/'snapshot.json', {}), saved,
                      read(DATA/'secrets/ip-password-map.json', {}), environment, duration, self.check_cancel),
                daemon=True, name='application-check').start()
            return self.application_check_state(identifier)

    def update_application_check_progress(self, identifier, phase, *, scope='target', assetId=None,
                                          serverIp=None, stage=None, **stats):
        """Persist bounded, locally authored activity; never capture terminal output."""
        with self.lock:
            job = self.check_job
            if not job or job['id'] != identifier or job['status'] != 'running':
                return
            stamp = now()
            key = 'target' if scope == 'target' else 'peer:'+assetId
            activities = job.setdefault('activities', [])
            current = next((item for item in activities if item['key'] == key), None)
            if current is None:
                current = {'key':key, 'scope':scope, 'serverIp':serverIp}
                activities.append(current)
            current.update(phase=phase, stage=stage, updatedAt=stamp)
            if 'samples' in stats: current['samples'] = stats['samples']
            if scope == 'target':
                job['phase'] = phase
                job.setdefault('progress', {}).update({k:v for k,v in stats.items() if k in (
                    'samples', 'elapsedSeconds', 'samplingStartedAt', 'samplingFinishedAt',
                    'lastObservedAt', 'upstream', 'downstream')})
                if 'environment' in stats: job['environment'] = stats['environment']
            job['updatedAt'] = stamp
            events = job.setdefault('events', [])
            if not events or (events[-1]['key'], events[-1]['message']) != (key, phase):
                events.append({'at':stamp, 'key':key, 'scope':scope, 'serverIp':serverIp, 'message':phase})
                del events[:-60]
            write(DATA/'checks/latest.json', job)
            write(DATA/'checks'/identifier/'job.json', job)

    def work_application_check(self, identifier, asset, process, snapshot, inventory, saved, ip_map, environment, duration, cancel):
        def progress(phase, **details):
            if cancel.is_set() and details.get('scope', 'target') == 'target':
                return
            self.update_application_check_progress(identifier, phase, **details)
        try:
            from application_check import inspect_application
            report = inspect_application(asset, process, inventory.get('apps', []), snapshot.get('assets', []),
                saved, ip_map, environment, duration, cancel=cancel, progress=progress)
            report.update(taskId=identifier, sourceVersion=self.check_job['sourceVersion'])
            write(DATA/'checks'/identifier/'report.json', report)
            status = report['status']
            phase = {'complete':'核验完成', 'partial':'核验完成，部分信息未能确认',
                     'failed':'核验失败，请查看结果中的原因', 'cancelled':'核验已取消，已保留观察证据'}[status]
        except Exception as exc:
            status, phase = 'failed', '应用核验执行异常，请查看报告中的错误代码'
            error = {'stage':'worker', 'code':'CHECK_INTERNAL_ERROR', 'exitCode':None,
                     'message':'内部核验异常：'+type(exc).__name__, 'diagnostics':[]}
            write(DATA/'checks'/identifier/'report.json', {
                'schemaVersion':1, 'taskId':identifier, 'sourceVersion':self.check_job['sourceVersion'],
                'status':'failed', 'startedAt':self.check_job['startedAt'], 'finishedAt':now(),
                'environment':environment, 'target':{'assetId':asset['id'],'serverIp':asset.get('ip'),'pid':process['pid']},
                'upstream':[], 'downstream':[], 'warnings':[error['message']], 'error':error,
                'coverage':{'method':'ss-polling','requestedSeconds':duration,'limitations':[]}})
        with self.lock:
            self.update_application_check_progress(identifier, phase, stage=status, serverIp=asset.get('ip'))
            sampling = self.check_job.get('progress', {})
            if sampling.get('samplingStartedAt'):
                sampling.setdefault('samplingFinishedAt', now())
            for activity in self.check_job.get('activities', []):
                if activity['stage'] not in ('complete', 'partial', 'failed', 'cancelled'):
                    activity.update(stage=status, phase='任务已结束', updatedAt=now())
            self.check_job.update(status=status, phase=phase, finishedAt=now())
            if 'report' in locals(): self.check_job['environment'] = report.get('environment')
            write(DATA/'checks/latest.json', self.check_job)
            write(DATA/'checks'/identifier/'job.json', self.check_job)

    def cancel_application_check(self, identifier):
        with self.lock:
            if not self.check_job or self.check_job['id'] != identifier:
                raise ValueError('核验任务不存在')
            if self.check_job['status'] == 'running':
                self.check_cancel.set()
                self.update_application_check_progress(identifier, '正在结束检查并保存已观察证据', stage='cancelling')
            return self.application_check_state(identifier)

    def jvm_analysis_state(self, identifier=None):
        from jvm_heap import displayed_heap_sizing

        with self.lock:
            if identifier is None:
                job = self.jvm_job
            else:
                if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
                    raise ValueError('无效 JVM 分析任务 ID')
                job = read(DATA/'jvm'/identifier/'job.json')
                if not job: raise ValueError('JVM 分析任务不存在')
            report = read(DATA/'jvm'/job['id']/'report.json') if job else None
            return {'job': deepcopy(job), 'report': report,
                    'recommendation': displayed_heap_sizing(report, job['id']) if job else None}

    def devops_jvm_adjustment(self, payload):
        from devops_jvm import DevopsJvm
        unit_id, environment = payload.get('unitId'), payload.get('environment')
        xms, xmx = payload.get('xmsNew') or '', payload.get('xmxNew') or ''
        gc_path = payload.get('gcLogPath') or '' if payload.get('addGc') is True else ''
        if payload.get('addGc') is True and not gc_path: raise ValueError('请填写 GC 日志文件绝对路径')
        if not isinstance(gc_path, str): raise ValueError('GC 日志路径无效')
        if not isinstance(unit_id, str) or not isinstance(xms, str) or not isinstance(xmx, str):
            raise ValueError('请求参数无效')
        if len(xms) > 32 or len(xmx) > 32: raise ValueError('堆大小格式无效')
        with self.devops_jvm_lock:
            self.require_source_environments(unit_id)
            unit = self.catalog_store.read(unit_id=unit_id, environment=environment, presence='present')
            app_id = unit.get('appId')
            if unit.get('unitType') != 'APPLICATION' or not re.fullmatch(r'\d+', str(app_id or '')):
                raise ValueError('部署单元没有唯一的 DevOps 应用身份')
            client = DevopsJvm((credentials().get('devops') or {}).get('value'))
            targets, digest = client.plan(str(app_id), environment, xms, xmx, gc_path)
            public = lambda t: {k:t[k] for k in ('ip','deploy','resource','beforeXms','beforeXmx','afterXms','afterXmx','gcAdded')}
            if payload.get('action') == 'preview':
                return {'appId':str(app_id), 'environment':environment, 'token':digest, 'instances':[public(t) for t in targets]}
            if payload.get('action') != 'apply' or payload.get('token') != digest:
                raise ValueError('配置或实例已变化，请重新预览')
            results = []
            for index, target in enumerate(targets):
                result = public(target)
                try:
                    current = client.page(target['resource'])
                    if current != target['rows']: raise ValueError('提交前配置已变化，请重新预览')
                    if [row for _, row in current] == target['changed']:
                        result['status'] = 'unchanged'; results.append(result); continue
                    client.save(target['changed'])
                    after = client.page(target['resource'])
                    if [row for _, row in after] != target['changed']:
                        raise ValueError('提交后回读不一致，请检查 DevOps 配置')
                    result['status'] = 'updated'
                    try:
                        self.catalog_store.save_jvm_adjustment({'unitId':unit_id, 'environment':environment,
                            'ip':target['ip'], 'currentJvmConfig':f"-Xms{target['beforeXms']} -Xmx{target['beforeXmx']}",
                            'xmsNew':xms, 'xmxNew':xmx, 'note':'\n'.join(filter(None, [payload.get('note'), '追加 GC 参数：' + ' '.join(target['gcAdded']) if target['gcAdded'] else None])), 'source':'DEVOPS'})
                    except Exception:
                        result['warning'] = 'DevOps 已更新，但调整记录保存失败'
                except Exception as exc:
                    result.update(status='unknown', error=str(exc) if isinstance(exc, ValueError) else '更新结果不确定，请检查 DevOps')
                    results.append(result)
                    results.extend({**public(t), 'status':'not_attempted'} for t in targets[index+1:])
                    break
                results.append(result)
            return {'appId':str(app_id), 'environment':environment, 'instances':results}

    def jvm_process_history(self, asset_id, pid, history_only=False):
        """Restore sizing evidence for the current JVM or a read-only archived JVM."""
        from jvm_heap import displayed_heap_sizing

        with self.lock:
            source, start = None, None
            if not history_only:
                try:
                    source, _, _, _, selected = self.application_process_target({'asset': asset_id, 'pid': pid})
                    start = selected.get('startedAt')
                except ValueError:
                    history_only = True
            state = {'job': None, 'report': None, 'recommendation': None, 'historical': history_only}
            if not start and not history_only:
                return state
            legacy_starts = {}
            for job_file in sorted((DATA/'jvm').glob('*/job.json'), reverse=True):
                identifier = job_file.parent.name
                if not re.fullmatch(r'\d{8}-\d{6}-\d{6}', identifier):
                    continue
                job = read(job_file, {})
                if (job.get('assetId'), job.get('pid')) != (asset_id, pid):
                    continue
                job_start = job.get('processStartedAt')
                version = job.get('sourceVersion')
                if not job_start and version == source:
                    job_start = start
                elif not job_start and isinstance(version, str) and re.fullmatch(r'[A-Za-z0-9-]{1,80}', version):
                    if version not in legacy_starts:
                        snapshot = read(DATA/'versions'/version/'jumpserver-snapshot.json', {})
                        matches = [p.get('startedAt') for asset in snapshot.get('assets', []) if asset.get('id') == asset_id
                                   for p in (asset.get('inspection') or {}).get('processes', []) if p.get('pid') == pid]
                        legacy_starts[version] = matches[0] if len(matches) == 1 else None
                    job_start = legacy_starts[version]
                report_file = job_file.with_name('report.json')
                if history_only and not state['job']:
                    if not report_file.is_file():
                        continue
                    start = job_start
                elif not start or job_start != start:
                    continue
                report = read(report_file)
                if not state['job']:
                    state.update(job={**job, 'processStartedAt': job_start}, report=report)
                if not report:
                    continue
                recommendation = displayed_heap_sizing(report, identifier)
                if recommendation:
                    state['recommendation'] = recommendation
                    break
            return state

    def start_jvm_analysis(self, payload):
        dump_mode = payload.get('dumpMode', 'all')
        if dump_mode not in ('all', 'live'):
            raise ValueError('无效堆转储模式')
        if dump_mode == 'live' and payload.get('confirmFullGc') is not True:
            raise ValueError('请确认 live 转储会请求 Full GC 并暂停进程')
        with self.lock:
            if self.environment_check_job and self.environment_check_job.get('status') == 'running':
                raise ValueError('请等待环境巡检完成后再进行 JVM 分析')
            if self.check_job and self.check_job.get('status') == 'running':
                raise ValueError('请等待上下游检测完成后再进行 JVM 分析')
            if self.jvm_job and self.jvm_job.get('status') == 'running':
                raise ValueError('已有 JVM 堆分析任务正在运行')
            if self.files_lock.locked() or self.archive_job and self.archive_job.get('status') == 'running':
                raise ValueError('请等待应用文件读取或日志下载完成后再进行 JVM 分析')
            if self.job and self.job.get('status') == 'running' or any(j.get('status') == 'running' for j in self.extra_jobs):
                raise ValueError('请等待当前采集或版本切换完成后再进行 JVM 分析')
            saved = credentials()
            if not saved.get('jumpserver', {}).get('value'):
                raise ValueError('请先保存 JumpServer Cookie')
            source, source_folder, _, asset, selected = self.application_process_target(payload)
            from jvm_heap import archive_application
            application = archive_application(selected, asset, read(source_folder/'snapshot.json', {}).get('apps', []))
            identifier = datetime.now(TZ).strftime('%Y%m%d-%H%M%S-%f')
            folder = DATA/'jvm'/identifier
            folder.mkdir(parents=True, mode=0o700, exist_ok=True)
            self.jvm_cancel = threading.Event()
            self.jvm_job = {'id':identifier, 'status':'running', 'phase':'正在通过 JumpServer 登录目标服务器',
                            'startedAt':now(), 'updatedAt':now(), 'sourceVersion':source,
                            'assetId':asset['id'], 'serverIp':asset.get('ip'), 'pid':selected['pid'],
                            'processName':selected.get('name'), 'processStartedAt':selected.get('startedAt'),
                            'dumpMode':dump_mode, 'progress':{}, 'events':[]}
            write(DATA/'jvm/latest.json', self.jvm_job)
            write(folder/'job.json', self.jvm_job)
            threading.Thread(target=self.work_jvm_analysis,
                             args=(identifier, asset, selected, folder, self.jvm_cancel, application, dump_mode),
                             daemon=True, name='jvm-heap').start()
            return self.jvm_analysis_state(identifier)

    def update_jvm_progress(self, identifier, phase, **stats):
        """只记录本地生成的阶段与计数，不保存终端输出。"""
        with self.lock:
            job = self.jvm_job
            if not job or job['id'] != identifier or job['status'] != 'running':
                return
            stamp = now()
            job['phase'] = phase
            job['updatedAt'] = stamp
            progress = job.setdefault('progress', {})
            for key in ('transferred', 'total', 'dumpBytes', 'compressedBytes'):
                if key in stats:
                    progress[key] = stats[key]
            if 'stage' in stats:
                job['stage'] = stats['stage']
            events = job.setdefault('events', [])
            if not events or events[-1]['message'] != phase:
                events.append({'at':stamp, 'message':phase})
                del events[:-80]
            write(DATA/'jvm/latest.json', job)
            write(DATA/'jvm'/identifier/'job.json', job)

    def work_jvm_analysis(self, identifier, asset, selected, folder, cancel, application, dump_mode):
        def progress(phase, **stats):
            if cancel.is_set():
                return
            self.update_jvm_progress(identifier, phase, **stats)
        try:
            from jvm_heap import analyze, heap_sizing_recommendation
            report = analyze(folder, asset, selected, credentials(),
                             read(DATA/'secrets/ip-password-map.json'),
                             progress=progress, cancelled=cancel.is_set, application=application, dump_mode=dump_mode)
            report.update(taskId=identifier, sourceVersion=self.jvm_job['sourceVersion'])
            recommendation = heap_sizing_recommendation(report)
            if recommendation:
                report['heapSizing'] = recommendation
            write(folder/'report.json', report)
            status = report['status']
            phase = {'complete':'分析完成', 'cancelled':'分析已取消', 'failed':'分析失败，请查看结果中的原因'}.get(status, '分析结束')
            if report.get('error'):
                phase = report['error']['message'] if status == 'failed' else phase
        except Exception as exc:
            status, phase = 'failed', 'JVM 分析执行异常'
            write(folder/'report.json', {
                'schemaVersion':1, 'taskId':identifier, 'sourceVersion':self.jvm_job['sourceVersion'],
                'status':'failed', 'startedAt':self.jvm_job['startedAt'], 'finishedAt':now(),
                'target':{'assetId':asset['id'], 'serverIp':asset.get('ip'), 'pid':selected['pid'],
                          'processName':selected.get('name')},
                'dump':{'mode':dump_mode}, 'heap':{}, 'runtime':{}, 'rss':[], 'topComponents':[], 'suspects':[],
                'reports':{}, 'warnings':[],
                'error':{'stage':'worker', 'code':'JVM_ANALYSIS_INTERNAL',
                         'message':'内部异常：'+type(exc).__name__}})
        with self.lock:
            self.update_jvm_progress(identifier, phase, stage=status)
            self.jvm_job.update(status=status, phase=phase, finishedAt=now(), updatedAt=now())
            write(DATA/'jvm/latest.json', self.jvm_job)
            write(folder/'job.json', self.jvm_job)

    def cancel_jvm_analysis(self, identifier):
        with self.lock:
            if not self.jvm_job or self.jvm_job['id'] != identifier:
                raise ValueError('JVM 分析任务不存在')
            if self.jvm_job['status'] == 'running':
                self.jvm_cancel.set()
                self.update_jvm_progress(identifier, '正在停止分析并保留已完成部分')
            return self.jvm_analysis_state(identifier)

    def jvm_report_file(self, identifier, doc):
        if doc not in ('overview', 'suspects', 'top'):
            raise ValueError('无效报告类型')
        state = self.jvm_analysis_state(identifier)
        entry = (state['report'] or {}).get('reports', {}).get(doc)
        if not entry or not re.fullmatch(r'[A-Za-z0-9_.-]{1,160}', entry.get('file', '')):
            raise ValueError('分析报告尚未生成')
        path = DATA/'jvm'/state['job']['id']/entry['file']
        if not path.is_file():
            raise ValueError('分析报告文件不存在')
        return path, entry['name']

    def application_process_target(self, payload):
        pid = payload.get('pid')
        if type(pid) is not int or not 0 < pid <= 2**31-1: raise ValueError('无效进程 ID')
        source = read(DATA/'current.json')['id']
        folder = self.version(source)
        snapshot = read(folder/'jumpserver-snapshot.json', {})
        assets = [a for a in snapshot.get('assets', []) if a.get('id') == payload.get('asset')]
        if len(assets) != 1: raise ValueError('当前版本中不存在唯一的目标资产')
        processes = [p for p in (assets[0].get('inspection') or {}).get('processes', []) if p.get('pid') == pid]
        if len(processes) != 1: raise ValueError('所选进程不在当前快照中，请重新采集')
        return source, folder, snapshot, assets[0], processes[0]

    def open_application_file_session(self, payload):
        """Bind reusable file operations to a snapshot process without a TCP check."""
        with self.lock:
            if not credentials().get('jumpserver', {}).get('value'):
                raise ValueError('请先保存 JumpServer Cookie')
            source, _, _, asset, selected = self.application_process_target(payload)
            key = json.dumps([source, asset['id'], selected['pid'], selected.get('startedAt')])
            identifier = 'files-'+hashlib.sha256(key.encode()).hexdigest()[:32]
            path = DATA/'checks'/identifier/'context.json'
            if not read(path):
                write(path, {'id':identifier, 'sourceVersion':source, 'assetId':asset['id'],
                             'pid':selected['pid'], 'createdAt':now()})
            return {'id':identifier, 'sourceVersion':source, 'assetId':asset['id'], 'pid':selected['pid']}

    def container_information(self, payload):
        from application_check import open_terminal, probe, is_docker_proxy, resolve_docker_target, ProbeError
        import container_info
        container_id = payload.get('containerId')
        if not isinstance(container_id, str) or not re.fullmatch(r'[0-9a-f]{64}', container_id):
            raise ValueError('无效容器 ID')
        action = payload.get('action')
        if action not in ('info', 'refresh', 'browse'): raise ValueError('无效容器操作')
        source, _, _, asset, selected = self.application_process_target(payload)
        inventory = (asset.get('inspection') or {}).get('docker') or {}
        matches = [c for c in inventory.get('containers', []) if c.get('id') == container_id]
        if len(matches) != 1: raise ValueError('容器不在当前资产快照中，请重新采集')
        key = json.dumps([asset['id'], selected['pid'], selected.get('startedAt'), container_id], ensure_ascii=False)
        cache_path = DATA/'checks'/'container-info'/(hashlib.sha256(key.encode()).hexdigest()+'.json')
        def read_cache():
            try:
                cached = read(cache_path)
            except (ValueError, OSError):
                return None
            if (isinstance(cached, dict) and cached.get('id') == container_id and
                    cached.get('assetId') == asset['id'] and cached.get('selectedPid') == selected['pid'] and
                    isinstance(cached.get('mounts'), list) and isinstance(cached.get('observedAt'), str)):
                return cached
            return None
        if action == 'info':
            with self.lock:
                cached = read_cache()
            if cached is not None:
                return {**cached, 'cacheHit':True}
        terminal = None
        try:
            terminal, _ = open_terminal(asset, credentials(), read(DATA/'secrets/ip-password-map.json', {}))
            sample = probe(terminal, 'target', selected['pid'])
            process = sample['processes'].get(selected['pid'])
            if not process or (selected.get('startedAt') and process.get('startedAt') != selected['startedAt']):
                raise ValueError('所选进程已变化，请重新采集服务器')
            basis = '进程树推断'
            if is_docker_proxy(process):
                try:
                    container, process = resolve_docker_target(terminal, process, probe, {})
                except ProbeError as exc:
                    raise ValueError(exc.details['message']) from exc
                if container['id'] != container_id: raise ValueError('Docker 代理关联的容器已变化，请重新采集')
                basis = 'Docker 发布端口与实时监听推断'
            info = container_info.inspect(terminal, process, container_id)
            if action == 'browse':
                index = payload.get('mountIndex')
                if type(index) is not int or not 0 <= index < len(info['mounts']) or (
                    info['mounts'][index]['source'] != payload.get('mountSource') or
                    info['mounts'][index]['destination'] != payload.get('mountDestination')):
                    raise ValueError('挂载已变化，请刷新容器信息')
                return container_info.browse(terminal, process, container_id, info, payload.get('mountIndex'), payload.get('path', ''), payload.get('offset', 0))
            result = {**info, 'assetId':asset['id'], 'selectedPid':selected['pid'], 'servicePid':process['pid'],
                      'association':basis, 'sourceVersion':source, 'observedAt':now()}
            with self.lock:
                # A slower first load must not overwrite a concurrent successful refresh.
                if action == 'info':
                    cached = read_cache()
                    if cached is not None:
                        return {**cached, 'cacheHit':True}
                write(cache_path, result)
            return {**result, 'cacheHit':False}
        finally:
            if terminal: terminal.close()

    def nginx_route_target_context(self, payload, action):
        """Shared validation for preview/apply: snapshot route, conf whitelist, target."""
        asset_id = payload.get('asset')
        if not isinstance(asset_id, str) or not re.fullmatch(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', asset_id):
            raise ValueError('无效的资产 ID')
        conf, uri = payload.get('conf'), payload.get('uri')
        member = payload.get('member')
        batch = 'memberEdits' in payload
        select_member = batch or member is not None
        if not isinstance(uri, str) or not uri: raise ValueError('无效的 URI')
        if payload.get('location', uri) != uri: raise ValueError('location 与所选快照路由不一致')
        if batch and member is not None: raise ValueError('请使用同一种 upstream 成员提交格式')
        source = (read(DATA/'current.json', {}) or {}).get('id')
        if not source: raise ValueError('缺少当前数据版本，请先同步')
        folder = self.version(source)
        snapshot = read(folder/'jumpserver-snapshot.json', {})
        assets = [a for a in snapshot.get('assets', []) if a.get('id') == asset_id]
        if len(assets) != 1: raise ValueError('当前版本中不存在唯一的目标资产')
        asset = assets[0]
        inspection = asset.get('inspection') or {}
        routes = inspection.get('nginxRoutes') or []
        route = route_modify.match_route(routes, conf if isinstance(conf, str) else '', uri, select_member=select_member)
        configuration_version = inspection.get('configurationVersion') or source
        if not re.fullmatch(r'[A-Za-z0-9-]{1,80}', configuration_version): raise ValueError('无效的配置归档版本')
        collected = route_modify.load_collected_files(DATA, configuration_version, asset_id, read)
        route_modify.validate_conf(conf if isinstance(conf, str) else '', collected, route.get('file'))
        target = {}
        if not batch:
            new_host, new_port = route_modify.validate_target(payload.get('newHost'), payload.get('newPort'))
            target = {'member':member, 'newHost':new_host, 'newPort':new_port}
        name = route_modify.upstream_name(route) if select_member else ''
        if select_member:
            edits = payload['memberEdits'] if batch else [target]
            target['memberEdits'] = route_modify.validate_member_edits(route.get('backends', []), edits)
            conf = route_modify.upstream_source(collected, name, route.get('instance'))
        if action == 'apply':
            sha = payload.get('oldSha256')
            if not batch and (not isinstance(sha, str) or not re.fullmatch(r'[0-9a-f]{64}', sha)):
                raise ValueError('缺少预览校验值，请先执行预览')
            if select_member and not isinstance(payload.get('previewToken'), str):
                raise ValueError('请先预览 upstream 成员与相关路由')
        return asset, route, {'version':source, 'configurationVersion':configuration_version, 'conf':conf,
                              'routeFile':route['file'], 'uri':uri, 'location':uri, 'upstream':name, **target}

    def nginx_route_target_plan(self, terminal, master, route, context):
        conf, name = context['conf'], context['upstream']
        if name:
            related = route_modify.inspect_upstream(terminal, master, route, name, conf)
            text = route_modify.read_remote_file(terminal, conf)
            changes = [route_modify.plan_upstream(text, name, member, replacement)
                       for member, replacement in context['memberEdits'].items()]
            return sorted(changes, key=lambda change:change['line']), related
        backend = route['backends'][0]
        change = route_modify.plan(route_modify.read_remote_file(terminal, conf), context['uri'],
                                   context['newHost'], context['newPort'], backend['host'], str(backend['port']))
        return [change], []

    @staticmethod
    def nginx_preview_token(asset, route, context, changes, related):
        evidence = json.dumps([asset['id'], route['instance'], context, changes, related], sort_keys=True).encode()
        return hmac.new(NGINX_PREVIEW_KEY, evidence, 'sha256').hexdigest()

    def nginx_route_target_preview(self, payload):
        from application_check import open_terminal
        asset, route, context = self.nginx_route_target_context(payload, 'preview')
        terminal = None
        try:
            terminal, _ = open_terminal(asset, credentials(), read(DATA/'secrets/ip-password-map.json', {}))
            master = route_modify.nginx_master(terminal, route.get('instance'))
            changes, related = self.nginx_route_target_plan(terminal, master, route, context)
            route_modify.remote_write_command(context['conf'], changes)
        finally:
            if terminal: terminal.close()
        single = {'change':changes[0]} if len(changes) == 1 else {}
        return {**context, **single, 'assetIp':asset.get('ip'), 'changes':changes,
                'backupPrefix':route_modify.backup_prefix(context['conf']), 'relatedRoutes':related,
                'previewToken':self.nginx_preview_token(asset, route, context, changes, related)}

    def append_nginx_change_log(self, entry):
        with self.lock:
            with open(DATA/'nginx-change-log.jsonl', 'a', encoding='utf-8') as handle:
                handle.write(json.dumps({**entry, 'at': now()}, ensure_ascii=False)+'\n')

    def nginx_route_target_apply(self, payload):
        from application_check import open_terminal
        asset, route, context = self.nginx_route_target_context(payload, 'apply')
        conf = context['conf']
        entry = {**context, 'action':'apply', 'assetId':asset['id'], 'assetIp':asset.get('ip')}
        # Per-asset lock: two applies to the same server never interleave.
        lock = self.nginx_change_locks.setdefault(asset['id'], threading.Lock())
        terminal = None
        try:
            with lock:
                terminal, _ = open_terminal(asset, credentials(), read(DATA/'secrets/ip-password-map.json', {}))
                entry['account'] = (getattr(terminal, 'account', None) or {}).get('username') or ''
                master = route_modify.nginx_master(terminal, route.get('instance'))
                changes, related = self.nginx_route_target_plan(terminal, master, route, context)
                if 'memberEdits' not in payload and changes[0]['oldSha256'] != payload.get('oldSha256'):
                    raise route_modify.ModifyError('配置内容与预览时不一致，请刷新页面重新预览')
                token = payload.get('previewToken')
                if context['upstream'] or token is not None:
                    expected = self.nginx_preview_token(asset, route, context, changes, related)
                    if not isinstance(token, str) or not token.isascii() or not hmac.compare_digest(token, expected):
                        raise route_modify.ModifyError('当前成员、配置或相关路由已变化，请重新预览')
                if (read(DATA/'current.json', {}) or {}).get('id') != context['version']:
                    raise route_modify.ModifyError('当前采集版本已切换，请刷新后重新预览')
                diff = [{key:change[key] for key in ('line', 'old', 'new')} for change in changes]
                single = diff[0] if len(diff) == 1 else {}
                entry.update(**single, changes=diff, relatedRoutes=related)
                command = route_modify.remote_write_command(conf, changes)
                backup = route_modify.backup_remote_file(terminal, conf)
                entry['backup'] = backup
                route_modify.write_remote_changes(terminal, command)
                result = route_modify.test_and_reload(terminal, master, conf, backup)
        except route_modify.ModifyError as exc:
            result = {'status':'rejected', 'testOutput':'', 'error':str(exc)}
        except (OSError, RuntimeError):
            if 'backup' not in entry:
                result = {'status':'rejected', 'testOutput':'', 'error':'JumpServer 会话失败，未执行配置写入'}
            else:
                result = {'status':'unknown', 'testOutput':'',
                          'error':'JumpServer 会话中断，请核实配置与 reload 状态（备份：'+entry['backup']+'）'}
        finally:
            if terminal: terminal.close()
        self.append_nginx_change_log({**entry, **result})
        if result['status'] == 'rejected':
            raise ValueError(result['error'])
        return {**context, **result, **single, 'assetIp':asset.get('ip'), 'changes':diff,
                'backup':entry.get('backup', '')}

    def application_file_context(self, identifier):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效应用文件会话 ID')
        job = read(DATA/'checks'/identifier/'context.json')
        if job:
            report = {'target':read(DATA/'checks'/identifier/'identity.json', {})}
        else:
            # Previously created TCP reports remain valid file contexts.
            state = self.application_check_state(identifier)
            job, report = state['job'], state['report']
            if job['status'] == 'running' or not report:
                raise ValueError('请等待上下游检测完成后再读取应用文件')
        folder = self.version(job['sourceVersion'])
        snapshot = read(folder/'jumpserver-snapshot.json', {})
        assets = [a for a in snapshot.get('assets', []) if a.get('id') == job['assetId']]
        if len(assets) != 1: raise ValueError('原检测版本中目标资产不唯一')
        processes = [p for p in (assets[0].get('inspection') or {}).get('processes', []) if p.get('pid') == job['pid']]
        if len(processes) != 1: raise ValueError('原检测版本中目标进程不唯一')
        return assets[0], processes[0], report

    def open_application_files(self, identifier, resolve_proxy=False):
        from application_check import (open_terminal, probe, ips, infer_environment, match_application,
                                       is_docker_proxy, resolve_docker_target, ProbeError)
        asset, selected, report = self.application_file_context(identifier)
        terminal, _ = open_terminal(asset, credentials(), read(DATA/'secrets/ip-password-map.json', {}))
        try:
            sample = probe(terminal, 'target', selected['pid'])
            process = sample['processes'].get(selected['pid'])
            target = report.get('target', {})
            if not process or (selected.get('startedAt') and process.get('startedAt') != selected['startedAt']) or (
                target.get('startTicks') and target['startTicks'] != process['startTicks']):
                raise ValueError('应用进程已变化，请重新采集并打开页面')
            selected_ticks = process['startTicks']
            proxy_target = None
            if resolve_proxy and is_docker_proxy(process):
                evidence = {'resolution':'UNKNOWN', 'mappings':[], 'processes':[]}
                try:
                    container, process = resolve_docker_target(terminal, process, probe, evidence)
                except ProbeError as exc:
                    raise ValueError(exc.details['message']) from exc
                proxy_target = {'containerId':container['id'], 'containerName':container['name'],
                                'pid':process['pid'], 'startTicks':process['startTicks']}
            context = read(DATA/'checks'/identifier/'context.json')
            application = target.get('application')
            if context:
                apps = read(self.version(context['sourceVersion'])/'snapshot.json', {}).get('apps', [])
                listeners = [] if proxy_target else sample['listeners']
                environment = infer_environment(process, ips(asset.get('ip')), listeners, apps)
                application = match_application(process, ips(asset.get('ip')), listeners, apps, environment)
                write(DATA/'checks'/identifier/'identity.json', {'startTicks':selected_ticks})
            if proxy_target:
                process = {**process, '_selectedStartTicks':selected_ticks, '_dockerTarget':proxy_target}
            return terminal, process, application
        except Exception:
            terminal.close()
            raise

    def application_files(self, payload):
        from application_files import catalogue, read_file, collect_nacos, read_nacos, snapshot_configs, read_snapshot, snapshot_jar_configs
        identifier, action = payload.get('id'), payload.get('action', 'list')
        if action == 'open': return self.open_application_file_session(payload)
        kind = payload.get('kind')
        if kind not in (None, 'config', 'log'): raise ValueError('无效应用文件类型')
        _, _, report = self.application_file_context(identifier)
        if action == 'archive': return self.start_log_archive(identifier, payload.get('group', 'all'))
        if action == 'cancel-archive':
            with self.lock:
                if self.archive_job and self.archive_job['id'] == identifier and self.archive_job['status'] == 'running':
                    self.archive_cancel.set()
            return self.log_archive_state(identifier)
        if action not in ('list', 'read', 'cached') or (action == 'cached' and kind != 'config'):
            raise ValueError('无效文件操作')
        with self.lock:
            if self.check_job and self.check_job.get('status') == 'running' or self.environment_check_job and self.environment_check_job.get('status') == 'running': raise ValueError('请等待当前检测完成后再读取文件')
            if self.jvm_job and self.jvm_job.get('status') == 'running': raise ValueError('请等待 JVM 堆分析完成后再读取文件')
            if self.job and self.job.get('status') == 'running' or any(j.get('status') == 'running' for j in self.extra_jobs):
                raise ValueError('请等待当前采集或版本切换完成')
            if not self.files_lock.acquire(blocking=False): raise ValueError('正在读取或下载应用文件，请稍后重试')
        terminal = None
        new_snapshot = None
        try:
            path = DATA/'checks'/identifier/('files-'+kind+'.json' if kind else 'files.json')
            if action == 'cached':
                catalog = read(path, {})
                from application_config.zookeeper import is_server as is_zookeeper_server
                from application_config.kibana import is_server as is_kibana_server
                from application_config.nginx import is_master as is_nginx_master
                _, selected_process, _ = self.application_file_context(identifier)
                if is_nginx_master(selected_process) and catalog.get('discoveryVersion') != 'nginx-v1':
                    return {'catalogue':None}
                if is_zookeeper_server(selected_process) and catalog.get('discoveryVersion') != 'zookeeper-v1':
                    return {'catalogue':None}
                if is_kibana_server(selected_process) and catalog.get('discoveryVersion') != 'kibana-v1':
                    return {'catalogue':None}
                snapshot_id = catalog.get('configSnapshotId', '')
                expected = report.get('target', {}).get('startTicks')
                if (not isinstance(snapshot_id, str) or not re.fullmatch(r'[0-9a-f]{32}', snapshot_id) or
                        not catalog.get('startTicks') or (expected and catalog.get('selectedStartTicks', catalog['startTicks']) != expected)):
                    return {'catalogue':None}
                snapshot = DATA/'checks'/identifier/'config-snapshots'/snapshot_id
                if snapshot.is_symlink() or not snapshot.is_dir():
                    return {'catalogue':None}
                def available(entry):
                    if entry.get('kind') != 'config' or entry.get('snapshotError'): return False
                    if entry.get('source') == 'nacos':
                        name = entry.get('storageName', '')
                        folder, pattern = 'nacos', r'[0-9a-f]{64}\.(?:yaml|txt)'
                    else:
                        name = entry.get('snapshotName', '')
                        folder, pattern = 'files', r'[0-9a-f]{32}'
                        if name != entry.get('id'): return False
                    if not isinstance(name, str) or not re.fullmatch(pattern, name): return False
                    file = snapshot/folder/name
                    return not file.is_symlink() and file.is_file()
                return {'catalogue':catalog if any(available(entry) for entry in catalog.get('files', [])) else None}
            if action == 'list':
                terminal, process, application = self.open_application_files(identifier, resolve_proxy=True) if kind == 'config' else self.open_application_files(identifier)
                result = catalogue(terminal, process, application, kind=kind)
                if process.get('_dockerTarget'):
                    result['selectedStartTicks'] = process['_selectedStartTicks']
                    result['dockerTarget'] = process['_dockerTarget']
                    result['warnings'].append('由 Docker 端口映射和实时监听定位容器服务 PID '+str(process['pid'])+'，配置来自该进程')
                if kind in (None, 'config'):
                    snapshot_id = uuid.uuid4().hex
                    new_snapshot = DATA/'checks'/identifier/'config-snapshots'/snapshot_id
                    new_snapshot.mkdir(parents=True, mode=0o700)
                    if result.get('processType') == 'NGINX':
                        from application_config.nginx import snapshot as snapshot_nginx
                        snapshot_nginx(result, new_snapshot/'files')
                    else:
                        snapshot_configs(terminal, process, result, new_snapshot/'files')
                    if result.get('processType') not in ('ZOOKEEPER', 'NGINX', 'KIBANA'):
                        snapshot_jar_configs(terminal, process, result, new_snapshot/'files')
                        collect_nacos(terminal, process, result, new_snapshot/'nacos', snapshot_folder=new_snapshot/'files')
                    result['configSnapshotId'] = snapshot_id
                old = read(path, {})
                write(path, result)
                new_snapshot = None
                old_id = old.get('configSnapshotId', '')
                other = read(DATA/'checks'/identifier/('files.json' if kind == 'config' else 'files-config.json'), {})
                if re.fullmatch(r'[0-9a-f]{32}', old_id) and old_id != other.get('configSnapshotId'):
                    shutil.rmtree(DATA/'checks'/identifier/'config-snapshots'/old_id, ignore_errors=True)
                return result
            catalog = read(path)
            expected = report.get('target', {}).get('startTicks')
            if not catalog or (expected and catalog.get('selectedStartTicks', catalog.get('startTicks')) != expected):
                raise ValueError('请先刷新应用文件列表')
            entries = [f for f in catalog['files'] if f['id'] == payload.get('file')]
            if len(entries) != 1: raise ValueError('文件不在应用文件列表中')
            if entries[0]['kind'] == 'config':
                snapshot_id = catalog.get('configSnapshotId', '')
                if not re.fullmatch(r'[0-9a-f]{32}', snapshot_id):
                    raise ValueError('配置快照不可用，请刷新配置文件')
                snapshot = DATA/'checks'/identifier/'config-snapshots'/snapshot_id
                if entries[0].get('source') == 'nacos':
                    return read_nacos(entries[0], snapshot/'nacos')
                return read_snapshot(entries[0], snapshot/'files')
            terminal, process, application = self.open_application_files(identifier)
            if catalog.get('startTicks') != process['startTicks']:
                raise ValueError('请先刷新应用文件列表')
            return read_file(terminal, process, entries[0])
        except ValueError: raise
        except Exception: raise ValueError('通过 JumpServer 读取应用文件失败，请检查登录态和权限')
        finally:
            if terminal: terminal.close()
            if new_snapshot: shutil.rmtree(new_snapshot, ignore_errors=True)
            self.files_lock.release()

    def log_archive_state(self, identifier):
        self.application_file_context(identifier)
        return read(DATA/'checks'/identifier/'archive.json', {'status':'idle'})

    def start_log_archive(self, identifier, group='all'):
        if group not in ('all', 'history'): raise ValueError('无效日志打包范围')
        with self.lock:
            if self.archive_job and self.archive_job.get('status') == 'running': raise ValueError('已有日志下载任务正在运行')
            if self.check_job and self.check_job.get('status') == 'running' or self.environment_check_job and self.environment_check_job.get('status') == 'running': raise ValueError('请等待当前应用检测完成')
            if self.jvm_job and self.jvm_job.get('status') == 'running': raise ValueError('请等待 JVM 堆分析完成')
            if self.job and self.job.get('status') == 'running' or any(j.get('status') == 'running' for j in self.extra_jobs): raise ValueError('请等待当前采集或版本切换完成')
            if not (read(DATA/'checks'/identifier/'files-log.json') or read(DATA/'checks'/identifier/'files.json')):
                raise ValueError('请先读取日志文件列表')
            if not self.files_lock.acquire(blocking=False): raise ValueError('正在读取应用文件，请稍后重试')
            self.archive_cancel = threading.Event()
            self.archive_job = {'id':identifier, 'logGroup':group, 'status':'running', 'phase':'正在登录并确认日志目录', 'startedAt':now(), 'transferred':0, 'total':None}
            write(DATA/'checks'/identifier/'archive.json', self.archive_job)
            threading.Thread(target=self.work_log_archive, args=(identifier,), daemon=True, name='application-logs').start()
            return dict(self.archive_job)

    def work_log_archive(self, identifier):
        from application_files import archive_logs, catalogue
        folder = DATA/'checks'/identifier
        terminal = None
        def progress(phase, transferred, total):
            with self.lock:
                self.archive_job.update(phase=phase, transferred=transferred, total=total)
                write(folder/'archive.json', self.archive_job)
        try:
            terminal, process, application = self.open_application_files(identifier)
            catalog = catalogue(terminal, process, application, kind='log')
            result = archive_logs(terminal, process, catalog.get('logScopes') or catalog['roots']['log'], folder/'logs.part', progress, self.archive_cancel.is_set,
                                  group=self.archive_job.get('logGroup', 'all'))
            os.replace(folder/'logs.part', folder/'logs.tar.gz')
            self.archive_job.update(result, status='complete', phase='日志压缩包已就绪')
        except Exception as exc:
            message = str(exc) if type(exc) is ValueError else '日志打包或传输失败，请检查 JumpServer 登录态与服务器权限'
            self.archive_job.update(status='cancelled' if self.archive_cancel.is_set() else 'failed', phase=message)
            (folder/'logs.part').unlink(missing_ok=True)
        finally:
            if terminal: terminal.close()
            self.archive_job['finishedAt'] = now()
            write(folder/'archive.json', self.archive_job)
            self.files_lock.release()

    def log_archive_file(self, identifier):
        state = self.log_archive_state(identifier)
        if state.get('status') != 'complete': raise ValueError('日志压缩包尚未就绪')
        path = DATA/'checks'/identifier/'logs.tar.gz'
        if not path.is_file(): raise ValueError('日志压缩包不存在，请重新打包')
        return path

    def nginx_configs(self, identifier, asset_id):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效版本')
        folder = DATA/'versions'/identifier
        if (read(folder/'version.json', {}) or {}).get('status') != 'ready':
            raise ValueError('只能读取完整版本')
        snapshot = read(folder/'jumpserver-snapshot.json', {})
        if not any(a['id'] == asset_id for a in snapshot.get('assets', [])):
            raise ValueError('该版本不存在此资产')
        filename = hashlib.sha256(asset_id.encode()).hexdigest()+'.json'
        result = read(folder/'nginx-configs'/filename)
        if result is None: raise ValueError('该版本未保存此资产的 Nginx 原始配置')
        return result

    def update_asset_elevation(self, asset_id, method, password=None):
        """Store one operator-chosen elevation method so the next inspection uses it.

        `su` stores the supplied root password; `sudo-su` stores no password and
        makes the next inspection retry `sudo su` with the configured folidev
        password. Writes only this asset's IP entry in the password map;
        collection tries the mapped method first and falls back to the normal
        probe (re-marking password_error if it also fails).
        """
        if not isinstance(asset_id, str) or not re.fullmatch(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', asset_id):
            raise ValueError('无效的资产 ID')
        if method not in ('su', 'sudo-su'):
            raise ValueError('无效的提权方式')
        if method == 'su' and (not isinstance(password, str) or not password or len(password) > 4096 or any(c in password for c in ('\r','\n','\x00'))):
            raise ValueError('root 密码格式无效')
        with self.lock:
            current = read(DATA/'current.json')
            identifier = current.get('id') if isinstance(current, dict) else None
            if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
                raise ValueError('缺少当前数据版本')
            snapshot = read(DATA/'versions'/identifier/'jumpserver-snapshot.json', {})
            ip = next((a.get('ip') for a in snapshot.get('assets', []) if a.get('id') == asset_id and a.get('ip')), None)
            if not ip: raise ValueError('当前数据版本不存在此资产')
            ip_map = read(DATA/'secrets/ip-password-map.json', {})
            ip_map[ip] = {'method': method, 'password': password if method == 'su' else None,
                          'status': 'normal', 'updatedAt': now()}
            write(DATA/'secrets/ip-password-map.json', ip_map)

    def ip_login_info(self, ip):
        """Return the login method and password stored for one JumpServer-managed IP.

        Reads the current data version's JumpServer snapshot (for hostname / asset id /
        inspection status) and secrets/ip-password-map.json (for the saved login
        method and password). Backs the /jumpserver/login/<ip> URL an operator can
        paste into the browser address bar to look up how to sudo or su into a
        specific machine; the URL is intentionally not linked from any page.
        """
        if not isinstance(ip, str) or not re.fullmatch(r'\d{1,3}(?:\.\d{1,3}){3}', ip):
            raise ValueError('IP 格式无效')
        with self.lock:
            current = read(DATA/'current.json')
            identifier = current.get('id') if isinstance(current, dict) else None
            if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
                raise ValueError('缺少当前数据版本')
            snapshot = read(DATA/'versions'/identifier/'jumpserver-snapshot.json', {})
            ip_map = read(DATA/'secrets/ip-password-map.json', {})
        assets = snapshot.get('assets', []) if isinstance(snapshot, dict) else []
        asset = next((a for a in assets if isinstance(a, dict) and a.get('ip') == ip), None)
        if not asset:
            raise ValueError('当前数据版本未收录此 IP')
        inspection = asset.get('inspection') if isinstance(asset.get('inspection'), dict) else None
        entry = ip_map.get(ip) if isinstance(ip_map, dict) else None
        info = {
            'ip': ip,
            'hostname': asset.get('hostname'),
            'assetId': asset.get('id'),
            'loginStatus': inspection.get('loginStatus') if inspection else None,
            'sudoStatus': inspection.get('sudoStatus') if inspection else None,
            'inspectionCheckedAt': inspection.get('checkedAt') if inspection else None,
            'elevation': None,
            'note': '',
        }
        if isinstance(entry, dict):
            method = entry.get('method')
            status = entry.get('status')
            info['elevation'] = {
                'method': method,
                'status': status,
                # Only expose the password when the entry is known-good; never
                # surface a stored value alongside a password_error marker.
                'password': entry.get('password') if status == 'normal' else None,
                'updatedAt': entry.get('updatedAt') or entry.get('verifiedAt'),
                'source': 'ip-password-map',
            }
            if status == 'password_error':
                info['note'] = '提权失败，仅普通用户；采集时先尝试免密 sudo su，其他方式暂不重试，可在 JumpServer 页面“单独采集”时选择 sudo su 或输入新 root 密码后重试'
            elif status == 'normal' and method == 'sudo-su':
                info['note'] = '采集时优先尝试免密 sudo su，需要密码时使用已保存的 folidev 密码提权到 root'
            elif status == 'normal' and method in ('sudo-i', 'su'):
                info['note'] = f'采集时使用 {method} 提权到 root；密码来自最近一次成功的提权或手动配置'
            else:
                info['note'] = '映射表存在此 IP 的记录，但方法或状态不完整'
        else:
            info['note'] = '未在 ip-password-map 中配置此服务器的提权方式；采集时按默认探测顺序：免密 sudo su → sudo -i（folidev）→ su -l（备选 root 密码1）→ su -l（备选 root 密码2）'
        return info

    def nginx_export_status(self):
        try:
            from nginx_export_selection import select_export
        except ModuleNotFoundError:
            from runtime.nginx_export_selection import select_export
        with self.lock:
            current = read(DATA/'current.json', {}).get('id')
            job = dict(self.nginx_export_job) if self.nginx_export_job else None
        manifest = select_export(DATA, current)
        result = None
        if manifest:
            version, identifier = manifest['sourceVersion'], manifest['id']
            result = {**manifest, 'downloads': {
                name: f'/api/settings/nginx-export/{version}/{identifier}/{name}' for name in NGINX_EXPORT_FILES
            }}
        return {'job': job, 'result': result, 'sourceVersion': current}

    def nginx_export_snapshot(self, version):
        current = read(DATA/'current.json', {}).get('id')
        if version != current and version != (self.nginx_export_status().get('result') or {}).get('sourceVersion'):
            raise ValueError('导出版本已变化，请刷新页面')
        return self.runtime_snapshot_folder(version)

    @staticmethod
    @lru_cache(maxsize=4)
    def monitoring_environments(folder):
        snapshot = read(folder/'snapshot.json')
        if not isinstance(snapshot, dict) or not isinstance(snapshot.get('apps'), list):
            raise ValueError('应用快照不可用')
        entries = set()
        for app in snapshot['apps']:
            app_id = str(app.get('id') or '').strip()
            if not app_id: continue
            for environment in REQUEST_ENVIRONMENTS:
                for deployment in app.get('envs', {}).get(environment, []):
                    try:
                        ip = str(ipaddress.ip_address(str(deployment.get('ip') or '').strip()))
                        port = int(deployment.get('port') or app.get('port') or 0)
                    except (ValueError, TypeError):
                        continue
                    if 1 <= port <= 65535:
                        entries.add((ip, port, app_id, environment))
        return [{'ip': ip, 'port': port, 'appId': app_id, 'environment': environment}
                for ip, port, app_id, environment in sorted(entries)]

    @staticmethod
    @lru_cache(maxsize=4)
    def monitoring_processes(folder):
        try:
            from api_monitoring_processes import classify_endpoints
        except ModuleNotFoundError:
            from runtime.api_monitoring_processes import classify_endpoints
        snapshot = read(folder/'jumpserver-snapshot.json')
        if not isinstance(snapshot, dict) or not isinstance(snapshot.get('assets'), list):
            raise ValueError('进程快照不可用')
        return classify_endpoints(snapshot)

    def nginx_export_environments(self, expected_version):
        folder = self.nginx_export_snapshot(expected_version)
        return {'sourceVersion': expected_version, 'deployments': self.monitoring_environments(folder)}

    def nginx_export_processes(self, expected_version):
        folder = self.nginx_export_snapshot(expected_version)
        return {'sourceVersion': expected_version, 'endpoints': self.monitoring_processes(folder)}

    def api_monitoring_data(self):
        try:
            from nginx_export_selection import monitoring_rows, BACKEND_HEADERS, FRONTEND_HEADERS
        except ModuleNotFoundError:
            from runtime.nginx_export_selection import monitoring_rows, BACKEND_HEADERS, FRONTEND_HEADERS
        status = self.nginx_export_status()
        result = status['result']
        if not result:
            return {'sourceVersion': status['sourceVersion'], 'result': None}
        version, identifier = result['sourceVersion'], result['id']
        folder = self.runtime_snapshot_folder(version)
        rows = monitoring_rows(DATA/'nginx-exports'/version/identifier, version)
        backend = [{key: row.get(key, '') for key in BACKEND_HEADERS} for row in rows['backend']]
        frontend = [{key: row.get(key, '') for key in FRONTEND_HEADERS} for row in rows['frontend']]
        endpoints = set()
        for row in backend:
            address = re.fullmatch(r'(?:\[([^\]]+)\]|(\d{1,3}(?:\.\d{1,3}){3})):(\d+)', row['服务IP+端口'].strip())
            if address:
                endpoints.add(((address[1] or address[2]).lower(), int(address[3])))
        warnings = []
        try:
            deployments = [row for row in self.monitoring_environments(folder) if (row['ip'], row['port']) in endpoints]
        except (OSError, ValueError):
            deployments = []
            warnings.append('环境信息读取失败，环境保留未知。')
        try:
            processes = [row for row in self.monitoring_processes(folder) if (row['ip'], row['port']) in endpoints]
        except (OSError, ValueError):
            processes = []
            warnings.append('进程校验未完成，清单沿用原始导出分类。')
        return {'sourceVersion': status['sourceVersion'],
                'result': {'id': identifier, 'sourceVersion': version, 'generatedAt': result['generatedAt']},
                'backend': backend, 'frontend': frontend, 'deployments': deployments,
                'processes': processes, 'warnings': warnings}

    def start_nginx_export(self, expected_version):
        with self.lock:
            running = self.nginx_export_job
            if running and running['status'] == 'running':
                raise ValueError('Nginx 导出正在生成，请等待完成')
            current = read(DATA/'current.json', {}).get('id')
            if not current or expected_version != current:
                raise ValueError('激活数据版本已变化，请刷新 Settings 后再生成')
            if not re.fullmatch(r'[A-Za-z0-9-]{1,80}', current):
                raise ValueError('无效数据版本')
            source = DATA/'versions'/current
            if read(source/'version.json', {}).get('status') != 'ready':
                raise ValueError('当前数据版本未就绪')
            job = {'id': 'export-'+uuid.uuid4().hex, 'sourceVersion': current, 'startedAt': now(), 'status': 'running'}
            self.nginx_export_job = job
            threading.Thread(target=self.run_nginx_export, args=(job, source), daemon=True).start()
        return self.nginx_export_status()

    def run_nginx_export(self, job, source):
        parent = DATA/'nginx-exports'/job['sourceVersion']
        target = parent/job['id']
        status = {'status': 'succeeded'}
        try:
            parent.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(prefix='nginx-export-', dir=parent) as temp:
                output = Path(temp)/'files'
                output.mkdir()
                proc = subprocess.run(
                    ['node', str(APP/'runtime/generate-nginx-export.mjs'), str(source), str(APP/'lib'),
                     str(output), job['sourceVersion'], str(parent)],
                    cwd=APP, capture_output=True, text=True, timeout=300, check=True,
                )
                if not all((output/name).stat().st_size for name in NGINX_EXPORT_FILES):
                    raise ValueError('Nginx export generated an empty file')
                counts = json.loads(proc.stdout)
                inputs = counts.pop('inputs', {})
                manifest = {'id': job['id'], 'sourceVersion': job['sourceVersion'],
                            'generatedAt': now(), 'counts': counts, 'inputs': inputs}
                write(output/'manifest.json', manifest)
                output.rename(target)
                with self.lock:
                    write(parent/'latest.json', manifest)
        except Exception as exc:
            status = {'status': 'failed', 'error': '生成 Nginx 导出失败，请查看容器日志后重试'}
            # Log the exception class and exit diagnostics without printing snapshot data.
            print(f"Nginx export {job['id']} failed: {type(exc).__name__}", flush=True)
        with self.lock:
            self.nginx_export_job = {**job, **status, 'finishedAt': now()}

    def nginx_export_file(self, version, identifier, filename):
        if not re.fullmatch(r'[A-Za-z0-9-]{1,80}', version) or not re.fullmatch(r'export-[a-f0-9]{32}', identifier) or filename not in NGINX_EXPORT_FILES:
            raise ValueError('导出文件不存在')
        folder = DATA/'nginx-exports'/version/identifier
        manifest = read(folder/'manifest.json', {})
        if (manifest.get('sourceVersion'), manifest.get('id')) != (version, identifier):
            raise ValueError('导出文件不存在')
        return folder/filename

    def topology_status(self):
        pointer=read(DATA/'topology/latest.json')
        identifier=pointer.get('id') if isinstance(pointer,dict) else None
        if not isinstance(identifier,str) or not re.fullmatch(r'topology-[A-Za-z0-9-]{1,80}',identifier): return None
        folder=DATA/'topology'/identifier
        report=read(folder/'version.json')
        if not report or report.get('status')!='ready' or not (folder/'topology.json').is_file(): return None
        return {'id':identifier,'sourceVersion':report.get('sourceVersion'),
                'generatedAt':report.get('generatedAt') or pointer.get('generatedAt') or report.get('finishedAt'),
                'stats':report.get('counts',{}),'validation':{'valid':report.get('valid'),'errorCount':report.get('errorCount',0),'warningCount':report.get('warningCount',0)},
                'viewHref':'/topology.json','downloadHref':f'/topology/{identifier}/download'}

    def generate_topology(self):
        current=read(DATA/'current.json')
        if not current or not current.get('id'): raise ValueError('缺少当前数据版本')
        folder=self.version(current['id'])
        with self.topology_build_lock:
            identifier='topology-'+datetime.now(TZ).strftime('%Y%m%d-%H%M%S-%f')
            output=DATA/'topology'/identifier;output.mkdir(parents=True)
            report={'id':identifier,'createdAt':now(),'status':'generating','kind':'topology','sourceVersion':current['id'],
                    'note':'基于当前激活数据版本生成 Topology；DNS 保留静态导入并补充当前版本公网云 DNS；EIP 使用静态快照'}
            write(output/'version.json',report)
            try:
                with tempfile.TemporaryDirectory(prefix='envscope-topology-') as tmp:
                    source=Path(tmp)/'lib';source.mkdir()
                    for name in TOPOLOGY_DYNAMIC_FILES:
                        if (folder/name).exists(): shutil.copyfile(folder/name, source/name)
                        else: write(source/name, OPTIONAL_DEFAULTS[name])
                    for name in TOPOLOGY_STATIC_FILES:shutil.copyfile(APP/'lib'/name,source/name)
                    with (output/'topology.log').open('w') as log:
                        proc=subprocess.run(['node',str(APP/'scripts/generate-topology.mjs'),str(Path(tmp))],cwd=APP,stdout=log,stderr=subprocess.STDOUT,timeout=300)
                    generated=Path(tmp)/'outputs/topology/topology.json'
                    topology=read(generated)
                    if proc.returncode or not topology or not topology.get('nodes') or not topology.get('edges'):
                        raise ValueError('Topology 生成失败，请查看 topology.log')
                    shutil.copyfile(generated,output/'topology.json');os.chmod(output/'topology.json',0o600)
                    report.update(status='ready',finishedAt=now(),generatedAt=topology.get('generatedAt'),valid=True,errorCount=0,
                                  warningCount=topology.get('stats',{}).get('ambiguousEdges',0),counts=topology.get('stats'),
                                  inputs=read(generated.with_name('inputs.json'), {}))
                    write(output/'version.json',report)
                    write(DATA/'topology/latest.json',{'id':identifier,'sourceVersion':current['id'],'generatedAt':topology.get('generatedAt')})
                return self.topology_status()
            except Exception as exc:
                report.update(status='failed',finishedAt=now(),error=str(exc));write(output/'version.json',report)
                raise

    def topology_file(self,identifier):
        if not isinstance(identifier,str) or not re.fullmatch(r'topology-[A-Za-z0-9-]{1,80}',identifier):
            raise ValueError('无效 Topology 版本')
        folder=DATA/'topology'/identifier;report=read(folder/'version.json')
        if not report or report.get('status')!='ready': raise ValueError('Topology 版本不存在或未生成完成')
        path=folder/'topology.json'
        if not path.is_file(): raise ValueError('Topology 数据不存在')
        return path

    def run_topology_query(self, command, *, cwd, timeout):
        try:
            return self.topology_worker.query(command, cwd=cwd, timeout=timeout)
        except (OSError, ValueError, KeyError) as exc:
            raise ValueError('拓扑查询进程暂时不可用，请重试') from exc

    def path_query(self,params):
        """Answer one topology path question against the active Topology version."""
        status=self.topology_status()
        if not status: raise ValueError('尚未生成 Topology；请先在 Settings 页面基于当前数据版本生成')
        kind=(params.get('kind') or [''])[0].strip().lower()
        if kind not in PATH_KINDS: raise ValueError('kind 必须是 domain、application 或 host')
        query=(params.get('q') or [''])[0].strip()
        if not query or len(query)>253: raise ValueError('q 必须是 1-253 个字符的域名、应用名或 IP')
        targets=[]
        for value in params.get('to') or []:
            for item in value.split(','):
                item=item.strip().upper()
                if not item: continue
                if item not in PATH_NODE_TYPES: raise ValueError('to 包含不支持的节点类型')
                targets.append(item)
        environment=(params.get('env') or [''])[0].strip().upper()
        if environment and environment not in PATH_ENVIRONMENTS: raise ValueError('env 必须是 PRODUCT、TEST、SIMULATION、GLOBAL 或 UNKNOWN')
        max_depth=bounded_int(params,'maxDepth',8,1,16)
        max_paths=bounded_int(params,'maxPaths',50,1,200)
        command=['node',str(APP/'scripts'/'topology-path.mjs'),kind,query,'--json','--file',str(self.topology_file(status['id'])),
                 '--max-depth',str(max_depth),'--max-paths',str(max_paths)]
        if targets: command+=['--to',','.join(targets)]
        if environment: command+=['--env',environment]
        try:
            proc=self.run_topology_query(command,cwd=APP,timeout=60)
        except subprocess.TimeoutExpired:
            raise ValueError('路径查询超时，请降低 maxDepth 后重试')
        if proc.returncode:
            detail=(proc.stderr or proc.stdout).strip()[-400:] or '未知错误'
            raise ValueError('路径查询失败：'+detail)
        try: result=json.loads(proc.stdout)
        except json.JSONDecodeError: raise ValueError('路径查询结果无法解析')
        return {'topology':{'id':status['id'],'generatedAt':status['generatedAt']},'result':result}

    def domain_chain_query(self,params):
        """Staged domain landing chain: DNS -> EIP -> NAT/ECS/CLB -> nginx -> upstream -> application."""
        status=self.topology_status()
        if not status: raise ValueError('尚未生成 Topology；请先在 Settings 页面基于当前数据版本生成')
        query=(params.get('q') or [''])[0].strip()
        if not query or len(query)>253: raise ValueError('q 必须是 1-253 个字符的域名')
        environment=(params.get('env') or [''])[0].strip().upper()
        if environment and environment not in PATH_ENVIRONMENTS: raise ValueError('env 必须是 PRODUCT、TEST、SIMULATION、GLOBAL 或 UNKNOWN')
        command=['node',str(APP/'scripts'/'topology-path.mjs'),'domain-chain',query,'--json','--file',str(self.topology_file(status['id']))]
        if environment: command+=['--env',environment]
        try:
            proc=self.run_topology_query(command,cwd=APP,timeout=60)
        except subprocess.TimeoutExpired:
            raise ValueError('域名链路查询超时')
        if proc.returncode:
            detail=(proc.stderr or proc.stdout).strip()[-400:] or '未知错误'
            raise ValueError('域名链路查询失败：'+detail)
        try: result=json.loads(proc.stdout)
        except json.JSONDecodeError: raise ValueError('域名链路查询结果无法解析')
        return {'topology':{'id':status['id'],'generatedAt':status['generatedAt']},'result':result}

    def request_path_query(self,params):
        """Request-aware end-to-end chain: URL -> DNS -> NAT/CLB -> nginx -> application -> repository."""
        status=self.topology_status()
        if not status: raise ValueError('尚未生成 Topology；请先在 Settings 页面基于当前数据版本生成')
        query=(params.get('q') or [''])[0].strip()
        if not query or len(query)>2048: raise ValueError('q 必须是 1-2048 个字符的 URL 或域名')
        environment=(params.get('env') or [''])[0].strip().upper()
        if environment and environment not in REQUEST_ENVIRONMENTS: raise ValueError('env 必须是 PRODUCT、TEST 或 SIMULATION')
        max_depth=bounded_int(params,'maxDepth',48,1,64)
        max_paths=bounded_int(params,'maxPaths',50,1,200)
        command=['node',str(APP/'scripts'/'topology-path.mjs'),'request',query,'--json','--file',str(self.topology_file(status['id'])),
                 '--max-depth',str(max_depth),'--max-paths',str(max_paths)]
        if environment: command+=['--env',environment]
        try:
            proc=self.run_topology_query(command,cwd=APP,timeout=60)
        except subprocess.TimeoutExpired:
            raise ValueError('请求链路查询超时')
        if proc.returncode:
            detail=(proc.stderr or proc.stdout).strip()[-400:] or '未知错误'
            raise ValueError('请求链路查询失败：'+detail)
        try: result=json.loads(proc.stdout)
        except json.JSONDecodeError: raise ValueError('请求链路查询结果无法解析')
        return {'topology':{'id':status['id'],'generatedAt':status['generatedAt']},'result':result}

    def nginx_location_query(self,params):
        """Reverse lookup: nginx routes whose location URI contains the query -> file/host/upstream/backends."""
        status=self.topology_status()
        if not status: raise ValueError('尚未生成 Topology；请先在 Settings 页面基于当前数据版本生成')
        query=(params.get('q') or [''])[0].strip()
        if not query or len(query)>253: raise ValueError('q 必须是 1-253 个字符的 location URI')
        environment=(params.get('env') or [''])[0].strip().upper()
        if environment and environment not in REQUEST_ENVIRONMENTS: raise ValueError('env 必须是 PRODUCT、TEST 或 SIMULATION')
        command=['node',str(APP/'scripts'/'topology-path.mjs'),'nginx-location',query,'--json','--file',str(self.topology_file(status['id']))]
        if environment: command+=['--env',environment]
        try:
            proc=self.run_topology_query(command,cwd=APP,timeout=60)
        except subprocess.TimeoutExpired:
            raise ValueError('Nginx Location 查询超时')
        if proc.returncode:
            detail=(proc.stderr or proc.stdout).strip()[-400:] or '未知错误'
            raise ValueError('Nginx Location 查询失败：'+detail)
        try: result=json.loads(proc.stdout)
        except json.JSONDecodeError: raise ValueError('Nginx Location 查询结果无法解析')
        return {'topology':{'id':status['id'],'generatedAt':status['generatedAt']},'result':result}

    def collection_job(self, identifier):
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效采集任务 ID')
        with self.lock:
            job = next((job for job in [self.job, *self.extra_jobs] if job and job.get('id') == identifier), None)
        if not job:
            report = read(DATA/'versions'/identifier/'version.json', {})
            status = {'ready': 'succeeded', 'failed': 'failed'}.get(report.get('status'))
            if not status or report.get('kind') not in ('devops_app', 'jumpserver_asset'):
                raise ValueError('未找到采集任务')
            return {'id': identifier, 'kind': report['kind'], 'status': status, 'phase': report.get('error') or '采集完成'}
        keys = ('id', 'kind', 'status', 'phase', 'startedAt', 'finishedAt')
        return {key: job[key] for key in keys if key in job}

    def collection_progress(self):
        with self.lock:
            return {'current': read(DATA/'current.json'),
                    'job': self._job_view(dict(self.job)) if self.job else None,
                    'extraJobs': [self._job_view(dict(job)) for job in self.extra_jobs],
                    'sourceStates': self._source_states()}

    def aliyun_tenant_summaries(self):
        return {'aliyunTenants': [tenancy.public_tenant(t) for t in tenancy.normalize(credentials())['tenants']]}

    def page_status(self):
        with self.lock:
            alerts = read(DATA/'cookie-alerts.json', {})
            return {'current': read(DATA/'current.json'),
                    'cookies': {key: {'alert': alerts.get(key)} for key in ('devops', 'aliyun', 'jumpserver')}}

    def status(self):
        with self.lock:
            saved = credentials()
            versions = []
            for path in (DATA/'versions').glob('*/version.json'):
                report = read(path)
                if report.get('status') == 'ready' and isinstance(report.get('counts'), dict) and 'wafDomains' not in report['counts']:
                    report = {**report, 'counts': {**report['counts'], 'wafDomains': waf_domain_count(path.parent)}}
                versions.append(report)
            job = self._job_view(dict(self.job)) if self.job else None
            alerts = read(DATA/'cookie-alerts.json', {})
            tenants = tenancy.normalize(saved)['tenants']
            tenant_alerts = read(DATA/'tenant-alerts.json', {})
            def public_tenant(tenant):
                alert = tenant_alerts.get(tenant['id'])
                if (alert or {}).get('credentialVersion') != tenant.get('credentialVersion'):
                    alert = None
                if alert is None and tenant['id'] == tenancy.LEGACY_TENANT:
                    alert = alerts.get('aliyun_accesskey_id' if tenant['auth']['mode'] == 'accesskey' else 'aliyun')
                return {**tenancy.public_tenant(tenant), 'alert': alert}
            access_key_id = (saved.get('aliyun_accesskey_id') or {}).get('value') or ''
            secret = (saved.get('aliyun_accesskey_secret') or {}).get('value') or ''
            masked = (access_key_id[:6] + '****' + access_key_id[-4:]) if len(access_key_id) > 12 else ('****' if access_key_id else '')
            access_key_updated = max(filter(None, [
                (saved.get('aliyun_accesskey_id') or {}).get('updatedAt'),
                (saved.get('aliyun_accesskey_secret') or {}).get('updatedAt')]), default=None)
            return {'aliyunTenants': [public_tenant(t) for t in tenants], 'codeupTenantId': tenancy.LEGACY_TENANT,
                    'cookies':{key:{'configured':bool(saved.get(key,{}).get('value')),
                    'updatedAt':saved.get(key,{}).get('updatedAt'),
                    'alert':alerts.get(key)} for key in ('devops','aliyun','jumpserver')},
                    'aliyunAccessKey':{'configured':bool(access_key_id and secret),
                    'mode':aliyun_mode(saved), 'accessKeyId':masked,
                    'updatedAt':access_key_updated,
                    'organizationId':(saved.get('codeup_organization_id') or {}).get('value') or '',
                    'alert':alerts.get('aliyun_accesskey_id')},
                    'folidev':{'configured':bool(saved.get('folidev',{}).get('value')), 'updatedAt':saved.get('folidev',{}).get('updatedAt')},
                    'rootAlt1':{'configured':bool(saved.get('rootAlt1',{}).get('value')), 'updatedAt':saved.get('rootAlt1',{}).get('updatedAt')},
                    'rootAlt2':{'configured':bool(saved.get('rootAlt2',{}).get('value')), 'updatedAt':saved.get('rootAlt2',{}).get('updatedAt')},
                    'current':read(DATA/'current.json'), 'schedule':read(DATA/'schedule.json'),
                    'versions':sorted(versions,key=lambda v:v['createdAt'],reverse=True), 'job':job,
                    'extraJobs':[self._job_view(dict(j)) for j in self.extra_jobs],
                    'sourceStates':self._source_states(),
                    'storage':'Docker 数据卷 envscope-data；每次同步独立目录，重建容器后保留','topology':self.topology_status()}

    def save_settings(self, payload):
        with self.lock:
            saved = credentials()
            previous_legacy_auth = deepcopy(next(t for t in tenancy.normalize(saved)['tenants'] if t['id'] == tenancy.LEGACY_TENANT)['auth'])
            for key,value in payload.get('cookies',{}).items():
                if key == 'local_gitlab': continue  # Ignore legacy settings clients; retain existing stored value.
                if key not in ('devops','aliyun','codeup','jumpserver') or not isinstance(value,str): raise ValueError('无效 Cookie 字段')
                if key == 'codeup': key = 'aliyun'  # Existing open Settings tabs remain compatible.
                value = value.strip()
                if not value: continue  # Empty form fields preserve saved credentials.
                if value.lower().startswith('cookie:'): value = value.split(':',1)[1].strip()
                if not value or len(value)>20000 or any(ord(c)<32 or ord(c)>255 for c in value):
                    raise ValueError('Cookie 必须是非空单行请求头内容')
                saved[key] = {'value':value,'updatedAt':now()}
            access = payload.get('aliyunAccessKey')
            if access is not None:
                if not isinstance(access, dict): raise ValueError('无效的阿里云 AccessKey 设置')
                mode = access.get('mode')
                if mode is not None:
                    if mode not in ('cookie','accesskey'): raise ValueError('无效的阿里云采集方式')
                    if aliyun_mode(saved) != mode:
                        saved['aliyun_auth_mode'] = {'value':mode,'updatedAt':now()}
                key_id = access.get('accessKeyId')
                if key_id is not None:
                    if not isinstance(key_id, str): raise ValueError('AccessKey ID 格式无效')
                    key_id = key_id.strip()
                    if key_id:
                        if key_id != tenancy.value(saved, 'aliyun_accesskey_id') and not access.get('accessKeySecret'):
                            raise ValueError('更换 AccessKey ID 时请同时填写 Secret')
                        if len(key_id) > 128 or any(ord(c) < 33 or ord(c) > 126 for c in key_id):
                            raise ValueError('AccessKey ID 格式无效')
                        saved['aliyun_accesskey_id'] = {'value':key_id,'updatedAt':now()}
                secret = access.get('accessKeySecret')
                if secret is not None:
                    if not isinstance(secret, str): raise ValueError('AccessKey Secret 格式无效')
                    secret = secret.strip()
                    if secret:
                        if len(secret) > 256 or any(c in secret for c in ('\r','\n','\x00')):
                            raise ValueError('AccessKey Secret 格式无效')
                        saved['aliyun_accesskey_secret'] = {'value':secret,'updatedAt':now()}
                organization = access.get('organizationId')
                if organization is not None:
                    if not isinstance(organization, str): raise ValueError('Codeup 企业 ID 格式无效')
                    organization = organization.strip()
                    if len(organization) > 128 or any(ord(c) < 32 or ord(c) > 126 for c in organization):
                        raise ValueError('Codeup 企业 ID 格式无效')
                    if organization:
                        saved['codeup_organization_id'] = {'value':organization,'updatedAt':now()}
                    else:
                        saved.pop('codeup_organization_id', None)
                if aliyun_mode(saved) == 'accesskey' and not aliyun_configured(saved):
                    raise ValueError('选择 AccessKey 采集方式前，请填写 AccessKey ID 和 Secret')
            password = payload.get('folidevPassword', '')
            if not isinstance(password, str) or len(password) > 4096 or any(c in password for c in ('\r','\n','\x00')):
                raise ValueError('folidev 密码格式无效')
            if password: saved['folidev'] = {'value':password, 'updatedAt':now()}
            password_changed = bool(password)
            for alt_key, alt_field in (('rootAlt1','rootPasswordAlt1'), ('rootAlt2','rootPasswordAlt2')):
                alt_pw = payload.get(alt_field, '')
                if not isinstance(alt_pw, str) or len(alt_pw) > 4096 or any(c in alt_pw for c in ('\r','\n','\x00')):
                    raise ValueError('备选 root 密码格式无效')
                if alt_pw:
                    saved[alt_key] = {'value':alt_pw, 'updatedAt':now()}
                    password_changed = True
            if password_changed:
                ip_map = read(DATA/'secrets/ip-password-map.json', {})
                cleared = {ip: e for ip, e in ip_map.items() if e.get('status') != 'password_error'}
                if len(cleared) != len(ip_map):
                    write(DATA/'secrets/ip-password-map.json', cleared)
            schedule = payload.get('schedule')
            tenancy.normalize(saved)
            original = next(t for t in saved['aliyunTenants']['tenants'] if t['id'] == tenancy.LEGACY_TENANT)
            if isinstance(access, dict) and original.get('accountId') and (access.get('accessKeyId') or access.get('accessKeySecret')):
                tenancy.verify(original)
            if 'aliyunTenants' in payload:
                tenancy.update(saved, payload['aliyunTenants'])
            if schedule is not None:
                if not isinstance(schedule.get('enabled'),bool) or not re.fullmatch(r'(?:[01]\d|2[0-3]):[0-5]\d',schedule.get('time','')):
                    raise ValueError('无效定时设置')
                if schedule['enabled']:
                    tenancy.select(saved)
                    tenancy.select(saved, 'codeup')
                    if any(not saved.get(k,{}).get('value') for k in ('devops','jumpserver')):
                        raise ValueError('启用每日同步前，请配置 DevOps 和 JumpServer Cookie')
            write(DATA/'secrets/cookies.json',saved)
            alerts=read(DATA/'cookie-alerts.json',{})
            for key,value in payload.get('cookies',{}).items():
                if key != 'local_gitlab' and isinstance(value,str) and value.strip(): alerts.pop('aliyun' if key=='codeup' else key,None)
            if isinstance(access, dict) and isinstance(access.get('accessKeyId'), str) and access['accessKeyId'].strip():
                alerts.pop('aliyun_accesskey_id', None)
            if 'aliyunTenants' in payload:
                current_auth = next(t for t in tenancy.normalize(saved)['tenants'] if t['id'] == tenancy.LEGACY_TENANT)['auth']
                if current_auth['cookie'] != previous_legacy_auth['cookie']:
                    alerts.pop('aliyun', None)
                if any(current_auth[field] != previous_legacy_auth[field] for field in ('accessKeyId', 'accessKeySecret')):
                    alerts.pop('aliyun_accesskey_id', None)
            write(DATA/'cookie-alerts.json',alerts)
            if schedule is not None:
                previous = read(DATA/'schedule.json',{})
                write(DATA/'schedule.json',{**previous,**schedule})

    def collection_error(self, folder):
        error=read(folder/'collection-error.json',{})
        with self.lock:
            alerts=read(DATA/'cookie-alerts.json',{})
            saved=credentials()
            tenant_alerts=read(DATA/'tenant-alerts.json', {})
            for failure in error.get('failures',[]):
                tenant = next((t for t in tenancy.normalize(saved)['tenants'] if t['id'] == failure.get('tenantId')), None)
                if tenant and failure.get('credentialVersion') == tenant.get('credentialVersion'):
                    previous = tenant_alerts.get(tenant['id'], {})
                    previous_id = str(previous.get('versionId') or '')
                    newer = (previous.get('credentialVersion') == failure['credentialVersion'] and
                             re.fullmatch(r'\d{8}-\d{6}-\d{6}', previous_id) and previous_id > folder.name)
                    if not newer:
                        tenant_alerts[tenant['id']] = {
                            **{k: failure[k] for k in ('message', 'credentialVersion', 'source', 'region') if k in failure},
                            'versionId': folder.name,
                        }
                key=failure.get('credential')
                if (key != 'local_gitlab' and failure.get('type') in ('cookie_expired','accesskey_invalid') and key in saved and
                        failure.get('credentialUpdatedAt')==saved[key].get('updatedAt')):
                    alerts[key]={'message':failure['message'],'detectedAt':now()}
            write(DATA/'cookie-alerts.json',alerts)
            write(DATA/'tenant-alerts.json',tenant_alerts)
        self._reconcile_tenant_alerts()
        return error.get('message') or '采集失败，请检查连接或平台响应'

    def _reconcile_tenant_alerts(self):
        """Clear only alerts covered by a newer, activated collection of that scope."""
        with self.lock:
            alerts = read(DATA/'tenant-alerts.json', {})
            if not alerts: return
            current = read(DATA/'current.json', {}).get('id')
            folder = DATA/'versions'/str(current or '')
            if read(folder/'version.json', {}).get('status') != 'ready': return
            tenants = {t['id']: t for t in tenancy.normalize(credentials())['tenants']}
            snapshots, manifests = {}, {}
            def manifest(identifier):
                if identifier not in manifests:
                    manifests[identifier] = read(DATA/'versions'/identifier/'version.json', {})
                return manifests[identifier]
            changed = False
            for tenant_id, alert in list(alerts.items()):
                tenant = tenants.get(tenant_id)
                if not tenant or alert.get('credentialVersion') != tenant.get('credentialVersion'): continue
                failure = alert
                if not failure.get('source') or not failure.get('versionId'):
                    # Older releases saved only the message and credential revision.
                    # Recover scope from its original error record, never from message text.
                    for error_file in sorted((DATA/'versions').glob('*/collection-error.json'), reverse=True):
                        try: errors = read(error_file, {}).get('failures', [])
                        except (OSError, ValueError): continue
                        match = next((item for item in errors if item.get('tenantId') == tenant_id and
                                      item.get('credentialVersion') == alert.get('credentialVersion') and
                                      item.get('message') == alert.get('message') and item.get('source')), None)
                        if match:
                            failure = {**match, 'versionId': error_file.parent.name}
                            break
                source = str(failure.get('source', '')).lower()
                failed_version = str(failure.get('versionId') or '')
                # Collection IDs include microseconds, so even retries within one
                # second are ordered. Unknown legacy IDs cannot prove recovery.
                if source not in tenancy.CLOUD_SOURCES or not re.fullmatch(r'\d{8}-\d{6}-\d{6}', failed_version): continue
                if 'region' not in failure: continue
                if source not in snapshots:
                    snapshots[source] = read(folder/f'{source}-snapshot.json', {})
                for scope in snapshots[source].get('tenants', []):
                    if (scope.get('tenantId') != tenant_id or scope.get('region', '') != failure['region'] or
                            scope.get('credentialVersion') != alert.get('credentialVersion') or scope.get('complete') is not True): continue
                    success_id = str(scope.get('sourceVersion') or '')
                    if not re.fullmatch(r'\d{8}-\d{6}-\d{6}', success_id) or success_id <= failed_version: continue
                    success = manifest(success_id)
                    if success.get('status') != 'ready': continue
                    planned = any(t.get('tenantId') == tenant_id and source in t.get('sources', []) and
                                  t.get('credentialVersion') == alert.get('credentialVersion') and
                                  failure['region'] in ([''] if source in ('dms', 'cloud-dns', 'waf') else t.get('regions', []))
                                  for t in success.get('cloudPlan', []))
                    if planned:
                        del alerts[tenant_id]
                        changed = True
                        break
            if changed: write(DATA/'tenant-alerts.json', alerts)

    def remember_tenant_identity(self, folder):
        """Adopt verified observations only while their credential revision is current."""
        with self.lock:
            saved = credentials()
            tenants = tenancy.normalize(saved)['tenants']
            changed = False
            for source in tenancy.CLOUD_SOURCES:
                for scope in read(folder/f'{source}-snapshot.json', {}).get('tenants', []):
                    tenant = next((t for t in tenants if t['id'] == scope['tenantId']), None)
                    if not tenant or scope.get('credentialVersion') != tenant.get('credentialVersion'): continue
                    account = scope.get('accountId')
                    if account and not tenant.get('accountId'):
                        tenant.update(accountId=account, verifiedAt=now()); changed = True
                    if scope.get('dmsTenantId') and not tenant.get('dmsTenantId'):
                        tenant['dmsTenantId'] = str(scope['dmsTenantId']); changed = True
            if changed: write(DATA/'secrets/cookies.json', saved)

    def set_job(self, **changes):
        with self.lock:
            self.job.update(changes); write(DATA/'job.json',self.job)

    def set_extra_job(self, job, **changes):
        with self.lock:
            job.update(changes); write(DATA/'extra-jobs.json',self.extra_jobs)

    def _set_job(self, job, **changes):
        # Route updates to the primary job.json or the concurrent extra-jobs.json.
        if job is self.job: self.set_job(**changes)
        else: self.set_extra_job(job, **changes)

    def _reconcile_recovered_failure(self):
        """Drop a failed full sync once every failed source has a successful retry.

        A concurrent retry builds and activates its own version, so leaving the
        primary failure in job.json keeps advertising a problem the user has
        already resolved. Version history still retains the failed record.
        """
        with self.lock:
            primary = self.job
            if not primary or primary.get('kind') != 'sync' or primary.get('status') != 'failed': return
            folder = DATA/'versions'/str(primary.get('id') or '')
            try: error = read(folder/'collection-error.json', {})
            except (json.JSONDecodeError, OSError): error = {}
            failed = {(str(item.get('source')), item.get('tenantId')) for item in (error or {}).get('failures') or [] if item.get('source')}
            if not failed: return
            succeeded = {(SOURCE_LABELS.get(job.get('kind')), job.get('tenantId')) for job in self.extra_jobs
                         if job.get('status') == 'succeeded'}
            if not all(item in succeeded or (item[0], None) in succeeded for item in failed): return
            self.job = None
            write(DATA/'job.json', {})
            self.extra_jobs = [job for job in self.extra_jobs if job.get('status') != 'succeeded']
            write(DATA/'extra-jobs.json', self.extra_jobs)

    def _active_jobs(self):
        jobs = []
        if self.job and self.job.get('status') == 'running': jobs.append(self.job)
        jobs.extend(j for j in self.extra_jobs if j.get('status') == 'running')
        return jobs

    def _any_running(self):
        return bool(self._active_jobs())

    @staticmethod
    def log_tail(path, limit=12000):
        with path.open('rb') as log:
            log.seek(0, os.SEEK_END)
            log.seek(max(0, log.tell() - limit))
            return log.read(limit).decode(errors='replace')

    def _job_view(self, job):
        """Return a job copy enriched with live progress, logs and failure detail."""
        if not job: return job
        # Every kind except 'switch' runs collect.py and writes collection.log
        # / progress.json / slots; switch only swaps an already-ready version.
        if job.get('status') == 'running' and job.get('kind') != 'switch':
            folder = DATA/'versions'/job['id']
            try: progress = read(folder/'progress.json')
            except json.JSONDecodeError: progress = None
            if progress:
                # Keep the seven per-source states; JumpServer's own counter must
                # not replace them, or the UI can only ever show one source.
                job['phase'] = progress.get('phase', job['phase'])
                job['progress'] = progress
            server_progress = read(folder/'server-progress.json')
            if server_progress and server_progress.get('completed',0) < server_progress.get('total',0):
                # Attach the JumpServer detail to the progress, not over it.
                job['progress'] = {**(job.get('progress') or {}), 'jumpServer': server_progress}
                if not (job.get('progress') or {}).get('sources'):
                    job['phase'] = server_progress.get('phase', job['phase'])
            log = folder/'collection.log'
            if log.exists():
                try: job['logTail'] = self.log_tail(log)
                except OSError: pass
            if progress and 'DevOps' in progress.get('phase','') and job.get('phase') == '正在采集数据':
                completed = len(list((folder/'applications').glob('*.json')))
                job['phase'] += f'（已采集 {completed} 个应用）'
            # Per-slot logs power the three concurrent-slot tabs.
            slot_dir = folder/'slots'
            if slot_dir.is_dir():
                slot_logs = {}
                for path in sorted(slot_dir.glob('*.log')):
                    try: slot_logs[path.stem] = self.log_tail(path)
                    except OSError: pass
                if slot_logs: job['slotLogs'] = slot_logs
        # For failed (or still-finishing) jobs, surface the full collection
        # log and structured failure details so the user can see exactly
        # which source failed and why, not just a generic error string.
        if job.get('id') and job.get('kind') != 'switch':
            folder = DATA/'versions'/job['id']
            if 'logTail' not in job:
                log = folder/'collection.log'
                if log.exists():
                    try: job['logTail'] = self.log_tail(log)
                    except OSError: pass
            try: error = read(folder/'collection-error.json', {})
            except (json.JSONDecodeError, OSError): error = {}
            if error.get('failures'):
                job['failures'] = error['failures']
        return job

    def _source_available(self, kind, tenant_id=None):
        """Whether a single-source sync for `kind` may start right now."""
        if kind not in SOURCE_LABELS: return False
        if not self._any_running(): return True
        if any(j.get('kind') == kind for j in self.extra_jobs if j.get('status') == 'running'):
            return False
        # Only one concurrent retry at a time; two would share the same base version.
        if any(j.get('status') == 'running' for j in self.extra_jobs): return False
        # Only a full sync whose source already failed may be retried concurrently:
        # parallel_collect() raises as soon as one source fails, so that sync can
        # never activate and cannot overwrite the retry's freshly built version.
        if not (self.job and self.job.get('status') == 'running' and self.job.get('kind') == 'sync' and self.job.get('id')):
            return False
        progress = read(DATA/'versions'/self.job['id']/'progress.json', {})
        if tenant_id:
            matches = [t for t in progress.get('tasks', {}).values() if t.get('tenantId') == tenant_id and t.get('source') == SOURCE_LABELS[kind]]
            return any(t['status'] == '失败' for t in matches)
        return ((progress or {}).get('sources') or {}).get(SOURCE_LABELS[kind]) == '失败'

    def _source_states(self):
        """Per-source {busy, retryable, reason} the Settings page renders as button gates."""
        active = self._any_running()
        primary = self.job if (self.job and self.job.get('status') == 'running') else None
        progress = read(DATA/'versions'/primary['id']/'progress.json', {}) if primary and primary.get('kind') == 'sync' and primary.get('id') else {}
        sources = (progress or {}).get('sources') or {}
        extra_running = any(j.get('status') == 'running' for j in self.extra_jobs)
        busy_kinds = {j.get('kind') for j in self.extra_jobs if j.get('status') == 'running'}
        states = {}
        for kind, label in SOURCE_LABELS.items():
            busy = kind in busy_kinds or sources.get(label) == '采集中'
            retryable = self._source_available(kind)
            if not active: reason = ''
            elif retryable: reason = '本轮同步该来源已失败，可立即并发重试'
            elif busy: reason = '该数据源正在采集中'
            elif extra_running: reason = '已有并发重试任务进行中，请等待其结束'
            else: reason = '需等待当前任务结束后再单独同步'
            states[kind] = {'busy': busy, 'retryable': retryable, 'reason': reason}
        return states

    def start(self, kind, identifier=None, asset_id=None, app_id=None, tenant_id=None):
        with self.lock:
            if kind == 'local_gitlab': raise ValueError('Local GitLab 采集任务已下线')
            if self.files_lock.locked(): raise ValueError('请等待应用文件读取或下载完成后再采集或切换版本')
            if self.archive_job and self.archive_job.get('status') == 'running': raise ValueError('请等待日志下载结束后再采集或切换版本')
            if self.check_job and self.check_job.get('status') == 'running' or self.environment_check_job and self.environment_check_job.get('status') == 'running': raise ValueError('请等待应用核验任务结束后再采集或切换版本')
            if self.backend is None: raise ValueError('应用正在恢复当前版本，请稍后重试')
            source_modes = ('codeup', 'ecs', 'clb', 'nat', 'dms', 'cloud-dns', 'waf', 'aliyun', 'jumpserver', 'devops', 'jumpserver_asset', 'devops_app')
            # While a job is running only a single-source retry whose source already
            # failed in the running full sync may start, and it runs concurrently.
            is_extra = False
            if self._any_running():
                if kind in SOURCE_LABELS and self._source_available(kind, tenant_id):
                    is_extra = True
                else:
                    reason = self._source_states().get(kind, {}).get('reason')
                    raise ValueError(f'{SOURCE_LABELS[kind]} 当前不可单独同步：{reason}' if reason
                                     else '已有同步或切换任务正在进行')
            if kind in ('sync', *source_modes):
                saved = credentials()
                if tenant_id and kind not in (*tenancy.CLOUD_SOURCES, 'aliyun'):
                    raise ValueError('仅云资源独立同步支持指定租户')
                aliyun_ok = aliyun_configured(saved)
                aliyun_hint = ('请先保存阿里云 AccessKey ID 和 Secret' if aliyun_mode(saved) == 'accesskey'
                               else '请先保存阿里云 Cookie')
                if kind == 'sync':
                    missing_other = any(not saved.get(k,{}).get('value') for k in ('devops','jumpserver'))
                    if missing_other or not aliyun_ok:
                        raise ValueError('请先保存 DevOps 和 JumpServer Cookie' if missing_other else aliyun_hint)
                    tenancy.select(saved)
                    tenancy.select(saved, 'codeup')
                elif kind in ('ecs','clb','nat','dms','cloud-dns','waf','codeup','aliyun'):
                    selected = tenancy.select(saved, None if kind == 'aliyun' else kind, tenant_id)
                    if kind == 'waf' and not any('waf' in tenancy.sources_for(t) for t in selected):
                        raise ValueError('WAF 采集需要启用 AccessKey 租户')
                elif kind == 'jumpserver_asset':
                    if not saved.get('jumpserver',{}).get('value'):
                        raise ValueError('请先保存 JumpServer Cookie')
                elif kind == 'devops_app':
                    if not saved.get('devops',{}).get('value'):
                        raise ValueError('请先保存 DevOps Cookie')
                elif not saved.get(kind,{}).get('value'):
                    raise ValueError('请先保存对应平台的 Cookie')
                if kind == 'jumpserver_asset':
                    if not isinstance(asset_id, str) or not re.fullmatch(r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', asset_id):
                        raise ValueError('无效的资产 ID')
                if kind == 'devops_app':
                    if not isinstance(app_id, str) or not re.fullmatch(r'\d{1,20}', app_id):
                        raise ValueError('无效的应用 ID')
                for _ in range(5):
                    identifier = datetime.now(TZ).strftime('%Y%m%d-%H%M%S-%f')
                    folder = DATA/'versions'/identifier
                    try: folder.mkdir(); break
                    except FileExistsError: continue
                else: raise ValueError('无法创建版本目录，请重试')
                note = '单独重新采集一台服务器的进程与 Nginx' if kind == 'jumpserver_asset' else \
                    f'单独重新采集 DevOps 应用 {app_id} 的部署记录' if kind == 'devops_app' else \
                    f'单独同步 {kind}' if kind in source_modes else '同步全部启用租户的 ECS、CLB、DMS、NAT、DNS 及现有平台'
                write(folder/'version.json',{'id':identifier,'createdAt':now(),'status':'collecting','kind':kind,
                      'note':note,'tenantId':tenant_id})
                frozen = deepcopy(saved)
                frozen.pop('local_gitlab', None)
                frozen['_tenantId'] = tenant_id
                frozen['_ipPasswordMap'] = read(DATA/'secrets/ip-password-map.json',{})
                self.collection_inputs[identifier] = frozen
                if kind in ('sync', 'aliyun') or kind in tenancy.CLOUD_SOURCES:
                    selected = tenancy.select(frozen, None if kind in ('sync', 'aliyun') else kind, tenant_id)
                    if kind == 'waf':
                        selected = [t for t in selected if 'waf' in tenancy.sources_for(t)]
                    report = read(folder/'version.json')
                    report['cloudPlan'] = [{'tenantId':t['id'],'tenantName':t['name'],'accountId':t.get('accountId',''),'regions':t['regions'],
                                            'sources':tenancy.sources_for(t) if kind in ('sync', 'aliyun') else [kind],
                                            'credentialVersion':t.get('credentialVersion')} for t in selected]
                    write(folder/'version.json', report)
            else: self.version(identifier)
            if is_extra:
                record = {'id':identifier,'kind':kind,'status':'running','startedAt':now(),
                          'phase':'任务准备中','assetId':asset_id,'concurrent':True,'tenantId':tenant_id}
                self.extra_jobs.append(record)
                if len(self.extra_jobs) > 6: self.extra_jobs = self.extra_jobs[-6:]
                write(DATA/'extra-jobs.json', self.extra_jobs)
                threading.Thread(target=self.work,args=(kind,identifier,asset_id,record),daemon=True,name='extra-sync').start()
                return identifier
            # No concurrent retry can be running here (they are handled above), so
            # this clears finished extra records before a fresh primary job starts.
            if self.extra_jobs:
                self.extra_jobs = [j for j in self.extra_jobs if j.get('status') == 'running']
                write(DATA/'extra-jobs.json', self.extra_jobs)
            self.job={'id':identifier,'kind':kind,'status':'running','startedAt':now(),'phase':'任务准备中','assetId':asset_id,'appId':app_id,'tenantId':tenant_id}
            write(DATA/'job.json',self.job)
            threading.Thread(target=self.work,args=(kind,identifier,asset_id,None,app_id),daemon=True).start()
            return identifier

    def work(self,kind,identifier,asset_id=None,job=None,app_id=None):
        folder=DATA/'versions'/identifier
        if job is None: job = self.job
        frozen = self.collection_inputs.pop(identifier, None)
        try:
            if kind == 'local_gitlab': raise ValueError('Local GitLab 采集任务已下线')
            if kind in ('sync', 'codeup', 'ecs', 'clb', 'nat', 'dms', 'cloud-dns', 'waf', 'aliyun', 'jumpserver', 'devops', 'jumpserver_asset', 'devops_app'):
                self._set_job(job, phase='正在采集数据')
                current_folder = self.version(read(DATA/'current.json')['id'])
                if kind in ('codeup', 'ecs', 'clb', 'nat', 'dms', 'cloud-dns', 'waf', 'aliyun', 'jumpserver', 'devops', 'jumpserver_asset', 'devops_app'):
                    for name in FILES: shutil.copyfile(current_folder/name, folder/name)
                    for name in OPTIONAL_FILES: write(folder/name, read(current_folder/name, OPTIONAL_DEFAULTS[name]))
                    # A source sync must produce fresh data, not accidentally retain the copied snapshot.
                    if kind in (*tenancy.CLOUD_SOURCES, 'aliyun'):
                        (folder/'base').mkdir(exist_ok=True)
                        for source in (tenancy.CLOUD_SOURCES if kind == 'aliyun' else (kind,)):
                            shutil.copyfile(folder/f'{source}-snapshot.json', folder/'base'/f'{source}-snapshot.json')
                            if source not in ('cloud-dns', 'waf') or kind != 'aliyun':
                                (folder/f'{source}-snapshot.json').unlink()
                    with tempfile.TemporaryDirectory(prefix='envscope-input-') as tmp:
                        creds=Path(tmp)/'credentials.json'
                        creds_data=deepcopy(frozen) if frozen is not None else credentials(); creds_data.pop('local_gitlab',None); creds_data.setdefault('_ipPasswordMap',read(DATA/'secrets/ip-password-map.json',{}))
                        write(creds, creds_data)
                        command=['python3',str(APP/'runtime/collect.py'),str(folder),str(creds),kind]
                        if kind == 'jumpserver_asset': command.append(asset_id)
                        if kind == 'devops_app': command.append(app_id)
                        with (folder/'collection.log').open('w') as log:
                            p=subprocess.run(command,stdout=log,stderr=log,timeout=7200)
                    if not p.returncode:
                        map_path=folder/'ip-password-map-updated.json'
                        if map_path.exists():
                            updates=read(map_path,{})
                            if updates:
                                with self.lock:
                                    ip_map=read(DATA/'secrets/ip-password-map.json',{})
                                    ip_map.update(updates)
                                    write(DATA/'secrets/ip-password-map.json',ip_map)
                    if p.returncode:
                        detail=self.collection_error(folder)
                        raise ValueError(f'{kind} 采集失败：{detail}；当前版本未改变')
                    if kind in ('clb', 'nat', 'dms', 'cloud-dns', 'waf') and not read(folder/f'{kind}-snapshot.json', {}).get('available'):
                        raise ValueError(f'缺少本次 {kind.upper()} 采集数据')
                    counts=validate(folder)
                    self._set_job(job, phase='数据校验完成，正在启用新版本')
                else:
                    previous = read(current_folder/'ecs-snapshot.json')
                    write(folder/'ecs-projects.json', {'projects':previous['projects'],'note':'项目名称目录沿用前版；ECS 实例及项目 ID 本次实时采集'})
                    write(folder/'cloud-dns-snapshot.json', read(current_folder/'cloud-dns-snapshot.json', EMPTY_DNS))
                    write(folder/'waf-snapshot.json', read(current_folder/'waf-snapshot.json', EMPTY_WAF))
                    with tempfile.TemporaryDirectory(prefix='envscope-input-') as tmp:
                        creds=Path(tmp)/'credentials.json'
                        with self.lock:
                            creds_data=deepcopy(frozen) if frozen is not None else credentials(); creds_data.pop('local_gitlab',None); creds_data.setdefault('_ipPasswordMap',read(DATA/'secrets/ip-password-map.json',{}))
                            write(creds,creds_data)
                        with (folder/'collection.log').open('w') as log:
                            p=subprocess.run(['python3',str(APP/'runtime/collect.py'),str(folder),str(creds)],stdout=log,stderr=log,timeout=7200)
                        if not p.returncode:
                            map_path=folder/'ip-password-map-updated.json'
                            if map_path.exists():
                                updates=read(map_path,{})
                                if updates:
                                    with self.lock:
                                        ip_map=read(DATA/'secrets/ip-password-map.json',{})
                                        ip_map.update(updates)
                                        write(DATA/'secrets/ip-password-map.json',ip_map)
                        if p.returncode:
                            detail=self.collection_error(folder)
                            raise ValueError('采集失败：'+detail+'；当前版本未改变')
                    if not read(folder/'clb-snapshot.json',{}).get('available'): raise ValueError('缺少本次 CLB 采集数据')
                    if not read(folder/'nat-snapshot.json',{}).get('available'): raise ValueError('缺少本次 NAT 采集数据')
                    counts=validate(folder)
                    self._set_job(job, phase='数据校验完成，正在启用新版本')
            if kind == 'switch':
                self.activate(identifier)
            else:
                self.remember_tenant_identity(folder)
                self.activate(identifier, counts=counts)
            self._set_job(job, status='succeeded',phase='已切换到指定数据版本' if kind=='switch' else '同步完成，已启用新版本',finishedAt=now())
            self._reconcile_tenant_alerts()
            self._reconcile_recovered_failure()
        except Exception as exc:
            message=str(exc) if isinstance(exc,ValueError) else '任务失败或超时，当前版本保持不变；请检查连接后重试'
            report=read(folder/'version.json')
            if report and report['status']=='collecting':
                report.update(status='failed',error=message,finishedAt=now());write(folder/'version.json',report)
            self._set_job(job, status='failed',phase=message,finishedAt=now())
            self._reconcile_recovered_failure()

    def launch(self,root,port):
        log=(root/'runtime.log').open('a')
        proc=subprocess.Popen(['node',str(APP/'node_modules/wrangler/bin/wrangler.js'),'dev','--local',
             '--config',str(root/'dist/server/wrangler.json'),'--ip','127.0.0.1','--port',str(port),'--inspector-port','0'],
             cwd=root,stdout=log,stderr=log,start_new_session=True)
        log.close()
        try:
            for _ in range(90):
                if proc.poll() is not None: raise ValueError('新版本启动失败，保留当前版本')
                try:
                    connection=http.client.HTTPConnection('127.0.0.1',port,timeout=3)
                    connection.request('GET','/settings');response=connection.getresponse();response.read();connection.close()
                    if response.status==200:return {'port':port,'proc':proc,'root':root}
                except OSError: pass
                time.sleep(1)
            raise ValueError('新版本启动超时，保留当前版本')
        except Exception:
            self.stop({'proc':proc,'root':root});raise

    def stop(self,backend):
        import signal
        try: os.killpg(backend['proc'].pid,signal.SIGTERM)
        except ProcessLookupError: pass
        try: backend['proc'].wait(timeout=10)
        except subprocess.TimeoutExpired:
            try: os.killpg(backend['proc'].pid,signal.SIGKILL)
            except ProcessLookupError: pass
        if backend['root']!=APP: shutil.rmtree(backend['root'],ignore_errors=True)

    def activate(self, identifier, *, counts=None):
        # Historical switches validate their target again. New collections
        # pass the counts returned by validate() on their completed files.
        if not isinstance(identifier, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,80}', identifier):
            raise ValueError('无效版本')
        folder = self.version(identifier) if counts is None else DATA/'versions'/identifier
        with self.lock:
            if counts is not None:
                report = read(folder/'version.json', {})
                if report.get('status') != 'collecting':
                    raise ValueError('采集版本状态无效')
                write(folder/'version.json', {**report, 'status':'ready', 'finishedAt':now(), 'counts':counts})
            try:
                # Readers see either the previous pointer or a fully ready one.
                write(DATA/'current.json', {'id':identifier, 'activatedAt':now()})
            except OSError:
                if counts is not None:
                    write(folder/'version.json', report)
                raise

    def boot(self):
        # A container restart terminates previous jobs but retains its /tmp layer.
        for stale in (DATA/'checks').glob('kong-analysis-*'):
            if stale.is_dir() and not stale.is_symlink():shutil.rmtree(stale,ignore_errors=True)
        for prefix in ('envscope-web-','envscope-input-','envscope-cookie-','envscope-topology-'):
            for stale in Path(tempfile.gettempdir()).glob(prefix+'*'):
                if stale.is_dir(): shutil.rmtree(stale,ignore_errors=True)
        self.version(read(DATA/'current.json')['id'])
        self.backend = self.launch(APP, 3101)
        threading.Thread(target=self.scheduler,daemon=True).start()
        threading.Thread(target=self.kong_log_scheduler.loop,daemon=True,name='kong-log-scheduler').start()
        threading.Thread(target=self.kong_config_scheduler.loop,daemon=True,name='kong-config-scheduler').start()
        if self.catalog_store.configured:
            threading.Thread(target=self.catalog_loop, daemon=True, name='catalog-worker').start()

    def scheduler(self):
        while True:
            try:
                with self.lock:
                    schedule=read(DATA/'schedule.json');stamp=datetime.now(TZ)
                    if schedule['enabled'] and stamp.strftime('%H:%M')>=schedule['time'] and schedule.get('lastDate')!=stamp.date().isoformat() and not self._any_running():
                        self.start('sync')
                        schedule['lastDate']=stamp.date().isoformat();write(DATA/'schedule.json',schedule)
            except Exception:pass
            time.sleep(30)


class Handler(BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(self,*args):pass
    def json(self,status,payload,*,compress=False):
        body=json.dumps(payload,ensure_ascii=False,separators=(',', ':')).encode()
        encoding = False
        if compress:
            accepted = [item.strip().lower() for item in self.headers.get('Accept-Encoding', '').split(',')]
            if 'gzip' in accepted and len(body) >= 1024:
                body = gzip.compress(body, compresslevel=1, mtime=0)
                encoding = True
        self.send_response(status);self.send_header('Content-Type','application/json; charset=utf-8')
        if compress: self.send_header('Vary', 'Accept-Encoding')
        if encoding: self.send_header('Content-Encoding', 'gzip')
        if status >= 400:
            # Rejected requests may still have unread bodies; never reuse that connection.
            self.close_connection=True;self.send_header('Connection','close')
        self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
    def topology(self):
        status=self.server.service.topology_status()
        if not status:return self.json(404,{'error':'尚未生成 Topology；请先在 Settings 页面基于当前数据版本生成'})
        try: body=self.server.service.topology_file(status['id']).read_bytes()
        except (OSError,ValueError):return self.json(404,{'error':'Topology 数据不存在，请重新生成'})
        self.send_response(200);self.send_header('Content-Type','application/json; charset=utf-8')
        self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(body)))
        self.end_headers();self.wfile.write(body)

    def topology_download(self, identifier):
        try: body=self.server.service.topology_file(identifier).read_bytes()
        except (OSError,ValueError) as exc:return self.json(404,{'error':str(exc)})
        self.send_response(200);self.send_header('Content-Type','application/json; charset=utf-8')
        self.send_header('Content-Disposition',f'attachment; filename="envscope-{identifier}.json"')
        self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(body)))
        self.end_headers();self.wfile.write(body)

    def jumpserver_login_info(self):
        # /jumpserver/login/<ip> — operator-only lookup of the saved sudo/su
        # method and password for one machine. The URL is not linked from any
        # page; it must be typed into the browser address bar. The path may
        # carry a query string (e.g. cache busters), so split before parsing.
        path = urlsplit(self.path).path
        prefix = '/jumpserver/login/'
        if not path.startswith(prefix) or path == prefix:
            return self.json(404, {'error': '请在 /jumpserver/login/ 后提供 IP 地址'})
        ip = path[len(prefix):]
        if not re.fullmatch(r'\d{1,3}(?:\.\d{1,3}){3}', ip):
            return self.json(400, {'error': 'IP 格式无效'})
        try:
            return self.json(200, self.server.service.ip_login_info(ip))
        except ValueError as exc:
            return self.json(404, {'error': str(exc)})

    def allowed_host(self):
        host = urlsplit('http://' + self.headers.get('Host', '')).hostname
        if host in ('localhost', '127.0.0.1', '::1'): return True
        if '*' in ALLOWED_HOSTS: return True
        return host in ALLOWED_HOSTS
    def do_GET(self):
        if not self.allowed_host():return self.json(403,{'error':'仅允许本机访问'})
        request_path = urlsplit(self.path).path
        if request_path == '/api/runtime-snapshots/current':
            try:
                return self.json(200, self.server.service.runtime_snapshot_manifest())
            except (OSError, ValueError):
                return self.json(503, {'error':'当前数据版本尚未就绪'})
        if request_path.startswith('/api/runtime-snapshots/'):
            parts = request_path[len('/api/runtime-snapshots/'):].split('/')
            if len(parts) != 2:
                return self.json(404, {'error':'快照不存在'})
            try:
                body = self.server.service.runtime_snapshot(*parts)
            except (OSError, ValueError):
                return self.json(404, {'error':'快照或数据版本不可用'})
            self.send_response(200)
            self.send_header('Content-Type', 'application/json; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Vary', 'Accept-Encoding')
            encodings = [item.strip().lower() for item in self.headers.get('Accept-Encoding', '').split(',')]
            if 'gzip' in encodings and len(body) >= 1024:
                body = gzip.compress(body, compresslevel=1, mtime=0)
                self.send_header('Content-Encoding', 'gzip')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if request_path == '/api/settings/kong-log-schedule':
            return self.json(200, self.server.service.kong_log_scheduler.view())
        if request_path == '/api/settings/kong-config-schedule':
            return self.json(200, self.server.service.kong_config_scheduler.view())
        if request_path == '/api/api-monitoring/list':
            try:
                return self.json(200, self.server.service.api_monitoring_data(), compress=True)
            except (OSError, ValueError):
                return self.json(503, {'error':'无法读取 API 监测清单，请刷新重试'})
        if request_path == '/api/api-monitoring/processes':
            try:
                return self.json(200, self.server.service.nginx_export_processes(parse_qs(urlsplit(self.path).query).get('version', [None])[0]))
            except (OSError, ValueError):
                return self.json(409, {'error': '无法读取当前版本的进程信息，请刷新页面'})
        if request_path == '/api/api-monitoring/environments':
            try:
                return self.json(200, self.server.service.nginx_export_environments(parse_qs(urlsplit(self.path).query).get('version', [None])[0]))
            except (OSError, ValueError):
                return self.json(409, {'error': '无法读取当前版本的环境信息，请刷新页面'})
        if request_path == '/api/settings/nginx-export':
            return self.json(200, self.server.service.nginx_export_status())
        if request_path.startswith('/api/settings/nginx-export/'):
            parts = request_path[len('/api/settings/nginx-export/'):].split('/')
            if len(parts) != 3: return self.json(404, {'error': '导出文件不存在'})
            try:
                body = self.server.service.nginx_export_file(*parts).read_bytes()
            except (OSError, ValueError):
                return self.json(404, {'error': '导出文件不存在'})
            self.send_response(200)
            self.send_header('Content-Type', NGINX_EXPORT_FILES[parts[-1]])
            self.send_header('Content-Disposition', f'attachment; filename="{parts[-1]}"')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if urlsplit(self.path).path == '/api/settings/git-address-check':
            return self.json(200, self.server.service.git_check_state())
        if urlsplit(self.path).path == '/api/settings/application-config-sync':
            with self.server.service.lock:
                return self.json(200, {'job':dict(self.server.service.config_sync_job)}, compress=True)
        if urlsplit(self.path).path == '/api/settings/application-config-sync/log':
            try:
                from application_config_log import tail
                with self.server.service.lock: return self.json(200, tail(DATA))
            except OSError: return self.json(503, {'error':'详细日志读取失败，请检查数据卷'})
        if urlsplit(self.path).path == '/api/settings/application-config-sync/nacos-unreachable':
            path = DATA/'nacos-unreachable.csv'
            try:
                body = path.read_bytes()
            except OSError:
                from application_config_log import reset_unreachable
                reset_unreachable(DATA)
                body = path.read_bytes()
            self.send_response(200)
            self.send_header('Content-Type', 'text/csv; charset=utf-8')
            self.send_header('Content-Disposition', 'attachment; filename="nacos-unreachable.csv"')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if urlsplit(self.path).path == '/api/settings/application-config-exclusions':
            try: return self.json(200, self.server.service.config_exclusions())
            except ValueError as exc: return self.json(503, {'error':str(exc)})
        if urlsplit(self.path).path == '/api/catalog/application-config':
            from application_config_view import list_ids, detail
            params = parse_qs(urlsplit(self.path).query)
            try:
                app_id = params.get('appId', [None])[0]
                result = detail(DATA, app_id, params.get('file', [None])[0]) if app_id is not None else list_ids(DATA)
                return self.json(200, result)
            except (ValueError, OSError) as exc: return self.json(404, {'error': str(exc)})
        if urlsplit(self.path).path == '/api/catalog/application-config/refresh':
            with self.server.service.lock:
                return self.json(200, {'job':dict(self.server.service.config_single_job), 'batchStatus':self.server.service.config_sync_job.get('status', 'idle')})
        if urlsplit(self.path).path == '/api/catalog/application-domains':
            try:
                return self.json(200, self.server.service.catalog_application_domains())
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': '业务领域暂不可用，请稍后重试'})
        if urlsplit(self.path).path == '/api/catalog/server-tags':
            try:
                with self.server.service.lock: return self.json(200, read(DATA/'server-tags.json', {}))
            except (ValueError, OSError): return self.json(503, {'error':'人工标签读取失败，请检查数据卷'})
        if urlsplit(self.path).path == '/api/catalog/server-business':
            try:
                return self.json(200, self.server.service.catalog_server_business())
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': '服务器业务关联暂不可用，请稍后重试'})
        if urlsplit(self.path).path == '/api/catalog/deployment-units':
            try:
                return self.json(200, self.server.service.catalog_query(parse_qs(urlsplit(self.path).query)))
            except (CatalogInputError, ValueError) as exc: return self.json(400, {'error': str(exc)})
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': '部署单元暂不可用，请稍后重试'})
        if urlsplit(self.path).path == '/api/catalog/business-options':
            try: return self.json(200, self.server.service.catalog_store.business_options())
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': '业务分类暂不可用，请稍后重试'})
        if urlsplit(self.path).path == '/api/catalog/jvm-adjustments':
            params = parse_qs(urlsplit(self.path).query)
            try:
                instance_id = params.get('instanceId', [None])[0]
                unit_id = params.get('unitId', [None])[0]
                ip = params.get('ip', [None])[0]
                environment = params.get('environment', [None])[0]
                limit = int(params.get('limit', ['50'])[0])
                return self.json(200, {'items': self.server.service.catalog_store.list_jvm_adjustments(instance_id=instance_id, unit_id=unit_id, ip=ip, environment=environment, limit=limit)})
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': 'JVM 调整历史暂不可用，请稍后重试'})
        if urlsplit(self.path).path == '/api/catalog/jvm-adjustments/export':
            params = parse_qs(urlsplit(self.path).query)
            try:
                from datetime import date as _date
                start = _date.fromisoformat(params.get('startDate', [''])[0] or '')
            except ValueError: return self.json(400, {'error': 'startDate 格式无效（需要 YYYY-MM-DD）'})
            try:
                end = _date.fromisoformat(params.get('endDate', [''])[0] or '')
            except ValueError: return self.json(400, {'error': 'endDate 格式无效（需要 YYYY-MM-DD）'})
            environment = params.get('environment', [None])[0] or None
            if start > end: return self.json(400, {'error': '开始日期不能晚于结束日期'})
            try:
                body = self.server.service.catalog_store.export_jvm_adjustments_csv(start, end, environment=environment)
            except CatalogError as exc: return self.json(503, {'error': str(exc)})
            except Exception: return self.json(503, {'error': 'JVM 调整记录导出失败，请稍后重试'})
            env_tag = (environment or 'ALL').lower()
            filename = f'jvm-adjustments-{start}-{end}-{env_tag}.csv'
            self.send_response(200)
            self.send_header('Content-Type', 'text/csv; charset=utf-8')
            self.send_header('Content-Disposition', f'attachment; filename="{filename}"')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            return self.wfile.write(body)
        if urlsplit(self.path).path in ('/api/settings/application-check/logs', '/api/settings/application-check/logs/download',
                                       '/api/settings/application-files/logs', '/api/settings/application-files/logs/download'):
            identifier = parse_qs(urlsplit(self.path).query).get('id', [''])[0]
            try:
                if urlsplit(self.path).path.endswith('/download'):
                    path = self.server.service.log_archive_file(identifier)
                    with path.open('rb') as source:
                        self.send_response(200); self.send_header('Content-Type','application/gzip')
                        self.send_header('Content-Disposition',f'attachment; filename="application-logs-{identifier}.tar.gz"')
                        self.send_header('Cache-Control','no-store'); self.send_header('Content-Length',str(os.fstat(source.fileno()).st_size))
                        self.end_headers(); shutil.copyfileobj(source, self.wfile, 262144)
                    return
                return self.json(200, self.server.service.log_archive_state(identifier))
            except ValueError as exc: return self.json(404, {'error':str(exc)})
        if urlsplit(self.path).path == '/api/catalog/environment-check/download':
            identifier = parse_qs(urlsplit(self.path).query).get('id', [''])[0]
            try:
                path, disposition = self.server.service.environment_check_report(identifier)
                with path.open('rb') as source:
                    self.send_response(200)
                    self.send_header('Content-Type', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet')
                    self.send_header('Content-Disposition', disposition)
                    self.send_header('Cache-Control', 'no-store')
                    self.send_header('Content-Length', str(os.fstat(source.fileno()).st_size))
                    self.end_headers()
                    shutil.copyfileobj(source, self.wfile, 262144)
                return
            except (ValueError, OSError): return self.json(404, {'error':'巡检报告不存在或尚未生成'})
        if urlsplit(self.path).path == '/api/catalog/kong-config':
            params = parse_qs(urlsplit(self.path).query)
            try: return self.json(200, self.server.service.kong_config_view(params.get('unitId',[None])[0], params.get('gateway',[None])[0]))
            except (ValueError, CatalogError) as exc: return self.json(400, {'error':str(exc)})
        if urlsplit(self.path).path == '/api/catalog/environment-check':
            params = parse_qs(urlsplit(self.path).query)
            try:
                if 'id' in params: return self.json(200, self.server.service.environment_check_state(params['id'][0]))
                if 'history' in params:
                    return self.json(200, self.server.service.environment_check_history(params.get('unitId',[None])[0], params.get('environment',[None])[0], params.get('before',[None])[0]))
                if 'preview' in params:
                    data, _, nodes = self.server.service.environment_check_preview(params.get('unitId', [None])[0], params.get('environment', [None])[0])
                    return self.json(200, {'unitName': data.get('unitName'), 'nodes': nodes})
                return self.json(200, self.server.service.active_environment_check(params.get('unitId', [None])[0], params.get('environment', [None])[0]))
            except ValueError as exc: return self.json(404, {'error':str(exc)})
        if urlsplit(self.path).path == '/api/settings/application-jvm':
            params = parse_qs(urlsplit(self.path).query)
            try:
                if 'asset' in params or 'pid' in params:
                    asset = params.get('asset', [''])[0]
                    pid = params.get('pid', [''])[0]
                    if not asset or not re.fullmatch(r'[0-9]{1,10}', pid) or not 0 < int(pid) <= 2**31-1:
                        raise ValueError('无效 JVM 进程')
                    history_only = params.get('history', [''])[0] == '1'
                    return self.json(200, self.server.service.jvm_process_history(asset, int(pid), history_only))
                return self.json(200, self.server.service.jvm_analysis_state(params.get('id',[None])[0]))
            except ValueError as exc: return self.json(404,{'error':str(exc)})
        if urlsplit(self.path).path == '/api/settings/application-jvm/report':
            params = parse_qs(urlsplit(self.path).query)
            try:
                path, name = self.server.service.jvm_report_file(params.get('id',[''])[0], params.get('doc',[''])[0])
                with path.open('rb') as source:
                    self.send_response(200); self.send_header('Content-Type','application/zip')
                    self.send_header('Content-Disposition','attachment; filename="jvm-%s-%s.zip"' % (name, params.get('id',[''])[0]))
                    self.send_header('Cache-Control','no-store')
                    self.send_header('Content-Length',str(os.fstat(source.fileno()).st_size))
                    self.end_headers(); shutil.copyfileobj(source, self.wfile, 262144)
                return
            except (ValueError, OSError) as exc: return self.json(404,{'error':str(exc)})
        if urlsplit(self.path).path == '/api/settings/application-check':
            params = parse_qs(urlsplit(self.path).query)
            try: return self.json(200,self.server.service.application_check_state(params.get('id',[None])[0]))
            except ValueError as exc: return self.json(404,{'error':str(exc)})
        if self.path=='/topology.json':return self.topology()
        if self.path.startswith('/topology/') and self.path.endswith('/download'):
            return self.topology_download(self.path[len('/topology/'):-len('/download')])
        if self.path.startswith('/api/settings/nginx-configs?'):
            params = parse_qs(urlsplit(self.path).query)
            try:
                return self.json(200, self.server.service.nginx_configs(params.get('version',[''])[0], params.get('asset',[''])[0]))
            except ValueError as exc: return self.json(404, {'error':str(exc)})
        if request_path == '/api/settings/collection-job':
            try:
                identifier = parse_qs(urlsplit(self.path).query).get('id', [None])[0]
                return self.json(200, {'job':self.server.service.collection_job(identifier)})
            except (OSError, ValueError):
                return self.json(404, {'error':'未找到采集任务'})
        if request_path == '/api/settings/collection-progress':
            return self.json(200, self.server.service.collection_progress())
        if request_path == '/api/settings/tenant-summaries':
            return self.json(200, self.server.service.aliyun_tenant_summaries())
        if self.path=='/api/settings/page-state':return self.json(200,self.server.service.page_status())
        if self.path=='/api/settings/state':return self.json(200,self.server.service.status(),compress=True)
        if self.path == '/api/topology/domain-chain' or self.path.startswith('/api/topology/domain-chain?'):
            params=parse_qs(urlsplit(self.path).query)
            try: return self.json(200,self.server.service.domain_chain_query(params))
            except ValueError as exc: return self.json(400,{'error':str(exc)})
        if self.path.startswith('/api/topology/path?'):
            params=parse_qs(urlsplit(self.path).query)
            try: return self.json(200,self.server.service.path_query(params))
            except ValueError as exc: return self.json(400,{'error':str(exc)})
        if self.path == '/api/topology/request-path' or self.path.startswith('/api/topology/request-path?'):
            params=parse_qs(urlsplit(self.path).query)
            try: return self.json(200,self.server.service.request_path_query(params))
            except ValueError as exc: return self.json(400,{'error':str(exc)})
        if self.path == '/api/topology/nginx-location' or self.path.startswith('/api/topology/nginx-location?'):
            params=parse_qs(urlsplit(self.path).query)
            try: return self.json(200,self.server.service.nginx_location_query(params))
            except ValueError as exc: return self.json(400,{'error':str(exc)})
        if self.path.startswith('/jumpserver/login/'):
            return self.jumpserver_login_info()
        if self.path.startswith('/api/settings/'):return self.json(404,{'error':'接口不存在'})
        self.proxy()
    def do_POST(self):
        if not self.allowed_host() or self.headers.get('Origin')!='http://'+self.headers.get('Host',''):
            return self.json(403,{'error':'请求来源无效'})
        if self.headers.get('Content-Type','').split(';')[0]!='application/json':return self.json(415,{'error':'需要 JSON 请求'})
        try:
            length=int(self.headers.get('Content-Length','0'))
            if not 0<length<=65536:raise ValueError('请求大小无效')
            payload=json.loads(self.rfile.read(length))
            if not isinstance(payload,dict):raise ValueError('请求格式无效')
            service=self.server.service
            if self.path=='/api/settings/kong-log-schedule':
                return self.json(200, service.kong_log_scheduler.settings(payload))
            if self.path=='/api/settings/kong-log-schedule/delete-files':
                return self.json(200, service.kong_log_scheduler.delete_files(payload.get('ip'),payload.get('files')))
            if self.path=='/api/settings/kong-log-schedule/remote-directory':
                return self.json(200, service.kong_log_scheduler.remote_directory(payload.get('ip')))
            if self.path=='/api/settings/nginx-export':
                return self.json(202, service.start_nginx_export(payload.get('sourceVersion')))
            elif self.path=='/api/settings/git-address-check':
                return self.json(202, service.start_git_check())
            elif self.path=='/api/settings/application-config-sync':
                return self.json(202, service.start_config_sync(payload))
            elif self.path=='/api/settings/application-config-exclusions':
                try: return self.json(200, service.update_config_exclusions(payload))
                except OSError: return self.json(503, {'error':'不用同步清单保存失败，请检查数据卷'})
            elif self.path=='/api/catalog/application-config/refresh':
                return self.json(202, service.start_single_config_sync(payload))
            elif self.path=='/api/catalog/server-tags':
                try:
                    try: from server_tags import update
                    except ModuleNotFoundError: from runtime.server_tags import update
                    with service.lock:
                        current = read(DATA/'current.json', {}).get('id')
                        if not current: raise ValueError('缺少当前数据版本')
                        snapshot = read(service.version(current)/'ecs-snapshot.json', {})
                        result = update(read(DATA/'server-tags.json', {}), snapshot, payload)
                        write(DATA/'server-tags.json', result)
                    return self.json(200, result)
                except OSError: return self.json(503, {'error':'人工标签保存失败，请检查数据卷'})
            elif self.path=='/api/catalog/deployment-units/import':
                return self.json(202, service.start_catalog_sync())
            elif self.path=='/api/catalog/deployment-units/edit':
                try: return self.json(200, service.catalog_store.edit_catalog(payload))
                except CatalogInputError as exc: return self.json(400, {'error': str(exc)})
                except CatalogError as exc: return self.json(503, {'error': str(exc)})
            elif self.path=='/api/catalog/jvm-adjustments':
                try:
                    item = service.catalog_store.save_jvm_adjustment(payload)
                    return self.json(201, item)
                except CatalogError as exc: return self.json(503, {'error': str(exc)})
                except Exception: return self.json(503, {'error': 'JVM 调整记录保存失败，请稍后重试'})
            elif self.path=='/api/catalog/devops-jvm':
                return self.json(200, service.devops_jvm_adjustment(payload))
            elif self.path=='/api/settings/config':service.save_settings(payload)
            elif self.path=='/api/catalog/environment-check':
                return self.json(202,service.start_environment_check(payload))
            elif self.path=='/api/settings/application-check':
                return self.json(202,service.start_application_check(payload))
            elif self.path=='/api/settings/application-check/cancel':
                return self.json(200,service.cancel_application_check(payload.get('id')))
            elif self.path=='/api/settings/application-jvm':
                return self.json(202,service.start_jvm_analysis(payload))
            elif self.path=='/api/settings/application-jvm/cancel':
                return self.json(200,service.cancel_jvm_analysis(payload.get('id')))
            elif self.path in ('/api/settings/application-check/files', '/api/settings/application-files'):
                return self.json(200,service.application_files(payload))
            elif self.path=='/api/settings/container-info':
                return self.json(200,service.container_information(payload))
            elif self.path=='/api/nginx/route-target/preview':
                return self.json(200,service.nginx_route_target_preview(payload))
            elif self.path=='/api/nginx/route-target/apply':
                return self.json(200,service.nginx_route_target_apply(payload))
            elif self.path=='/api/settings/topology':service.generate_topology()
            elif self.path=='/api/settings/sync':service.start('sync')
            elif self.path.startswith('/api/settings/sync/'):
                source = self.path.rsplit('/', 1)[-1]
                if source not in ('ecs', 'clb', 'nat', 'dms', 'cloud-dns', 'waf', 'aliyun', 'jumpserver', 'devops', 'codeup'): return self.json(404,{'error':'不支持的数据源'})
                service.start(source, tenant_id=payload.get('tenantId'))
                return self.json(200, service.status())
            elif self.path=='/api/settings/jumpserver-inspect':
                # rootPassword / method 先更新这台服务器在密码映射表中的提权方式，再按原流程开始单独采集。
                root_password = payload.get('rootPassword')
                if root_password is not None:
                    service.update_asset_elevation(payload.get('asset'), 'su', root_password)
                elif payload.get('method') == 'sudo-su':
                    service.update_asset_elevation(payload.get('asset'), 'sudo-su')
                identifier = service.start('jumpserver_asset', asset_id=payload.get('asset'))
                return self.json(200, {'job': service.collection_job(identifier)})
            elif self.path=='/api/settings/devops-app':
                identifier = service.start('devops_app', app_id=payload.get('appId'))
                return self.json(200, {'job': service.collection_job(identifier)})
            elif self.path=='/api/settings/switch':service.start('switch',payload.get('id'))
            else:return self.json(404,{'error':'接口不存在'})
            return self.json(200,service.status())
        except json.JSONDecodeError:return self.json(400,{'error':'请求 JSON 格式无效'})
        except ValueError as exc:return self.json(400,{'error':str(exc)})
        except CatalogError as exc:return self.json(503,{'error':str(exc)})
        except (TypeError,AttributeError):return self.json(400,{'error':'请求格式无效'})
        except Exception:return self.json(500,{'error':'操作失败，请稍后重试'})
    def proxy(self):
        service=self.server.service
        backend=service.backend
        if not backend:return self.json(503,{'error':'应用正在启动'})
        try:
            connection=http.client.HTTPConnection('127.0.0.1',backend['port'],timeout=120)
            connection.request('GET',self.path,headers={k:v for k,v in self.headers.items() if k.lower() not in ('connection','host')})
            response=connection.getresponse();body=response.read()
            self.send_response(response.status)
            for key,value in response.getheaders():
                if key.lower() not in ('connection','transfer-encoding','content-length','cache-control'):self.send_header(key,value)
            self.send_header('Cache-Control','no-store');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
            connection.close()
        except (OSError,http.client.HTTPException):self.json(502,{'error':'应用暂时不可用，请刷新重试'})


if __name__=='__main__':
    service=Service()
    server=ThreadingHTTPServer(('0.0.0.0',3000),Handler);server.service=service
    threading.Thread(target=server.serve_forever,daemon=True).start()
    service.boot()
    threading.Event().wait()
