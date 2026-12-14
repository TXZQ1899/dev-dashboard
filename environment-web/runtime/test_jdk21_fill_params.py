from contextlib import redirect_stdout
from http.client import IncompleteRead
from io import StringIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import jdk21_fill_params as fill
import devops_jvm as j


COMMAND = '\n'.join([
    '/usr/lib/jvm/jdk-21-temurin/bin/java',
    '-Xmx384m',
    '-XX:+UseG1GC',
    '-XX:MaxRAMPercentage=50.0',
    '-XX:+HeapDumpOnOutOfMemoryError',
    '-XX:HeapDumpPath=/opt/apache-tomcat-phoenix-preprocess/logs',
    '-XX:+ExitOnOutOfMemoryError',
    '-DLOG_HOME=/opt/apache-tomcat-phoenix-preprocess/logs',
    '-Dfile.encoding=UTF-8',
    '-Duser.timezone=Asia/Shanghai',
    '-Djava.security.egd=file:/dev/./urandom',
    '-Dspring.cloud.inetutils.preferred-networks=10.58.9.',
    '-Danchor.domainName=phoenix-preprocess',
    '-Dcatalina.base=/opt/apache-tomcat-phoenix-preprocess',
    '-Dcatalina.home=/opt/apache-tomcat-phoenix-preprocess',
    '-Djava.io.tmpdir=/opt/apache-tomcat-phoenix-preprocess/temp',
    '-jar',
    '/opt/apps/phoenix-preprocess/current.jar',
    '--spring.profiles.active=test',
    '--spring.cloud.nacos.config.server-addr=10.58.1.112:8848',
    '--spring.cloud.nacos.config.namespace=phoenix',
    '--spring.cloud.nacos.config.group=test',
    '--spring.cloud.nacos.discovery.server-addr=10.58.1.112:8848',
    '--spring.cloud.nacos.discovery.namespace=public',
    '--spring.cloud.nacos.discovery.group=DEFAULT_GROUP',
])
EXTRA_JVM_OPTS = ' '.join(token for token in COMMAND.splitlines()
                          if token.startswith('-D') and token[2:].split('=')[0] in fill.EXTRA_JVM_PROPERTY)


def jdk21_page(resource='38653', **overrides):
    """Build an HTML form simulating the JDK 21 managed parameter page."""
    def row(name, prop, value, valid='Y'):
        options = (f'<option value="Y" {"selected" if valid == "Y" else ""}>Yes</option>'
                   f'<option value="N" {"selected" if valid == "N" else ""}>No</option>')
        return (f'<tr><td><input name="sceneResourceId" value="{resource}">'
                f'<input name="propId" value="{prop}">'
                f'<input name="sceneResourcePropId" value="{prop}1">{name}</td><td></td>'
                f'<td><textarea name="configValue">{value}</textarea></td>'
                f'<td><textarea name="scenePropDescription"></textarea></td>'
                f'<td><select name="isValid">{options}</select></td></tr>')
    fields = [
        ('http1.1_port', '6001'), ('appName', 'phoenix-preprocess'), ('activeEnv', ''),
        ('Xms', ''), ('Xmx', ''), ('Xss', ''), ('AddOpens', ''),
        ('spring.cloud.nacos.config.server-addr', ''),
        ('spring.cloud.nacos.config.namespace', ''),
        ('spring.cloud.nacos.config.group', ''),
        ('spring.cloud.nacos.discovery.server-addr', ''),
        ('spring.cloud.nacos.discovery.namespace', ''),
        ('spring.cloud.nacos.discovery.group', ''),
        ('other-app-params', ''), ('other-jvm-params', ''), ('extraJvmOpts', ''),
        ('version_code', '20261101-120000-1-main-admin'),
        ('dp_jenkins_url', 'http://10.58.9.227:8080'),
    ]
    fields = [(name, overrides.get(name, value)) for name, value in fields]
    return ('<form action="/theone-web/sceneResourceProp/updatePropValues">'
            + ''.join(row(name, str(index + 1), value) for index, (name, value) in enumerate(fields))
            + '</form>')


