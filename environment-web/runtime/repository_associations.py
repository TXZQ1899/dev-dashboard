"""Reconcile one application's repository links using the existing inventory."""
import hashlib
from collections import Counter

from daily_collection import normalize_local_gitlab_url, normalize_url


def reconcile_application(repositories, app):
    app_id = str(app['id'])
    member = {'id': app_id, 'name': app['name'], 'branch': app.get('branch') or ''}
    refs = {
        row.get('repository') for rows in app.get('envs', {}).values() for row in rows
    } | {app.get('repository')}
    targets = {}
    invalid = []
    for raw in sorted(value for value in refs if value):
        try:
            host, path, url = normalize_url(raw)
            targets[normalize_local_gitlab_url(host, path) or url] = (host, path)
        except ValueError as exc:
            invalid.append({'appId': app_id, 'appName': app['name'], 'reason': str(exc)})

    def canonical(url):
        try:
            host, path, normalized = normalize_url(url)
            return normalize_local_gitlab_url(host, path) or normalized
        except (AttributeError, TypeError, ValueError):
            return url

    rows = []
    existing = set()
    key_counts = Counter(canonical(repo.get('url')) for repo in repositories['repos'])
    for key in targets:
        if key_counts[key] > 1:
            invalid.append({'appId': app_id, 'appName': app['name'], 'reason': '规范化仓库地址对应多个候选'})
    for repo in repositories['repos']:
        key = canonical(repo.get('url'))
        members = repo.get('apps') or []
        others = [linked for linked in members if str(linked.get('id')) != app_id]
        if key in targets:
            existing.add(key)
            if key_counts[key] == 1:
                others.append(member)
        if len(others) == len(members) and key not in targets:
            rows.append(repo)
            continue
        listed = (repo.get('inCodeup') or repo.get('difference') in ('both', 'codeup_only')
                  or (repo.get('source') == 'local_gitlab' and repo.get('access') == '是'))
        if not others and not listed and repo.get('difference') == 'devops_only':
            continue
        difference = ('both' if listed else 'devops_only') if others else 'codeup_only' if listed else repo.get('difference')
        rows.append({**repo, 'apps': others, 'inDevops': bool(others), 'difference': difference})

    for url in sorted(targets.keys() - existing):
        host, path = targets[url]
        groups = [group for group in repositories.get('groups', [])
                  if host == 'codeup.aliyun.com' and group.get('path') and path.startswith(group['path'] + '/')]
        group = max(groups, key=lambda item: len(item['path']), default={})
        rows.append({
            'id': hashlib.sha256(url.encode()).hexdigest()[:20], 'name': path.rsplit('/', 1)[-1],
            'path': path, 'url': url, 'groupId': group.get('id', ''),
            'source': 'local_gitlab' if host == 'gitlab.dev.thomascook.com.cn' else 'codeup',
            'access': '无法确认', 'reason': 'DevOps 声明的地址不在已有代码库清单，尚未核验访问权限',
            'match': '完整地址未匹配', 'apps': [member], 'inCodeup': False, 'inDevops': True,
            'difference': 'devops_only',
        })
    return {
        **repositories,
        'repos': sorted(rows, key=lambda repo: repo.get('url') or ''),
        'invalidReferences': [item for item in repositories.get('invalidReferences', [])
                              if str(item.get('appId')) != app_id] + invalid,
        'comparison': {state: sum(repo.get('difference') == state for repo in rows)
                       for state in ('both', 'codeup_only', 'devops_only')},
    }
