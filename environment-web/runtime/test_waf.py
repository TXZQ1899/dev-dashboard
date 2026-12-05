import unittest
from waf import collect_waf_ak
from export_devops import ExportError

class Client:
    def __init__(self, *args): self.calls = 0
    def call(self, action, params):
        if action == 'DescribeInstanceInfo': return {'InstanceInfo': {'InstanceId': 'waf-test', 'Status': 1}}
        if action == 'DescribeDomainList': return {'DomainNames': ['app.example.com'], 'TotalCount': 1}
        return {'Domain': {'AccessType': 'waf-cloud-dns', 'Cname': 'waf.example.net', 'SourceIps': ['192.0.2.1'], 'HttpPort': [80], 'HttpsPort': [443], 'HttpToUserIp': 0, 'secretHeader': 'do-not-save'}}

class WafTests(unittest.TestCase):
    def test_collects_routing_fields_without_headers(self):
        result = collect_waf_ak('key', 'secret', None, Client)
        row = result['instances'][0]
        self.assertEqual(row['SourceIps'], ['192.0.2.1'])
        self.assertEqual(row['HttpPort'], [80])
        self.assertNotIn('secretHeader', row)
        self.assertEqual(result['coverage'], 'waf2-mainland-default-resource-group')

    def test_missing_instance_is_not_empty_success(self):
        class Missing(Client):
            def call(self, action, params): return {'InstanceInfo': {}}
        with self.assertRaises(ExportError): collect_waf_ak('k', 's', None, Missing)

    def test_incomplete_list_fails(self):
        class Broken(Client):
            def call(self, action, params):
                if action == 'DescribeDomainList': return {'DomainNames': [], 'TotalCount': 1}
                return super().call(action, params)
        with self.assertRaises(ExportError): collect_waf_ak('k', 's', None, Broken)

    def test_changed_list_fails(self):
        class Changed(Client):
            def call(self, action, params):
                if action == 'DescribeDomainList':
                    self.calls += 1
                    return {'DomainNames': ['a.example' if self.calls == 1 else 'b.example'], 'TotalCount': 1}
                return super().call(action, params)
        with self.assertRaises(ExportError): collect_waf_ak('k', 's', None, Changed)

    def test_explicit_no_instance(self):
        class Empty(Client):
            def call(self, action, params): return {'InstanceInfo': {'PayType': 0}}
        self.assertEqual(collect_waf_ak('k', 's', None, Empty)['instances'], [])

if __name__ == '__main__': unittest.main()