class ParseCommandTest(unittest.TestCase):
    def test_example_command(self):
        parsed = fill.parse_command(COMMAND)
        self.assertEqual(parsed['java'], '/usr/lib/jvm/jdk-21-temurin/bin/java')
        self.assertEqual(parsed['jar'], '/opt/apps/phoenix-preprocess/current.jar')
        self.assertEqual(parsed['heap'], {'Xmx': '384m'})
        self.assertEqual(parsed['xx'], ['+UseG1GC', 'MaxRAMPercentage=50.0', '+HeapDumpOnOutOfMemoryError',
                                       'HeapDumpPath=/opt/apache-tomcat-phoenix-preprocess/logs',
                                       '+ExitOnOutOfMemoryError'])
        self.assertEqual(parsed['appargs']['spring.profiles.active'], 'test')
        self.assertEqual(parsed['sysprops']['spring.cloud.inetutils.preferred-networks'], '10.58.9.')
        self.assertEqual(parsed['unknown'], [])

    def test_single_line_and_missing_java_path(self):
        parsed = fill.parse_command('-Xmx2g -XX:+UseZGC -Dk=v --a=b')
        self.assertIsNone(parsed['java'])
        self.assertEqual(parsed['heap'], {'Xmx': '2g'})
        self.assertEqual(parsed['xx'], ['+UseZGC'])
        self.assertEqual(parsed['sysprops'], {'k': 'v'})
        self.assertEqual(parsed['appargs'], {'a': 'b'})


class BuildAssignmentTest(unittest.TestCase):
    def test_example_mapping(self):
        assignment = fill.build_assignment(fill.parse_command(COMMAND))
        self.assertEqual(assignment['values'], {
            'xmx': '384m', 'activeenv': 'test',
            'spring.cloud.nacos.config.server-addr': '10.58.1.112:8848',
            'spring.cloud.nacos.config.namespace': 'phoenix',
            'spring.cloud.nacos.config.group': 'test',
            'spring.cloud.nacos.discovery.server-addr': '10.58.1.112:8848',
            'spring.cloud.nacos.discovery.namespace': 'public',
            'spring.cloud.nacos.discovery.group': 'DEFAULT_GROUP',
            'extrajvmopts': EXTRA_JVM_OPTS,
            'other-jvm-params': 'HeapDumpPath=/opt/apache-tomcat-phoenix-preprocess/logs',
        })
        verify = ' '.join(assignment['verify'])
        self.assertIn('/opt/apps/phoenix-preprocess/current.jar', verify)
        notes = ' '.join(assignment['notes'])
        self.assertIn('file.encoding', notes)           # executor-injected
        self.assertIn('UseG1GC', notes)                 # runtime default GC
        self.assertIn('MaxRAMPercentage=50.0', notes)
        self.assertNotIn('other-app-params', assignment['values'])

    def test_unsupported_jvm_flag_fails_closed(self):
        command = fill.parse_command('java -Xmx1g -XX:+UseG1GC -XX:+PrintGCDetails -jar a.jar')
        assignment = fill.build_assignment(command)
        self.assertNotIn('other-jvm-params', assignment['values'])
        self.assertTrue(any('PrintGCDetails' in item for item in assignment['verify']))

    def test_managed_and_invalid_app_options_rejected(self):
        command = fill.parse_command('java -Xmx1g --server.port=8080 -Dspring.profiles.active=staging '
                                    '-Dspring.cloud.nacos.config.namespace=bad_ns! -jar a.jar')
        assignment = fill.build_assignment(command)
        self.assertNotIn('other-app-params', assignment['values'])
        self.assertNotIn('extrajvmopts', assignment['values'])
        self.assertNotIn('activeenv', assignment['values'])
        self.assertNotIn('spring.cloud.nacos.config.namespace', assignment['values'])
        verify = ' '.join(assignment['verify'])
        self.assertIn('server.port', verify)
        self.assertIn('staging', verify)
        self.assertIn('bad_ns!', verify)

    def test_xms_greater_than_xmx_rejected(self):
        with self.assertRaisesRegex(ValueError, '不能大于'):
            fill.build_assignment(fill.parse_command('java -Xms2g -Xmx1g -jar a.jar'))

    def test_add_opens_and_nacos_from_sysprops(self):
        command = fill.parse_command(
            'java -Xss512k --add-opens java.base/java.lang=ALL-UNNAMED '
            '-Dspring.cloud.nacos.config.server-addr=10.58.1.112:8848 '
            '-Dspring.profiles.active=prod -jar a.jar')
        assignment = fill.build_assignment(command)
        self.assertEqual(assignment['values']['xss'], '512k')
        self.assertEqual(assignment['values']['addopens'], 'java.base/java.lang=ALL-UNNAMED')
        self.assertEqual(assignment['values']['activeenv'], 'prod')
        self.assertEqual(assignment['values']['spring.cloud.nacos.config.server-addr'], '10.58.1.112:8848')

    def test_conflicting_duplicate_options_flagged(self):
        command = fill.parse_command('java -XX:MaxGCPauseMillis=100 -XX:MaxGCPauseMillis=200 '
                                    '-Danchor.domainName=first -jar a.jar --anchor.domainName=second')
        assignment = fill.build_assignment(command)
        self.assertNotIn('other-jvm-params', assignment['values'])
        verify = ' '.join(assignment['verify'])
        self.assertIn('MaxGCPauseMillis', verify)
        self.assertIn('与 -- 形式的取值冲突', verify)

    def test_shell_line_continuations_and_jar_boundary(self):
        parsed = fill.parse_command(' \\\n'.join(COMMAND.splitlines()) + ' -Danchor.domainName=ignored')
        self.assertEqual(parsed['sysprops']['anchor.domainName'], 'phoenix-preprocess')
        self.assertEqual(parsed['unknown'], ['-Danchor.domainName=ignored'])

    def test_unsafe_jvm_properties_and_credentials_are_not_sent(self):
        parsed = fill.parse_command('java -Djava.security.properties=/opt/custom '
                                    '-Djava.io.tmpdir=/opt/app/../custom -jar a.jar --password=example')
        assignment = fill.build_assignment(parsed)
        self.assertEqual(assignment['values'], {})
        self.assertNotIn('example', ' '.join(assignment['verify']))


