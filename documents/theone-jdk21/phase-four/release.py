"""Shared release metadata for the phoenix-order TEST deployment."""
import hashlib
import json
import re
import stat
from pathlib import Path

APP = 1532
CONFIG = 18557
SCENE = 283
RESOURCE_TYPE = 167
BUILD_RESOURCE = 38516
ARTIFACT = 'phoenix-order-web-exec.jar'
REF = 'refs/heads/release-test-jdk21'
RUN_PATTERN = r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}'
STEPS = (
    (1, 'install'),
    (8, 'install-flume'),
    (19, 'configure-anchor'),
    (5, 'update-configuration'),
    (20, 'rsync-center'),
    (11, 'deploy'),
    (18, 'sync-status'),
    (25, 'pull-out'),
    (4, 'stop'),
    (3, 'start'),
    (24, 'push-in'),
)


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def protected_file(path):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_uid == 0
            and not info.st_mode & 0o022, 'Expected a root-owned protected file')
    return path


def load_json(path):
    return json.loads(protected_file(path).read_text())


def digest(path):
    checksum = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            checksum.update(block)
    return checksum.hexdigest()


def validate_receipt(receipt, run):
    expected = {
        'runId': run, 'appId': APP, 'configId': CONFIG, 'resourceId': BUILD_RESOURCE,
        'gitRef': REF, 'job': 'JDK_21_Jar', 'artifact': ARTIFACT, 'status': 'READY',
        'buildResult': 'SUCCESS', 'repositoryVerification': 'VERIFIED_LOCAL',
        'verificationHost': '10.179.2.153', 'buildJdkSpec': 21, 'mainClassMajor': 65,
        'jenkinsArchive': 'phoenix-order/phoenix-order-web/target/' + ARTIFACT,
    }
    require(re.fullmatch(RUN_PATTERN, run), 'Invalid build run ID')
    require(all(receipt.get(key) == value for key, value in expected.items()),
            'The build and local verification receipt do not match phoenix-order TEST')
    for key in ('buildNumber', 'queueId', 'size'):
        require(type(receipt.get(key)) is int and receipt[key] > 0, 'Invalid ' + key)
    require(re.fullmatch(r'[0-9a-f]{40}', receipt.get('commit', '')), 'Invalid commit')
    require(re.fullmatch(r'[0-9a-f]{64}', receipt.get('sha256', '')), 'Invalid digest')
    require(re.fullmatch(r'4\.[0-9]+\.[0-9]+', receipt.get('springBoot', '')),
            'Expected Spring Boot 4')
    version = 'jenkins-{}-{}'.format(receipt['buildNumber'], receipt['commit'][:12])
    require(receipt.get('version') == version, 'Release version does not match build and commit')
    return version
