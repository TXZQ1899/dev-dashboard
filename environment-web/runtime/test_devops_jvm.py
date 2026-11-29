import copy
import unittest
from unittest.mock import patch
from threading import Lock

import devops_jvm as j
import test_service


def form(resource='11', xms='1G -XX:+UseParallelGC', xmx='2G'):
    """Build an HTML form simulating the DevOps jar-style (independent Xms/Xmx) config page."""
    def row(name, prop, value, valid='Y'):
        options = f'<option value="Y" {"selected" if valid=="Y" else ""}>Yes</option><option value="N" {"selected" if valid=="N" else ""}>No</option>'
        return f'''<tr><td><input name="sceneResourceId" value="{resource}"><input name="propId" value="{prop}"><input name="sceneResourcePropId" value="{prop}1">{name}</td><td></td><td><textarea name="configValue">{value}</textarea></td><td><textarea name="scenePropDescription"></textarea></td><td><select name="isValid">{options}</select></td></tr>'''
    return '<form action="/theone-web/sceneResourceProp/updatePropValues">' + row('Xms', '1', xms) + row('Xmx', '2', xmx) + row('other', '3', 'keep &amp; more') + '</form>'


def form_tomcat(resource='11', prop_name='theoneJVMProp',
                value='-server -Xmx4G -Xms4G -Xss256k -XX:MaxPermSize=256M -XX:+HeapDumpOnOutOfMemoryError -Djava.awt.headless=true'):
    """Build an HTML form simulating the DevOps tomcat/war8-style config page,
    where all JVM args live in a single textarea.
    """
    def row(name, prop, value, valid='Y'):
        options = f'<option value="Y" {"selected" if valid=="Y" else ""}>Yes</option><option value="N" {"selected" if valid=="N" else ""}>No</option>'
        return f'''<tr><td><input name="sceneResourceId" value="{resource}"><input name="propId" value="{prop}"><input name="sceneResourcePropId" value="{prop}1">{name}</td><td></td><td><textarea name="configValue">{value}</textarea></td><td><textarea name="scenePropDescription"></textarea></td><td><select name="isValid">{options}</select></td></tr>'''
    return ('<form action="/theone-web/sceneResourceProp/updatePropValues">'
            + row(prop_name, '1', value)
            + row('server_xml_docBase', '2', '/var/www/webapps/fotour-sys-order')
            + row('deploy_user', '3', 'tomcat')
            + '</form>')


