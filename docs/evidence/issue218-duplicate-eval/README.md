# Issue #218 — duplicate EVAL JSON regression evidence

[Issue #218](https://github.com/ishizuki-tech/Survey2026/issues/218) independently tracks the December 4, 2026 Swahili Q15 incident on Galaxy S25 (SM-S931U1), production Build 194 / LiteRT-LM 0.20.0. Two identical EVAL JSON objects were returned consecutively; strict validation correctly rejected the ambiguous output. Original callback payloads are unavailable, so the earliest duplication boundary remains unknown.

[Issue #77](https://github.com/ishizuki-tech/Survey2026/issues/77) is historical related context and remains closed. A common root cause or regression has not been established.

## Preserved investigation results

The completed Pixel 9a investigation used LiteRT-LM 0.20.0. Historical step labels are retained only to identify the existing evidence:

| Step | Default EVALs | Constrained EVALs | Message callbacks | Limitation |
| --- | ---: | ---: | ---: | --- |
| 77A | 3 | 3 | 108 | Q15 temperature forced to 0 instead of production 1.0 |
| 77B | 10 | 9 | 379 | Configured per-node sampling; final constrained native stage incomplete |
| 77C | 2 | 0 | 36 | Q15 production sampling verified; no completed matched pairs |
| Total | 15 | 12 | 523 | 27 completed EVALs across differing conditions |

No duplicate EVAL, callback ownership anomaly or mismatch between captured SDK callback concatenation and repository/collected output was observed in these completed calls. This heterogeneous, bounded sample does not establish Galaxy reproduction, a shared cause with the historical incident, schema superiority or defect resolution.

Production Q15 uses temperature **1.0**, top-k **64**, top-p **0.95**, GPU and an EVAL output cap of **64 tokens**. Step 77B used configured per-node sampling, including Q11's temperature-zero override. Step 77C checked Q15's actual SDK sampler. Step 77A's temperature-zero results are not production-equivalent Q15 validation.

The final campaign stopped when an independent host deadline expired during Whisper transcription: the host stage window was **120.020 seconds**. The isolated diagnostic process was terminated; Whisper completion and native cleanup remain **unconfirmed**. Process termination is not successful native cleanup or a reproduced spontaneous native crash. This diagnostic limitation does not establish the cause of the EVAL incident.

The investigation is complete with root cause unresolved. No production correction is justified by the available evidence. Preserve strict fail-closed parsing and default-disabled optional JSON Schema. The raw/private investigation artifacts remain separately preserved and are not included here.

## Deterministic regression scope

`SurveyAiPolicyTest.issue218_identical_and_contradictory_eval_objects_fail_closed` verifies that a valid single-object control is accepted and identical/contradictory object pairs are rejected with no separator, a space, LF or CRLF. It exercises existing production admission logic without native inference.

This test-only change preserves production source, parser, configuration, prompts, sampling, routing, dependencies and runtime behavior. Live replay runners, deadline controllers, native-stage gates, incomplete capture tooling and private respondent content are excluded. Passing JVM tests protect strict rejection; they do not reproduce the model defect or establish a fix. Issue #218 remains unresolved, and no additional device inference is part of this change.

## Validation for this test-only change

Focused JVM validation: **15 tests, zero failures/errors/skips**, including the Issue #218 regression.

```bash
./gradlew :app:testDebugUnitTest --tests com.negi.survey.vm.SurveyAiPolicyTest --no-daemon \
  -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false
```

Whitespace and two-file scope checks passed. No new device/model inference, CI or release validation was performed.
