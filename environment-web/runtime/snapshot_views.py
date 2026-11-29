"""Small browser views over immutable JumpServer snapshots."""
import json
from functools import lru_cache


def fields(row, keys):
    return {key: row[key] for key in keys if key in row}


@lru_cache(maxsize=4)
def jumpserver_view(path, view):
    snapshot = json.loads(path.read_bytes())
    inspection_keys = ('checkedAt', 'loginStatus', 'account', 'sudoStatus', 'reason', 'warnings')
    if view == 'jumpserver-routes.json':
        inspection_keys = ('nginxRoutes', 'configurationVersion', 'nginxStatus', 'checkedAt')
    assets = []
    for asset in snapshot['assets']:
        row = fields(asset, ('id', 'ip', 'hostname', 'os', 'platform'))
        inspection = asset.get('inspection')
        if isinstance(inspection, dict):
            row['inspection'] = fields(inspection, inspection_keys)
        assets.append(row)
    result = {'assets': assets, **fields(snapshot, ('collectedAt', 'fetchedAt'))}
    if view == 'jumpserver-assets.json':
        result['groups'] = snapshot['groups']
    return json.dumps(result, ensure_ascii=False, separators=(',', ':')).encode()
