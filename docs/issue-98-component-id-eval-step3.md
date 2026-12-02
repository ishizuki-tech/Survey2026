# Issue #98 Step 3 — 最終結果

分類: **ISSUE98_NO_CHANGE_RECOMMENDED**。理由は「baseline が合格した」ではなく、**prompt-only A1 と sampling-only A2 が比較上の改善を示さなかったため**。PARTIAL 3 ケースの component-ID 省略と誤った ACHIEVED が残る。Issue #98 の解決・受入完了は主張しない。

## Baseline と実行環境

- Worktree `/private/tmp/Survey2026-issue-98-component-id-eval`、branch `codex/issue-98-component-id-eval`。
- HEAD / 最終 fetch 後 origin/main: `036febd19c6328975c85af3946ad9729f3edb696`。関連する main の進行なし。
- Step 1 / Step 2 の報告は無変更。元の Issue #186 worktree は変更していない。
- Pixel 9a / Android 16 / API 36、serial `55191JEBF03764`。resolved graph は `com.google.ai.edge.litertlm:litertlm-android:0.20.0`。
- Gemma 3n E4B IT INT4: 4,919,541,760 bytes、SHA-256 `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。既存 shared file と、新規の専用 private copy の hash を双方確認。
- 専用 package `com.negi.survey.local.issue98` / `.test` が未使用と確認して新規インストール。以後の更新もこの2 packageだけ。production / 他 test app の overwrite・uninstall・clear-data、既存モデルの変更・download、Whisper 呼出し、manual UX testing はない。
- SW baseline YAML SHA-256 `8dc233b93569de815ad36257019e2418839c3351a77e87bb84f8421eff33cc32`。EN YAML も無変更。
- 実験ごとの exact APK/config hash、commit、fixture selection は `/private/tmp/issue98-step3-evidence/A0-metadata.json`、`A1-metadata.json`、`A2-metadata.json`。raw NDJSON、source diff、instrumentation/logcat も同ディレクトリに分離保存。

## 最小 test seam と停止条件

`LiteRtLM.initialize` と `initializeIfNeeded` に per-initialization `allowCpuFallback: Boolean = true` を追加。既存 production call sites は変更せず default=true を維持した。GPU exception の catch 先頭で判定し、false の場合は CPU config/Engine 構築に入る前に元の例外を再送出する。失敗時の破棄と所有権は既存 outer initialization owner に任せ、native lifecycle を変更していない。mutable global flag は追加していない。

`ISSUE98_STRICT_RUNTIME=true` の harness は同引数 false で GPU を初期化し、外側 CPU fallback に入らない。各 EVAL/FOLLOWUP の logical Flow 完了だけでは進まず、既存 `RepositoryTraceEvent.Finished` の `native-terminated`、error=null、generation safepoint と同一 Engine identity を確認する。修復失敗、timeout、error、未確認状態は shared test session を停止し、後続 request/fixture を拒否する。イベントは app-private file に fsync して保存する。

最終 teardown は repository gate の session exit を待ち、既存の generation retirement / teardown join と HEALTHY・generation不在の確認を使用する。callback、close呼出し、delay を完了の代用にしていない。既定 instrumentation は従来の実行分岐を保持。

実機では各候補1回ずつ計 **GPU init 3回**、**EVAL 26回 + FOLLOWUP 11回 = 37 native requests** が確認付きで完了。native-terminal confirmation **37/37**、最終 cleanup confirmation **3/3**。対象PIDで unexpected fallback / native crash / timeout / STOP は **0**。cold A0 init 約51.5秒、cache利用の A1/A2 約7.8/7.7秒。latencyの性能比較は主張しない。

## A0 / A1 / A2 比較

各セルは **observed canonical IDs / score / admission / observed EVAL latency(ms)**。全実行 **26/26 strict JSON parse 成功**、unknown/duplicate ID、false missing ID は0。raw order と JSON全体は NDJSON に保存。latency は既存 UI runner の観測値で、native修復待機等を含み、純粋なtoken生成時間ではない。

| Fixture | Expected IDs | A0 | A1 | A2 |
|---|---|---|---|---|
| Q14b_COMPLETE | ∅ | ∅ / 95 / ACHIEVED / 10270 | ∅ / 95 / ACHIEVED / 10311 | ∅ / 95 / ACHIEVED / 10506 |
| Q15_COMPLETE | ∅ | ∅ / 95 / ACHIEVED / 8883 | ∅ / 93 / ACHIEVED / 8519 | ∅ / 95 / ACHIEVED / 9324 |
| Q14b_PARTIAL_ANIMALS | feeding_frequency | ∅ / 93 / ACHIEVED / 8083 | ∅ / 95 / ACHIEVED / 8578 | ∅ / 95 / ACHIEVED / 8579 |
| Q14b_PARTIAL_FREQUENCY | animals | ∅ / 95 / ACHIEVED / 8003 | ∅ / 95 / ACHIEVED / 7891 | ∅ / 95 / ACHIEVED / 8238 |
| Q15_PARTIAL | source_reason | source_reason / 65 / GENERATE / 9250 | source_reason / 75 / GENERATE / 8532 | source_reason / 75 / GENERATE / 9662 |
| Q15_PARTIAL_REASON | seed_source | ∅ / 95 / ACHIEVED / 8675 | ∅ / 95 / ACHIEVED / 7742 | ∅ / 95 / ACHIEVED / 9199 |
| Q14b_UNHELPFUL | animals, feeding_frequency | animals, feeding_frequency / 65 / GENERATE / 9741 | animals, feeding_frequency / 65 / GENERATE / 9632 | 未実行 |
| Q15_UNHELPFUL | seed_source, source_reason | seed_source, source_reason / 65 / GENERATE / 9759 | seed_source, source_reason / 65 / GENERATE / 9776 | 未実行 |
| Q14b_UNHELPFUL_REPEAT | animals, feeding_frequency | animals, feeding_frequency / 65 / GENERATE / 9677 | animals, feeding_frequency / 65 / GENERATE / 9580 | 未実行 |
| Q15_UNHELPFUL_REPEAT | seed_source, source_reason | seed_source, source_reason / 65 / GENERATE / 9714 | seed_source, source_reason / 65 / GENERATE / 9822 | 未実行 |

- A0: 初期 matrix **5/8** + historical UNHELPFUL 反復 **2/2** = **7/10**。
- A1: 両質問の EVAL だけに独立成分評価と exact ID を明記。sampling/global contract/catalog/FOLLOWUP は維持。初期 **5/8** + 反復 **2/2** = **7/10**、同じ3失敗で未採用。
- A2: prompt は完全に baseline に戻し、Q14b/Q15 の EVAL=0.0 / FOLLOWUP=1.0 のみ変更。top_k=64、top_p=0.95、max_tokens=4096、global temperature=1.0 を維持。失敗3件＋controls3件の **3/6**。改善がないため残り4件へ拡大せず未採用。
- A2 runtime request 境界で EVAL profile=0.0 / FOLLOWUP profile=1.0 を実測記録した。既存 `buildConversationConfig` が profile を SamplerConfig に適用し、config snapshot 比較で Conversation を準備する経路も確認。YAML解析だけを適用確認としていない。native内部の乱数決定性は主張しない。
- historical raw artifact は Step 1 と同じく未取得。既存 fixture の UNHELPFUL inputs を再利用し、今回の2/2成功を過去の2/2失敗の否定には用いない。

失敗の raw は missing_points=[]、score=93または95、followup_needed=false で、policy は contractどおり ACHIEVED を許可した。設定catalog不足やparser failureではなく、モデルが未回答成分を見落とす semantic omission と、それに伴う誤 admission である。有効なsubsetのpolicy admissionは網羅性の証明にはならない。

## 最終差分と production 保持

新しい production YAML は採用せず、asset全体は HEAD と一致する。parser / policy / questionnaire / routing / repository / SLM facade / native lifecycle / dependency は無変更。

変更ファイル（今回6コードファイル＋本報告）:

- `app/src/main/kotlin/com/negi/survey/slm/LiteRtLM.kt`: defaultを保持したfallback禁止seam（9行追加）。
- `app/src/androidTest/java/com/negi/survey/vm/AiViewModelSurveyBaseTest.kt`: strict GPU init、durable safety evidence、確認付きfinal cleanup。
- `app/src/androidTest/java/com/negi/survey/screens/RealLiteRtAiFollowupFlowInstrumentationTest.kt`: strict repository wrapper、opt-in 8ケース＋2反復とsubset選択、ID集合比較、raw fields / runtime sampling evidence。既存fixture期待値と既定選択は維持。
- `app/src/testShared/kotlin/com/negi/survey/StrictHarnessSession.kt`: test-only fail-closed admission。
- `app/src/test/kotlin/com/negi/survey/slm/Issue98RuntimeSafetyTest.kt`: call-count / ordering を含むfocused safety 8件。
- `app/build.gradle.kts`: JVM / Android testsだけにshared Kotlin sourceを登録。
- `docs/issue-98-component-id-eval-step3.md`: 本結果。Step 1/2報告は既存のuntrackedのまま保持。

この seam/harness は実験を可能にした独立した infrastructure 改善として残す。**Issue #98のEVAL修正PRへ自動的に含める提案はしない**。今回stage/commit/push/PR作成・issue操作は行っていない。

## 回帰結果とコマンド

共通環境: `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`、`ANDROID_HOME=/Users/negi/Library/Android/sdk`。共通flags: `--no-daemon -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false`。

- Focused: `./gradlew :app:testDebugUnitTest --tests '*Issue98RuntimeSafetyTest' --tests '*SurveyAiPolicyTest' --tests '*PhaseSamplingConfigTest' --tests '*NativeLifecycle*' :app:assembleDebug :app:assembleDebugAndroidTest` + 共通flags。**60/60**（new safety8、lifecycle35、policy14、sampling3）。失敗/skip=0。
- A1: `:app:testDebugUnitTest --tests '*PhaseSamplingConfigTest' --tests '*SurveyAiPolicyTest' --tests '*SurveyConfigConditionalNavigationTest' :app:assembleDebug` + 共通flags。**37/37** 成功（sampling3、policy14、config20）。
- A2: `:app:testDebugUnitTest --tests '*Issue98RuntimeSafetyTest' --tests '*PhaseSamplingConfigTest' --tests '*SurveyConfigConditionalNavigationTest' :app:assembleDebug :app:assembleDebugAndroidTest` + 共通flags。**31/31** 成功（safety8、sampling3、config20）。
- Real model: `adb -s 55191JEBF03764 shell am instrument -w -r -e class 'com.negi.survey.screens.RealLiteRtAiFollowupFlowInstrumentationTest#q7_q16_real_model_fixture_runner' -e ISSUE98_STRICT_RUNTIME true -e ISSUE98_MATRIX true -e ITERATIONS 1 -e RESULT_RUN_ID <candidate-id> -e clearPackageData false -e useTestStorageService false com.negi.survey.local.issue98.test/androidx.test.runner.AndroidJUnitRunner`。A2のみ `-e ISSUE98_FIXTURES Q14b_COMPLETE,Q15_COMPLETE,Q14b_PARTIAL_ANIMALS,Q14b_PARTIAL_FREQUENCY,Q15_PARTIAL,Q15_PARTIAL_REASON`。harness test は各候補1/1成功だが、report-only semantic結果の合格率は上記のとおり。
- 既存 deterministic instrumentation: `SurveyTwoStepFlowTest` と `AiFollowupPersistenceTest` を専用packageの同runnerで実行、**23/23**。original answer / answered history / accumulated evaluation / stale inconsistent result等を確認。モデルやWhisperは使わない。
- 最終: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:dependencies --configuration debugRuntimeClasspath` + 共通flags。統合 **685/685**（89 classes、failure/error/skip=0）、lint **0 errors / 85 warnings**、両APK build成功。全suiteは最終判断後に1回。
- 最終APKを専用packageへ戻した。YAMLはbaseline。追加推論はしていない。モデルと証拠を残し、uninstall/data clearはしていない。
- `git diff --check`、untracked新規fileのwhitespace検査、最終scope確認に成功。latest origin/mainとHEADは同じ。

