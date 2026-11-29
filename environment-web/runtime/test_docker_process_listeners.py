import base64
import json
import unittest
from datetime import datetime, timezone
from unittest.mock import patch
import docker_process_listeners as m

CID = 'a' * 64
WHEN = datetime.fromtimestamp(1700000000, timezone.utc).isoformat()

def process(pid=10, parent=1):
    return {'pid': pid, 'ppid': parent, 'name': 'nginx', 'kind': 'Nginx', 'startedAt': WHEN}

def container(init=10):
    return {'id': CID, 'initPid': init}

def output(pid=11, cid=CID, epoch=1700000000, state='observed'):
    ports = {'80/tcp': [{'HostIp': '0.0.0.0', 'HostPort': '8081'}], '443/tcp': None, '81/tcp': [{'HostIp': '', 'HostPort': '8082'}]}
    data = base64.b64encode(json.dumps(ports).encode()).decode()
    return f'DOCKER_PROC\t{pid}\t{cid}\t500\tnet:[42]\t{epoch}\t{data}\nDOCKER_LISTENER\t{pid}\t*\t80\nDOCKER_LISTENER\t{pid}\t[::]\t80\nDOCKER_LISTENER_STATUS\t{pid}\t{state}\nDOCKER_END\n'

class DockerListenersTest(unittest.TestCase):
    def test_descendant_direct_listeners_and_matching_published_mapping(self):
        ps = [process(), process(11, 10)]
        chosen = m.candidates(ps, {'containers': [container()]})
        self.assertEqual([p['pid'] for p, _ in chosen], [10, 11])
        result = m.parse_output(output(), chosen)
        self.assertEqual(result['observed'], 1)
        self.assertEqual(ps[1]['dockerListeners']['listeners'][0]['port'], 80)
        self.assertEqual(ps[1]['dockerListeners']['publishedPorts'], [{'containerPort': 80, 'hostIp': '0.0.0.0', 'hostPort': 8081}])
        self.assertNotIn('ports', ps[1])

    def test_identity_conflict_and_unknown_listener_do_not_attach(self):
        for body in (output(cid='b'*64), output(epoch=1700000100), output(state='unknown')):
            p = process(11, 10)
            m.parse_output(body, [(p, container())])
            self.assertNotIn('dockerListeners', p)

    def test_ambiguous_container_parent_and_no_docker_data(self):
        p = process()
        self.assertEqual(m.candidates([p], {'containers': [container(), container()]}), [])
        result = m.collect_docker_process_listeners(None, [p], {'status': 'failed', 'containers': []})
        self.assertEqual(result['status'], 'not_collected')

    def test_probe_commands_respect_terminal_line_limit(self):
        ps = [process(100+i, 10) for i in range(12)] + [process()]
        calls = []
        class Terminal:
            def run(self, command, timeout):
                calls.append(command)
                return 0, 'DOCKER_END\n'
        result = m.collect_docker_process_listeners(Terminal(), ps, {'status':'complete', 'containers':[container()]})
        self.assertEqual(result['status'], 'partial')
        self.assertEqual(len(calls), 2)
        self.assertTrue(all(len(line.encode()) < 4096 for line in calls))

if __name__ == '__main__': unittest.main()
