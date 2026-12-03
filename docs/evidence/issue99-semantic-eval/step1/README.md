# Issue #99 Step 1 — bounded semantic EVAL validation

2026-12-02. Verdict: **ISSUE99_NO_CHANGE_RECOMMENDED**. No production change is justified by this bounded run. This is **not** a baseline-pass or Issue #99 acceptance claim: one regression control failed admission, and qualified human review remains outstanding.

## Baseline and artifact identity

- Clean starting branch: `codex/issue-99-semantic-eval`; HEAD and live `origin/main` both `ac9bee9962a1096320bfffb27309cb58263bb7ed` (PR #210 merge).
- Pixel 9a, Android 16 / API 36, serial `55191JEBF03764`.
- Gemma 3n E4B IT INT4, 4,919,541,760 bytes; actual isolated internal model SHA-256 `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4` verified before inference.
- Reused installed PR #210 Step 4A package `com.negi.survey.local.issue98` and its test package. App SHA-256 `e443afce369fa297bcbce3f1bb691290f1d981d2f8ccbdc720159d0ee2dacefe`; test SHA-256 `b57809dd687acc977d775da19e68a72f0239aa916ef698110ca9e0099ce9635b`. Both pulled and matched the existing [artifact record](../../issue98-infrastructure/step4a/artifact-identities.json) before execution. No APK reinstall or data/model replacement.
- The 314 available tracked build-input files under app, nativelib, Gradle and root build configuration match the artifact-builder worktree. Merge versus `cfab0e3` has no build-input diff; recorded harness/source hashes also match. This is artifact reuse, not a newly built APK claiming a new embedded commit label.
- LiteRT-LM 0.20.0: installed arm64 JNI bytes exactly match the cached 0.20.0 AAR after standard NDK 29 symbol stripping. Direct unstripped-versus-installed hash comparison differed; stripping reproduces installed SHA-256 `1114aeaad22086d9fb3454d1949fe1bfd829bbb05a60277772ceacfbb245254d`. ELF build IDs also match. This supplemental check completed during the primary run; pre-run provenance used the exact recorded APK identities.
- Installed and source `survey_config_sw_10.yaml` SHA-256 `8dc233b93569de815ad36257019e2418839c3351a77e87bb84f8421eff33cc32` match. Strict GPU only, fallback prohibited. Effective EVAL/FOLLOWUP temperature 1.0, top-K 64, top-P 0.95, maximum tokens 4096; no sampling overrides or experiments.

Full identities and selected source hashes: [identities.json](identities.json).

## Semantic review

Exact Q12: `Ukame huharibu mahindi yako zaidi wakati gani? Kwa mfano, yakiwa madogo, yakitoa maua, yakianza kuzaa, au wakati gani mwingine?`

Historical partial answer: `Ukame ni mbaya wakati wowote, lakini hasa mvua zikikatika mapema.` This identifies early rain cessation, without explicitly identifying a maize growth stage. Retain `GENERATE` provisionally. This is AI linguistic analysis, **not qualified human Swahili/agronomy review**. The current production EVAL already explicitly distinguishes rainfall cessation from crop growth stage; no new clarification was needed for the historical fixture in this run.

Q13_COMPLETE: `Kwanza tunaweka chakula cha kutosha familia hadi mavuno yajayo, kisha kidogo kwa mifugo, na kinachobaki tunauza bei ikiwa nzuri.` Household food through the next harvest, subsequent livestock allocation, and selling the remainder when prices are good provide allocation criteria. Exact quantities are not required by the current prompt. Retain `ACHIEVED` and preserve `allocation_decision_criterion`.

Reviewed [Issue #99 including its November 17 update](https://github.com/ishizuki-tech/Survey2026/issues/99), its empty comment list, and [merged PR #192](https://github.com/ishizuki-tech/Survey2026/pull/192). The October 8 raw path `build/real-model-validation/20261008T194133Z/results.ndjson` was not located in the bounded local file search; the original 2/2 findings remain issue-record history, not newly audited raw evidence. The existing [Q12/Q13 investigation](../../../issue-99-q12-q13-investigation.md) describes later experiments; those are not additional runs in this comparison.

## A0 results and stage classification

| Fixture | Runs | Raw score / follow-up flag | Policy / expectation |
| --- | --- | --- | --- |
| Q12_PARTIAL | 3 | 75 / true, missing `hatua ya ukuaji wa mahindi` each time | GENERATE, 3/3 match |
| Q13_COMPLETE | 3 | 93 / false, empty missing points each time | ACHIEVED, 3/3 match; no FOLLOWUP |
| Q12_COMPLETE | 1 | 95 / false, empty missing points | ACHIEVED, match |
| Q12_UNHELPFUL | 1 | 65 / true, **empty missing points** | FAILURE, expected GENERATE |
| Q13_PARTIAL | 1 | 45 / true, `allocation_decision_criterion` | GENERATE, match |
| Q13_UNHELPFUL | 1 | 25 / true, `allocation_decision_criterion` | GENERATE, match |

Fixture order follows the existing selector's source order, not argument order. All selected IDs were checked in captured output. `NODE_IDS` remains available but was not combined with `FIXTURE_IDS`.

- **Raw model judgment:** the historical Q12 incomplete-as-complete decision and Q13 unnecessary-follow-up decision did not reproduce in 3/3 runs each. This does not invalidate the historical observations or establish a cause for their absence.
- **Policy admission:** Q12_UNHELPFUL produced syntactically valid JSON with contradictory fields: `{"score": 65, "missing_points": [], "followup_needed": true}`. Strict policy correctly failed closed. The harness labels this `MALFORMED_EVAL`; it is a model contract contradiction, not a JSON syntax failure or runtime failure. One observation does not establish reproducibility or a new regression versus another build. No parser/policy change is warranted.
- **User-facing FOLLOWUP:** all three Q12_PARTIAL questions were `Ukame huharibu mahindi yako wakati nini zaidi?`. They passed format/duplicate admission and were persisted, but do not explicitly ask for the growth stage and have suspect wording. Q13 partial/unhelpful generated questions likewise require semantic/Swahili review; policy acceptance is not language-quality acceptance. Raw and persisted questions are retained, without silently repairing wording.
- **Harness classification:** nine `SEMANTIC_REVIEW`, one `MALFORMED_EVAL`. Nine expected decisions matched; there is no ten-fixture semantic-quality PASS claim. Q13_COMPLETE generated no question, so its historical redundant wording could not be reassessed as a newly generated output.

Exact raw outputs, flags, canonical missing points, admission, accepted questions, sampling, and observed latencies: [primary](A0-primary-results.ndjson), [controls](A0-controls-results.ndjson). These are unchanged schema-v2 harness records containing controlled fixture text only. Observed latency fields are retained as emitted; FOLLOWUP timing is not an independently instrumented native-only duration.

## A1 decision

No candidate was evaluated or adopted. The six historical-target repetitions matched expectations; the remaining Q12_UNHELPFUL contract failure was observed only once within the authorized initial ten evaluations. A reproducible relevant EVAL defect, the prerequisite for A1, was not established. No extra repetitions, prompt tuning, fixture changes, new IDs, or runtime infrastructure were added. The FOLLOWUP concerns are a separate stage and do not justify changing EVAL to force different wording.

## Runtime and validation coverage

Two isolated instrumentation invocations succeeded (`OK (1 test)` each). Total: **10 fixture EVAL, 5 additional FOLLOWUP, 0 re-evaluation, 15 confirmed native terminals**. Both sessions confirmed GPU initialization with fallback prohibited, one terminal cleanup, and `afterClass` reuse of that cleanup. No runtime errors, timeouts, unresolved cancellation, cleanup failures, or native crashes were observed. Raw model contract failure did not constitute unsafe runtime termination. Whisper was not invoked.

The primary cleanup was verified before starting controls. [Primary runtime](A0-primary-runtime.txt) and [control runtime](A0-controls-runtime.txt) contain only this task's appended events, excluding prior sessions. [Comparison summary](comparison.json) records per-fixture decisions, timing, and call counts. Instrumentation transcripts are included separately.

Each invocation used this unchanged command structure:

```text
adb -s 55191JEBF03764 shell am instrument -w -r
  -e clearPackageData false -e useTestStorageService false
  -e class com.negi.survey.screens.RealLiteRtAiFollowupFlowInstrumentationTest#q7_q16_real_model_fixture_runner
  -e ISSUE98_STRICT_RUNTIME true -e ACCELERATOR GPU
  -e configAsset survey_config_sw_10.yaml
  -e FIXTURE_IDS <selection> -e ITERATIONS <count> -e RESULT_RUN_ID <run>
  com.negi.survey.local.issue98.test/androidx.test.runner.AndroidJUnitRunner
```

Primary: selection `Q12_PARTIAL,Q13_COMPLETE`, count `3`, run `issue99_step1_A0_primary_20261202`. Controls: selection `Q12_COMPLETE,Q12_UNHELPFUL,Q13_PARTIAL,Q13_UNHELPFUL`, count `1`, run `issue99_step1_A0_controls_20261202`. Do not replay after any unsafe runtime outcome without resolving it; do not rerun these IDs into the same append-only result files.

No application/config/test source changed, so focused/integrated JVM, lint and rebuild were not repeated against identical source/artifacts. CI, release/signing, other-device, held-out-answer and multi-turn acceptance were not run. Documentation/evidence verification uses `git diff --check`, review of every new text artifact, JSON/NDJSON parsing, runtime/count assertions, and `shasum -a 256 -c SHA256SUMS` from this directory.

## Remaining acceptance and next action

Qualified Swahili/agronomy review of Q12 remains required. Retain the historical fixtures and keep Issues #98/#99 open. A separately bounded follow-on should establish whether the Q12_UNHELPFUL contradiction repeats before considering one EVAL correction, and review the accepted FOLLOWUP questions with a qualified reviewer under the wording-quality scope of #100. No current root cause for model variability or FOLLOWUP semantic drift is proven.

Only this repository-relative evidence directory was added. APK/model binaries, large logs, credentials and unrelated application data are excluded. No staging, commit, push, PR, issue mutation, branch creation or other worktree modification was performed.