開発中、closure捕捉によるKotlin smart castとshared Kotlin source-set登録のコンパイル失敗を修正した。失敗logも evidence に保持。最終は成功。既存 Kotlin/JDK警告とlint85件を抑制していない。Step 1の677件を今回の結果として再利用せず、今回追加8件込みの685件を報告する。

## リスク・次の一手

限定標本であり、UNHELPFULの間欠的failureは否定できない。温度0も決定性を保証しない。実機のnative failureを故意に発生させず、failure停止経路はdeterministic testsで検証した。production既定CPU fallbackそのものの実機failure試験は未実施。

回答履歴経路は既存deterministic fixturesで確認したが、Q14b/Q15に実モデルのfollow-up回答を追加するsemantic試験、English実モデルcontrols、包括的言語parity / Swahili自然さ / ASR品質 / CI / release検証は未実施。EN/SW catalog・global契約・未知/重複ID・strict fence・score条件・Q11 sampling等は既存JVM回帰と無変更diffで保持を確認。別issue #99/#100/#101/#185/#208/#201の受入は主張しない。

**次の一手: seam/harnessだけを独立した infrastructure 差分としてレビューする。** Issue #98のEVAL修正PRは提案しないため、修正用commit message / PR titleはなし。PARTIAL欠陥のraw evidenceをIssue #98の継続判断に利用する。

最終分類: `ISSUE98_NO_CHANGE_RECOMMENDED`

```text
## codex/issue-98-component-id-eval...origin/main
 M app/build.gradle.kts
 M app/src/androidTest/java/com/negi/survey/screens/RealLiteRtAiFollowupFlowInstrumentationTest.kt
 M app/src/androidTest/java/com/negi/survey/vm/AiViewModelSurveyBaseTest.kt
 M app/src/main/kotlin/com/negi/survey/slm/LiteRtLM.kt
?? app/src/test/kotlin/com/negi/survey/slm/Issue98RuntimeSafetyTest.kt
?? app/src/testShared/
?? docs/issue-98-component-id-eval-step1.md
?? docs/issue-98-component-id-eval-step2.md
?? docs/issue-98-component-id-eval-step3.md
```
