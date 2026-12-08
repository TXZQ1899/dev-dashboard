import unittest

from import_product_java_parameters import parse_java_command, transaction_sql


class ProductJavaParametersTest(unittest.TestCase):
    def test_pasted_command_with_backslashes_and_both_nacos_scopes(self):
        text = r'''/opt/jdk-21/bin/java\
-Xms2g\
-Xmx2g\
-Xss512k\
\--add-opens\
java.base/java.lang=ALL-UNNAMED\
--add-opens=java.base/java.nio=ALL-UNNAMED\
-Dspring.cloud.nacos.config.namespace=orders-prod\
-jar\
/var/www/webapps/example/example-exec.jar\
\--spring.profiles.active=prod\
\--spring.cloud.nacos.discovery.namespace=services-prod'''
        self.assertEqual(parse_java_command(text), {
            'Xms': '2g', 'Xmx': '2g', 'Xss': '512k',
            'AddOpens': 'java.base/java.lang=ALL-UNNAMED,java.base/java.nio=ALL-UNNAMED',
            'spring.cloud.nacos.config.namespace': 'orders-prod',
            'spring.cloud.nacos.discovery.namespace': 'services-prod',
        })

    def test_conflicting_nacos_values_are_rejected(self):
        with self.assertRaisesRegex(ValueError, 'Conflicting'):
            parse_java_command('java -Dspring.cloud.nacos.config.group=ONE -jar app.jar '
                               '--spring.cloud.nacos.config.group=TWO')

    def test_test_profile_and_invalid_heap_are_rejected(self):
        with self.assertRaisesRegex(ValueError, 'profile'):
            parse_java_command('java -Xmx384m -jar app.jar --spring.profiles.active=test')
        with self.assertRaisesRegex(ValueError, 'Xss'):
            parse_java_command('java -Xss1g -jar app.jar')

    def test_preview_cannot_write_rows(self):
        sql = transaction_sql(1532, 19569, {'Xmx': '2g'}, apply=False)
        self.assertIn("d.id=19569 AND d.app_id=1532 AND d.app_env='PRODUCT'", sql)
        self.assertIn('AND 0=1', sql)
        self.assertTrue(sql.strip().endswith('ROLLBACK;'))


if __name__ == '__main__':
    unittest.main()
