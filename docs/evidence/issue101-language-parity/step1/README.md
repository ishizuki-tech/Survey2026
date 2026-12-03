# Issue #101 Step 1 — English fixture準備・中断再開後の部分証跡

2026-12-02–03（利用者のAmerica/Los_Angeles日付）。英語30-case matrixの実装と決定論的検証は完了したが、最初の実機fixtureが回答送信前のCompose UI待機で失敗した。**英語EVAL/FOLLOWUPのモデル出力は0件。Issue #101の意味品質受入・parity完了は主張しない。** 安全制御とcleanup契約は変更せず、失敗後の再試行・追加Swahili実験は行っていない。

## 基準と再開監査

- Worktree `/private/tmp/Survey2026-issue-101-language-parity`、branch `codex/issue-101-language-parity`。開始時clean。HEADと開始時に照会した最新origin/mainはともに `c3fe1dae605443f30f0feaa8882c46cd1e566172`。
- [Issue #101](https://github.com/ishizuki-tech/Survey2026/issues/101)、merged [PR #210](https://github.com/ishizuki-tech/Survey2026/pull/210)、[PR #211](https://github.com/ishizuki-tech/Survey2026/pull/211)、[PR #212](https://github.com/ishizuki-tech/Survey2026/pull/212)を読取。Issue metadataは変更していない。
- 利用制限による中断前のホストscriptは、欠損resultの`adb ls`標準出力を空bytesと比較するpreflight assertionで停止していた。remoteエラー文字列が標準出力に返るため誤判定したもので、instrumentation開始前。再開時にhost process一覧、端末target PID、既存result一覧、runtime tailを確認し、Issue101 resultなし・進行中の実験なし・前セッションcleanup確認済みと判定した。存在確認のみ`test -e`のreturn codeへ修正し、未実行run IDで1 invocationを開始した。
- 完了済みビルド、focused/integrated JVM、lint、決定論的Android testsを再利用。成功fixtureの再実行は0件。今回のホストscript変更はローカル収集用だけで、新しいbenchmark frameworkやruntime infrastructureは追加していない。
- 一度試した`dumpsys activity instrumentation`はこのOSで未対応だったため、process一覧・`dumpsys activity processes`・result/runtime記録で照合した。最終target app PIDなし。test APKのcached Activity processは残っていたが、実行中instrumentationとしては扱っていない。

## Fixture coverageと変更範囲

[fixture-definitions.json](fixture-definitions.json)に、10 node × COMPLETE/PARTIAL/UNHELPFULの**英語30件**、対応する元Swahili回答、各expected decision、supplied/unresolved information、exact/required/allowed missing IDs、曖昧性を収録した。Q14bのANIMALS/FREQUENCYとQ15のREASONという追加PARTIAL **3件**も英訳済み。追加matrixの元のrepeat定義は保持したが、今回は実行していない。

- 元の回答文、数値、単位、固有地名、欠落情報を保存。例: Q08は10%・2 bags/acre・20 days、Q09は30% plants、Q10は4 months・20 bags/acre、Q11は10 bags/acre、Q14bは2 cows・chickens・dry season daily、Q16はGithunguri・same-day cash。
- 元Swahili定義をtestSharedへ移動。回答literalと期待値はbyte単位で維持し、移動したdefinition block全体もvisibility差だけ正規化して旧HEADと照合した。Swahili source order、default config、Issue98追加matrixとrepeatsは維持。[validation.json](validation.json)にhash照合結果を保存。
- `configAsset`が未指定なら従来どおりSwahili。`survey_config10.yaml`は英語、`survey_config_sw_10.yaml`はSwahiliを選ぶ。任意の`FIXTURE_LANGUAGE=en|sw`はconfigと一致する必要があり、unknown/empty config・言語不一致を拒否する。言語指定だけでconfigを暗黙変更しない。
- 既存`FIXTURE_IDS`/`NODE_IDS`とsource orderをそのまま利用。対応対象はstrict-supportedの`q7_q16_real_model_fixture_runner`。Whisper handoff等を実行対象に拡張していない。
- evidenceの`expectedLanguage`を選択言語から記録し、generated FOLLOWUPのmanual-review noteとQ14bの狭いdirect-reaskチェックを英語にも対応させた。実機で`expectedLanguage=en`は確認したが、生成がないため英語FOLLOWUP noteの実表示・品質は未観測。共有expectation説明中の`wakati mwingine`は元fixture由来で、英語回答の`Sometimes`に対応する。
- `StrictHarnessSession`、strict method guard、fallback/terminal cleanup、production Kotlin/YAML、dependencies、native/ASR設定は変更なし。

変更ファイルと目的:

| ファイル | 目的 |
| --- | --- |
| `app/src/androidTest/java/com/negi/survey/screens/RealLiteRtAiFollowupFlowInstrumentationTest.kt` | 言語選択・fixture catalog利用・言語metadata/note・英語direct-reaskチェック |
| `app/src/testShared/kotlin/com/negi/survey/FollowupSemanticFixtures.kt` | 元Swahili定義を保持した共有catalogと33件の英訳 |
| `app/src/testShared/kotlin/com/negi/survey/FixtureLanguage.kt` | test-onlyのconfig/言語pairingと不一致拒否 |
| `app/src/testShared/kotlin/com/negi/survey/EnglishFixtureTest.kt` | matrix完全性、期待値保存、selector、pairing、component別PARTIAL検証 |
| `app/src/test/kotlin/com/negi/survey/EnglishConfigurationFixtureTest.kt` | actual YAMLのcanonical IDs、samplingとQ13 catalog非対称性の検証 |
| このevidence directory | raw capture、fixture定義、identity、比較・制約・検証結果 |

## 実行件数と英語結果

優先予定はQ11/Q12/Q13/Q14b/Q15各3件の15 initial EVAL、安全完了時だけ残り5問へ拡張し上限30 initial EVAL。selectorはsource orderを維持するため、最初はQ11_PARTIALだった。

| Node | COMPLETE | PARTIAL | UNHELPFUL |
| --- | --- | --- | --- |
| Q07 | 未実行 | 未実行 | 未実行 |
| Q08 | 未実行 | 未実行 | 未実行 |
| Q09 | 未実行 | 未実行 | 未実行 |
| Q10 | 未実行 | 未実行 | 未実行 |
| Q11 | 未実行 | **UI失敗、回答未送信、モデル未呼出し** | 未実行 |
| Q12 | 未実行 | 未実行 | 未実行 |
| Q13 | 未実行 | 未実行 | 未実行 |
| Q14b | 未実行 | 未実行 | 未実行 |
| Q15 | 未実行 | 未実行 | 未実行 |
| Q16 | 未実行 | 未実行 | 未実行 |

1 fixture attempt / 1 error record / **0 completed semantic fixtures、0 native EVAL、0 FOLLOWUP、0 re-EVAL**。残り29 fixtureは未試行。追加Swahili 0/最大3。初期budgetを使い切ったわけではないが、runtime失敗の自動再試行を禁じる制約に従い停止した。

- [raw result](A0-priority-results.ndjson): `RUNTIME_ERROR`、`rawEval=""`、`evalError="Condition still not satisfied after 15000 ms"`、`composerRole=UNKNOWN`。raw `productionPolicyDecision=FAILURE`と`productionParseSuccess=false`はfailure recordの値であり、**モデルのEVAL不正・意味判定失敗ではない**。`unexpectedNoFollowup=true`もUI失敗から作られた記録であり、モデルが必要なFOLLOWUPを拒否した証拠にはしない。
- [task-filtered logcat](A0-priority-logcat.txt): `awaitMainComposerInput`で`No compose hierarchies found in the app`。回答送信ログもstrict requestイベントもない。画面消失の根因・言語との因果関係は未確定。待機時間を伸ばす修正、Activity/runtime変更、再試行はしていない。
- `evalTimedOut=false`はモデルstep timeoutが起きていないことを表す。UI待機timeoutは別の失敗である。EVAL/FOLLOWUP latencyはnull、failure recordの`overallElapsedMs=0`は構築時のplaceholderで実測0msではない。
- 不要/予期しないFOLLOWUP率、EVAL validity率、admission一致率、canonical ID欠落率は**算出不能（有効な英語モデル評価の分母0）**。英語文法・自然さ・意味的関連・非反復・回答しやすさも未評価。

## English/Swahili比較可能性

[comparison JSON](cross-language-comparison.json)に**変更していないA0のみ25 records**の参照、fixture一致、raw EVAL、missing IDs、FOLLOWUP、sampling、latency、関連source hash照合を保存した。#98のA1/A2、#100のA1はbaselineに含めていない。過去証跡のSHA256SUMSは全件成功（#98:35、#99:9、#100:25 entries）。

これは歴史的なproduction-configuration比較の準備・制約評価であり、同時期のmatched experimentではない。英語モデル結果が0件なので、以下のSwahili所見に対応する英語の良否はすべて**未判定**。

| 所有Issue / A0 fixture | 歴史的Swahili所見 | 今回の英語 |
| --- | --- | --- |
| #98 Q14b COMPLETE / Q15 COMPLETE | 両方ACHIEVED、missing空 | 未実行 |
| #98 Q14b PARTIAL_ANIMALS | 頻度欠落なのにACHIEVED、`feeding_frequency`欠落 | 英訳定義のみ |
| #98 Q14b PARTIAL_FREQUENCY | 動物欠落なのにACHIEVED、`animals`欠落 | 英訳定義のみ |
| #98 Q15 PARTIAL_REASON | source欠落なのにACHIEVED、`seed_source`欠落 | 英訳定義のみ |
| #98 Q15 PARTIAL / Q14b,Q15 UNHELPFUL（repeats含む） | GENERATE、期待canonical IDs。A0全体7/10期待一致 | 未実行 |
| #99 Q12 PARTIAL | 3/3 GENERATE、growth stage不足。FOLLOWUPの言い回し・焦点に懸念 | 未実行 |
| #99 Q12 COMPLETE / UNHELPFUL | COMPLETEはACHIEVED。UNHELPFULは`missing_points=[]`かつ`followup_needed=true`、policy FAILURE | 未実行 |
| #99 Q13 COMPLETE / PARTIAL / UNHELPFUL | COMPLETE 3/3 ACHIEVED。後2つGENERATE、`allocation_decision_criterion` | 未実行 |
| #100 Q13 A0（独立first-turn 5件） | EVALは期待一致。PARTIAL/UNHELPFULの受理質問に意味逸脱・文法/自然さ問題。暫定5/10・3/10 | 未実行 |

#98の3件はcanonical文字列の誤記ではなく、不足componentをmissing一覧に出さず完全扱いしたfailure。今回これが英語でも起きるかは不明。#99 Q12_UNHELPFULはJSON syntax failureではなく矛盾したEVAL fieldsをpolicyがfail closedしたもの。#100のformat/policy受理は言語品質合格と同義ではない。Swahiliの5次元rubric（各0–2）は暫定AI補助評価であり、母語話者承認は未完。

モデルは同じGemma 3n E4B IT INT4 SHA-256、同じPixel 9a/API36、LiteRT-LM 0.20.0 native library。同じ関連production source hashesを確認した。APKは今回再buildした別hashであり、旧APKと同一binaryとは主張しない。#98 Step3はPR210最終cleanup修正前の歴史的harness、#99/#100は最終修正後のharnessで、この差も比較JSONに記録した。

### 質問・fixture期待の非同等性と曖昧性

原質問10対は同じ概念を尋ねていると暫定的に照合した。明確に異なるrespondent-facing targetは見つからなかったが、翻訳と農学的意味の専門家承認ではない。実効EVALの指示・契約は以下で非同等となる。

- **Q11:** Swahiliだけにbag countと「最低継続収量からswitch thresholdを認める」明示指示、および専用FOLLOWUP指示がある。元COMPLETEは10 bags/acreで継続する回答で、total bags・閾値未満での明示的switchはない。歴史的ACHIEVED期待を保持し、英語でGENERATEしても直ちに確定model欠陥としない。
- **Q12:** Swahiliには早期降雨停止だけではgrowth stage未回答という明示指示がある。英語もgrowth stageをtargetとするが、その補足がない。PARTIALの同等性は天候時期を述べgrowth stageを省略する点にある。農学・Swahili reviewerの確認はなお必要。
- **Q13:** Swahiliだけに`allocation_decision_criterion` catalogと詳細なEVAL指示（数量を要求しない等）がある。英語にはcatalogがないため、英語Q13へそのcanonical IDを要求しない。原質問は配分判断を尋ねる同じ概念だが、構造化契約・判定指示の厳密なparityは成立しない。
- **Q09 COMPLETE:** 両言語とも袋数のloss thresholdを問うのにfixtureは30%の被害株率を答える。元ACHIEVED期待はそのまま維持したが、袋数は導けないため期待自体が曖昧。GENERATEを確定failureと扱わない。
- **Q08 COMPLETE:** 10%と約2 bags/acreを併記し、回答の単位・数量関係を補正せず保存した。質問はbagsを求めるが、面積基準の補足をどう扱うかはreview対象。
- **Q14b PARTIAL:** `sometimes`/`wakati mwingine`が定性的な頻度を供給し得る。`animals`は必須、`feeding_frequency`はallowedであって必須ではない。両方を無条件にmissingとする期待へ変更していない。

### Samplingとoutput budget

| 設定 | English | Swahili |
| --- | --- | --- |
| top-K / top-P | 1 / 0.0 | 64 / 0.95 |
| global temperature | 0.0 | 1.0 |
| Q11 EVAL / FOLLOWUP temperature | 0.0 / 0.0 | **0.0 / 0.3** |
| 他9問 EVAL / FOLLOWUP temperature | 0.0 / 0.0 | 1.0 / 1.0 |
| max tokens | **1024** | **4096** |

英語の値は今回初期化modelのmetadataで確認したが、inferenceへの実適用は未観測。Swahiliは過去raw metadataと現行YAML・resolver/testsを照合。samplingは変更していない。温度だけでなくtop-K/P、max tokens、Q11/Q12/Q13指示差も交絡する。将来比較できてもproduction configurationのbehavioral parityであり、言語能力固有差の実験ではない。各1観測から統計的なfailure rateを主張しない。

## Runtime安全性・latency

[execution-summary.json](execution-summary.json)、[runtime](A0-priority-runtime.txt)、[instrumentation](A0-priority-instrumentation.txt)に失敗を含めて保存。GPU initializationはfallback=PROHIBITEDで確認。requestとnative-terminalはともに0イベントなので、native inference completionを1件以上確認したとは主張しない。最初のfixture failureでstrict guardがSTOPし、terminal cleanup 1回をCONFIRMED、afterClassでREUSED CONFIRMED。captured logcatにCPU fallback・native crashは見つからない。cleanup後のtarget process不在も確認した。

device logcat timestampsによる壁時計値は、GPU初期化11.771秒、UI待機ログ18.324秒（設定timeout15秒）、cleanup 1.624秒。instrumentation総時間44.389秒。EVAL/FOLLOWUP latencyは未測定。失敗recordの0msをlatencyとして採用しない。

raw NDJSONはapp-private captureとSHA-256一致（`c9871cf547d541ac87330ca593345f0204fbc98466a81c07c581fcf6d75b976e`）。runtimeはこのinvocationの追記部分だけを保存した。instrumentation transcriptのfailure 3件は同じ失敗がtest/teardown/afterClassへ伝播したもので、3 fixtureや3回のnative失敗ではない。retry、unsafe stateの自動restart、Whisper、production data置換、device model変更は行っていない。隔離app/test APKは検証版のまま保持した。

## 決定論的検証・APK検査

[validation.json](validation.json)、[identities.json](identities.json)、[deterministic-instrumentation.txt](deterministic-instrumentation.txt)を参照。

- focused JVM **31/31**、integrated JVM **705/705**（92 classes、failure/error/skip 0）。integrated suiteは最終test-only実装後に1回だけ実行し、再開時は再利用した。
- Android deterministic **18/18**（EnglishFixtureTest 4、StrictInfrastructureTest 14）。実モデルsemantic testの成功とは区別する。
- isolated app + androidTest APK、production debug APK build成功。production appは端末へinstallしていない。
- lintDebug **0 errors、85 warnings**。既存警告を抑制していない。release/CI/native-speaker/real interview/他device試験は未実施。
- default production APKとisolated app APKのDEXにfixture/test-only classesがないことを確認し、androidTest APKにはcatalogと言語classが含まれることも確認した。両app APK内のEN/SW YAML bytesはsourceと一致。
- sourceとAPK内native libraryのSHA照合、resolved graphでLiteRT-LM **0.20.0**を確認。既存modelを再hashし、4,919,541,760 bytes / `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`と一致。
- 初回のJVM buildは新worktreeの同梱Swahili ASR asset欠損で失敗。既存PR210 builderのignored ASR資材2件をこのworktreeへコピーし、既存Swahili検証taskを通過後にbuildした。deviceモデルの置換・ASR実行ではない。

実行済みcommands（`JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`、`ANDROID_HOME=/Users/negi/Library/Android/sdk`）:

```text
# Common safe flags:
--no-daemon -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false

# Focused tests + isolated artifacts, with -PlocalBuild=true -Papp.applicationIdSuffix=.issue98:
./gradlew :app:testDebugUnitTest --tests '*English*FixtureTest' --tests '*StrictInfrastructureTest' --tests '*Issue98RuntimeSafetyTest' --tests '*PhaseSamplingConfigTest' :app:assembleDebugAndroidTest [common + isolated flags]
# Earlier successful focused build also included :app:assembleDebug and :app:assembleDebugAndroidTest.

# Integrated suite once, lint, production debug artifact and resolved graph:
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:dependencies --configuration debugRuntimeClasspath [common flags]

# Deterministic Android only:
adb -s 55191JEBF03764 shell am instrument -w -r -e clearPackageData false -e useTestStorageService false -e class com.negi.survey.EnglishFixtureTest,com.negi.survey.StrictInfrastructureTest com.negi.survey.local.issue98.test/androidx.test.runner.AndroidJUnitRunner
```

実モデルinvocationの完全なargvは[A0-priority-command.json](A0-priority-command.json)。各run IDはappend-onlyのため同じIDへ再実行しない。この失敗後の推論再開をこのREADMEで許可するものではない。

## 次の作業とIssue101の残件

1. 別途scopeを定め、`awaitMainComposerInput`時のCompose hierarchy消失の原因を調べる。foreground/Activity状態とJUnit/Compose ruleの起動順を確認し、英語固有原因と断定しない。時間延長やruntime lifecycle変更を先行させない。
2. 安全なUI経路を確認できてから、未完の英語semantic matrixを新たに範囲・budget明示して検証する。今回成功したモデルfixtureはないが、失敗したQ11_PARTIALの自動retryは行わない。
3. Q09/Q11等のfixture期待の曖昧性、Q11/Q12/Q13設定差、token budgetとsampling差を保持したまま比較解釈する。Q12農学/Swahili確認と#100母語話者reviewは別途必要。
4. 完了したのはfixture matrix・期待値文書・言語選択・決定論的検証・artifact/evidence同一性。未完は英語実モデルEVAL validity/admission、missing情報/canonical completeness、不要/予期しないFOLLOWUP率、文章品質、answered-second-turn重複・rephrase、実測parity、必要に応じたfocused Issueへの割当。英語の新しいsemantic defectは確定していないためIssueを作成していない。

Issues #98/#99/#100/#101は変更せずopenのまま。staging、commit、push、PR、merge、tag、他worktree変更なし。binary、credentials、private respondent dataはevidenceへ含めない。

分類: **ISSUE101_BLOCKED_WITH_EVIDENCE**
