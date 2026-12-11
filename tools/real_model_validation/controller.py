"""Strict harness integration; local managed Survey runtime admission."""
import argparse
import contextlib
import fcntl
import hashlib
import json
import io
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile
import uuid
import time
import shlex
import socket
import stat


class Rejected(ValueError):
    pass


def require(condition, message):
    if not condition:
        raise Rejected(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def encode(value):
    return (json.dumps(value, indent=2, sort_keys=True, allow_nan=False) + "\n").encode()


def decode(text):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            require(key not in result, "Duplicate JSON key")
            result[key] = value
        return result
    return json.loads(text, object_pairs_hook=unique,
                      parse_constant=lambda value: require(False, 'Nonfinite JSON value: ' + value))


def load(path):
    return decode(Path(path).read_text())


def keys(value, expected):
    require(isinstance(value, dict) and set(value) == set(expected.split()),
            "Unexpected or missing manifest fields")


def integer(value, lower, upper):
    return type(value) is int and lower <= value <= upper


def artifact_identity(artifact, with_path=False):
    keys(artifact, "sha256 path" if with_path else "sha256")
    require(isinstance(artifact['sha256'], str) and re.fullmatch('[0-9a-f]{64}', artifact['sha256']),
            "SHA256 identity required")


def validate(m):
    require(isinstance(m, dict), 'Manifest must be an object')
    keys({k: v for k, v in m.items() if k != 'device_authorization'},
         "version run_id serial approved package expected_source_commit artifacts arms budget timeout_seconds retries")
    if 'device_authorization' in m:
        auth = m['device_authorization']
        keys(auth, "dedicated_device serial device_id mode")
        require(type(auth['dedicated_device']) is bool and auth['serial'] == m['serial'] and
                isinstance(auth['device_id'], str) and bool(auth['device_id']) and
                auth['mode'] in ('bootstrap', 'reentry'), 'Invalid operator authorization')
    require(type(m['version']) is int and m['version'] in (1, 2), "Unsupported version")
    for key in ('run_id', 'serial'):
        require(isinstance(m[key], str) and re.fullmatch(r'[A-Za-z0-9_.:-]{1,100}', m[key]),
                "Explicit safe run_id and ADB serial required")
    require(type(m['approved']) is bool, "approved must be boolean")
    require(m['package'] == 'com.negi.survey.local.issue98', "Only existing strict test package supported")
    require(isinstance(m['expected_source_commit'], str) and
            re.fullmatch('[0-9a-f]{40}', m['expected_source_commit']), 'Expected source commit required')
    keys(m['artifacts'], "model")
    artifact_identity(m['artifacts']['model'], with_path=True)
    require(isinstance(m['artifacts']['model']['path'], str) and
            re.fullmatch(r'files/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_.-]+', m['artifacts']['model']['path']) and
            '..' not in m['artifacts']['model']['path'], "Unsafe model path")
    require(integer(m['timeout_seconds'], 1, 900), "Timeout must be bounded")
    require(type(m['retries']) is int and m['retries'] == 0, "Retries prohibited")
    keys(m['budget'], "eval followup")
    require(integer(m['budget']['eval'], 1, 10) and integer(m['budget']['followup'], 0, 8),
            "Absolute budget exceeded")
    require(isinstance(m['arms'], list) and 1 <= len(m['arms']) <= 2, "Bounded arms required")
    totals = {'eval': 0, 'followup': 0}
    names = set()
    for arm in m['arms']:
        keys(arm, "name eval_temperature followup_temperature fixtures artifacts" +
             (" fixture_order" if m['version'] == 2 else ""))
        require(arm['name'] in ('A0', 'A2') and arm['name'] not in names, "Invalid/duplicate arm")
        names.add(arm['name'])
        keys(arm['artifacts'], "apk test_apk config")
        for role, artifact in arm['artifacts'].items():
            artifact_identity(artifact, with_path=role == 'config')
        config_path = arm['artifacts']['config']['path']
        require(isinstance(config_path, str) and
                re.fullmatch(r'assets/[A-Za-z0-9_/-]+\.yaml', config_path), 'Unsafe config asset path')
        for key in ('eval_temperature', 'followup_temperature'):
            value = arm[key]
            require(type(value) in (int, float) and math.isfinite(value) and 0 <= value <= 2,
                    "Invalid temperature")
        keys(arm['fixtures'], "PARTIAL UNHELPFUL COMPLETE")
        for category, count in arm['fixtures'].items():
            require(integer(count, 0, 10), "Invalid fixture count")
            totals['eval'] += count
            if category != 'COMPLETE':
                totals['followup'] += count
        if m['version'] == 2:
            order = arm['fixture_order']
            require(isinstance(order, list) and len(order) == sum(arm['fixtures'].values()) and
                    all(isinstance(category, str) and category in arm['fixtures'] for category in order) and
                    all(order.count(category) == count for category, count in arm['fixtures'].items()),
                    'Explicit fixture order must match fixture counts')
    require(0 < totals['eval'] <= m['budget']['eval'] and totals['followup'] <= m['budget']['followup'],
            "Planned fixture calls exceed budget")
    return totals


STATE_ROOT = Path.home() / '.local/state/survey2026-real-model'
REPO_ROOT = Path(__file__).resolve().parents[2]
_HELD_LOCKS = {}
LOCAL_ASSUMPTIONS = ['single-administrator', 'single-host', 'dedicated-test-device',
                     'no-out-of-band-Survey-or-runtime-starts', 'preserve-host-history']


@contextlib.contextmanager
def device_lock(serial, root):
    private_directory(root, exist_ok=True)
    key = digest(serial.encode())
    lock_path = root / (key + '.lock')
    fd = os.open(lock_path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'r+b') as handle:
        info = os.fstat(handle.fileno())
        require(stat.S_ISREG(info.st_mode) and info.st_uid == os.getuid() and
                not info.st_mode & 0o077, 'Existing device lock is not private')
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as exc:
            raise Rejected('Concurrent device controller') from exc
        try:
            _HELD_LOCKS[str(root.resolve() / key)] = handle
            yield root / (key + '.unsafe.json')
        finally:
            _HELD_LOCKS.pop(str(root.resolve() / key), None)
            fcntl.flock(handle, fcntl.LOCK_UN)


def save(path, data):
    # The mode applies atomically at creation, including receipts and registration records.
    path = Path(path)
    private_owned(path.parent, directory=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'wb') as handle:
        handle.write(data)
        handle.flush()
        os.fsync(handle.fileno())
    directory = os.open(path.parent, os.O_RDONLY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)


def private_directory(path, exist_ok=False):
    """Create only missing controller-owned directories; never chmod existing paths."""
    path = Path(path)
    if not path.parent.exists():
        private_directory(path.parent, exist_ok=True)
    try:
        path.mkdir(mode=0o700)
    except FileExistsError:
        if not exist_ok:
            raise
    private_owned(path, directory=True)


class Evidence:
    def __init__(self, path, manifest):
        self.path = Path(path)
        private_directory(self.path)
        save(self.path / 'manifest.json', encode(manifest))
        save(self.path / 'source.json', encode({'expected_source_commit': manifest['expected_source_commit'],
                                                'verification': 'DECLARED_ONLY'}))
        self.commands = []
        self.launches = 0
        self.admitted = False
        self.completed = []
        self.admission = None
        self.before = None
        self.state = None

    def adb(self, manifest, *args, binary=False, instrument=False, optional=False):
        # exec-out's raw exec service does not provide reliable remote exit status.
        # Use shell v2 without a PTY: quote the remote command once, preserving sh -c's script.
        scripted = len(args) == 6 and args[0] == 'exec-out' and args[3:5] == ('sh', '-c')
        if scripted:
            args = ('shell', '-T', shlex.join(args[1:]))
        argv = ['adb', '-s', manifest['serial'], *args]
        number = len(self.commands)
        self.commands.append(argv)
        save(self.path / f'{number}.command.json', encode(argv))
        try:
            result = subprocess.run(argv, capture_output=True,
                                    timeout=manifest['timeout_seconds'] if instrument else min(30, manifest['timeout_seconds']),
                                    check=False)
        except subprocess.TimeoutExpired as exc:
            save(self.path / f'{number}.stdout', exc.stdout or b'')
            save(self.path / f'{number}.stderr', exc.stderr or b'')
            raise Rejected('ADB timeout; host termination proves no native cleanup') from exc
        save(self.path / f'{number}.stdout', result.stdout)
        save(self.path / f'{number}.stderr', result.stderr)
        save(self.path / f'{number}.returncode.json', encode(result.returncode))
        if scripted and result.returncode in (0, 44):
            require(not result.stderr and not re.search(
                rb'(?m)^\s*(?:/system/bin/)?(?:sh|run-as|cat|test):', result.stdout),
                'Ambiguous shell diagnostic output; remote success/absence is unconfirmed')
        if optional and result.returncode == 44:
            require(not result.stdout and not result.stderr, 'Ambiguous missing diagnostic')
            return None
        require(result.returncode == 0, 'Instrumentation failed' if instrument else
                'ADB read failed (rc=' + str(result.returncode) + '): ' + ' '.join(argv[3:]))
        return result.stdout if binary else result.stdout.decode('utf-8', errors='strict')

    def finish(self, reason, planned, arm='A0', diagnostics='FAILED', success=False):
        save(self.path / 'verdict.json', encode({
            'verdict': 'SAFE_COMPLETION' if success else 'BLOCKED', 'reason': reason, 'planned_calls': planned,
            'instrumentation_launches': self.launches,
            'observed_requests': sum_counts(self.completed) if success else None,
            'native_cleanup': 'HARNESS_CONFIRMED' if success else 'UNVERIFIED',
            'diagnostics': diagnostics, 'ownership': 'ADMITTED' if self.admitted else 'UNKNOWN',
            'gpu_isolation': 'UNVERIFIED', 'arm': arm,
            'operating_assumptions': self.admission.get('operating_assumptions', []) if self.admission else [],
            'operator_confirmations': self.admission.get('operator_confirmations', {}) if self.admission else {},
            'observed_facts': self.admission.get('observed_facts', {}) if self.admission else {},
            'operator_authorization': self.admission.get('operator_authorization', {}) if self.admission else {},
            'reservation_status': ('DURABLY_BLOCKED' if self.state and self.state.exists() else
                                   'VERIFIED_COMPLETE' if success else 'NO_RUNTIME_MUTATION'),
        }))
        save(self.path / 'checksums.json', encode({
            p.name: digest(p.read_bytes()) for p in sorted(self.path.iterdir())
        }))


def probe(m, evidence, arm):
    require(evidence.adb(m, 'get-state').strip() == 'device', 'Device not ready')
    processes = evidence.adb(m, 'shell', 'ps', '-A', '-o', 'NAME')
    require(not any('com.negi.survey' in p for p in processes.splitlines()),
            'Active Survey process: ordinary or unknown ownership')
    for role, package in [('apk', m['package']), ('test_apk', m['package'] + '.test')]:
        paths = evidence.adb(m, 'shell', 'pm', 'path', package).splitlines()
        require(len(paths) == 1 and re.fullmatch(r'package:/data/app/[A-Za-z0-9_./=+~-]+\.apk', paths[0]),
                'Missing/split/unknown APK identity')
        content = evidence.adb(m, 'exec-out', 'cat', paths[0][8:], binary=True)
        require(digest(content) == arm['artifacts'][role]['sha256'], 'Artifact mismatch: ' + role)
        if role == 'apk':
            config = arm['artifacts']['config']
            with zipfile.ZipFile(io.BytesIO(content)) as apk:
                require(apk.namelist().count(config['path']) == 1, 'Missing/duplicate configuration asset')
                require(digest(apk.read(config['path'])) == config['sha256'], 'Artifact mismatch: config')
    output = evidence.adb(m, 'shell', 'run-as', m['package'], 'sha256sum', m['artifacts']['model']['path'])
    require(output.split()[0] == m['artifacts']['model']['sha256'], 'Artifact mismatch: model')
    return evidence.adb(m, 'exec-out', 'run-as', m['package'], 'sh', '-c',
                        'test -r files && test -x files || exit 45; '
                        'test ! -L files/issue98-runtime.txt || exit 45; '
                        'if test -e files/issue98-runtime.txt; then cat files/issue98-runtime.txt; else exit 44; fi',
                        optional=True)
    # Read-only diagnostics do not establish ownership, GPU isolation or cleanup.


EXECUTION_BLOCKER = ('Managed Survey runtime admission requires private device registration, '
                     'verified connected identity, lifecycle evidence and a captured local build record. '
                     'Hardware-wide GPU exclusivity is outside this contract.')


HARNESS_FILES = (
    'app/src/testShared/kotlin/com/negi/survey/StrictHarnessSession.kt',
    'app/src/testShared/kotlin/com/negi/survey/StrictInfrastructureTest.kt',
    'app/src/androidTest/java/com/negi/survey/screens/RealLiteRtAiFollowupFlowInstrumentationTest.kt',
    'app/src/androidTest/java/com/negi/survey/vm/AiViewModelSurveyBaseTest.kt',
)


def build_binding(m, arm):
    root = REPO_ROOT
    return {'source_baseline': m['expected_source_commit'],
            'local_harness': {name: digest((root / name).read_bytes()) for name in HARNESS_FILES},
            'artifacts': {**arm['artifacts'], **m['artifacts']}}


def file_hash(path):
    with Path(path).open('rb') as handle:
        h = hashlib.sha256()
        for chunk in iter(lambda: handle.read(1024 * 1024), b''):
            h.update(chunk)
        return h.hexdigest()


def private_owned(path, directory=False):
    path = Path(path)
    require(not path.is_symlink() and (path.is_dir() if directory else path.is_file()),
            'Missing/unsafe local record: ' + str(path))
    info = path.stat()
    require(info.st_uid == os.getuid() and not info.st_mode & 0o077,
            'Local records must be private to their owner: ' + str(path))


def source_snapshot(root= None):
    root = root or REPO_ROOT
    def git(*args):
        result = subprocess.run(['git', '-C', str(root), *args], capture_output=True, timeout=30, check=True)
        return result.stdout
    paths = set(filter(None, git('ls-files', '--cached', '--others', '--exclude-standard', '-z').decode().split('\0')))
    # Ignored assets/local tool configuration can still affect actual builds.
    for tree in ('app/src', 'nativelib/src', 'gradle'):
        paths.update(str(p.relative_to(root)) for p in (root / tree).rglob('*') if p.is_file())
    if (root / 'local.properties').exists(): paths.add('local.properties')
    inputs = {}
    for name in sorted(paths):
        path = root / name
        if path.is_dir():
            # Submodule inputs are also captured; dirty/untracked native inputs cannot hide behind a gitlink.
            nested = source_snapshot(path)
            inputs[name + '/@HEAD'] = nested['baseline']
            inputs.update({name + '/' + k: v for k, v in nested['files'].items()})
        else:
            require(not path.is_symlink() and path.is_file(), 'Unsupported/missing source input: ' + name)
            inputs[name] = file_hash(path)
    return {'baseline': git('rev-parse', 'HEAD').decode().strip(), 'files': inputs}


BUILD_COMMAND = ['./gradlew', ':app:assembleDebug', ':app:assembleDebugAndroidTest',
                 '--offline', '--no-daemon', '--rerun-tasks', '-PskipModelDownload=true',
                 '-Pdebug.embedSecrets=false', '-Prelease.allowSecrets=false',
                 '-Papp.applicationIdSuffix=.local.issue98',
                 '-x', ':app:checkSubmodule', '-x', ':app:verifySwahiliAsrModel']


def record_build(m, arm, output, model):
    """Explicit host-build workflow. Never called by plan/preflight/run or this task's validation."""
    validate(m)
    require(m['version'] == 2, 'Legacy manifests are read-only; use a new v2 manifest')
    output = Path(output).resolve()
    require(not output.is_relative_to(REPO_ROOT), 'Build records must be outside the source checkout')
    private_directory(output)
    before = source_snapshot()
    require(before['baseline'] == m['expected_source_commit'], 'Build source baseline mismatch')
    model_digest = file_hash(model)
    save(output / 'inputs-before.json', encode(before))
    save(output / 'command.json', encode(BUILD_COMMAND))
    started = time.time_ns()
    result = subprocess.run(BUILD_COMMAND, cwd=REPO_ROOT, capture_output=True, check=False)
    save(output / 'stdout', result.stdout)
    save(output / 'stderr', result.stderr)
    save(output / 'returncode.json', encode(result.returncode))
    require(result.returncode == 0, 'Build failed; no trusted record produced')
    after = source_snapshot()
    save(output / 'inputs-after.json', encode(after))
    require(before == after and file_hash(model) == model_digest, 'Build inputs changed during invocation')
    binding = build_binding(m, arm)
    binding['artifacts'] = {**arm['artifacts'], **m['artifacts']}
    binding = json.loads(encode(binding))
    for role, name in [('apk', 'app/build/outputs/apk/debug/app-debug.apk'),
                       ('test_apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')]:
        path = REPO_ROOT / name
        require(path.is_file() and not path.is_symlink() and path.stat().st_mtime_ns >= started,
                'Missing/stale build output: ' + name)
        data = path.read_bytes()
        save(output / (role + '.apk'), data)
        binding['artifacts'][role]['sha256'] = digest(data)
    config = binding['artifacts']['config']
    with zipfile.ZipFile(output / 'apk.apk') as apk:
        require(apk.namelist().count(config['path']) == 1, 'Missing/duplicate built config')
        config['sha256'] = digest(apk.read(config['path']))
    require(before['files'].get('app/src/main/' + config['path']) == config['sha256'],
            'Built config differs from captured main asset input')
    binding['artifacts']['model']['sha256'] = model_digest
    save(output / 'record.json', encode({'binding': binding, 'source_root': str(REPO_ROOT),
                                       'model_input': str(Path(model).resolve()), 'started_ns': started,
                                       'host': socket.gethostname(), 'uid': os.getuid(),
                                       'environment': {k: os.environ.get(k) for k in
                                           ('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME')}}))
    return binding


def verify_local_build(m, arm, record_path):
    path = Path(record_path)
    private_owned(path.parent, directory=True)
    for name in ('record.json', 'command.json', 'inputs-before.json', 'inputs-after.json',
                 'returncode.json', 'stdout', 'stderr', 'apk.apk', 'test_apk.apk'):
        private_owned(path.parent / name)
    record = load(path)
    require(record.get('host') == socket.gethostname() and record.get('uid') == os.getuid(),
            'Build record is outside the trusted local host/account')
    require(path.name == 'record.json' and load(path.parent / 'command.json') == BUILD_COMMAND and
            load(path.parent / 'returncode.json') == 0, 'Unverified local build invocation')
    inputs = load(path.parent / 'inputs-before.json')
    require(inputs == load(path.parent / 'inputs-after.json') == source_snapshot() and
            inputs['baseline'] == m['expected_source_commit'] and
            record['source_root'] == str(REPO_ROOT), 'Local build inputs/baseline changed')
    expected = build_binding(m, arm)
    require(record['binding'] == expected, 'Local build provenance binding mismatch')
    for role in ('apk', 'test_apk'):
        require(file_hash(path.parent / (role + '.apk')) == expected['artifacts'][role]['sha256'],
                'Retained build APK mismatch: ' + role)
    config = expected['artifacts']['config']
    with zipfile.ZipFile(path.parent / 'apk.apk') as apk:
        require(apk.namelist().count(config['path']) == 1 and
                digest(apk.read(config['path'])) == config['sha256'] ==
                inputs['files'].get('app/src/main/' + config['path']), 'Local build config mismatch')
    require(file_hash(record['model_input']) == expected['artifacts']['model']['sha256'],
            'Local build model input changed')
    return {'record': str(path.resolve()), 'record_sha256': file_hash(path), 'input_snapshot_sha256': digest(encode(inputs))}


def device_admission_evidence(m, arm, evidence):
    """Local observations plus explicit operational assumptions; no hardware-wide exclusion or attestation."""
    root, key = evidence.state.parent, digest(m['serial'].encode())
    handle = _HELD_LOCKS.get(str(root.resolve() / key))
    require(handle is not None and not handle.closed and
            os.fstat(handle.fileno()).st_ino == (root / (key + '.lock')).stat().st_ino,
            'Managed admission requires the original per-device lock to remain held')
    private_owned(root, directory=True)
    registration_path = root / (key + '.registration.json')
    private_owned(registration_path)
    registration = load(registration_path)
    require(registration.get('host') == socket.gethostname() and registration.get('uid') == os.getuid() and
            registration.get('state_root') == str(root.resolve()) and registration.get('serial') == m['serial'],
            'Device registration belongs to another host/account/state root')
    require(registration.get('operator') and registration.get('assumptions') == LOCAL_ASSUMPTIONS,
            'Missing explicit single-administrator/single-host operating boundary')
    qualified_claims = []
    archive = registration.get('qualification_archive')
    if archive:
        archive = Path(archive)
        private_owned(archive.parent, directory=True)
        private_owned(archive)
        archived = load(archive)
        require(isinstance(archived, dict) and bool(archived), 'Empty qualification archive')
        for name, expected in archived.items():
            require(Path(name).name == name and name != archive.name, 'Unsafe qualification archive entry')
            private_owned(archive.parent / name)
            require(file_hash(archive.parent / name) == expected, 'Qualification archive changed')
            if name.endswith('.claim.json') and (root / name).is_file():
                require(file_hash(root / name) == expected, 'Preserved replay claim changed')
                qualified_claims.append(name)
    confirmations = registration.get('initial_confirmation', {})
    require(all(confirmations.get(k) is True for k in ('respondent_data_protected', 'pending_uploads_protected',
                                                       'safe_initial_Survey_state')),
            'Initial respondent/upload/runtime protection confirmation is missing')
    serial = evidence.adb(m, 'get-serialno').strip()
    device_id = evidence.adb(m, 'shell', 'getprop', 'ro.serialno').strip()
    boot_id = evidence.adb(m, 'exec-out', 'cat', '/proc/sys/kernel/random/boot_id').strip()
    require(serial == m['serial'] and device_id == registration.get('device_id') ==
            m['device_authorization']['device_id'] and device_id.lower() not in ('', 'unknown', 'null', 'none', '0') and
            serial.lower() not in ('unknown', 'null', 'none', '0'), 'Connected device identity mismatch')
    require(re.fullmatch(r'[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}', boot_id) and
            boot_id != '00000000-0000-0000-0000-000000000000' and boot_id == registration.get('boot_id'),
            'Device boot changed or boot identity unavailable; operator requalification required')
    install = {}
    for package_name in (m['package'], m['package'] + '.test'):
        package = evidence.adb(m, 'shell', 'dumpsys', 'package', package_name)
        install[package_name] = {}
        for field in ('firstInstallTime', 'lastUpdateTime'):
            values = re.findall(r'^\s*' + field + r'=(\S.*)$', package, re.MULTILINE)
            require(len(values) == 1, 'Package install diagnostic unavailable/ambiguous: ' + package_name + ' ' + field)
            install[package_name][field] = values[0].strip()
    require(install == registration.get('install_identity'), 'Package installation changed; requalification required')
    processes = evidence.adb(m, 'shell', 'ps', '-A', '-o', 'NAME')
    require(processes.splitlines() and processes.splitlines()[0].strip() == 'NAME', 'Survey process diagnostic unsupported')
    require(not any('com.negi.survey' in p for p in processes.splitlines()[1:]), 'Competing/ordinary Survey process active')
    require(not evidence.state.exists(), 'Unresolved runtime state blocks managed admission')
    provenance = verify_local_build(m, arm, registration.get('build_records', {}).get(arm['name'], ''))
    receipts = list(root.glob(key + '.*.started.json'))
    history, last = 'PRISTINE', None
    if receipts:
        history = 'COMPLETE'
        match = re.search(r'runId=([a-f0-9]{32}) REUSED terminal-cleanup CONFIRMED\s*$', evidence.before or '')
        require(match is not None, 'Unknown runtime ownership: fresh scoped cleanup is missing')
        last = match[1]
    else:
        require(evidence.before in (None, ''), 'Unknown runtime ownership: non-pristine initial journal')
    return {
        'serial': serial, 'device_id': device_id, 'boot_id': boot_id,
        'manifest_sha256': digest(encode(m)), 'arm': arm['name'],
        'managed_runtime_reservation': True, 'retain_on_uncertainty': True,
        'reservation_id': str(os.fstat(handle.fileno()).st_ino),
        'operator_confirmations': confirmations, 'operating_assumptions': LOCAL_ASSUMPTIONS,
        'operator_authorization': {'operator': registration['operator'], 'registration': str(registration_path),
                                   'registration_sha256': file_hash(registration_path),
                                   'qualification_archive': str(archive) if archive else None},
        'qualified_prior_claims': qualified_claims,
        'observed_facts': {'serial': serial, 'device_id': device_id, 'boot_id': boot_id,
                           'install_identity': install, 'Survey_processes': [], 'host_lock_held': True},
        'runtime_basis': 'initial_operator_qualification' if not receipts else 'prior_harness_cleanup',
        'valid_until': time.time() + m['timeout_seconds'] + 600,
        'build_provenance': build_binding(m, arm), 'local_build_record': provenance,
        'runtime_sha256': digest(evidence.before.encode()) if evidence.before is not None else None,
        'history': history, 'last_run_id': last, 'initial_state_operator_confirmed': not receipts,
    }


def admit_device(m, arm, evidence):
    auth = m.get('device_authorization', {})
    require(auth.get('dedicated_device') is True and auth.get('serial') == m['serial'],
            'Explicit dedicated-device operator authorization required')
    state = evidence.state
    key = digest(m['serial'].encode())
    starts = list(state.parent.glob(key + '.*.started.json'))
    finishes = list(state.parent.glob(key + '.*.completed.json'))
    require(all(Path(str(p).replace('.completed.json', '.started.json')).is_file() for p in finishes) and
            all(Path(str(p).replace('.started.json', '.completed.json')).is_file() for p in starts),
            'Interrupted execution history blocks admission even if unsafe state/logs were deleted')
    proof = device_admission_evidence(m, arm, evidence)
    require(isinstance(proof, dict), EXECUTION_BLOCKER)
    require(proof.get('serial') == m['serial'] and proof.get('device_id') == auth['device_id'] and
            isinstance(proof.get('boot_id'), str) and bool(proof['boot_id']), 'Unknown/mismatched device identity')
    require(proof.get('manifest_sha256') == digest(encode(m)) and proof.get('arm') == arm['name'],
            'Reservation is not bound to this execution')
    require(proof.get('managed_runtime_reservation') is True and proof.get('retain_on_uncertainty') is True and
            isinstance(proof.get('reservation_id'), str) and bool(proof['reservation_id']),
            'Unverified managed Survey runtime reservation')
    require(proof.get('operating_assumptions') == LOCAL_ASSUMPTIONS and
            all(proof.get('operator_confirmations', {}).get(k) is True for k in
                ('respondent_data_protected', 'pending_uploads_protected', 'safe_initial_Survey_state')) and
            proof.get('runtime_basis') in ('initial_operator_qualification', 'prior_harness_cleanup'),
            'Missing managed operating assumptions, protection confirmation or runtime basis')
    require(type(proof.get('valid_until')) in (int, float) and math.isfinite(proof['valid_until']) and
            proof['valid_until'] > time.time() + m['timeout_seconds'] + 120, 'Admission evidence expired')
    expected = build_binding(m, arm)
    require(proof.get('build_provenance') == expected, 'Unverified build provenance or artifact/harness mismatch')
    before = evidence.before
    require('runtime_sha256' in proof and
            proof['runtime_sha256'] == (digest(before.encode()) if before is not None else None),
            'Admission evidence does not attest current runtime journal')
    if proof.get('history') == 'PRISTINE':
        claims = [load(p) for p in state.parent.glob('*.claim.json')
                  if p.name not in proof.get('qualified_prior_claims', [])]
        require(auth.get('mode') == 'bootstrap' and not starts and before in (None, '') and
                not any(load(Path(c['evidence']) / 'manifest.json')['serial'] == m['serial'] for c in claims) and
                proof.get('initial_state_operator_confirmed') is True,
                'Bootstrap requires qualified pristine history; missing logs are insufficient')
        mode = 'bootstrap'
    else:
        require(proof.get('history') == 'COMPLETE' and starts and before is not None,
                'Re-entry requires fresh attributable prior cleanup evidence')
        run_id = proof.get('last_run_id')
        require(isinstance(run_id, str) and re.fullmatch('[a-f0-9]{32}', run_id), 'Missing prior run identity')
        receipt = load(state.parent / (key + '.' + run_id + '.completed.json'))
        require(receipt['device_id'] == proof['device_id'] and receipt['boot_id'] == proof['boot_id'] and
                receipt['runtime_sha256'] == proof['runtime_sha256'] and
                before.rstrip().endswith('runId=' + run_id + ' REUSED terminal-cleanup CONFIRMED'),
                'Stale or unattributable prior cleanup')
        previous = Path(receipt['evidence'])
        prior_manifest = load(previous / 'manifest.json')
        require(digest(encode(prior_manifest)) == receipt['manifest_sha256'], 'Prior manifest changed')
        prior_arm = next(a for a in prior_manifest['arms'] if a['name'] == receipt['arm'])
        verify_unit(previous, prior_manifest, prior_arm, receipt['unit'])
        mode = 'reentry'
    evidence.admission = {**proof, 'mode': mode}
    return True


def sum_counts(counts):
    return {phase: sum(c[phase] for c in counts) for phase in ('eval', 'followup')}


def command(m, arm, unit):
    require(arm['artifacts']['config']['path'] in
            ('assets/survey_config10.yaml', 'assets/survey_config_sw_10.yaml'), 'Unsupported fixture config')
    require(m['artifacts']['model']['path'] == 'files/models/gemma-3n-E4B-it-int4.litertlm',
            'Unsupported harness model path')
    require(re.fullmatch('[a-f0-9]{32}', unit['run_id']) and
            unit['fixture'] in ('Q13_PARTIAL', 'Q13_UNHELPFUL', 'Q13_COMPLETE'), 'Unsupported unit')
    require(unit['eval'] == 1 and unit['followup'] == int(unit['fixture'] != 'Q13_COMPLETE'),
            'Unsupported unit budget')
    args = {
        'clearPackageData': 'false', 'useTestStorageService': 'false',
        'class': 'com.negi.survey.screens.RealLiteRtAiFollowupFlowInstrumentationTest#q7_q16_real_model_fixture_runner',
        'ISSUE98_STRICT_RUNTIME': 'true', 'ACCELERATOR': 'GPU', 'ITERATIONS': '1',
        'RESULT_RUN_ID': unit['run_id'], 'STRICT_BUDGET_MODE': 'repository-requests',
        'STRICT_EVAL_LIMIT': str(unit['eval']), 'STRICT_FOLLOWUP_LIMIT': str(unit['followup']),
        'STRICT_EXPECTED_EVAL_TEMPERATURE': str(arm['eval_temperature']),
        'STRICT_EXPECTED_FOLLOWUP_TEMPERATURE': str(arm['followup_temperature']),
        'FIXTURE_IDS': unit['fixture'], 'configAsset': arm['artifacts']['config']['path'][7:],
        'FIXTURE_LANGUAGE': 'sw' if '_sw_' in arm['artifacts']['config']['path'] else 'en',
        'PHASE2_CONSTRAINED_EVAL': 'false',
    }
    return ['adb', '-s', m['serial'], 'shell', 'am', 'instrument', '-w', '-r',
            *[part for key, value in args.items() for part in ('-e', key, value)],
            m['package'] + '.test/androidx.test.runner.AndroidJUnitRunner']


def units(m, arm):
    require(m['version'] == 2, 'Legacy manifests are read-only; recorded plans own historical order')
    result = []
    for category in arm['fixture_order']:
        unit = {'run_id': uuid.uuid4().hex, 'fixture': 'Q13_' + category,
                'eval': 1, 'followup': int(category != 'COMPLETE')}
        unit['command'] = command(m, arm, unit)
        result.append(unit)
    require(result, 'Selected arm has no fixtures')
    return result


def verify_runtime(before, after, unit, arm):
    require(after.startswith(before) and after != before, 'Missing/stale runtime evidence')
    require(('runId=' + unit['run_id']) not in before, 'Replayed run identity')
    prefix = 'ISSUE98_RUNTIME runId=' + unit['run_id'] + ' '
    lines = after[len(before):].splitlines()
    require(lines and all(line.startswith(prefix) for line in lines), 'Stale/foreign runtime evidence')
    events = [line[len(prefix):] for line in lines]
    require(not any(re.search(r'\b(STOP|FAILED|UNCONFIRMED)\b', e) for e in events), 'Unresolved runtime/cleanup')
    require(events[0] == f"BUDGET unit=repository-requests eval={unit['eval']} followup={unit['followup']}",
            'Runtime budget mismatch')
    require(events[1:3] == ['BEGIN gpu-initialization fallback=PROHIBITED',
                            'CONFIRMED gpu-initialization fallback=PROHIBITED'] and
            events.count('CONFIRMED gpu-initialization fallback=PROHIBITED') == 1,
            'Missing strict GPU initialization')
    counts = {'eval': 0, 'followup': 0}
    sequence, active, stage, cleanup = 0, None, 0, 0
    for event in events[1:]:
        if event.startswith('BEGIN request '):
            require(active is None and cleanup == 0, 'Overlapping/late request')
            match = re.fullmatch(r'BEGIN request phase=(EVAL|FOLLOWUP) temperature=([0-9.eE+-]+)', event)
            require(match is not None, 'Unknown request phase')
            phase = match[1].lower()
            require(phase == 'eval' or counts['eval'] == 1, 'FOLLOWUP before EVAL')
            require(float(match[2]) == arm[phase + '_temperature'], 'Sampling identity mismatch')
            active, stage = match[1], 0
        elif event.startswith('RESERVED request '):
            sequence += 1
            require(active is not None and stage == 0, 'Unexpected request reservation')
            counts[active.lower()] += 1
            require(all(counts[k] <= unit[k] for k in counts), 'Request budget exhausted')
            require(event == f"RESERVED request requestId={sequence} phase={active} eval={counts['eval']} followup={counts['followup']}",
                    'Request identity/count mismatch')
            stage = 1
        elif re.match(r'(BEGIN|CONFIRMED) (native-terminal|safepoint)', event):
            expected = ['BEGIN native-terminal', 'BEGIN safepoint', 'CONFIRMED safepoint', 'CONFIRMED native-terminal']
            require(active is not None and 1 <= stage <= 4 and
                    event == f'{expected[stage - 1]} requestId={sequence} phase={active}',
                    'Missing/duplicate/out-of-order terminal or safepoint')
            stage += 1
        elif event.startswith('CONFIRMED request '):
            match = re.fullmatch(r'CONFIRMED request phase=(EVAL|FOLLOWUP) temperature=([0-9.eE+-]+)', event)
            require(active is not None and stage == 5 and match is not None and match[1] == active and
                    float(match[2]) == arm[active.lower() + '_temperature'], 'Unverified request completion')
            active = None
        elif event == 'BEGIN terminal-cleanup':
            require(active is None and cleanup == 0, 'Cleanup before request verification')
            cleanup = 1
        elif event == 'CONFIRMED terminal-cleanup':
            require(cleanup == 1, 'Unexpected cleanup confirmation')
            cleanup = 2
        elif event == 'REUSED terminal-cleanup CONFIRMED':
            require(cleanup >= 2, 'Stale cleanup reuse')
            cleanup = 3
        else:
            require(re.fullmatch(r'(BEGIN|CONFIRMED) (gpu-initialization fallback=PROHIBITED|fixture Q13_(PARTIAL|UNHELPFUL|COMPLETE))', event),
                    'Unsupported runtime event')
    require(active is None and cleanup == 3 and events[-1] == 'REUSED terminal-cleanup CONFIRMED' and
            counts['eval'] == unit['eval'], 'Missing request, terminal, safepoint or cleanup evidence')
    return counts


def verify_result(row, unit, counts):
    """Validate report schema 2 and phase accounting, separately from semantic expectations."""
    strings = ('runId fixtureId nodeId category questionText initialAnswer semanticUnresolvedTarget '
               'suppliedInformation expectedPolicyDecision rawEval productionPolicyDecision composerRole '
               'classification expectedLanguage languageReviewStatus languageReviewNote').split()
    booleans = ('expectedDecisionMatch productionParseSuccess productionFollowupPolicyAccepted '
                'followupAccepted expectedFollowup followupBehaviorMatch unnecessaryFollowup '
                'unexpectedNoFollowup evalTimedOut followupTimedOut').split()
    optional_booleans = ('expectedMissingIdsMatch requiredMissingIdsMatch allowedMissingIdsMatch '
                         'followupReasksSuppliedInformation deterministicExpectationMatch').split()
    arrays = 'expectedMissingIds requiredMissingIds allowedMissingIds rawMissingIds canonicalMissingPoints'.split()
    optional_strings = 'rawFollowup acceptedFollowup evalError followupError'.split()
    times = 'evalObservedElapsedMs followupObservedElapsedMs overallElapsedMs'.split()
    fields = strings + booleans + optional_booleans + arrays + optional_strings + times
    keys(row, ' '.join(fields + ['schemaVersion', 'iteration', 'runtime', 'score', 'followupNeeded']))
    require(type(row['schemaVersion']) is int and row['schemaVersion'] == 2, 'Unsupported result schema')
    require(all(isinstance(row[k], str) for k in strings) and
            all(type(row[k]) is bool for k in booleans) and
            all(row[k] is None or type(row[k]) is bool for k in optional_booleans) and
            all(row[k] is None or isinstance(row[k], str) for k in optional_strings), 'Malformed result fields')
    for name in arrays:
        value = row[name]
        require((value is None and name in ('expectedMissingIds', 'allowedMissingIds', 'rawMissingIds')) or
                (isinstance(value, list) and all(isinstance(v, str) for v in value)), 'Malformed result array: ' + name)
    require(all(row[k] is None or integer(row[k], 0, 2**63 - 1) for k in times) and
            row['overallElapsedMs'] is not None, 'Malformed result latency')
    runtime = row['runtime']
    keys(runtime, 'strictRuntime constrainedEval configAsset top_k top_p temperature eval_temperature followup_temperature max_tokens')
    require(type(runtime['strictRuntime']) is bool and type(runtime['constrainedEval']) is bool and
            isinstance(runtime['configAsset'], str) and integer(runtime['top_k'], 1, 2**31 - 1) and
            integer(runtime['max_tokens'], 1, 2**31 - 1) and
            all(type(runtime[k]) in (int, float) and math.isfinite(runtime[k]) and
                0 <= runtime[k] <= (1 if k == 'top_p' else 2)
                for k in ('top_p', 'temperature', 'eval_temperature', 'followup_temperature')),
            'Malformed result runtime')
    category = unit['fixture'][4:]
    require(row['nodeId'] == 'Q13' and row['category'] == category and
            type(row['iteration']) is int and row['iteration'] == 1 and
            row['expectedPolicyDecision'] == ('ACHIEVED' if category == 'COMPLETE' else 'GENERATE') and
            row['expectedFollowup'] == (category != 'COMPLETE'), 'Unsupported fixture result contract')
    decision = row['productionPolicyDecision']
    require(row['productionParseSuccess'] and decision in ('ACHIEVED', 'GENERATE', 'LIMIT_REACHED') and
            row['classification'] in ('PASS', 'EXPECTATION_MISMATCH', 'SEMANTIC_REVIEW') and
            row['evalError'] is None and row['followupError'] is None and
            not row['evalTimedOut'] and not row['followupTimedOut'], 'Unsuccessful fixture observation')
    raw = row['rawEval'].strip()
    if raw.splitlines()[:1] and raw.splitlines()[0].lower() == '```json' and raw.endswith('\n```'):
        raw = '\n'.join(raw.splitlines()[1:-1])
    evaluation = decode(raw)
    require(isinstance(evaluation, dict) and integer(evaluation.get('score'), 1, 100) and
            type(row['score']) is int and row['score'] == evaluation['score'] and
            isinstance(evaluation.get('missing_points'), list) and
            all(isinstance(v, str) for v in evaluation['missing_points']) and
            row['rawMissingIds'] == evaluation['missing_points'] and
            bool(row['canonicalMissingPoints']) == bool(evaluation['missing_points']) and
            ('followup_needed' not in evaluation or type(evaluation['followup_needed']) is bool) and
            row['followupNeeded'] == evaluation.get('followup_needed') and
            (row['followupNeeded'] is None or type(row['followupNeeded']) is bool),
            'Raw EVAL/result fields disagree')
    generated = counts['followup'] == 1
    needs_followup = row['followupNeeded'] if row['followupNeeded'] is not None else True
    require((row['score'] >= 90 and not row['canonicalMissingPoints'] and not needs_followup)
            if decision == 'ACHIEVED' else
            (row['score'] < 90 and bool(row['canonicalMissingPoints']) and needs_followup),
            'Production EVAL decision contradicts reported evaluation')
    require(counts['eval'] == 1 and counts['followup'] in (0, 1) and
            generated == (decision == 'GENERATE') and
            (row['followupNeeded'] is not False if decision != 'ACHIEVED' else row['followupNeeded'] is not True),
            'Production decision/admitted phases disagree')
    if generated:
        require(isinstance(row['rawFollowup'], str) and bool(row['rawFollowup'].strip()) and
                isinstance(row['acceptedFollowup'], str) and bool(row['acceptedFollowup'].strip()) and
                row['productionFollowupPolicyAccepted'] and row['followupAccepted'] and
                row['followupObservedElapsedMs'] is not None, 'Missing or unsuccessful admitted FOLLOWUP')
    else:
        require(row['rawFollowup'] is None and row['acceptedFollowup'] is None and
                not row['productionFollowupPolicyAccepted'] and not row['followupAccepted'] and
                row['followupObservedElapsedMs'] is None, 'FOLLOWUP output without admission')
    require(row['expectedDecisionMatch'] == (decision == row['expectedPolicyDecision']) and
            row['unnecessaryFollowup'] == (not row['expectedFollowup'] and generated) and
            row['unexpectedNoFollowup'] == (row['expectedFollowup'] and not generated) and
            row['followupBehaviorMatch'] == (generated == row['expectedFollowup']) and
            row['languageReviewStatus'] in ('PASS', 'REVIEW', 'FAIL', 'NOT_APPLICABLE'),
            'Contradictory production result flags')


def verify_unit(path, m, arm, unit):
    require(unit['command'] == command(m, arm, unit), 'Unit command mismatch')
    stem = path / unit['run_id']
    index = load(str(stem) + '.command-index.json')
    require(type(index) is int and index >= 0, 'Invalid command index')
    require(load(path / f'{index}.command.json') == unit['command'] and
            load(path / f'{index}.returncode.json') == 0 and
            b'OK (1 test)' in (path / f'{index}.stdout').read_bytes(), 'Instrumentation did not succeed')
    admission = load(str(stem) + '.admission.json')
    require(admission.get('build_provenance', {}).get('source_baseline') == m['expected_source_commit'] and
            admission['build_provenance']['artifacts'] == {**arm['artifacts'], **m['artifacts']} and
            set(admission['build_provenance']['local_harness']) == set(HARNESS_FILES) and
            admission.get('serial') == m['serial'] and admission.get('arm') == arm['name'] and
            admission.get('manifest_sha256') == digest(encode(m)) and
            admission.get('mode') in ('bootstrap', 'reentry'), 'Admission/provenance snapshot mismatch')
    before_bytes = Path(str(stem) + '.before.txt').read_bytes()
    if admission['mode'] == 'bootstrap':
        require(not before_bytes and admission.get('history') == 'PRISTINE' and
                admission.get('initial_state_operator_confirmed') is True and
                admission.get('runtime_sha256') in (None, digest(b'')), 'Invalid bootstrap snapshot')
    else:
        require(admission.get('history') == 'COMPLETE' and bool(before_bytes) and
                admission.get('runtime_sha256') == digest(before_bytes) and
                isinstance(admission.get('last_run_id'), str) and
                before_bytes.rstrip().endswith(('runId=' + admission['last_run_id'] +
                    ' REUSED terminal-cleanup CONFIRMED').encode()), 'Stale re-entry snapshot')
    counts = verify_runtime(Path(str(stem) + '.before.txt').read_text(),
                            Path(str(stem) + '.after.txt').read_text(), unit, arm)
    rows = [decode(line) for line in Path(str(stem) + '.results.ndjson').read_text().splitlines()]
    require(len(rows) == 1, 'Missing/duplicate fixture results')
    row = rows[0]
    verify_result(row, unit, counts)
    require(row['runId'] == unit['run_id'] and row['fixtureId'] == unit['fixture'] and
            row['iteration'] == 1 and row['runtime']['strictRuntime'] is True and
            row['runtime']['constrainedEval'] is False and
            row['runtime']['configAsset'] == arm['artifacts']['config']['path'][7:] and
            row['expectedLanguage'] == ('sw' if '_sw_' in arm['artifacts']['config']['path'] else 'en') and
            all(row['runtime'][p + '_temperature'] == arm[p + '_temperature'] for p in counts) and
            all(row[k] is False for k in ('evalTimedOut', 'followupTimedOut')) and
            all(row[k] is None for k in ('evalError', 'followupError')), 'Fixture/runtime identity mismatch')
    return counts


def execute_units(m, arm, evidence, state, before):
    plan = units(m, arm)
    save(evidence.path / 'execution-plan.json', encode(plan))
    for number, unit in enumerate(plan):
        if number:
            before = probe(m, evidence, arm)
            evidence.before = before
            require(admit_device(m, arm, evidence) is True, EXECUTION_BLOCKER)
        require(evidence.admission is not None, 'Missing verified admission')
        bootstrap = evidence.admission['mode'] == 'bootstrap'
        before = before or ''
        require(('runId=' + unit['run_id']) not in before, 'Stale run identity')
        remote = 'files/real_model_test_results'
        directory = evidence.adb(m, 'exec-out', 'run-as', m['package'], 'sh', '-c',
            'test -r files && test -x files || exit 45; '
            'if test -d files/real_model_test_results; then '
            'test -r files/real_model_test_results && test -x files/real_model_test_results || exit 45; '
            'elif test -e files/real_model_test_results || test -L files/real_model_test_results; '
            'then exit 45; else exit 44; fi', optional=True)
        require(directory is not None or bootstrap, 'Missing result directory during re-entry')
        evidence.adb(m, 'shell', 'run-as', m['package'], 'test', '!', '-e', remote + '/' + unit['run_id'] + '.ndjson')
        stem = evidence.path / unit['run_id']
        save(Path(str(stem) + '.before.txt'), before.encode())
        save(Path(str(stem) + '.command-index.json'), encode(len(evidence.commands)))
        if number == 0:
            # Bind this experiment identity across arms and prohibit retries/replays even after success.
            binding = state.parent / (digest(encode([m['serial'], m['run_id']])) + '.manifest.json')
            identity = encode({'manifest_sha256': digest(encode(m))})
            if binding.exists():
                require(binding.read_bytes() == identity, 'Experiment manifest identity changed')
            else:
                save(binding, identity)
            claim = state.parent / (digest(encode([m['serial'], m['run_id'], arm['name']])) + '.claim.json')
            save(claim, encode({'evidence': str(evidence.path.resolve())}))
        save(Path(str(stem) + '.admission.json'), encode(evidence.admission))
        require(evidence.admission['valid_until'] > time.time() + m['timeout_seconds'] + 60,
                'Admission expired before dispatch')
        history = state.parent / (digest(m['serial'].encode()) + '.' + unit['run_id'])
        # Durable history survives removal of unsafe state; proof-provider history is independent.
        save(Path(str(history) + '.started.json'), encode({'evidence': str(evidence.path.resolve())}))
        # Last host checkpoint before the only runtime-mutating operation.
        save(state, encode({'status': 'UNRESOLVED', 'run_id': unit['run_id'],
                            'evidence': str(evidence.path.resolve())}))
        evidence.launches += 1
        failure = None
        try:
            evidence.adb(m, *unit['command'][3:], instrument=True)
        except BaseException as exc:
            failure = exc
        for suffix, remote_path in [('after.txt', 'files/issue98-runtime.txt'),
                                    ('results.ndjson', remote + '/' + unit['run_id'] + '.ndjson')]:
            try:
                data = evidence.adb(m, 'exec-out', 'run-as', m['package'], 'cat', remote_path, binary=True)
                save(Path(str(stem) + '.' + suffix), data)
            except BaseException as exc:
                failure = failure or exc
        if failure:
            raise failure
        counts = verify_unit(evidence.path, m, arm, unit)
        evidence.completed.append(counts)
        save(Path(str(stem) + '.verified.json'), encode(counts))
        save(Path(str(history) + '.completed.json'), encode({
            'device_id': evidence.admission['device_id'], 'boot_id': evidence.admission['boot_id'],
            'runtime_sha256': digest(Path(str(stem) + '.after.txt').read_bytes()),
            'manifest_sha256': digest(encode(m)), 'arm': arm['name'], 'unit': unit,
            'evidence': str(evidence.path.resolve()),
        }))
        # Host state retirement is allowed only after all current-unit evidence verifies.
        state.unlink()
        directory = os.open(state.parent, os.O_RDONLY)
        try:
            os.fsync(directory)
        finally:
            os.close(directory)


def operate(m, output, execute=False, root=STATE_ROOT, arm_name='A0'):
    planned = validate(m)
    require(m['version'] == 2, 'Legacy manifests are read-only; use a new v2 manifest')
    require(m['approved'], 'Illustrative/unapproved manifest: device commands prohibited')
    arm = next((a for a in m['arms'] if a['name'] == arm_name), None)
    require(arm is not None, 'Selected arm missing')
    identities = [*m['artifacts'].values(), *arm['artifacts'].values()]
    require(all(a['sha256'] != '0' * 64 for a in identities), 'Placeholder identities')
    with device_lock(m['serial'], root) as state:
        require(not state.exists(), 'Persistent unsafe state blocks device; external resolution required')
        evidence = Evidence(output, m)
        evidence.state = state
        diagnostics = 'FAILED'
        try:
            before = probe(m, evidence, arm)
            evidence.before = before
            diagnostics = 'VERIFIED'
            if execute:
                require(admit_device(m, arm, evidence) is True, EXECUTION_BLOCKER)
                evidence.admitted = True
                execute_units(m, arm, evidence, state, before)
        except BaseException as exc:
            evidence.finish(str(exc), planned, arm_name, diagnostics)
            raise
        evidence.finish('Verified selected units' if execute else EXECUTION_BLOCKER, planned, arm_name, diagnostics, execute)
        return verify(evidence.path)


def verify(path):
    path = Path(path)
    require(path.is_dir() and not path.is_symlink(), 'Invalid evidence directory')
    entries = list(path.iterdir())
    require(all(p.is_file() and not p.is_symlink() for p in entries), 'Nonregular evidence')
    checksums = load(path / 'checksums.json')
    require(isinstance(checksums, dict) and set(checksums) == {p.name for p in entries} - {'checksums.json'},
            'Evidence inventory mismatch')
    require({'manifest.json', 'source.json', 'verdict.json'} <= checksums.keys(), 'Incomplete evidence')
    for name, expected in checksums.items():
        require(digest((path / name).read_bytes()) == expected, 'Evidence checksum mismatch')
    manifest = load(path / 'manifest.json')
    planned = validate(manifest)
    require(load(path / 'source.json') == {'expected_source_commit': manifest['expected_source_commit'],
                                         'verification': 'DECLARED_ONLY'}, 'Source identity mismatch')
    verdict = load(path / 'verdict.json')
    arm = next((a for a in manifest['arms'] if a['name'] == verdict.get('arm')), None)
    require(arm is not None and verdict.get('diagnostics') in ('VERIFIED', 'FAILED') and
            verdict.get('gpu_isolation') == 'UNVERIFIED' and verdict.get('planned_calls') == planned,
            'Invalid verdict metadata')
    launches = sum(load(p)[3:6] == ['shell', 'am', 'instrument'] for p in path.glob('*.command.json'))
    require(verdict.get('instrumentation_launches') == launches, 'Launch count mismatch')
    if verdict.get('verdict') == 'SAFE_COMPLETION':
        require(verdict.get('ownership') == 'ADMITTED' and verdict.get('native_cleanup') == 'HARNESS_CONFIRMED',
                'Unsupported execution verdict: fresh native terminal/safepoint/cleanup cannot be verified')
        plan = load(path / 'execution-plan.json')
        require(len(plan) == launches == sum(arm['fixtures'].values()) and
                len({u['run_id'] for u in plan}) == len(plan), 'Execution plan count mismatch')
        for category, count in arm['fixtures'].items():
            require(sum(u['fixture'] == 'Q13_' + category for u in plan) == count, 'Fixture count mismatch')
        if manifest['version'] == 2:
            require([u['fixture'] for u in plan] == ['Q13_' + c for c in arm['fixture_order']],
                    'Execution order differs from manifest')
        unit_counts = [verify_unit(path, manifest, arm, u) for u in plan]
        indices = [load(path / (u['run_id'] + '.command-index.json')) for u in plan]
        require(indices == sorted(set(indices)), 'Recorded execution command order mismatch')
        for previous, current in zip(plan, plan[1:]):
            require((path / (current['run_id'] + '.before.txt')).read_bytes() ==
                    (path / (previous['run_id'] + '.after.txt')).read_bytes(),
                    'Recorded execution runtime chain mismatch')
        observed = sum_counts(unit_counts)
        require(observed == verdict.get('observed_requests') and
                all(observed[k] <= manifest['budget'][k] for k in observed), 'Verified count mismatch')
    else:
        require(verdict.get('verdict') == 'BLOCKED' and verdict.get('native_cleanup') == 'UNVERIFIED' and
                verdict.get('observed_requests') is None and verdict.get('ownership') in ('UNKNOWN', 'ADMITTED'),
                'Unsupported execution verdict: fresh native terminal/safepoint/cleanup cannot be verified')
    return {'integrity': 'VERIFIED', 'diagnostics': verdict['diagnostics'],
            'execution': verdict['verdict'], 'native_cleanup': verdict['native_cleanup'],
            'ownership': verdict['ownership'], 'gpu_isolation': 'UNVERIFIED', 'arm': verdict['arm'],
            'expected_source_commit': manifest['expected_source_commit'],
            'operating_assumptions': verdict.get('operating_assumptions', []),
            'reservation_status': verdict.get('reservation_status', 'UNKNOWN')}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    for command in ('plan', 'preflight', 'run'):
        child = sub.add_parser(command)
        child.add_argument('manifest', type=Path)
        if command != 'plan':
            child.add_argument('--output', type=Path, required=True)
            child.add_argument('--arm', choices=('A0', 'A2'), required=True)
    sub.add_parser('verify').add_argument('evidence', type=Path)
    build = sub.add_parser('record-build', help='Explicit future host build; never invoked by run')
    build.add_argument('manifest', type=Path)
    build.add_argument('--arm', choices=('A0', 'A2'), required=True)
    build.add_argument('--output', type=Path, required=True)
    build.add_argument('--model', type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == 'verify':
            result = verify(args.evidence)
        elif args.command == 'record-build':
            manifest = load(args.manifest)
            arm = next(a for a in manifest['arms'] if a['name'] == args.arm)
            result = record_build(manifest, arm, args.output, args.model)
        else:
            manifest = load(args.manifest)
            planned = validate(manifest)
            if args.command == 'plan':
                result = {'valid': True, 'planned_calls': planned, 'executable': False,
                          'reason': 'Planning does not grant managed-device admission',
                          'fixture_order': {a['name']: a.get('fixture_order') for a in manifest['arms']},
                          'legacy_read_only': manifest['version'] == 1}
            else:
                result = operate(manifest, args.output, args.command == 'run', arm_name=args.arm)
        print(json.dumps(result))
        return 0
    except (ValueError, OSError, KeyError, TypeError, IndexError, zipfile.BadZipFile) as exc:
        print('BLOCKED: ' + str(exc), file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
