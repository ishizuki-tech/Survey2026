"""Bounded host driver adapted from the existing Step 5A runner; no inference retries."""
from pathlib import Path
import subprocess, json, sys, time, hashlib
root = Path(__file__).resolve().parents[4]
out = Path(__file__).resolve().parent
serial = '55191JEBF03764'
pkg = 'com.negi.survey.local.issue98'
def adb(*args, check=True):
    return subprocess.run(['adb', '-s', serial, *args], capture_output=True, check=check).stdout
arm, fixture, turn = sys.argv[1:]
assert arm in ['F0', 'F1'] and fixture in ['Q13_PARTIAL', 'Q13_UNHELPFUL'] and turn in ['first', 'second']
assert not (out / 'candidate-stop.json').exists(), 'Candidate already stopped'
run = f'{arm}_{fixture}_{turn}'
assert not (out / (run + '-command.json')).exists(), 'Never replay an evidence run'
previous = len(list(out.glob('*-command.json')))
assert previous < 8, 'Absolute FOLLOWUP budget exhausted'
assert json.loads((out / ('second-pre-inference-gate.json' if turn == 'second' else 'pre-inference-gate.json')).read_text())['pass']
for path, digest in json.loads((out / 'validated-source-identities.json').read_text()).items():
    assert hashlib.sha256((root / path).read_bytes()).hexdigest() == digest, 'Source drift'
policy = adb('shell', 'dumpsys', 'window', 'policy').decode()
assert ('mIsShowing=false' in policy or 'showing=false' in policy) and 'interactiveState=INTERACTIVE_STATE_AWAKE' in policy
before = adb('exec-out', 'run-as', pkg, 'cat', 'files/issue98-runtime.txt')
assert before.rstrip().endswith(b'REUSED terminal-cleanup CONFIRMED'), 'Prior cleanup unconfirmed'
assert subprocess.run(['adb', '-s', serial, 'shell', 'run-as', pkg, 'test', '-e', 'files/followup_quality_step6/' + run + '.ndjson'], capture_output=True).returncode == 1
cmd = ['adb', '-s', serial, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'clearPackageData', 'false', '-e', 'useTestStorageService', 'false', '-e', 'class', 'com.negi.survey.screens.TargetedFollowupInstrumentationTest#followup_only', '-e', 'ISSUE98_STRICT_RUNTIME', 'true', '-e', 'ACCELERATOR', 'GPU', '-e', 'FOLLOWUP_ARM', arm, '-e', 'FIXTURE_IDS', fixture, '-e', 'FOLLOWUP_SECOND_TURN', str(turn == 'second').lower(), pkg + '.test/androidx.test.runner.AndroidJUnitRunner']
(out / (run + '-command.json')).write_text(json.dumps({'argv': cmd, 'previousFollowupCallsReserved': previous, 'followupCallsReserved': 1, 'EVALCalls': 0}, indent=2) + '\n')
logpath = Path('/private/tmp/step6-' + run + '-logcat.txt')
with logpath.open('wb') as log:
    logger = subprocess.Popen(['adb', '-s', serial, 'logcat', '-v', 'threadtime', '-T', '1'], stdout=log)
    start = time.monotonic()
    failure = None
    try:
        result = subprocess.run(cmd, capture_output=True, timeout=240)
        (out / (run + '-instrumentation.txt')).write_bytes(result.stdout + result.stderr)
    except BaseException as exc:
        failure = exc
    finally:
        logger.terminate()
        logger.wait()
for suffix, remote in [('results', run), ('send', run + '-send')]:
    (out / (run + '-' + suffix + '.ndjson')).write_bytes(adb('exec-out', 'run-as', pkg, 'cat', 'files/followup_quality_step6/' + remote + '.ndjson', check=False))
after = adb('exec-out', 'run-as', pkg, 'cat', 'files/issue98-runtime.txt', check=False)
assert after.startswith(before)
runtime = after[len(before):]
(out / (run + '-runtime.txt')).write_bytes(runtime)
lines = logpath.read_text(errors='replace').splitlines()
selected = [line for line in lines if any(s in line for s in ['Issue98Runtime', 'sendMessageAsync', 'AndroidRuntime', 'Fatal signal', 'SamplerConfig', 'EngineConfig', 'maxOutputToken', 'FOLLOWUP'])]
(out / (run + '-timeline.txt')).write_text('\n'.join(selected) + '\n')
if failure:
    raise failure
assert result.returncode == 0 and b'OK (1 test)' in result.stdout, 'STOP instrumentation failure'
rows = [json.loads(line) for line in (out / (run + '-results.ndjson')).read_text().splitlines()]
sends = [json.loads(line) for line in (out / (run + '-send.ndjson')).read_text().splitlines()]
assert len(rows) == len(sends) == 1
row, sent = rows[0], sends[0]
manifest = json.loads((out / ('second-input-manifest.json' if turn == 'second' else 'input-manifest.json')).read_text())
approved = next(x for x in manifest if x['arm'] == arm and x['fixtureId'] == fixture)
assert row['inputIdentity'] == approved and all(sent[k] == v for k, v in approved.items())
assert row['sdkPromptSha256'] == sent['sdkPromptSha256'] == approved['promptSha256']
assert sent['sdkMaxOutputToken'] == 64 and sent['sdkSchema'] is None and sent['forwardedToNative'] and sent['nativeSamplerVerified']
assert row['nativeTerminal'] == 'native-terminated' and row['runtimeError'] is None
assert runtime.count(b'BEGIN followup-request') == runtime.count(b'CONFIRMED native-terminal') == 1
assert b'CONFIRMED terminal-cleanup' in runtime and b'REUSED terminal-cleanup CONFIRMED' in runtime
assert not any(s in runtime for s in [b'STOP ', b'UNCONFIRMED', b'FAILED terminal-cleanup', b'phase=EVAL'])
print(json.dumps({'run': run, 'raw': row['raw'], 'admitted': row['admitted'], 'requestBoundaryMs': row['requestBoundaryMs'], 'nativeTerminal': row['nativeTerminal'], 'cleanup': 'CONFIRMED', 'wallSeconds': round(time.monotonic() - start, 2)}, ensure_ascii=False), flush=True)
