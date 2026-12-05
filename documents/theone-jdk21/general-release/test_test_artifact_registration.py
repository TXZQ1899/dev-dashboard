import os
import subprocess
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch

import validate_pom as validator


REPO = 'org/team/example.git'
ARCHIVE = 'service/web/target/example-web-exec.jar'
PROFILE = ('42', 'example', REPO, 'refs/heads/release', ARCHIVE, 'team/example',
           '/var/lib/jenkins/.ssh/example')
SOURCE = {'appId': 42, 'url': 'https://codeup.aliyun.com/'+REPO, 'ref': 'test', 'pom': 'service/pom.xml'}


def validated(source):
    repo, ref, _ = validator.coordinates(source)
    return {'result': 'OK', 'commit': 'a'*40, 'repository': 'https://codeup.aliyun.com/'+repo,
            'ref': ref, 'artifact': ARCHIVE, 'artifactDirectory': 'team/example'}


class TestArtifactRegistration(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        directory = Path(temp.name)
        self.catalog = directory/'catalog'
        self.test_catalog = directory/'test-catalog'
        self.catalog.write_text('|'.join(PROFILE)+'\n')
        for constant, path in (('CATALOG', self.catalog), ('TEST_CATALOG', self.test_catalog)):
            override = patch.object(validator, constant, path)
            override.start()
            self.addCleanup(override.stop)

    def test_parallel_saves_register_once_and_preserve_manual_catalog(self):
        with ThreadPoolExecutor(max_workers=2) as pool:
            outcomes = list(pool.map(lambda _: validator.register_test(SOURCE, validated), range(2)))
        self.assertCountEqual([row['result'] for row in outcomes], ['REGISTERED', 'ALREADY_REGISTERED'])
        self.assertEqual(validator.catalog(), [PROFILE])
        self.assertEqual(validator.catalog(self.test_catalog), [PROFILE[:3]+('refs/heads/test',)+PROFILE[4:]])

    def test_failed_validation_or_changed_artifact_leaves_catalog_unwritten(self):
        self.assertEqual(validator.register_test(SOURCE, lambda _: {'result': 'MISMATCH'})['result'], 'MISMATCH')
        changed = dict(validated(SOURCE), artifact='service/web/target/another.jar')
        self.assertEqual(validator.register_test(SOURCE, lambda _: changed)['result'], 'ARTIFACT_UNCONFIRMED')
        self.assertFalse(self.test_catalog.exists())

    def test_unknown_profile_and_conflicting_exact_mapping_are_rejected(self):
        self.assertEqual(validator.register_test(dict(SOURCE, appId=41), validated)['result'], 'PROFILE_MISSING')
        left = PROFILE[:3]+('refs/heads/test',)+PROFILE[4:]
        right = left[:5]+('another/path',)+left[6:]
        self.test_catalog.write_text('\n'.join('|'.join(row) for row in (left, right))+'\n')
        old = self.test_catalog.read_bytes()
        self.assertEqual(validator.register_test(SOURCE, validated)['result'], 'REGISTRATION_CONFLICT')
        self.assertEqual(self.test_catalog.read_bytes(), old)

    def test_jenkins_only_accepts_automatic_registration_for_test_job(self):
        self.assertEqual(validator.register_test(SOURCE, validated)['result'], 'REGISTERED')
        original = Path(__file__).parent.parent/'source_code/config/jenkins/jdk21-jar.sh'
        script = original.read_text().replace('/etc/jenkins/jdk21-jar-apps.conf', str(self.catalog))
        script = script.replace('/etc/jenkins/jdk21-jar-test-apps.conf', str(self.test_catalog))
        for job, expected in [('JDK_21_Jar_TEST', 0), ('JDK_21_Jar_SIMULATION', 1), ('JDK_21_Jar', 1)]:
            with self.subTest(job=job):
                env = dict(os.environ, JOB_NAME=job, APP_ID='42', VALIDATED_COMMIT='a'*40,
                           GIT_URL=SOURCE['url'], GIT_REF='refs/heads/test')
                result = subprocess.run(['bash', '-s', '--', 'validate'], input=script.encode(),
                                        env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                self.assertEqual(result.returncode, expected, result.stderr.decode())

    def test_archive_must_match_the_repository_and_selected_pom_module(self):
        sources = {
            'pom.xml': b'<project><packaging>pom</packaging><modules><module>service</module></modules></project>',
            'service/pom.xml': b'<project><packaging>pom</packaging><modules><module>web</module></modules></project>',
            'service/web/pom.xml': b'''<project><artifactId>example-web</artifactId><packaging>jar</packaging>
                <build><finalName>${project.artifactId}-exec</finalName><plugins><plugin>
                  <groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId>
                </plugin></plugins></build></project>''',
        }
        maven = validator.Maven(sources.get, lambda _: None)
        self.assertTrue(validator.matches_maven_artifact(sources.get, maven, SOURCE['pom'], ARCHIVE))
        self.assertFalse(validator.matches_maven_artifact(sources.get, maven, SOURCE['pom'], 'service/web/target/wrong.jar'))
        sources['pom.xml'] = sources['pom.xml'].replace(b'<module>service</module>', b'')
        self.assertFalse(validator.matches_maven_artifact(sources.get, maven, SOURCE['pom'], ARCHIVE))


if __name__ == '__main__':
    unittest.main()
