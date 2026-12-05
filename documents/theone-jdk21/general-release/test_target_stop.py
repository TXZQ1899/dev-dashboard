import hashlib
import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import time
import unittest


@unittest.skipUnless(sys.platform == 'linux' and os.geteuid() == 0, 'requires root-owned Linux fixtures')
class TestDeploymentStop(unittest.TestCase):
    app = 'fixture-app'
    version = 'jenkins-test-5-bd4e2ffb22db'
    old_version = 'jenkins-23-67a7cfc33741'

    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        root = Path(fixture.name)
        self.home = root / 'apps' / self.app
        self.releases = self.home / 'releases'
        self.releases.mkdir(parents=True)
        self.state = self.home / '.theone-jdk21-runs'
        self.run_dir = self.state / '101'
        self.run_dir.mkdir(parents=True)
        self.launch = root / 'webapps' / self.app / (self.app + '-exec.jar')
        self.launch.parent.mkdir(parents=True)
        self.old_archive = self.releases / (self.old_version + '.jar')
        self.cutover = self.state / 'cutover'
        self.pid = self.home / 'app.pid'

        script = Path(__file__).with_name('target.sh').read_text()
        script = script.replace('app_root=/opt/apps', 'app_root=' + shlex.quote(str(self.home.parent)), 1)
        script = script.replace('webapps=/var/www/webapps', 'webapps=' + shlex.quote(str(self.launch.parent.parent)), 1)
        self.script = root / 'target.sh'
        self.script.write_text(script)
        commands = root / 'tools'
        commands.mkdir()
        for name, body in {
            'java': """printf '%s\n' 'openjdk version "21.0.1"'""",
            'ss': """test "${PORT_STATE:-free}" != error || exit 1
test "${PORT_STATE:-free}" != busy || printf 'LISTEN *:6001\n'""",
            'curl': 'exit 1',
            'unzip': 'exit 1',
            'free': "printf 'Mem: 1024 0 1024 0 0 1024\n'",
            'ps': 'test -d "/proc/$2" && printf "S\n"',
            'readlink': '''if [[ -n ${FAKE_JVM_PID:-} && $2 == "/proc/$FAKE_JVM_PID/exe" ]]; then
    printf '%s/java\n' "${0%/*}"
else
    exec /usr/bin/readlink "$@"
fi''',
        }.items():
            path = commands / name
            path.write_text('#!/bin/bash\n' + body + '\n')
            path.chmod(0o755)
        (root / 'bin').symlink_to(commands)
        self.env = {'PATH': f"{commands}:{os.environ['PATH']}", 'THEONE_DEPLOY_ENV': 'TEST'}
        config = self.home / 'bin'
        config.mkdir()
        settings = {
            'startup.sh': f"JAVA21_HOME={shlex.quote(str(root))}\nAPP_ARGS='--spring.profiles.active=test'\n",
            'port': '6001\n',
            'context': '/fixture\n',
        }
        checksums = []
        for name, content in settings.items():
            path = config / name
            path.write_text(content)
            checksums.append(f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path}\n')
        (self.run_dir / 'config.sha256').write_text(hashlib.sha256(''.join(checksums).encode()).hexdigest() + '\n')
        candidate = self.releases / (self.version + '.jar')
        candidate.write_bytes(b'new JAR')
        (self.run_dir / 'version').write_text(self.version + '\n')
        (self.run_dir / 'candidate.sha256').write_text(hashlib.sha256(candidate.read_bytes()).hexdigest() + '\n')

    def execute(self, action='stop', **env):
        return subprocess.run(
            ['bash', str(self.script), action, self.app, '101'],
            env=self.env | env, text=True, capture_output=True, timeout=10,
        )

    def previous_release(self, *, archived=False, digest_matches=True):
        self.launch.write_bytes(b'old JAR')
        (self.home / '.active-release').symlink_to(self.old_archive)
        if archived:
            self.old_archive.write_bytes(self.launch.read_bytes())
        receipt = self.state / '100'
        receipt.mkdir()
        (receipt / 'version').write_text(self.old_version + '\n')
        expected = self.launch.read_bytes() if digest_matches else b'different JAR'
        (receipt / 'candidate.sha256').write_text(hashlib.sha256(expected).hexdigest() + '\n')

    def assert_skipped(self, result, previous):
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertIn('SKIPPED_STOP', result.stdout)
        self.assertEqual((self.run_dir / 'previous').read_text().strip(), previous)
        self.assertEqual((self.run_dir / 'previous.pid').read_text().strip(), '')
        self.assertEqual(self.cutover.read_text().strip(), '101')

    def test_manual_stop_keeps_rollback_and_is_retryable(self):
        self.previous_release(archived=True)
        stopped = subprocess.Popen(['true'])
        self.assertEqual(stopped.wait(timeout=5), 0)
        self.pid.write_text(f'{stopped.pid}\n')
        self.assert_skipped(self.execute(), self.old_version)
        self.assertFalse(self.pid.exists())
        self.assert_skipped(self.execute(), self.old_version)

    def test_plain_stop_with_missing_archive_is_retryable(self):
        self.previous_release()
        with subprocess.Popen(['true']) as stopped:
            self.assertEqual(stopped.wait(timeout=5), 0)
            self.pid.write_text(f'{stopped.pid}\n')
        current_archive = self.releases / '5339276-37.jar'
        current_archive.write_bytes(b'legacy JAR')
        current = self.home / 'current.jar'
        current.symlink_to(current_archive)

        for _ in range(2):
            result = self.execute('stop-current')
            self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
            self.assertIn('应用已停止', result.stdout)
            self.assertIn('JDK21_TARGET_SUCCESS', result.stdout)
            self.assertFalse(self.pid.exists())
            self.assertFalse(self.cutover.exists())
            self.assertEqual((self.home / '.active-release').readlink(), self.old_archive)
            self.assertFalse(self.old_archive.exists())
            self.assertEqual(current.readlink(), current_archive)
            self.assertEqual(current.read_bytes(), b'legacy JAR')

    def test_plain_stop_requires_a_free_port(self):
        self.previous_release()
        for state in ('busy', 'error'):
            with self.subTest(port=state):
                result = self.execute('stop-current', PORT_STATE=state)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('无法确认当前进程已退出并释放端口', result.stderr + result.stdout)
                self.assertNotIn('JDK21_TARGET_SUCCESS', result.stdout)

    def test_plain_stop_rejects_unrelated_live_pid(self):
        self.previous_release()
        self.pid.write_text(f'{os.getpid()}\n')
        result = self.execute('stop-current')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('PID 对应其他进程', result.stderr)
        self.assertTrue(self.pid.exists())

    def test_plain_stop_preserves_existing_cutover(self):
        self.previous_release()
        self.cutover.write_text('100\n')
        result = self.execute('stop-current')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.cutover.read_text(), '100\n')

    def test_restart_stop_still_requires_archive(self):
        self.previous_release()
        result = self.execute('restart-stop')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('JDK21_TARGET_FAILED stage=restart-stop', result.stdout)
        self.assertFalse(self.cutover.exists())

    def test_restores_missing_archive_and_can_roll_back_without_starting_old_jvm(self):
        self.previous_release()
        self.assert_skipped(self.execute(), self.old_version)
        self.assertEqual(self.old_archive.read_bytes(), self.launch.read_bytes())
        (self.run_dir / 'config.sha256').write_text('changed\n')
        result = self.execute('start')
        self.assertEqual(result.returncode, 1, result.stderr + result.stdout)
        self.assertIn('已恢复切换前的版本和运行状态', result.stdout)
        self.assertEqual(self.launch.read_bytes(), b'old JAR')
        self.assertFalse(self.cutover.exists())
        self.assertFalse(self.pid.exists())

    def test_refuses_to_restore_unverified_archive(self):
        self.previous_release(digest_matches=False)
        result = self.execute()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('无法用历史 SHA-256 恢复', result.stderr)
        self.assertFalse(self.old_archive.exists())
        self.assertFalse(self.cutover.exists())

    def test_busy_or_unobservable_port_does_not_create_cutover(self):
        for state in ('busy', 'error'):
            with self.subTest(port=state):
                result = self.execute(PORT_STATE=state)
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn('SKIPPED_STOP', result.stdout)
                self.assertFalse(self.cutover.exists())

    def test_first_deploy_has_no_prior_release(self):
        self.assert_skipped(self.execute(), '')

    def test_unrelated_live_pid_blocks_skip_even_with_free_port(self):
        self.pid.write_text(f'{os.getpid()}\n')
        result = self.execute()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('PID 对应其他进程', result.stderr)
        self.assertFalse(self.cutover.exists())

    def test_managed_process_without_listener_is_still_stopped(self):
        self.previous_release(archived=True)
        for action in ('stop-current', 'stop'):
            with self.subTest(action=action), subprocess.Popen(
                [sys.executable, '-c', 'import time; time.sleep(60)', '-jar', str(self.launch)]
            ) as process:
                try:
                    cmdline = Path(f'/proc/{process.pid}/cmdline')
                    for _ in range(100):
                        if str(self.launch).encode() in cmdline.read_bytes().split(b'\0'):
                            break
                        time.sleep(0.01)
                    else:
                        self.fail('fixture process did not publish its command line')
                    self.pid.write_text(f'{process.pid}\n')
                    result = self.execute(action, FAKE_JVM_PID=str(process.pid))
                    self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
                    self.assertIn('已发送 SIGTERM', result.stdout)
                    self.assertNotIn('SKIPPED_STOP', result.stdout)
                    self.assertEqual(process.wait(timeout=5), -15)
                    self.assertFalse(self.pid.exists())
                    if action == 'stop':
                        self.assertEqual((self.run_dir / 'previous.pid').read_text().strip(), str(process.pid))
                finally:
                    if process.poll() is None:
                        process.terminate()


if __name__ == '__main__':
    unittest.main()
