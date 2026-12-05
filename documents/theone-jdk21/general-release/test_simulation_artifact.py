import hashlib
from pathlib import Path
import shutil
import tempfile
import unittest
from zipfile import ZipFile

from publish_simulation_artifact import promote_product, publish


class SimulationArtifactTest(unittest.TestCase):
    def setUp(self):
        self.fixture = tempfile.TemporaryDirectory()
        self.addCleanup(self.fixture.cleanup)
        self.root = Path(self.fixture.name).resolve()
        self.lock = self.root / 'lock'
        self.spec = {
            'appId': 1508,
            'appName': 'phoenix-product',
            'build': 22,
            'branch': 'refs/heads/release-test-jdk21',
            'commit': '67a7cfc33741204aaf821dc3e1d5a45a8259caf5',
            'resource': '',
            'directory': 'phoenix/phoenix-product',
            'packageVersion': '20261202143041',
            'jar': 'phoenix-product-web-exec.jar',
            'codeVersion': '20261202-143041-1508-release-test-jdk21-qa',
        }
        (self.root / 'sim').mkdir()
        self.source = self.root / 'jdk21-jar/phoenix/phoenix-product/20261202143041'
        self.source.mkdir(parents=True)
        self.build_jar = self.source / self.spec['jar']
        with ZipFile(self.build_jar, 'w') as jar:
            jar.writestr('META-INF/MANIFEST.MF', 'Build-Jdk-Spec: 21\r\n'
                         'Main-Class: org.springframework.boot.loader.launch.JarLauncher\r\n')
        self.sha = hashlib.sha256(self.build_jar.read_bytes()).hexdigest()
        (self.source / 'SHA256SUMS').write_text(self.sha + '  ' + self.spec['jar'] + '\n')
        (self.source / 'READY').write_text(
            'APP_ID=1508\nAPP_NAME=phoenix-product\nBUILD_NUMBER=22\nGIT_REF=refs/heads/release-test-jdk21\n'
            'GIT_COMMIT=' + self.spec['commit'] + '\nTHEONE_RESOURCE_ID=\nPACKAGE_VERSION=20261202143041\n')
        self.folder = self.root / 'sim' / ('phoenix-product' + self.spec['codeVersion'] + '_zoom')

    def test_legacy_layout_and_idempotent_retry(self):
        self.assertEqual(publish(self.root, self.spec, self.lock), self.folder)
        jar = self.folder / 'phoenix-product/phoenix-product-exec.jar'
        self.assertEqual(jar.read_bytes(), self.build_jar.read_bytes())
        self.assertEqual((self.folder / 'SHA256SUMS').read_text(), self.sha + '  phoenix-product-exec.jar\n')
        self.assertIn('CODE_VERSION=' + self.spec['codeVersion'] + '\n', (self.folder / 'READY').read_text())
        original = jar.stat().st_ino
        self.assertEqual(publish(self.root, self.spec, self.lock), self.folder)
        self.assertEqual(jar.stat().st_ino, original)

    def test_bad_digest_does_not_publish(self):
        (self.source / 'SHA256SUMS').write_text('0' * 64 + '  ' + self.spec['jar'] + '\n')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            publish(self.root, self.spec, self.lock)
        self.assertFalse(self.folder.exists())

    def test_same_code_cannot_replace_an_existing_release(self):
        self.folder.mkdir()
        (self.folder / 'legacy.file').write_text('keep')
        with self.assertRaises(ValueError):
            publish(self.root, self.spec, self.lock)
        self.assertEqual((self.folder / 'legacy.file').read_text(), 'keep')

    def test_commit_mismatch_does_not_publish(self):
        with self.assertRaisesRegex(ValueError, 'READY'):
            publish(self.root, dict(self.spec, commit='1' * 40), self.lock)
        self.assertFalse(self.folder.exists())

    def test_simulation_job_identity_is_required_and_preserved(self):
        ready = self.source / 'READY'
        historical = ready.read_text()
        self.spec['jenkinsJob'] = 'JDK_21_Jar_SIMULATION'
        with self.assertRaisesRegex(ValueError, 'READY'):
            publish(self.root, self.spec, self.lock)
        ready.write_text(historical + 'JENKINS_JOB=JDK_21_Jar_TEST\n')
        with self.assertRaisesRegex(ValueError, 'READY'):
            publish(self.root, self.spec, self.lock)
        ready.write_text(historical + 'JENKINS_JOB=JDK_21_Jar_SIMULATION\n')
        self.assertEqual(publish(self.root, self.spec, self.lock), self.folder)
        self.assertIn('JENKINS_JOB=JDK_21_Jar_SIMULATION\n', (self.folder / 'READY').read_text())

    def test_production_promotion_reuses_verified_archive(self):
        publish(self.root, self.spec, self.lock)
        (self.root / 'prod').mkdir()
        args = self.root, '1508', 'phoenix-product', self.spec['codeVersion'], self.lock
        self.assertEqual(promote_product(*args), self.sha)
        target = self.root / 'prod' / self.folder.name
        jar = target / 'phoenix-product/phoenix-product-exec.jar'
        original = jar.stat().st_ino
        self.assertEqual(jar.read_bytes(), self.build_jar.read_bytes())
        self.assertEqual(promote_product(*args), self.sha)
        self.assertEqual(jar.stat().st_ino, original)
        shutil.rmtree(self.folder)
        with self.assertRaisesRegex(ValueError, 'Missing SIMULATION'):
            promote_product(*args)
        self.assertEqual(promote_product(*args, known_digest=self.sha), self.sha)
        jar.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            promote_product(*args, known_digest=self.sha)
        self.assertEqual(jar.read_bytes(), b'changed')

    def test_production_promotion_rejects_source_for_another_app_or_a_modified_jar(self):
        publish(self.root, self.spec, self.lock)
        (self.root / 'prod').mkdir()
        with self.assertRaisesRegex(ValueError, 'version code'):
            promote_product(self.root, '1509', 'phoenix-product', self.spec['codeVersion'], self.lock)
        (self.folder / 'phoenix-product/phoenix-product-exec.jar').write_bytes(b'invalid')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            promote_product(self.root, '1508', 'phoenix-product', self.spec['codeVersion'], self.lock)
        self.assertFalse((self.root / 'prod' / self.folder.name).exists())


if __name__ == '__main__':
    unittest.main()
