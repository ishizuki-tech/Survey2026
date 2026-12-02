# Issue #98 infrastructure evidence

This repository-relative bundle supplements the original [Step 1](../../issue-98-component-id-eval-step1.md), [Step 2](../../issue-98-component-id-eval-step2.md), and [Step 3](../../issue-98-component-id-eval-step3.md) reports. Their `/private/tmp` paths identify original local capture locations; reviewers can use the files here without those paths. The original reports are preserved as historical records.

## Historical Step 3

`step3/A0-results.ndjson`, `A1-results.ndjson`, and `A2-results.ndjson` contain controlled fixed-text fixture inputs, expected IDs, exact raw EVAL strings, original ordered raw IDs, canonical IDs, admission, sampling, observed latency, errors, and generated follow-ups. No real respondent data is included. Redundant UI/language metadata was omitted; original capture hashes and field provenance are in `source-provenance.json`.

`A0-metadata.json`, `A1-metadata.json`, `A2-metadata.json`, and `final-step3-metadata.json` identify historical commit/configuration/APK hashes. They do not describe Step 4A binaries. The model SHA-256 was verified for the shared source and its isolated private copy in Step 3: `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4` (4,919,541,760 bytes). Device: Pixel 9a, API 36, serial `55191JEBF03764`; resolved LiteRT-LM 0.20.0.

`runtime-completion.txt` is the original task-private runtime event capture: three sessions, 37 confirmed request completions and three confirmed final cleanups. Those healthy-run observations do not validate the failure-teardown defect corrected in Step 4A. `jvm-results.json`, `lint-summary.json`, and `validation-history.json` preserve test totals separately from semantic acceptance.

`*-historical-config.patch.txt` files preserve rejected configurations as evidence only. Production YAML is unchanged. `A2-tested-source.patch.txt` plus the two `*.historical.txt` test helpers describe the historical A2 source delta against `036febd19c6328975c85af3946ad9729f3edb696`; these are not active sources. A0 source hashes are recorded separately. Original large device logs, APKs, models, credentials, and unrelated application data are excluded.

To inspect the EVAL result counts without a device:

```bash
python3 - <<'PYCODE'
import json
from pathlib import Path
root = Path('docs/evidence/issue98-infrastructure/step3')
for candidate in ('A0', 'A1', 'A2'):
    records = [json.loads(line) for line in (root / (candidate + '-results.ndjson')).read_text().splitlines()]
    passed = 0
    for row in records:
        expected = row['expectedMissingIds']
        complete = not expected
        passed += bool(row['productionParseSuccess'] and
            set(row['canonicalMissingPoints']) == set(expected) and
            row['productionPolicyDecision'] == row['expectedPolicyDecision'] and
            row['followupNeeded'] is (not complete) and
            (90 <= row['score'] <= 100 if complete else 1 <= row['score'] <= 89) and
            not row['evalTimedOut'] and row['evalError'] is None)
    print(candidate, passed, '/', len(records))
PYCODE
```

Expected output: A0 7/10, A1 7/10, A2 3/6. Issue #98 remains open; this bundle provides no EVAL improvement claim.

## Step 4A

`step4a/` contains new correction-validation summaries and newly built APK hashes, distinct from Step 3. No additional prompt or sampling comparisons are performed. `SHA256SUMS` covers all bundle files except itself. Verify from this directory using `shasum -a 256 -c SHA256SUMS`; the SHA-256 of `SHA256SUMS` identifies the complete bundle.

## Correction validation and use

M1: `StrictHarnessSession.terminalCleanup` is a separate, permanently admission-closing single flight. Concurrent/repeated teardown joins the same result. It preserves the first failure, attaches cleanup failures, and explicitly reports CONFIRMED, FAILED, or UNCONFIRMED. The caller uses existing repository/session and generation-retirement contracts. Both `tearDown` and `afterClass` use that flight; no failed cleanup is retried.

M2: an outermost JUnit rule rejects unsupported strict methods before other rules and `setUp`. Strict mode currently supports only `RealLiteRtAiFollowupFlowInstrumentationTest#q7_q16_real_model_fixture_runner`. The Issue #77 handoff is deliberately skipped in strict mode; its non-strict body is unchanged. Rejection is an assumption skip, not a passing runtime test.

L1: `FIXTURE_IDS` selects exact existing IDs and `NODE_IDS` selects existing nodes (use one argument). Both preserve source order, reject empty/unknown selections, and leave the full suite unchanged when absent. `ISSUE98_MATRIX=true` selects the separate eight-case matrix plus two repetitions; `ISSUE98_FIXTURES` remains a compatible alias within that matrix and cannot be combined with generic selectors.

Examples for the supported fixture-runner method (not additional executed experiments):

- `-e FIXTURE_IDS Q14b_COMPLETE,Q15_COMPLETE`
- `-e NODE_IDS Q12,Q13`
- No selector: the existing full-suite default.

New Step 4A validation is recorded in `step4a/jvm-results.json`, `lint-summary.json`, `artifact-identities.json`, and `device-validation.json`: focused JVM 39/39, integrated JVM 699/699 (90 classes, no failures/errors/skips), deterministic Android tests 14/14, one intentional pre-initialization handoff skip, and one healthy Q14b COMPLETE GPU fixture. There was one EVAL, no FOLLOWUP, one confirmed cleanup callback, and one reuse of that cleanup outcome by `afterClass`. No native failure was intentionally triggered. Shared test-class exclusion was checked in the newly built production APK DEX.

The original Step 3 APK identities and 37-call comparison remain historical. Newly built Step 4A APK hashes and source hashes are in `step4a/artifact-identities.json`; no claim is made that they equal Step 3 APKs. The single healthy fixture checks the corrected harness, not a new semantic candidate. No A1/A2 configuration is retained in production YAML. Issue #98 remains open.

Validation commands used the environment `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`, `ANDROID_HOME=/Users/negi/Library/Android/sdk`, with common flags `--no-daemon -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false`:

```text
./gradlew :app:testDebugUnitTest --tests '*StrictInfrastructureTest' --tests '*Issue98RuntimeSafetyTest' --tests '*SurveyAiPolicyTest' --tests '*PhaseSamplingConfigTest' [common flags]
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest [common flags]
```

Device invocations used `adb -s 55191JEBF03764 shell am instrument -w -r`, `-e clearPackageData false -e useTestStorageService false`, and runner `com.negi.survey.local.issue98.test/androidx.test.runner.AndroidJUnitRunner`:

```text
-e class com.negi.survey.StrictInfrastructureTest
-e class com.negi.survey.screens.RealLiteRtAiFollowupFlowInstrumentationTest#issue77_q10_real_litert_whisper_litert_handoff -e ISSUE98_STRICT_RUNTIME true
-e class com.negi.survey.screens.RealLiteRtAiFollowupFlowInstrumentationTest#q7_q16_real_model_fixture_runner -e ISSUE98_STRICT_RUNTIME true -e FIXTURE_IDS Q14b_COMPLETE -e ITERATIONS 1 -e RESULT_RUN_ID issue98_step4a_healthy
```

All evidence is repository-relative; no external artifact publication is required for reviewing the included text bundle. APK and model binaries are deliberately omitted. External publication, Git changes, and issue metadata changes were not performed.
