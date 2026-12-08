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
SOURCE = {'appId': 42, 'appName': 'example', 'url': 'https://codeup.aliyun.com/'+REPO, 'ref': 'test', 'pom': 'service/pom.xml'}


def validated(source):
    repo, ref, _ = validator.coordinates(source)
    return {'result': 'OK', 'commit': 'a'*40, 'repository': 'https://codeup.aliyun.com/'+repo,
            'ref': ref, 'artifact': ARCHIVE, 'artifactDirectory': 'team/example', 'registrationKey': PROFILE[6]}


def accepted(source):
    result = validated(source)
    result.pop('registrationKey')
    return result


class TestArtifactRegistration(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        directory = Path(temp.name)
        self.catalog = directory/'catalog'
        self.test_catalog = directory/'test-catalog'
        self.simulation_catalog = directory/'simulation-catalog'
        self.catalog.write_text('|'.join(PROFILE)+'\n')
        for constant, path in (('CATALOG', self.catalog), ('TEST_CATALOG', self.test_catalog),
                               ('SIMULATION_CATALOG', self.simulation_catalog)):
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
        self.assertEqual(validator.register_test(dict(SOURCE, appId=41), validated)['result'], 'ARTIFACT_UNCONFIRMED')
        left = PROFILE[:3]+('refs/heads/test',)+PROFILE[4:]
        right = left[:5]+('another/path',)+left[6:]
        self.test_catalog.write_text('\n'.join('|'.join(row) for row in (left, right))+'\n')
        old = self.test_catalog.read_bytes()
        self.assertEqual(validator.register_test(SOURCE, validated)['result'], 'REGISTRATION_CONFLICT')
        self.assertEqual(self.test_catalog.read_bytes(), old)

    def test_jenkins_reads_automatic_registration_only_for_its_environment(self):
        self.assertEqual(validator.register_test(SOURCE, validated)['result'], 'REGISTERED')
        simulation = dict(SOURCE, ref='master')
        self.assertEqual(self.register_simulation(simulation), accepted(simulation))
        original = Path(__file__).parent.parent/'source_code/config/jenkins/jdk21-jar.sh'
        script = original.read_text().replace('/etc/jenkins/jdk21-jar-apps.conf', str(self.catalog))
        script = script.replace('/etc/jenkins/jdk21-jar-test-apps.conf', str(self.test_catalog))
        script = script.replace('/etc/jenkins/jdk21-jar-simulation-apps.conf', str(self.simulation_catalog))
        for job, expected_ref in [('JDK_21_Jar_TEST', 'test'), ('JDK_21_Jar_SIMULATION', 'master'),
                                  ('JDK_21_Jar', None)]:
            for branch in ('test', 'master'):
                env = dict(os.environ, JOB_NAME=job, APP_ID='42', VALIDATED_COMMIT='a'*40,
                           GIT_URL=SOURCE['url'], GIT_REF='refs/heads/'+branch)
                result = subprocess.run(['bash', '-s', '--', 'validate'], input=script.encode(),
                                        env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                with self.subTest(job=job, branch=branch):
                    self.assertEqual(result.returncode, 0 if branch == expected_ref else 1, result.stderr.decode())

    def register_simulation(self, source, validation=validated):
        with patch.object(validator, 'checked_as_jenkins', return_value=validation(source)) as check:
            result = validator.register_simulation(source)
        if check.called:
            check.assert_called_once_with(source, simulation=True)
        else:
            self.assertEqual(result['result'], 'REGISTRATION_CONFLICT')
        return result

    def test_simulation_reuses_registration_and_returns_the_validated_commit(self):
        self.assertEqual(self.register_simulation(SOURCE), accepted(SOURCE))
        old = self.simulation_catalog.read_bytes()
        self.assertEqual(self.register_simulation(SOURCE), accepted(SOURCE))
        self.assertEqual(self.simulation_catalog.read_bytes(), old)
        self.assertEqual(validator.catalog(), [PROFILE])
        self.assertFalse(self.test_catalog.exists())

    def test_simulation_reuses_exact_test_only_registration(self):
        source = dict(SOURCE, appId=41)
        row = ('41',)+PROFILE[1:3]+('refs/heads/test',)+PROFILE[4:]
        self.test_catalog.write_text('|'.join(row)+'\n')
        self.assertEqual(self.register_simulation(source), accepted(source))
        self.assertEqual(validator.catalog(self.simulation_catalog), [row])
        self.assertEqual(validator.catalog(), [PROFILE])

    def test_test_can_reuse_simulation_mapping_for_a_new_branch(self):
        source = dict(SOURCE, appId=41)
        row = ('41',)+PROFILE[1:]
        self.simulation_catalog.write_text('|'.join(row)+'\n')
        self.assertEqual(validator.register_test(source, validated, return_proof=True), accepted(source))
        self.assertEqual(validator.catalog(self.test_catalog), [row[:3]+('refs/heads/test',)+row[4:]])

    def test_first_registration_uses_unique_proof_in_either_environment(self):
        for simulation, app_id in ((False, 41), (True, 43)):
            with self.subTest(simulation=simulation):
                source = dict(SOURCE, appId=app_id)
                proof = dict(validated(source), artifactDirectory='apps/'+str(app_id))
                with patch.object(validator, 'ssh_key', return_value=PROFILE[6]):
                    if simulation:
                        result = self.register_simulation(source, lambda _: proof)
                        self.assertEqual(result['artifactDirectory'], proof['artifactDirectory'])
                    else:
                        result = validator.register_test(source, lambda _: proof, return_proof=True)
                        self.assertEqual(result['artifactDirectory'], proof['artifactDirectory'])
                self.assertNotIn('registrationKey', result)
                catalog_path = self.simulation_catalog if simulation else self.test_catalog
                self.assertEqual(validator.catalog(catalog_path)[0][5], proof['artifactDirectory'])

    def test_first_registration_rejects_missing_proof_or_changed_identity(self):
        source = dict(SOURCE, appId=41)
        self.assertEqual(validator.register_test(source, lambda _: {'result': 'OK'})['result'], 'ARTIFACT_UNCONFIRMED')
        with patch.object(validator, 'ssh_key', return_value='/var/lib/jenkins/.ssh/other'):
            proof = dict(validated(source), artifactDirectory='apps/41')
            self.assertEqual(validator.register_test(source, lambda _: proof)['result'], 'ARTIFACT_UNCONFIRMED')
        self.assertFalse(self.test_catalog.exists())

    def test_discovered_path_for_new_branch_preserves_existing_branch(self):
        proof = dict(validated(SOURCE), artifact='service/web/target/renamed.jar', discovered=True)
        result = validator.register_test(SOURCE, lambda _: proof, return_proof=True)
        self.assertEqual(result['artifact'], proof['artifact'])
        self.assertNotIn('discovered', result)
        self.assertEqual(validator.catalog(), [PROFILE])
        self.assertEqual(validator.catalog(self.test_catalog)[0][4], proof['artifact'])

    def test_simulation_cannot_register_an_unverified_jar_or_ambiguous_tag_repository(self):
        self.assertEqual(self.register_simulation(SOURCE, lambda _: {'result': 'PACKAGING_MISMATCH'}),
                         {'result': 'PACKAGING_MISMATCH'})
        self.assertEqual(self.register_simulation(SOURCE, lambda req: dict(validated(req), artifact='other.jar')),
                         {'result': 'ARTIFACT_UNCONFIRMED'})
        other = PROFILE[:2]+('org/team/another.git', 'refs/heads/test')+PROFILE[4:]
        self.catalog.write_text('\n'.join('|'.join(row) for row in (PROFILE, other))+'\n')
        self.assertEqual(self.register_simulation(SOURCE), {'result': 'REGISTRATION_CONFLICT'})
        self.assertFalse(self.simulation_catalog.exists())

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

    def test_discovers_unique_boot_artifact_with_inherited_repackage(self):
        parent = b'''<project><groupId>team</groupId><artifactId>parent</artifactId><version>1</version>
             <packaging>pom</packaging><modules><module>web</module></modules>
             <build><pluginManagement><plugins><plugin><groupId>org.springframework.boot</groupId>
              <artifactId>spring-boot-maven-plugin</artifactId><executions><execution><id>boot</id>
              <goals><goal>repackage</goal></goals></execution></executions>
             </plugin></plugins></pluginManagement></build>
             <profiles><profile><id>native</id><build><plugins><plugin>
              <groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId>
             </plugin></plugins></build></profile></profiles></project>'''
        child = b'''<project><parent><groupId>team</groupId><artifactId>parent</artifactId><version>1</version></parent>
             <artifactId>example-web</artifactId><build><finalName>example-web-exec</finalName>
             <plugins><plugin><groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId>
             </plugin></plugins></build></project>'''
        sources = {'pom.xml': parent, 'web/pom.xml': child}
        maven = validator.Maven(sources.get, lambda _: None)
        self.assertEqual(validator.discover_maven_archive(sources.get, maven, 'pom.xml'),
                         'web/target/example-web-exec.jar')
        sources['.mvn/maven.config'] = b'-Pnative'
        maven = validator.Maven(sources.get, lambda _: None)
        with self.assertRaisesRegex(validator.Unconfirmed, 'profile'):
            validator.discover_maven_archive(sources.get, maven, 'pom.xml')
        del sources['.mvn/maven.config']
        sources['pom.xml'] = parent.replace(b'</modules>', b'<module>other</module></modules>')
        sources['other/pom.xml'] = child
        maven = validator.Maven(sources.get, lambda _: None)
        self.assertIsNone(validator.discover_maven_archive(sources.get, maven, 'pom.xml'))


if __name__ == '__main__':
    unittest.main()
