"""Offline evidence verification only. Never invokes a device or model."""
from pathlib import Path
import hashlib, json, re, subprocess
out = Path(__file__).resolve().parent
root = out.parents[3]
def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()
initial = json.loads((out / 'initial-identities.json').read_text())
for path, digest in initial['previousEvidenceSha256'].items():
    assert sha(root / path) == digest, 'Previous evidence changed: ' + path
for path, digest in json.loads((out / 'validated-source-identities.json').read_text()).items():
    assert sha(root / path) == digest, 'Validated source drift: ' + path
subprocess.run(['git', 'merge-base', '--is-ancestor', initial['baseline'], 'HEAD'], cwd=root, check=True)
production = ['app/src/main', 'app/src/debug', 'nativelib', 'gradle', 'app/build.gradle.kts', 'build.gradle.kts', 'settings.gradle.kts', 'whisper.cpp']
assert not subprocess.check_output(['git', 'diff', '--name-only', initial['baseline'], '--', *production], cwd=root).strip()
staged = subprocess.check_output(['git', 'diff', '--cached', '--name-only'], cwd=root).decode().splitlines()
allowed_sources = {
    'app/src/androidTest/java/com/negi/survey/ComponentAssessmentSendCapture.kt',
    'app/src/androidTest/java/com/negi/survey/TargetedFollowupInputs.kt',
    'app/src/androidTest/java/com/negi/survey/TargetedFollowupInputInstrumentationTest.kt',
    'app/src/androidTest/java/com/negi/survey/screens/TargetedFollowupInstrumentationTest.kt',
    'app/src/testShared/kotlin/com/negi/survey/TargetedFollowupCandidate.kt',
    'app/src/test/kotlin/com/negi/survey/TargetedFollowupCandidateTest.kt',
}
assert all(path in allowed_sources or path.startswith(str(out.relative_to(root)) + '/') for path in staged)
commands = list(out.glob('*-command.json'))
rows = [json.loads(p.read_text()) for p in sorted(out.glob('*-results.ndjson'))]
assert len(commands) == len(rows) == 2
manifest = json.loads((out / 'input-manifest.json').read_text())
for row in rows:
    request = row['inputIdentity']
    approved = next(x for x in manifest if x['arm'] == row['arm'] and x['fixtureId'] == row['fixtureId'])
    assert request == approved and row['fixtureId'] == 'Q13_PARTIAL' and row['turn'] == 1
    sent = json.loads((out / (row['runId'] + '-send.ndjson')).read_text())
    assert all(sent[k] == v for k, v in approved.items())
    assert sent['sdkPromptSha256'] == row['sdkPromptSha256'] == hashlib.sha256(request['prompt'].encode()).hexdigest()
    assert sent['forwardedToNative'] and sent['nativeSamplerVerified'] and sent['sdkMaxOutputToken'] == 64 and sent['sdkSchema'] is None
    assert row['raw'] == row['extracted'] == row['admitted'] and row['admission'] == 'Accepted'
    assert row['nativeTerminal'] == 'native-terminated' and row['runtimeError'] is None and row['remainingFollowups'] == 1
    runtime = (out / (row['runId'] + '-runtime.txt')).read_text()
    assert runtime.count('BEGIN followup-request') == runtime.count('CONFIRMED native-terminal') == 1
    for expected in ['CONFIRMED gpu-initialization fallback=PROHIBITED', 'CONFIRMED terminal-cleanup', 'REUSED terminal-cleanup CONFIRMED']:
        assert expected in runtime
    assert not any(x in runtime for x in ['STOP ', 'UNCONFIRMED', 'phase=EVAL'])
    assert 'OK (1 test)' in (out / (row['runId'] + '-instrumentation.txt')).read_text()
stop = json.loads((out / 'candidate-stop.json').read_text())
assert stop['FOLLOWUPCalls'] == 2 and stop['EVALCalls'] == 0 and stop['decision'] == 'PHASE2_FOLLOWUP_REJECTED'
rubric = json.loads((out / 'rubric.json').read_text())
assert len(rubric['records']) == 2
for row, grade in zip(rows, rubric['records']):
    assert row['raw'] == grade['raw'] and sum(grade['scores'].values()) == grade['totalOutOf10']
assert all(json.loads((out / 'device-final.json').read_text())[key]['matchesStart'] for key in ['app', 'test'])
for path in out.glob('*.json'):
    json.loads(path.read_text())
for path in out.glob('*.ndjson'):
    for line in path.read_text().splitlines():
        json.loads(line)
for target in re.findall(r'\]\(([^)]+)\)', (out / 'README.md').read_text()):
    if not target.startswith('https://') and target != 'verification.json':
        assert (out / target).exists(), 'Missing reference: ' + target
paths = list(out.rglob('*'))
paths += [root / p for p in subprocess.check_output(['git', 'ls-files', '--others', '--exclude-standard', 'app'], cwd=root).decode().splitlines()]
for path in paths:
    if path.is_file():
        for number, line in enumerate(path.read_text().splitlines(), 1):
            assert line.rstrip() == line, f'Trailing whitespace: {path}:{number}'
subprocess.run(['git', 'diff', '--check'], cwd=root, check=True)
report = {'pass': True, 'previousEvidenceFilesUnchanged': len(initial['previousEvidenceSha256']), 'validatedSourceHashesUnchanged': True, 'productionDifferences': [], 'stagedScopeValid': True, 'FOLLOWUPCalls': 2, 'EVALCalls': 0, 'nativeTerminals': 2, 'confirmedCleanups': 2, 'firstTurnActualSdkIdentitiesVerified': 2, 'plannedNonInferenceInputsVerified': 4, 'semanticSecondTurn': 'NOT_TESTED early candidate rejection', 'qualifiedSwahiliAcceptance': False, 'isolatedApksRestoredToStartingHashes': True, 'jsonWhitespaceAndReferences': 'PASS'}
(out / 'verification.json').write_text(json.dumps(report, indent=2) + '\n')
files = sorted(p for p in out.rglob('*') if p.is_file() and p.name != 'SHA256SUMS')
(out / 'SHA256SUMS').write_text(''.join(sha(p) + '  ' + str(p.relative_to(out)) + '\n' for p in files))
print(json.dumps(report, indent=2))
