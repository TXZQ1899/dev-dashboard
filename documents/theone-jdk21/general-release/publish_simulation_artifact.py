#!/usr/bin/python3
"""Publish one verified JDK 21 build in TheOne's legacy SIMULATION layout."""
import base64
import fcntl
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path('/data/devops/buildpkg')
LOCK = Path('/usr/local/libexec/theone-jdk21/.publish-simulation.lock')
MAX_JAR_SIZE = 1024 * 1024 * 1024
PATTERNS = {
    'appId': r'[1-9][0-9]{0,17}',
    'appName': r'[A-Za-z0-9][A-Za-z0-9_-]{0,79}',
    'build': r'[1-9][0-9]{0,17}',
    'branch': r'refs/(?:heads|tags)/[A-Za-z0-9][A-Za-z0-9._/-]{0,210}',
    'commit': r'[a-f0-9]{40}',
    'resource': r'[0-9]{0,18}',
    'directory': r'[A-Za-z0-9_][A-Za-z0-9_.-]*(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)*',
    'packageVersion': r'[0-9]{14}',
    'jar': r'[A-Za-z0-9_][A-Za-z0-9_.-]*\.jar',
    'codeVersion': r'[0-9]{8}-[0-9]{6}-[1-9][0-9]{0,17}-[A-Za-z0-9_.-]+',
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def checked(spec):
    values = {}
    for key, pattern in PATTERNS.items():
        value = str(spec.get(key, ''))
        require(re.fullmatch(pattern, value) is not None, 'Invalid build receipt field ' + key)
        values[key] = value
    app, stamp, code = (values[k] for k in ('appName', 'packageVersion', 'codeVersion'))
    prefix = stamp[:8] + '-' + stamp[8:] + '-' + values['appId'] + '-'
    require(code.startswith(prefix) and len(app + code + '_zoom') <= 255, 'Invalid simulation version code')
    return values


def file_under(directory, name, max_size):
    path = directory / name
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= max_size,
            'Missing or invalid artifact file ' + name)
    return path


def digest(path):
    checksum = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            checksum.update(block)
    return checksum.hexdigest()


def verify_manifest(path):
    with ZipFile(str(path)) as jar:
        info = jar.getinfo('META-INF/MANIFEST.MF')
        require(info.file_size <= 65536, 'Unexpected JAR manifest size')
        manifest = jar.read(info).decode('utf-8')
    require(re.search(r'^Build-Jdk-Spec: 21\r?$', manifest, re.M), 'The JAR build JDK must be 21')
    require(re.search(r'^Main-Class: org\.springframework\.boot\.loader(?:\.launch)?\.'
                      r'(?:JarLauncher|PropertiesLauncher)\r?$', manifest, re.M),
            'The registered JAR must be a Spring Boot executable')


def publish(root, spec, lock):
    s = checked(spec)
    app, code = s['appName'], s['codeVersion']
    source = root / 'jdk21-jar' / s['directory'] / s['packageVersion']
    require(source.is_dir() and source.resolve() == source, 'Invalid JDK 21 release directory')
    repo_jar = file_under(source, s['jar'], MAX_JAR_SIZE)
    required = {
        'APP_ID': s['appId'], 'APP_NAME': app, 'BUILD_NUMBER': s['build'], 'GIT_REF': s['branch'],
        'GIT_COMMIT': s['commit'], 'THEONE_RESOURCE_ID': s['resource'], 'PACKAGE_VERSION': s['packageVersion'],
    }
    job = spec.get('jenkinsJob', 'JDK_21_Jar')
    require(job in ('JDK_21_Jar', 'JDK_21_Jar_SIMULATION'), 'Invalid Jenkins job for the simulation release')
    if job != 'JDK_21_Jar':
        required['JENKINS_JOB'] = job
    ready_lines = file_under(source, 'READY', 4096).read_text().splitlines()
    require(all([line for line in ready_lines if line.startswith(key + '=')] == [key + '=' + val]
                for key, val in required.items()),
            'Jenkins READY does not match the selected release')
    checksum = file_under(source, 'SHA256SUMS', 4096).read_text().split()
    require(len(checksum) == 2 and re.fullmatch(r'[a-f0-9]{64}', checksum[0]) and checksum[1] == s['jar'],
            'Invalid Jenkins SHA256SUMS')
    destination_root = root / 'sim'
    require(destination_root.is_dir() and destination_root.resolve() == destination_root,
            'Invalid SIMULATION repository directory')
    folder = destination_root / (app + code + '_zoom')
    jar_name = app + '-exec.jar'
    published_ready = ''.join(key + '=' + val + '\n' for key, val in
                              sorted(dict(required, CODE_VERSION=code).items()))
    published_checksum = checksum[0] + '  ' + jar_name + '\n'

    with lock.open('a') as mutex:
        fcntl.flock(mutex, fcntl.LOCK_EX)
        if folder.exists() or folder.is_symlink():
            require(folder.is_dir() and folder.resolve() == folder and (folder / app).resolve() == folder / app,
                    'Invalid existing simulation version directory')
            require(file_under(folder, 'READY', 4096).read_text() == published_ready
                    and file_under(folder, 'SHA256SUMS', 4096).read_text() == published_checksum
                    and digest(file_under(folder / app, jar_name, MAX_JAR_SIZE)) == checksum[0],
                    'Simulation code version conflicts with an existing artifact')
            return folder
        with tempfile.TemporaryDirectory(dir=str(destination_root), prefix='.jdk21-sim-publish-') as tmp:
            staged = Path(tmp) / 'release'
            (staged / app).mkdir(parents=True)
            jar = staged / app / jar_name
            shutil.copyfile(str(repo_jar), str(jar))
            require(digest(jar) == checksum[0], 'JAR SHA-256 mismatch')
            verify_manifest(jar)
            (staged / 'SHA256SUMS').write_text(published_checksum)
            (staged / 'READY').write_text(published_ready)
            for path in (staged, staged / app):
                path.chmod(0o755)
            for path in (jar, staged / 'SHA256SUMS', staged / 'READY'):
                path.chmod(0o644)
            staged.rename(folder)
    return folder


