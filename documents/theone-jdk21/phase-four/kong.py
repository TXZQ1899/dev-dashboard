"""Operate on one existing target in a dedicated TEST upstream."""
import json
import re
from pathlib import Path
from urllib.parse import quote, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from release import protected_file, require


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Kong:
    def __init__(self, binding, endpoint):
        base = urlsplit(binding['admin'])
        require(binding.get('adminProperty') == 'kongApi_url_test'
                and base.scheme in ('http', 'https') and base.hostname == 'devops.folidaymall.com'
                and base.port in (None, 80 if base.scheme == 'http' else 443)
                and base.username is None and base.password is None and not (base.query or base.fragment)
                and base.path in ('/kong_api_test', '/kong_api_test/'), 'Invalid TEST Kong admin endpoint')
        upstream = binding['upstreamId']
        target = binding['targetId']
        require(all(re.fullmatch(r'[0-9a-f-]{36}', item) for item in (upstream, target)),
                'Expected exact Kong upstream and target IDs')
        require(re.fullmatch(r'[A-Za-z0-9_.-]+', binding['upstreamName']),
                'Invalid TEST upstream name')
        require(binding.get('approvedDedicatedTest') is True, 'Kong upstream approval required')
        require(type(binding.get('weight')) is int and 0 < binding['weight'] <= 65535,
                'Invalid target weight')
        self.base = binding['admin'].rstrip('/')
        self.upstream = '/upstreams/' + quote(upstream)
        self.target = target
        self.endpoint = endpoint
        self.binding = binding
        self.opener = build_opener(NoRedirect)

    def request(self, path, data=None, method=None):
        headers = {'Accept': 'application/json'}
        if self.binding.get('adminTokenFile'):
            require(self.base.startswith('https://'), 'Kong admin token requires HTTPS')
            token = protected_file(Path(self.binding['adminTokenFile'])).read_text().strip()
            require(token and '\r' not in token and '\n' not in token, 'Invalid Kong credential')
            headers['Kong-Admin-Token'] = token
        if data is not None:
            headers['Content-Type'] = 'application/json'
            data = json.dumps(data).encode('utf-8')
        with self.opener.open(Request(self.base + path, data=data, headers=headers, method=method), timeout=8) as response:
            return json.load(response)

    def weight(self):
        upstream = self.request(self.upstream)
        require(upstream.get('id') == self.binding['upstreamId']
                and upstream.get('name') == self.binding['upstreamName'],
                'Kong upstream identity changed')
        targets = self.request(self.upstream + '/targets')
        data = targets.get('data')
        require(isinstance(data, list) and not targets.get('next') and len(data) == 1,
                'TEST upstream is not dedicated to the scoped target')
        entry = data[0]
        require(entry.get('id') == self.target and entry.get('target') == self.endpoint,
                'Kong target identity changed')
        require(type(entry.get('weight')) is int and entry['weight'] in (0, self.binding['weight']),
                'Kong target weight changed outside the deployment')
        return entry['weight']

    def set_weight(self, weight):
        if self.weight() == weight:
            return
        path = self.upstream + '/targets/' + quote(self.target)
        self.request(path, {'weight': weight}, method='PATCH')
        require(self.weight() == weight, 'Kong did not confirm the requested target weight')
