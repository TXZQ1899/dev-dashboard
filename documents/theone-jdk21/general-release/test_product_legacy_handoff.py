import hashlib
import os
from pathlib import Path
import shlex
import signal
import subprocess
import sys
import tempfile
import time
import unittest


@unittest.skipUnless(sys.platform == 'linux' and os.geteuid() == 0, 'requires root-owned Linux fixtures')
class TestProductLegacyHandoff(unittest.TestCase):
    app = 'fixture-app'
    deploy = '42'
    runtime_name = app

    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.home = self.root / 'product' / self.deploy / self.app
        self.webapp = self.root / 'webapps' / self.runtime_name
        self.launch = self.webapp / (self.runtime_name + '-exec.jar')
        self.archive = self.webapp / 'releases/5366598-14.jar'
        self.archive.parent.mkdir(parents=True)
        self.archive.write_bytes(b'old application')
        self.launch.symlink_to('releases/5366598-14.jar')
        self.version = 'product-42-0123456789ab'
        releases = self.home / 'releases'
        releases.mkdir(parents=True)
        candidate = releases / (self.version + '.jar')
        candidate.write_bytes(b'new application')
        state = self.home / '.theone-jdk21-runs'
        self.cutover = state / 'cutover'
        self.run = state / '101'
        self.handoff = self.run / 'legacy-handoff'
        config = self.run / 'config'
        config.mkdir(parents=True)
        self.tools = self.root / 'bin'
        self.tools.mkdir()
        self.listener = self.root / 'listener'
        self.env = {**os.environ, 'PATH': f'{self.tools}:{os.environ["PATH"]}', 'THEONE_DEPLOY_ENV': 'PRODUCT',
                    'THEONE_JDK21_PRODUCT_DEPLOY_ID': self.deploy, 'LISTENER_FILE': str(self.listener)}
        self.addCleanup(self.clean_processes)
        self.processes = []

        source = Path(__file__).with_name('target.sh').read_text()
        source = source.replace('/opt/theone-jdk21/product', str(self.root / 'product'))
        source = source.replace('/var/www/webapps', str(self.webapp.parent))
        self.script = self.root / 'target.sh'
        self.script.write_text(source)
        (config / 'startup.sh').write_text(
            f'JAVA21_HOME={shlex.quote(str(self.root))}\nXMX=256m\nAPP_ARGS=--spring.profiles.active=prod\n')
        (config / 'port').write_text('6003\n')
        (config / 'context').write_text('/phoenix/order\n')
        checksums = ''.join(f'{hashlib.sha256((config / name).read_bytes()).hexdigest()}  {config / name}\n'
                            for name in ('startup.sh', 'port', 'context'))
        (self.run / 'config.sha256').write_text(hashlib.sha256(checksums.encode()).hexdigest() + '\n')
        (self.run / 'version').write_text(self.version + '\n')
        (self.run / 'candidate.sha256').write_text(hashlib.sha256(candidate.read_bytes()).hexdigest() + '\n')

        python = shlex.quote(sys.executable)
        jvm = self.root / 'jvm.py'
        jvm.write_text('import os,sys,time\nfrom pathlib import Path\n'
                       'Path(os.environ["LISTENER_FILE"]).write_text(str(os.getpid()))\ntime.sleep(60)\n')
        self.tool('java', f'''if [[ $1 == -version ]]; then echo 'openjdk version "21.0.1"'; exit; fi
if [[ $1 == {jvm} ]]; then shift; fi
exec -a "$0" {python} {jvm} "$@"''')
        self.tool('readlink', f'''if [[ ( $1 == -e || $1 == -f ) && $2 == {self.tools / 'java'} ]]; then
    exec /usr/bin/readlink -e {python}
fi
exec /usr/bin/readlink "$@"''')
        self.tool('ss', '''if [[ ${PORT_MODE:-} == error ]]; then exit 1; fi
if [[ ${PORT_MODE:-} == ambiguous ]]; then printf 'LISTEN users:(("java",pid=1,fd=13),("java",pid=2,fd=14))\\n'; exit; fi
if [[ ! -s $LISTENER_FILE ]]; then exit 0; fi
pid=$(cat "$LISTENER_FILE")
if [[ -r /proc/$pid/cmdline ]] && [[ -n $(tr -d '\\000' < "/proc/$pid/cmdline") ]]; then
    printf 'LISTEN *:6003 users:(("java",pid=%s,fd=13))\\n' "$pid"
fi''')
        self.tool('curl', '''if [[ -s $LISTENER_FILE && -d /proc/$(cat "$LISTENER_FILE") ]]; then
    printf '{"status":"UP"}\\n'
else
    exit 22
fi''')
        self.tool('unzip', 'exit 0')
        self.tool('free', 'printf "Mem: 4096 0 4096 0 0 4096\\n"')

    def tool(self, name, body):
        path = self.tools / name
        path.write_text('#!/bin/bash\n' + body + '\n')
        path.chmod(0o755)

    def clean_processes(self):
        for proc in self.processes:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=5)
        if self.listener.exists():
            pid = int(self.listener.read_text())
            cmdline = Path(f'/proc/{pid}/cmdline')
            if cmdline.exists() and str(self.root / 'jvm.py').encode() in cmdline.read_bytes():
                os.kill(pid, signal.SIGTERM)

    def old_instance(self, jar=None):
        proc = subprocess.Popen([str(self.tools / 'java'), '-jar', str(jar or self.launch)], cwd=self.webapp,
                                env={**self.env, 'LEGACY_FIXTURE': 'original value'})
        self.processes.append(proc)
        for _ in range(100):
            if self.listener.exists() and self.listener.read_text() == str(proc.pid):
                return proc
            time.sleep(0.02)
        self.fail('Old JVM fixture did not publish its listener')

    def action(self, mode, **env):
        return subprocess.run(['bash', str(self.script), mode, self.app, '101'],
                              env={**self.env, **env}, capture_output=True, text=True, timeout=12)

    def succeeds(self, mode):
        result = self.action(mode)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result.stdout

    def test_legacy_listener_is_stopped_and_rolled_back_with_its_original_environment(self):
        proc = self.old_instance()
        self.assertIn(f'PID {proc.pid}', self.succeeds('pre-cutover'))
        self.succeeds('pre-cutover')
        self.assertEqual(self.handoff.stat().st_mode & 0o777, 0o700)
        self.assertEqual(self.launch.readlink(), Path('releases/5366598-14.jar'))
        self.succeeds('stop')
        self.assertEqual(proc.wait(timeout=5), -signal.SIGTERM)
        self.succeeds('stop')
        self.assertFalse(self.launch.is_symlink())
        (self.run / 'config.sha256').write_text('changed\n')
        result = self.action('start')
        self.assertEqual(result.returncode, 1, result.stderr + result.stdout)
        self.assertIn('已恢复切换前的版本和运行状态', result.stdout)
        self.assertIn('JDK21_TARGET_VERIFIED', self.succeeds('product-rollback-verified'))
        self.assertEqual(self.launch.readlink(), Path('releases/5366598-14.jar'))
        new_pid = int(self.listener.read_text())
        self.assertNotEqual(new_pid, proc.pid)
        self.assertIn(b'LEGACY_FIXTURE=original value', Path(f'/proc/{new_pid}/environ').read_bytes().split(b'\0'))

    def test_free_port_with_leftover_jar_skips_stop_and_completes_deployment(self):
        self.assertIn('端口 6003 未监听', self.succeeds('pre-cutover'))
        self.assertEqual((self.handoff / 'argv').read_bytes(), b'')
        self.assertIn('已跳过旧进程停机', self.succeeds('stop'))
        self.succeeds('start')
        self.assertIn('JDK21_TARGET_VERIFIED', self.succeeds('verify-release'))
        self.succeeds('finish')
        self.assertEqual(self.launch.read_bytes(), b'new application')
        self.assertEqual(self.archive.read_bytes(), b'old application')
        self.assertFalse((self.handoff / 'environ').exists())

    def test_free_port_without_leftover_jar_uses_normal_first_deployment(self):
        self.launch.unlink()
        self.succeeds('pre-cutover')
        self.assertFalse(self.handoff.exists())
        self.succeeds('stop')
        self.succeeds('start')

    def test_rollback_on_empty_port_restores_jar_without_starting_a_process(self):
        self.succeeds('pre-cutover')
        self.succeeds('stop')
        (self.run / 'config.sha256').write_text('changed\n')
        self.assertIn('已恢复切换前的版本和运行状态', self.action('start').stdout)
        self.assertFalse(self.listener.exists())
        self.assertEqual(self.launch.readlink(), Path('releases/5366598-14.jar'))
        self.assertNotEqual(self.action('product-rollback-verified').returncode, 0)

    def test_occupied_port_after_empty_preflight_blocks_stop(self):
        self.succeeds('pre-cutover')
        proc = self.old_instance()
        result = self.action('stop')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('在预检后被占用', result.stderr)
        self.assertIsNone(proc.poll())
        self.assertTrue(self.launch.is_symlink())
        self.assertFalse(self.cutover.exists())

    def test_unknown_or_ambiguous_listener_fails_before_cutover(self):
        for state in ('ambiguous', 'error'):
            with self.subTest(state=state):
                self.assertNotEqual(self.action('pre-cutover', PORT_MODE=state).returncode, 0)
                self.assertFalse(self.handoff.exists())
        proc = self.old_instance(self.webapp / 'some-other-app.jar')
        self.assertNotEqual(self.action('pre-cutover').returncode, 0)
        self.assertIsNone(proc.poll())
        self.assertFalse(self.handoff.exists())


class TestLegacyAdapterServiceHandoff(TestProductLegacyHandoff):
    app = 'fosun-legacy-adapter'
    deploy = '8675309'
    runtime_name = 'fosun-legacy-adapter-service'

    def test_existing_service_symlink_chain_is_used_for_cutover_and_next_release(self):
        self.launch.unlink()
        (self.webapp / 'current.jar').symlink_to(self.archive)
        self.launch.symlink_to(self.webapp / 'current.jar')
        proc = self.old_instance()
        self.assertIn(f'PID {proc.pid}', self.succeeds('pre-cutover'))
        self.assertIsNone(proc.poll())
        self.succeeds('stop')
        self.assertEqual(proc.wait(timeout=5), -signal.SIGTERM)
        self.succeeds('start')
        self.succeeds('finish')
        self.assertEqual(self.launch.read_bytes(), b'new application')
        self.assertEqual((self.webapp / 'current.jar').read_bytes(), b'old application')
        self.assertEqual((self.webapp / '.theone-jdk21-product-deploy-id').read_text().strip(), self.deploy)
        self.assertFalse((self.webapp.parent / self.app).exists())
        self.succeeds('pre-cutover')


if __name__ == '__main__':
    unittest.main()