def verify_release(folder, app_id, app, code):
    require(folder.is_dir() and folder.resolve() == folder, 'Invalid release directory')
    ready = file_under(folder, 'READY', 4096).read_text().splitlines()
    for key, value in (('APP_ID', app_id), ('APP_NAME', app), ('CODE_VERSION', code)):
        require([line for line in ready if line.startswith(key + '=')] == [key + '=' + value],
                'Release READY does not match ' + key)
    jar_name = app + '-exec.jar'
    checksum = file_under(folder, 'SHA256SUMS', 4096).read_text().split()
    require(len(checksum) == 2 and re.fullmatch(r'[a-f0-9]{64}', checksum[0]) and checksum[1] == jar_name,
            'Invalid release SHA256SUMS')
    require((folder / app).resolve() == folder / app, 'Invalid application directory')
    jar = file_under(folder / app, jar_name, MAX_JAR_SIZE)
    require(digest(jar) == checksum[0], 'Release JAR SHA-256 mismatch')
    verify_manifest(jar)
    return checksum[0]


def promote_product(root, app_id, app, code, lock, known_digest=None):
    for field, value in (('appId', app_id), ('appName', app), ('codeVersion', code)):
        require(re.fullmatch(PATTERNS[field], value), 'Invalid ' + field)
    name = app + code + '_zoom'
    require(code.split('-', 3)[2] == app_id and len(name) <= 255, 'Invalid production version code')
    simulation = root / 'sim'
    production = root / 'prod'
    require(all(path.is_dir() and path.resolve() == path for path in (simulation, production)),
            'Invalid production or simulation repository')
    require(known_digest is None or re.fullmatch(r'[a-f0-9]{64}', known_digest), 'Invalid registered SHA-256')

    with lock.open('a') as mutex:
        fcntl.flock(mutex, fcntl.LOCK_EX)
        source, destination = simulation / name, production / name
        if source.exists() or source.is_symlink():
            expected = verify_release(source, app_id, app, code)
            require(known_digest is None or expected == known_digest, 'SIMULATION differs from registered SHA-256')
        else:
            require(known_digest is not None, 'Missing SIMULATION release for initial production promotion')
            expected = known_digest
        if destination.exists() or destination.is_symlink():
            require(verify_release(destination, app_id, app, code) == expected,
                    'The production version already names a different artifact')
            return expected
        with tempfile.TemporaryDirectory(dir=str(production), prefix='.jdk21-prod-publish-') as tmp:
            stage = Path(tmp) / 'release'
            (stage / app).mkdir(parents=True)
            for file in ('READY', 'SHA256SUMS', app + '/' + app + '-exec.jar'):
                target = stage / file
                shutil.copyfile(str(source / file), str(target))
                target.chmod(0o644)
            require(verify_release(stage, app_id, app, code) == expected, 'Production copy did not verify')
            stage.chmod(0o755)
            (stage / app).chmod(0o755)
            stage.rename(destination)
        return expected


def main():
    if len(sys.argv) in (5, 6) and sys.argv[1] == 'promote-product':
        known_digest = sys.argv[5] if len(sys.argv) == 6 else None
        checksum = promote_product(ROOT, sys.argv[2], sys.argv[3], sys.argv[4], LOCK, known_digest)
        print('JDK21_PRODUCT_ARTIFACT ' + checksum)
        return
    require(len(sys.argv) == 2 and len(sys.argv[1]) <= 4096, 'Invalid publish request')
    spec = json.loads(base64.urlsafe_b64decode(sys.argv[1].encode('ascii')).decode('utf-8'))
    folder = publish(ROOT, spec, LOCK)
    print('JDK21_SIMULATION_ARTIFACT ' + str(folder))


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, KeyError) as exc:
        print(str(exc), file=sys.stderr)
        sys.exit(1)
