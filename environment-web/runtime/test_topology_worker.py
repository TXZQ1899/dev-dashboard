import json
import shutil
import tempfile
import unittest
from pathlib import Path

from topology_worker import TopologyWorker


@unittest.skipUnless(shutil.which('node'), 'Node is required for the topology worker')
class TopologyWorkerTest(unittest.TestCase):
    def test_pins_and_reuses_one_index_then_reloads_for_new_path(self):
        root = Path(__file__).resolve().parent.parent
        worker = TopologyWorker()
        self.addCleanup(worker._close)
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp)/name for name in ('one.json', 'two.json')]
            for path in paths:
                path.write_text(json.dumps({'nodes':[], 'edges':[]}))
            cmd = ['node', str(root/'scripts/topology-path.mjs'), 'domain', 'fixture.example',
                   '--json', '--file', str(paths[0])]
            first = worker.query(cmd, cwd=root, timeout=5)
            self.assertEqual(first.returncode, 0, first.stderr)
            paths[0].unlink()
            self.assertEqual(worker.query(cmd, cwd=root, timeout=5).stdout, first.stdout)
            second = worker.query([*cmd[:-1], str(paths[1])], cwd=root, timeout=5)
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertNotEqual(worker.query(cmd, cwd=root, timeout=5).returncode, 0)
