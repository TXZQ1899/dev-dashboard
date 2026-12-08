import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from tag_simulation_release import publish_tag, simulation_scope


class SimulationTagTest(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        root = Path(fixture.name)
        self.remote = root / 'codeup.git'
        self.work = root / 'source'
        self.work.mkdir()
        self.env = dict(os.environ, GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL='/dev/null')
        self.git(self.work, 'init', '--quiet')
        self.git(self.remote.parent, 'init', '--quiet', '--bare', str(self.remote))
        self.ref = 'refs/heads/release-test-jdk21'
        self.tag = '20261202-143041-1508-release-test-jdk21-contractprobe'
        self.commit = self.commit_source('release')
        self.git(self.work, 'push', '--quiet', self.remote.as_uri(), 'HEAD:' + self.ref)

    def git(self, cwd, *args):
        return subprocess.run(['git', '-c', 'user.name=Fixture', '-c', 'user.email=fixture@localhost', *args],
                              cwd=str(cwd), env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              universal_newlines=True, check=True).stdout.strip()

    def commit_source(self, message):
        self.git(self.work, 'commit', '--quiet', '--allow-empty', '-m', message)
        return self.git(self.work, 'rev-parse', 'HEAD')

    def publish(self, commit, dry_run=False):
        return publish_tag(self.remote.as_uri(), self.ref, self.tag, commit, self.env, dry_run=dry_run)

    def test_annotated_tag_and_idempotent_retry(self):
        self.assertEqual(self.publish(self.commit), 'created')
        self.assertEqual(self.git(self.remote, 'cat-file', '-t', 'refs/tags/' + self.tag), 'tag')
        self.assertEqual(self.git(self.remote, 'rev-parse', 'refs/tags/' + self.tag + '^{}'), self.commit)
        self.assertIn('devops tag', self.git(self.remote, 'cat-file', '-p', 'refs/tags/' + self.tag))
        self.assertEqual(self.publish(self.commit), 'reused')

    def test_existing_tag_at_other_commit_is_never_moved(self):
        self.publish(self.commit)
        changed = self.commit_source('next')
        self.git(self.work, 'push', '--quiet', self.remote.as_uri(), 'HEAD:' + self.ref)
        with self.assertRaisesRegex(ValueError, 'another commit'):
            self.publish(changed)
        self.assertEqual(self.git(self.remote, 'rev-parse', 'refs/tags/' + self.tag + '^{}'), self.commit)

    def test_advanced_branch_tags_the_verified_commit(self):
        changed = self.commit_source('next')
        self.git(self.work, 'push', '--quiet', self.remote.as_uri(), 'HEAD:' + self.ref)
        self.assertNotEqual(self.commit, changed)
        self.assertEqual(self.publish(self.commit), 'created')
        self.assertEqual(self.git(self.remote, 'rev-parse', 'refs/tags/' + self.tag + '^{}'), self.commit)

    def test_dry_run_leaves_remote_without_tag(self):
        self.assertEqual(self.publish(self.commit, dry_run=True), 'dry-run')
        self.assertEqual(self.git(self.remote, 'tag', '--list'), '')

    def test_scope_matches_one_registered_branch_for_the_application(self):
        catalog = self.work / 'catalog'
        simulation_catalog = self.work / 'simulation-catalog'
        row = '1508|phoenix-product|team/apps/phoenix.git|{}|product/target/product.jar|phoenix/product|/var/lib/jenkins/.ssh/test\n'
        catalog.write_text(row.format(self.ref))
        simulation_catalog.write_text(row.format('refs/heads/master'))
        with patch('tag_simulation_release.CATALOG', catalog), \
                patch('tag_simulation_release.SIMULATION_CATALOG', simulation_catalog):
            for ref in (self.ref, 'refs/heads/master'):
                tag = '20261202-143041-1508-' + ref.rsplit('/', 1)[-1] + '-contractprobe'
                scope = dict(appId=1508, ref=ref, codeVersion=tag, commit=self.commit)
                self.assertEqual(simulation_scope(scope)[:2],
                                 ('ssh://git@codeup.aliyun.com:22/team/apps/phoenix.git', ref))
            with self.assertRaisesRegex(ValueError, 'Git ref'):
                simulation_scope(dict(scope, ref='refs/heads/unregistered',
                                      codeVersion='20261202-143041-1508-unregistered-contractprobe'))
            catalog.write_text(row.format(self.ref) + row.format('refs/heads/master'))
            self.assertEqual(simulation_scope(scope)[1], 'refs/heads/master')
            simulation_catalog.write_text(row.format('refs/heads/master').replace('team/apps/phoenix.git', 'team/other/phoenix.git'))
            with self.assertRaisesRegex(ValueError, 'match one'):
                simulation_scope(scope)


if __name__ == '__main__':
    unittest.main()