class PlanTest(unittest.TestCase):
    def test_only_sizes_change_and_other_parameters_survive(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        client.page = lambda resource: j.parse_form(form(), resource)
        targets, token = client.plan('1', 'PRODUCT', '512M', '1G')
        self.assertEqual(len(token), 64)
        self.assertEqual(targets[0]['changed'][0]['configValue'], '512M -XX:+UseParallelGC')
        self.assertEqual(targets[0]['changed'][1]['configValue'], '1G')
        self.assertEqual(targets[0]['changed'][2], targets[0]['rows'][2][1])
        self.assertEqual(targets[0]['changed'][2]['configValue'], 'keep & more')
        with self.assertRaisesRegex(ValueError, '不能大于'): client.plan('1', 'PRODUCT', '3G', '1G')
        with self.assertRaises(ValueError): j.parse_form(form(resource='12'), '11')
        client.page = lambda resource: j.parse_form(form(xms='${XMS} -XX:+UseParallelGC'), resource)
        with self.assertRaisesRegex(ValueError, '无法安全识别'): client.plan('1', 'PRODUCT', '1G', '')

    def test_duplicate_or_missing_properties_fail_closed(self):
        # parse_form itself is lenient — it parses whatever rows the HTML contains.
        # Validation is delegated to detect_form_type, called per-instance during plan().
        j.parse_form(form().replace('>Xmx</td>', '>other</td>'), '11')          # no longer raises
        # But duplicate prop IDs still fail the parser.
        with self.assertRaises(ValueError): j.parse_form(form().replace('value="21"', 'value="11"'), '11')
        # And detect_form_type will raise when neither jar-split nor tomcat-aggregate layout can be identified.
        rows = j.parse_form(form().replace('>Xmx</td>', '>other</td>'), '11')
        with self.assertRaises(ValueError): j.detect_form_type(rows)

    def test_gc_parameters_preserve_existing_and_detect_conflicts(self):
        before = '1G -XX:+UseParallelGC -XX:+PrintGCDetails -Dcustom=hello'
        after, added = j.add_gc_options(before, '/var/www/webapps/app/logs/gc.log')
        self.assertTrue(after.startswith(before + ' '))
        self.assertEqual(after.count('-XX:+PrintGCDetails'), 1)
        self.assertNotIn('-XX:+PrintGCDetails', added)
        self.assertIn('-Xloggc:/var/www/webapps/app/logs/gc.log', added)
        self.assertEqual(j.add_gc_options(after, '/var/www/webapps/app/logs/gc.log')[1], [])
        with self.assertRaisesRegex(ValueError, '冲突'): j.add_gc_options(before + ' -XX:-PrintGCDetails', '/logs/gc.log')
        with self.assertRaises(ValueError): j.add_gc_options(before, '/logs/../../tmp/gc.log')
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        client.page = lambda resource: j.parse_form(form(), resource)
        targets, _ = client.plan('1', 'PRODUCT', '', '', '/var/www/webapps/app/logs/gc.log')
        self.assertTrue(targets[0]['changed'][0]['configValue'].startswith('1G -XX:+UseParallelGC '))
        self.assertEqual(targets[0]['changed'][1], targets[0]['rows'][1][1])
        self.assertEqual(targets[0]['changed'][2], targets[0]['rows'][2][1])


class IntegrationTest(unittest.TestCase):
    def test_preview_apply_and_partial_failure(self):
        base = j.parse_form(form(), '11')
        real_client = j.DevopsJvm
        class Fake:
            pages = {'11': copy.deepcopy(base), '12': j.parse_form(form('12'), '12')}
            def __init__(self, cookie): pass
            def plan(self, app, env, xms, xmx, gc_path=''):
                c = real_client('x')
                c.client.get = lambda *a, **kw: {'deployList':[{'ip':'192.0.2.1','deployId':1,'sceneResourceId':11}, {'ip':'192.0.2.2','deployId':2,'sceneResourceId':12}]}
                c.page = self.page
                return c.plan(app, env, xms, xmx, gc_path)
            def page(self, rid): return copy.deepcopy(self.pages[rid])
            def save(self, rows):
                rid = rows[0]['sceneResourceId']
                if rid == '12': raise ValueError('提交结果不确定')
                self.pages[rid] = [(name, row) for (name, _), row in zip(self.pages[rid], rows)]
        from unittest.mock import Mock
        service = test_service.s.Service.__new__(test_service.s.Service)
        service.devops_jvm_lock = Lock()
        service.catalog_store = Mock()
        service.catalog_store.read = lambda **kw: {'unitType':'APPLICATION','appId':'1431'}
        saved = []
        service.catalog_store.save_jvm_adjustment = lambda p: saved.append(p)
        req = {'unitId':'unit','environment':'PRODUCT','xmsNew':'512M','xmxNew':'1G','action':'preview'}
        with patch.object(j, 'DevopsJvm', Fake), patch.object(test_service.s, 'credentials', return_value={}):
            preview = service.devops_jvm_adjustment(req)
            with self.assertRaisesRegex(ValueError, '重新预览'):
                service.devops_jvm_adjustment({**req, 'action':'apply', 'token':'bad'})
            result = service.devops_jvm_adjustment({**req, 'action':'apply', 'token':preview['token']})
        self.assertEqual([r['status'] for r in result['instances']], ['updated', 'unknown'])
        self.assertEqual(len(saved), 1)
        self.assertEqual(Fake.pages['11'][0][1]['configValue'], '512M -XX:+UseParallelGC')


class TomcatPlanTest(unittest.TestCase):
    """Tests for the Tomcat / war8 mode where all JVM args live in one textarea."""

    def test_detect_form_type_jar(self):
        rows = j.parse_form(form(), '11')
        detected = j.detect_form_type(rows)
        self.assertEqual(detected['mode'], 'jar')
        self.assertEqual(detected['xms'][0], 'Xms')

    def test_detect_form_type_tomcat(self):
        rows = j.parse_form(form_tomcat(), '11')
        detected = j.detect_form_type(rows)
        self.assertEqual(detected['mode'], 'tomcat')
        self.assertEqual(detected['prop'][0], 'theoneJVMProp')

    def test_detect_tomcat_labels(self):
        """Various Chinese/English labels should all be recognized."""
        for label in ('JVM参数', 'JVM options', 'catalina_jvm_opts', 'TomcatJVMProp', 'theoneJVMProp'):
            rows = j.parse_form(form_tomcat(prop_name=label), '11')
            self.assertEqual(j.detect_form_type(rows)['mode'], 'tomcat', f'label={label}')

    def test_replace_xms_xmx_basic(self):
        original = '-server -Xmx4G -Xms4G -Xss256k -XX:+HeapDumpOnOutOfMemoryError'
        new = j.replace_xms_xmx(original, new_xms='2G', new_xmx='8G')
        self.assertIn('-Xms2G', new)
        self.assertIn('-Xmx8G', new)
        self.assertNotIn('-Xms4G', new)
        self.assertNotIn('-Xmx4G', new)
        self.assertTrue(new.startswith('-server'))
        self.assertIn('-Xss256k', new)
        self.assertIn('-XX:+HeapDumpOnOutOfMemoryError', new)

    def test_replace_xms_xmx_missing_token_gets_appended(self):
        # Only -Xmx present, no -Xms — new -Xms should be appended.
        original = '-server -Xmx4G -Xss256k'
        new = j.replace_xms_xmx(original, new_xms='1G', new_xmx=None)
        self.assertIn('-Xmx4G', new)
        self.assertIn('-Xms1G', new)
        self.assertTrue(new.endswith('-Xms1G'))

    def test_replace_xms_xmx_skips_when_none(self):
        original = '-server -Xmx4G -Xms4G'
        new = j.replace_xms_xmx(original, new_xms=None, new_xmx=None)
        self.assertEqual(new, original)

    def test_extract_xms_xmx(self):
        self.assertEqual(j.extract_xms_xmx('-server -Xmx4G -Xms4G -Xss256k'), ('4G', '4G'))
        self.assertEqual(j.extract_xms_xmx('-server -Xmx4G'), (None, '4G'))
        self.assertEqual(j.extract_xms_xmx('no jvm args here'), (None, None))

    def test_tomcat_plan_replaces_in_single_field(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        client.page = lambda resource: j.parse_form(form_tomcat(), resource)
        targets, token = client.plan('1', 'PRODUCT', '2G', '8G')
        self.assertEqual(targets[0]['mode'], 'tomcat')
        self.assertEqual(targets[0]['beforeXms'], '4G')
        self.assertEqual(targets[0]['beforeXmx'], '4G')
        self.assertEqual(targets[0]['afterXms'], '2G')
        self.assertEqual(targets[0]['afterXmx'], '8G')
        # The first row is the JVM prop row; its configValue should have been updated.
        first_changed = targets[0]['changed'][0]['configValue']
        self.assertIn('-Xms2G', first_changed)
        self.assertIn('-Xmx8G', first_changed)
        self.assertNotIn('-Xms4G', first_changed)
        self.assertNotIn('-Xmx4G', first_changed)
        # Other rows unchanged
        self.assertEqual(targets[0]['changed'][1]['configValue'], '/var/www/webapps/fotour-sys-order')
        self.assertEqual(targets[0]['changed'][2]['configValue'], 'tomcat')
        # Digest still a 64-char hex
        self.assertEqual(len(token), 64)

    def test_tomcat_plan_gc_append(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        client.page = lambda resource: j.parse_form(form_tomcat(), resource)
        targets, _ = client.plan('1', 'PRODUCT', '', '', '/var/www/webapps/fotour-sys-order/logs/gc.log')
        first_changed = targets[0]['changed'][0]['configValue']
        self.assertIn('-Xloggc:/var/www/webapps/fotour-sys-order/logs/gc.log', first_changed)
        self.assertIn('-XX:+PrintGCDetails', first_changed)
        self.assertNotIn('-Xms4G', first_changed.replace('-Xms4G', 'Xms4G'))  # xms/xmx untouched
        self.assertIn('-Xms4G', first_changed)
        self.assertIn('-Xmx4G', first_changed)

    def test_tomcat_plan_xms_bigger_than_xmx_rejected(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        client.page = lambda resource: j.parse_form(form_tomcat(), resource)
        with self.assertRaisesRegex(ValueError, '不能大于'):
            client.plan('1', 'PRODUCT', '8G', '2G')

    def test_tomcat_plan_missing_xms_xmx_in_string_rejected(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        # Missing -Xmx only — detect_form_type still succeeds (label hints + -Xms present),
        # but extract_xms_xmx sees None for -Xmx and plan() raises the safety check.
        bad_form = form_tomcat(value='-server -Xms4G -Xss256k -XX:+HeapDumpOnOutOfMemoryError')
        client.page = lambda resource: j.parse_form(bad_form, resource)
        with self.assertRaisesRegex(ValueError, '无法安全识别'):
            client.plan('1', 'PRODUCT', '1G', '2G')

    def test_tomcat_plan_gc_conflict_detection(self):
        client = j.DevopsJvm('cookie')
        client.client.get = lambda *args, **kwargs: {'deployList':[{'ip':'192.0.2.1', 'deployId':1, 'sceneResourceId':11}]}
        conflict_form = form_tomcat(value='-server -Xmx4G -Xms4G -XX:-PrintGCDetails')
        client.page = lambda resource: j.parse_form(conflict_form, resource)
        with self.assertRaisesRegex(ValueError, '冲突'):
            client.plan('1', 'PRODUCT', '', '', '/var/www/webapps/app/logs/gc.log')

    def test_unrecognized_form_rejected(self):
        # Neither Xms/Xmx nor a JVM-args-like textarea — should raise.
        def row(name, prop, value):
            return f'''<tr><td><input name="sceneResourceId" value="11"><input name="propId" value="{prop}"><input name="sceneResourcePropId" value="{prop}1">{name}</td><td></td><td><textarea name="configValue">{value}</textarea></td><td><textarea name="scenePropDescription"></textarea></td><td><select name="isValid"><option value="Y" selected>Yes</option><option value="N">No</option></select></td></tr>'''
        html = '<form action="/theone-web/sceneResourceProp/updatePropValues">' + row('foo', '1', 'bar') + row('baz', '2', 'qux') + '</form>'
        rows = j.parse_form(html, '11')
        with self.assertRaisesRegex(ValueError, '无法安全决定|可识别'):
            j.detect_form_type(rows)

