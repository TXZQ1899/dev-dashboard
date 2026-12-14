from concurrent.futures import ThreadPoolExecutor
from base64 import b64encode
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(sys.platform == 'linux' and os.geteuid() == 0, 'requires root-owned Linux fixtures')
class TestRuntimeInstall(unittest.TestCase):
    def setUp(self):
        fixture = tempfile.TemporaryDirectory()
        self.addCleanup(fixture.cleanup)
        root = self.root = Path(fixture.name)
        local = Path(__file__).parent
        java = root / 'jdk/bin/java'
        java.parent.mkdir(parents=True)
        java.write_text('#!/bin/bash\necho \'openjdk version "21.0.1"\'\n')
        java.chmod(0o755)
        self.tools = root / 'tools'
        self.tools.mkdir()
        for name in ('ss', 'curl', 'unzip'):
            command = self.tools / name
            command.write_text('#!/bin/bash\nexit 1\n')
            command.chmod(0o755)
        cache = root / 'cache/1.0.0'
        cache.mkdir(parents=True)
        (cache / 'startup.sh').write_bytes((local / 'runtime-template/startup.sh').read_bytes())
        (cache / 'runtime.defaults').write_text(f'JAVA21_HOME={java.parent.parent}\nXMX=512m\n')
        sums = ''.join(f'{hashlib.sha256((cache / name).read_bytes()).hexdigest()}  {name}\n'
                       for name in ('startup.sh', 'runtime.defaults'))
        (cache / 'SHA256SUMS').write_text(sums)

        source = (local / 'target.sh').read_text()
        source = source.replace('/etc/theone-jdk21', str(root / 'etc'))
        source = source.replace('/opt/theone-jdk21', str(root / 'opt'))
        source = source.replace('/opt/apps', str(root / 'test-apps'))
        source = source.replace('/usr/lib/jvm', str(root / 'jvm'))
        source = source.replace('/opt/jdk-21/scripts', str(cache.parent))
        self.runtime_root = root / 'host-opt'
        self.runtime_root.mkdir()
        source = source.replace('local root=/opt metadata', f'local root={self.runtime_root} metadata')
        source = re.sub(r'^runtime_template_manifest=\w+$',
                        'runtime_template_manifest=' + hashlib.sha256(sums.encode()).hexdigest(), source, flags=re.M)
        self.script = root / 'target.sh'
        self.script.write_text(source)
        self.settings = root / 'etc/simulation/fixture-app'
        self.home = root / 'opt/simulation/fixture-app'

    def install(self, port='6003', context='/phoenix/order', initial='1g', maximum='2g', **overrides):
        return self.run_install('SIMULATION', port, context, initial, maximum, **overrides)

    def run_install(self, environment, *args, **overrides):
        env = dict(os.environ, THEONE_DEPLOY_ENV=environment, **overrides)
        env['PATH'] = f'{self.tools}:{env["PATH"]}'
        return subprocess.run(['bash', str(self.script), 'install', 'fixture-app', *args],
                              env=env, text=True, capture_output=True, timeout=12)

    def assert_success(self, result):
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('Install 完成', result.stdout)

    def test_first_install_generates_and_reuses_app_configuration(self):
        self.assert_success(self.install())
        env = self.settings / 'runtime.env'
        before = env.read_bytes()
        self.assertIn(b'SIMULATION_TEST_XMS=1g', before)
        self.assertIn(b'XMX=2g', before)
        self.assertIn(b'--server.port=6003', before)
        self.assertIn(b'--server.servlet.context-path=/phoenix/order', before)
        self.assertEqual(env.stat().st_mode & 0o777, 0o600)
        self.assertEqual(before, (self.home / 'bin/runtime.env').read_bytes())
        self.assert_success(self.install(port='other', initial='128m'))
        self.assertEqual(before, env.read_bytes())

    def test_missing_test_heap_uses_template_defaults(self):
        self.assert_success(self.install(initial='', maximum=''))
        self.assertNotIn('XMX=', (self.settings / 'runtime.env').read_text())
        self.assertIn('XMX=512m', (self.home / 'bin/runtime.defaults').read_text())

    def test_simulation_override_wins_over_test_initial_heap(self):
        self.assert_success(self.install(THEONE_JDK21_XMX='768m'))
        self.assertNotIn('SIMULATION_TEST_XMS=', (self.settings / 'runtime.env').read_text())

    def test_invalid_ports_and_explicit_heap_do_not_create_settings(self):
        self.assertNotEqual(self.install(port='65536').returncode, 0)
        self.assertNotEqual(self.install(THEONE_JDK21_XMS='3g').returncode, 0)
        self.assertFalse(self.settings.exists())

    def test_parallel_install_reuses_a_complete_configuration(self):
        with ThreadPoolExecutor(max_workers=2) as workers:
            results = list(workers.map(lambda _: self.install(), range(2)))
        for result in results:
            self.assert_success(result)
        self.assertEqual((self.home / 'bin/runtime.env').read_bytes(), (self.settings / 'runtime.env').read_bytes())

    def test_test_install_without_per_app_template_uses_shared_template(self):
        self.assert_success(self.run_install('TEST', '7001', '/adapter', '', ''))
        template = self.root / 'etc/test/fixture-app'
        runtime = self.root / 'test-apps/fixture-app/bin'
        self.assertEqual((template / 'port').read_text(), '7001\n')
        self.assertEqual((template / 'context').read_text(), '/adapter\n')
        self.assertIn('XMX=512m', (runtime / 'runtime.defaults').read_text())
        self.assertEqual((runtime / 'runtime.env').read_bytes(), (template / 'runtime.env').read_bytes())

    def test_shared_template_reuses_system_java21_if_default_is_missing(self):
        alternate = self.root / 'jvm/jdk-21-temurin'
        alternate.parent.mkdir()
        (self.root / 'jdk').rename(alternate)
        self.assert_success(self.run_install('TEST', '7001', '', '', ''))
        generated = self.root / 'etc/test/fixture-app/runtime.env'
        self.assertIn(f'JAVA21_HOME={alternate}\n', generated.read_text())

    def test_test_launch_can_reuse_application_logs_and_keep_managed_stdout(self):
        self.assert_success(self.run_install('TEST', '7001', '', '', ''))
        home = self.root / 'test-apps/fixture-app'
        app_logs = self.root / 'legacy/logs'
        stdout_logs = home / 'logs'
        stdout_logs.mkdir()
        app_logs.mkdir(parents=True)
        env_file = home / 'bin/runtime.env'
        with env_file.open('a') as config:
            config.write(f'LOG_HOME={app_logs}\nHEAP_DUMP_DIR={app_logs}\nSTDOUT_LOG_DIR={stdout_logs}\n')
            config.write("ADD_OPENS='--add-opens java.base/java.lang=ALL-UNNAMED'\n")
            config.write("APP_ARGS+=' --spring.cloud.nacos.discovery.namespace=public'\n")
        probe = self.root / 'launch-probe.sh'
        capture = self.root / 'capture'
        functions = self.script.read_text().split('\ncase $mode in\n', 1)[0]
        probe.write_text(functions + '''
setsid() { printf '%s\\0' "$@" > "$CAPTURE"; }
verify() { [[ -s $CAPTURE ]]; }
runtime
start_jvm fixture "$profile"
''')
        env = dict(os.environ, THEONE_DEPLOY_ENV='TEST', CAPTURE=str(capture))
        env['PATH'] = f'{self.tools}:{env["PATH"]}'
        result = subprocess.run(['bash', str(probe), 'fixture', 'fixture-app'], env=env,
                                text=True, capture_output=True, timeout=12)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        argv = capture.read_text().split('\0')
        self.assertIn(f'-DLOG_HOME={app_logs}', argv)
        self.assertIn(f'-XX:HeapDumpPath={app_logs}', argv)
        self.assertIn('--spring.cloud.nacos.discovery.namespace=public', argv)
        opens = argv.index('--add-opens')
        self.assertEqual(argv[opens + 1], 'java.base/java.lang=ALL-UNNAMED')
        self.assertTrue((stdout_logs / 'stdout.log').exists())
        self.assertFalse((app_logs / 'stdout.log').exists())

    def test_test_install_preserves_legacy_startup_and_fills_missing_context(self):
        template = self.root / 'etc/test/fixture-app'
        template.mkdir(parents=True)
        startup = f"JAVA21_HOME={self.root / 'jdk'}\nAPP_ARGS='--spring.profiles.active=test'\nXMX=512m\n"
        (template / 'startup.sh').write_text(startup)
        (template / 'port').write_text('7012\n')
        self.assert_success(self.run_install('TEST', '7001', '/adapter', '', ''))
        runtime = self.root / 'test-apps/fixture-app/bin'
        self.assertEqual((runtime / 'startup.sh').read_text(), startup)
        self.assertEqual((runtime / 'port').read_text(), '7012\n')
        self.assertEqual((runtime / 'context').read_text(), '/adapter\n')
        self.assertFalse((runtime / 'runtime.defaults').exists())

    def test_incomplete_simulation_settings_retain_explicit_port(self):
        self.settings.mkdir(parents=True)
        (self.settings / 'port').write_text('6012\n')
        self.assert_success(self.install())
        self.assertIn('--server.port=6012', (self.settings / 'runtime.env').read_text())
        self.assertEqual((self.home / 'bin/port').read_text(), '6012\n')

    def test_production_first_install_generates_instance_settings_and_retry_uses_snapshot(self):
        production = {'THEONE_JDK21_PRODUCT_DEPLOY_ID': '42'}
        result = self.run_install('PRODUCT', '101', '9001', '/prod-app', '', '', **production)
        self.assert_success(result)
        runtime = self.root / 'opt/product/42/fixture-app/.theone-jdk21-runs/101/config'
        template = self.root / 'etc/product/42/fixture-app'
        for files in (runtime, template):
            self.assertEqual((files / 'port').read_text(), '9001\n')
            self.assertEqual((files / 'context').read_text(), '/prod-app\n')
        result = self.run_install('PRODUCT', '101', '9002', '/other', '', '', **production)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual((runtime / 'port').read_text(), '9001\n')

    def test_production_extra_arguments_keep_jvm_and_application_arguments_separate(self):
        production = {'THEONE_JDK21_PRODUCT_DEPLOY_ID': '42'}
        heap_dump = self.root / 'heap-dumps'
        dubbo = '--dubbo.registry.address=zookeeper://10.179.4.245:2181'
        value = '--parameter2=with spaces = and a literal $(false)'
        extra = ('-Danchor.domainName=fixture-app', '-Djava.awt.headless=true',
                 '-Dspring.cloud.inetutils.preferred-networks=10.58.9.')
        result = self.run_install('PRODUCT', '101', '9001', '/prod-app', '', '',
                                  '--app-property=' + dubbo[2:], '--app-property=' + value[2:],
                                  f'--jvm-xx=HeapDumpPath={heap_dump}', '--jvm-xx=MaxRAMPercentage=60.0',
                                  '--jvm-xx=+UseZGC', *('--jvm-extra=' + entry for entry in extra), **production)
        self.assert_success(result)
        home = self.root / 'opt/product/42/fixture-app'
        runtime = home / '.theone-jdk21-runs/101/config'
        (home / 'logs').mkdir()
        probe = self.root / 'launch-product-probe.sh'
        capture = self.root / 'capture'
        functions = self.script.read_text().split('\ncase $mode in\n', 1)[0]
        probe.write_text(functions + '''
setsid() { printf '%s\\0' "$@" > "$CAPTURE"; }
verify() { [[ -s $CAPTURE ]]; }
runtime "$RUNTIME_CONFIG"
start_jvm fixture "$profile"
''')
        env = dict(os.environ, THEONE_DEPLOY_ENV='PRODUCT', CAPTURE=str(capture),
                   RUNTIME_CONFIG=str(runtime), **production)
        env['PATH'] = f'{self.tools}:{env["PATH"]}'
        result = subprocess.run(['bash', str(probe), 'fixture', 'fixture-app'], env=env,
                                text=True, capture_output=True, timeout=12)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        argv = capture.read_text().split('\0')
        jar = argv.index('-jar')
        self.assertIn(dubbo, argv[jar + 2:])
        self.assertIn(value, argv[jar + 2:])
        self.assertEqual([arg for arg in argv[:jar] if arg in extra], list(extra))
        self.assertIn('--spring.profiles.active=prod', argv[jar + 2:])
        self.assertIn('-XX:+UseZGC', argv[:jar])
        self.assertIn('-XX:MaxRAMPercentage=60.0', argv[:jar])
        self.assertIn(f'-XX:HeapDumpPath={heap_dump}', argv[:jar])
        self.assertNotIn('-XX:+UseG1GC', argv)
        self.assertNotIn('-XX:MaxRAMPercentage=50.0', argv)
        self.assertEqual(sum(arg.startswith('-XX:HeapDumpPath=') for arg in argv), 1)

    def test_nonproduction_launch_uses_page_values_and_overrides_existing_nacos(self):
        for environment in ('TEST', 'SIMULATION'):
            with self.subTest(environment=environment):
                self.assert_success(self.run_install(environment, '7001', '', '', ''))
                home = self.home if environment == 'SIMULATION' else self.root / 'test-apps/fixture-app'
                (home / 'logs').mkdir()
                with (home / 'bin/runtime.env').open('a') as config:
                    config.write("APP_ARGS+=' --spring.cloud.nacos.config.group=old'\n")
                extras = ['-Danchor.domainName=fixture-app', '-Djava.awt.headless=true',
                          '-DLOG_HOME=/opt/legacy/logs', '-Dcatalina.base=/opt/legacy']
                options = ['--spring.cloud.nacos.config.group=test', '--jvm-xx=MaxGCPauseMillis=200',
                           '--jvm-xss=512k', *('--jvm-extra=' + entry for entry in extras)]
                if environment == 'SIMULATION':
                    options.append('--runtime-profile=test')
                encoded = b64encode('\n'.join(options).encode()).decode()
                capture = self.root / 'capture'
                capture.unlink(missing_ok=True)
                probe = self.root / 'launch-nonproduction.sh'
                functions = self.script.read_text().split('\ncase $mode in\n', 1)[0]
                probe.write_text(functions + '''
setsid() { printf '%s\\0' "$@" > "$CAPTURE"; }
verify() { [[ -s $CAPTURE ]]; }
port_free() { return 0; }
activate_release() { return 0; }
runtime
start_release fixture
''')
                env = dict(os.environ, THEONE_DEPLOY_ENV=environment, THEONE_JDK21_XMX='384m',
                           THEONE_JDK21_RUNTIME_OPTIONS=encoded, CAPTURE=str(capture))
                env['PATH'] = f'{self.tools}:{env["PATH"]}'
                result = subprocess.run(['bash', str(probe), 'fixture', 'fixture-app'], env=env,
                                        text=True, capture_output=True, timeout=12)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                argv = capture.read_text().split('\0')
                jvm, app = argv[:argv.index('-jar')], argv[argv.index('-jar') + 2:]
                self.assertEqual([arg for arg in jvm if arg in extras], extras)
                self.assertIn('-Xmx384m', jvm)
                self.assertIn('-Xss512k', jvm)
                self.assertIn('-XX:MaxGCPauseMillis=200', jvm)
                self.assertEqual([arg for arg in app if arg.startswith('--spring.profiles.active=')],
                                 ['--spring.profiles.active=test'])
                self.assertEqual([arg for arg in app if arg.startswith('--spring.cloud.nacos.config.group=')],
                                 ['--spring.cloud.nacos.config.group=test'])

    def test_production_extra_arguments_reject_managed_properties_and_conflicting_collectors(self):
        production = {'THEONE_JDK21_PRODUCT_DEPLOY_ID': '42'}
        for options in (
            ('--app-property=server.port=6001',),
            ('--app-property=parameter2=one', '--app-property=parameter2=two'),
            ('--jvm-xx=+UseG1GC', '--jvm-xx=+UseZGC'),
            ('--jvm-xx=HeapDumpPath=/tmp/../log',),
        ):
            with self.subTest(options=options):
                result = self.run_install('PRODUCT', '101', '9001', '', '', '', *options, **production)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertFalse((self.root / 'etc/product/42/fixture-app/runtime.env').exists())

    def test_production_restart_uses_published_arguments_after_new_install(self):
        production = {'THEONE_JDK21_PRODUCT_DEPLOY_ID': '42'}
        published = '--dubbo.registry.address=zookeeper://10.179.4.245:2181'
        pending = '--dubbo.registry.address=zookeeper://10.179.4.246:2181'
        self.assert_success(self.run_install('PRODUCT', '101', '9001', '', '', '',
                                             '--app-property=' + published[2:], '--jvm-xx=MaxGCPauseMillis=150',
                                             **production))
        home = self.root / 'opt/product/42/fixture-app'
        (home / '.active-runtime').write_text('101\n')
        self.assert_success(self.run_install('PRODUCT', '102', '9001', '', '', '',
                                             '--app-property=' + pending[2:], '--jvm-xx=MaxGCPauseMillis=250',
                                             **production))
        probe = self.root / 'read-active-arguments.sh'
        functions = self.script.read_text().split('\ncase $mode in\n', 1)[0]
        probe.write_text(functions + '''
runtime "$(active_product_config)"
printf '%s\\n' "${OTHER_APP_ARGS[@]}" "${OTHER_JVM_ARGS[@]}"
''')
        env = dict(os.environ, THEONE_DEPLOY_ENV='PRODUCT', **production)
        env['PATH'] = f'{self.tools}:{env["PATH"]}'
        for run, expected in ((101, (published, '-XX:MaxGCPauseMillis=150')),
                              (102, (pending, '-XX:MaxGCPauseMillis=250'))):
            (home / '.active-runtime').write_text(f'{run}\n')
            result = subprocess.run(['bash', str(probe), 'fixture', 'fixture-app'], env=env,
                                    text=True, capture_output=True, timeout=12)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual(tuple(result.stdout.splitlines()), expected)

    def test_production_install_reports_non_root_opt_before_creating_settings(self):
        os.chown(self.runtime_root, 501, 20)
        result = self.run_install('PRODUCT', '101', '9001', '/prod-app', '', '',
                                  THEONE_JDK21_PRODUCT_DEPLOY_ID='42')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('JDK 21 Install 无法初始化', result.stderr)
        self.assertIn('UID=501 GID=20 权限=755', result.stderr)
        self.assertFalse((self.root / 'etc/product/42/fixture-app').exists())


if __name__ == '__main__':
    unittest.main()