class ApplyValuesTest(unittest.TestCase):
    def test_fill_example_page(self):
        rows = j.parse_form(jdk21_page(), '38653')
        assignment = fill.build_assignment(fill.parse_command(COMMAND))
        payload, changes, unchanged, missing = fill.apply_values(rows, assignment['values'])
        self.assertEqual(missing, [])
        changed = {label: new for label, old, new in changes}
        self.assertEqual(changed['Xmx'], '384m')
        self.assertEqual(changed['activeEnv'], 'test')
        self.assertEqual(changed['spring.cloud.nacos.config.server-addr'], '10.58.1.112:8848')
        self.assertEqual(changed['extraJvmOpts'], EXTRA_JVM_OPTS)
        self.assertNotIn('version_code', [label for label, _, _ in changes])   # readonly never changed
        by_prop = {row['sceneResourcePropId']: row for row in payload}
        self.assertNotIn('171', by_prop)                              # readonly version_code skipped
        self.assertEqual(len(payload), len(changes))
        kept = dict(unchanged)
        self.assertEqual(kept['appName'], 'phoenix-preprocess')
        self.assertEqual(kept['http1.1_port'], '6001')
        self.assertEqual(kept['dp_jenkins_url'], 'http://10.58.9.227:8080')
        self.assertNotIn('11', by_prop)                              # untouched values kept by the server

    def test_same_value_not_rewritten(self):
        rows = j.parse_form(jdk21_page(Xmx='384m'), '38653')
        payload, changes, unchanged, missing = fill.apply_values(rows, {'xmx': '384m'})
        self.assertEqual(changes, [])
        self.assertEqual(missing, [])
        self.assertEqual(dict(unchanged)['Xmx'], '384m')

    def test_page_without_template_fields_fails_closed(self):
        rows = j.parse_form(
            '<form action="/theone-web/sceneResourceProp/updatePropValues">'
            '<tr><td><input name="sceneResourceId" value="11"><input name="propId" value="1">'
            '<input name="sceneResourcePropId" value="11">nacos.config.server.info</td><td></td>'
            '<td><textarea name="configValue">x</textarea></td>'
            '<td><textarea name="scenePropDescription"></textarea></td>'
            '<td><select name="isValid"><option value="Y" selected>Y</option></select></td></tr></form>', '11')
        with self.assertRaisesRegex(ValueError, 'JDK 21 模板字段'):
            fill.apply_values(rows, {'xmx': '1g'})

    def test_missing_field_reported(self):
        html = re.sub(r'<tr><td><input name="sceneResourceId" value="38653"><input name="propId" value="16">'
                      r'<input name="sceneResourcePropId" value="161">.*?</tr>', '', jdk21_page(), flags=re.S)
        rows = j.parse_form(html, '38653')
        assignment = fill.build_assignment(fill.parse_command(COMMAND))
        payload, changes, unchanged, missing = fill.apply_values(rows, assignment['values'])
        self.assertIn('extrajvmopts', missing)
        self.assertNotIn('extraJvmOpts', [label for label, _, _ in changes])

    def test_duplicate_labels_rejected(self):
        html = jdk21_page().replace('>activeEnv<', '>Xmx<')
        rows = j.parse_form(html, '38653')
        with self.assertRaisesRegex(ValueError, '重复字段'):
            fill.apply_values(rows, {'xmx': '1g'})

    def test_first_save_with_empty_resource_property_id(self):
        html = jdk21_page().replace('name="sceneResourcePropId" value="161"',
                                    'name="sceneResourcePropId" value=""')
        rows = j.parse_form(html, '38653', allow_new_rows=True)
        payload, _, _, missing = fill.apply_values(rows, {'extrajvmopts': EXTRA_JVM_OPTS})
        self.assertEqual(missing, [])
        self.assertEqual(payload[0]['sceneResourcePropId'], '')
        self.assertEqual(payload[0]['propId'], '16')


