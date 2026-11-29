import unittest
from runtime.api_monitoring_processes import classify_endpoints


def asset(ip='192.0.2.1', listeners=None, processes=None):
    return {'ip': ip, 'inspection': {'loginStatus': 'can_login', 'portStatus': 'complete', 'processStatus': 'complete', 'checkedAt': 'now',
        'appPorts': listeners if listeners is not None else [{'port': 3000, 'addresses': ['*'], 'pids': [42], 'kind': 'Node.js'}],
        'processes': processes if processes is not None else [{'pid': 42, 'kind': 'Node.js'}]}}


class ProcessClassificationTest(unittest.TestCase):
    def test_node_and_java(self):
        java = asset('192.0.2.2', [{'port': 8080, 'addresses': ['0.0.0.0'], 'pids': [7], 'kind': 'Java'}], [{'pid': 7, 'kind': 'Java'}])
        result = classify_endpoints({'assets': [asset(), java]})
        self.assertEqual([item['category'] for item in result], ['NON_JAVA', 'JAVA'])
        self.assertEqual(result[0]['observedAt'], 'now')

    def test_conflicts_unknown_and_unverified_ownership_are_not_classified(self):
        cases = [
            asset(listeners=[{'port': 3000, 'addresses': ['*'], 'pids': [42], 'kind': 'Node.js', 'ownershipConfidence': 'INFERRED'}]),
            asset(processes=[{'pid': 42, 'kind': '未分类'}]),
            asset(listeners=[{'port': 3000, 'addresses': ['*'], 'pids': [42], 'kind': 'Node.js'}, {'port': 3000, 'addresses': [], 'pids': [], 'kind': 'Java'}]),
            asset(listeners=[{'port': 3000, 'addresses': ['127.0.0.1'], 'pids': [42], 'kind': 'Node.js'}]),
            asset(listeners=[{'port': 3000, 'addresses': ['*'], 'pids': [42, 7], 'kind': 'Node.js'}], processes=[{'pid': 42, 'kind': 'Node.js'}, {'pid': 7, 'kind': 'Java'}]),
        ]
        for item in cases:
            with self.subTest(item=item): self.assertEqual(classify_endpoints({'assets': [item]}), [])
        self.assertEqual(classify_endpoints({'assets': [asset(), asset()]}), [])

if __name__ == '__main__': unittest.main()