class ReadCookieTest(unittest.TestCase):
    def test_default_cookie_file_and_explicit_overrides(self):
        args = SimpleNamespace(base_url=fill.DEFAULT_BASE, cookie_file=None)
        with TemporaryDirectory() as folder:
            cookie_file = Path(folder) / 'devops-cookie.txt'
            cookie_file.write_text('Cookie: default=session\n', encoding='utf-8')
            with (patch.object(fill, 'DEFAULT_COOKIE_FILE', cookie_file),
                  patch.dict(fill.os.environ, {}, clear=True),
                  patch.object(fill.getpass, 'getpass') as prompt):
                self.assertEqual(fill.read_cookie(args), 'default=session')
                with patch.dict(fill.os.environ, {'DEVOPS_COOKIE': 'env=session'}):
                    self.assertEqual(fill.read_cookie(args), 'env=session')
                    args.cookie_file = cookie_file
                    self.assertEqual(fill.read_cookie(args), 'default=session')
                prompt.assert_not_called()

    def test_other_base_url_does_not_use_replica_cookie_file(self):
        args = SimpleNamespace(base_url='https://example.test', cookie_file=None)
        with TemporaryDirectory() as folder:
            cookie_file = Path(folder) / 'devops-cookie.txt'
            cookie_file.write_text('default=session', encoding='utf-8')
            with (patch.object(fill, 'DEFAULT_COOKIE_FILE', cookie_file),
                  patch.dict(fill.os.environ, {}, clear=True),
                  patch.object(fill.getpass, 'getpass', return_value='prompt=session') as prompt):
                self.assertEqual(fill.read_cookie(args), 'prompt=session')
                prompt.assert_called_once()


class SaveRowsTest(unittest.TestCase):
    def _save(self, body):
        class Response:
            def __init__(self, data):
                self.data = data
            def read(self):
                if isinstance(self.data, Exception):
                    raise self.data
                return self.data
            def __enter__(self):
                return self
            def __exit__(self, *args):
                return False
        class Opener:
            def open(self, request, timeout=None):
                self.request = request
                return Response(body)
        return Opener()

    def test_success_and_rejection(self):
        rows = j.parse_form(jdk21_page(), '38653')
        opener = self._save(b'{"isSucess":true,"code":200}')
        with patch.object(fill, 'build_opener', return_value=opener):
            fill.save_rows('http://example', 'cookie', [row for _, row in rows])
        self.assertIn(b'sceneResourceId', opener.request.data)
        with patch.object(fill, 'build_opener', return_value=self._save(b'')):
            self.assertIsNone(fill.save_rows('http://example', 'cookie', []))
        opener = self._save(b'{"isSucess":false,"code":500,"message":"boom"}')
        with patch.object(fill, 'build_opener', return_value=opener):
            with self.assertRaisesRegex(ValueError, '保存被拒绝'):
                fill.save_rows('http://example', 'cookie', [row for _, row in rows])

    def test_bad_json_and_transport_fail(self):
        rows = j.parse_form(jdk21_page(), '38653')
        opener = self._save(b'<html>login</html>')
        with patch.object(fill, 'build_opener', return_value=opener):
            with self.assertRaisesRegex(ValueError, '不确定'):
                fill.save_rows('http://example', 'cookie', [row for _, row in rows])
        from urllib.error import URLError
        class Failing:
            def open(self, request, timeout=None):
                raise URLError('no route')
        with patch.object(fill, 'build_opener', return_value=Failing()):
            with self.assertRaisesRegex(ValueError, '不确定'):
                fill.save_rows('http://example', 'cookie', [row for _, row in rows])

    def test_apply_verifies_persisted_values_when_response_is_truncated(self):
        before = j.parse_form(jdk21_page(), '38653')
        after = j.parse_form(jdk21_page(Xmx='384m'), '38653')
        opener = self._save(IncompleteRead(b'partial'))
        with (patch.object(fill, 'read_cookie', return_value='cookie'),
              patch.object(fill, 'fetch_rows', side_effect=[before, after]) as fetch,
              patch.object(fill, 'build_opener', return_value=opener),
              patch('sys.stdin', StringIO('java -Xmx384m -jar app.jar')),
              redirect_stdout(StringIO()) as output):
            self.assertEqual(fill.main(['--resource', '38653', '--apply']), 0)
        self.assertEqual(fetch.call_count, 2)
        self.assertIn('所有已映射字段与命令行一致', output.getvalue())


if __name__ == '__main__':
    unittest.main()
