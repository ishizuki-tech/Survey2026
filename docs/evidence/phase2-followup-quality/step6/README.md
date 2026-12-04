# Phase 2 Step 6 — Q13 targeted FOLLOWUP

2026-12-04。結論: **PHASE2_FOLLOWUP_REJECTED**。PARTIALのmatched pairで候補が継続条件を満たさず停止した。FOLLOWUP **2/8回**、EVAL **0回**、候補1個。UNHELPFULと回答済み第2ターンのモデル生成は実施していない。構造上の受理を言語品質の成功と扱わない。

## 基準と参照

開始時clean、branch `codex/ai-followup-quality`、HEAD `f7929b4c0f1a147bfde0316fe5fdf5f466e7f3b7`。GitHub connectorの`branches/main`で最新mainも同一と確認した。shellの`git ls-remote`はsandboxのDNS制限で失敗したため、その出力をremote確認の根拠にはしていない。

[Issue #100](https://github.com/ishizuki-tech/Survey2026/issues/100)、[PR #192](https://github.com/ishizuki-tech/Survey2026/pull/192)、[PR #212](https://github.com/ishizuki-tech/Survey2026/pull/212)を読取。両PRはmerged、Issue #100はopen。既存EVAL調査を再実行していない。mainの[CI run 47388471586](https://github.com/ishizuki-tech/Survey2026/actions/runs/47388471586)は開始確認時in_progress、終了確認時completed/success。これは基準mainのCIであり、今回の未commit変更のCIではない。workflowを新たに起動していない。

以前の[棄却候補](../../issue100-followup-quality/step1/A1-candidate.patch.txt)はQ13のSwahili指示文を変更した実験で、文法/usabilityと食用への限定が問題だった。今回の候補はその文言の再実行ではない。既存442 evidence filesのhashを保存し、終了時に全件不変を照合した。他worktreeを変更していない。

## 具体的な弱点と単一候補

productionのYAML、SurveyConfigLoaderのresolver、SurveyViewModelの`getFollowupPrompt`/`answeredHistory`、AiViewModelの呼出し・抽出・admission、SurveyAiPolicy、既存テストを確認した。

productionは既にcanonical ID **とSwahiliのDescription**を末尾へ付けている。説明が全くないという問題ではない。一方、Q13の本文は全体目標と元質問・原回答・履歴・EVAL_JSONの列挙で、欠落Descriptionを「今回の単一要求」に結びつけ、既答の用途/順序と未説明の判断基準を切り分ける指示が弱い。この情報整理を候補の対象とした。

`TargetedFollowupCandidate`はtestShared専用。F0はcanonical configurationそのまま。F1はmemory上でQ13の`followupPrompt`のみ置換し、既答・質問済み履歴・未解決Description・次の単一要求を明示する。判断基準を聞き、用途や量の列挙だけを判断基準と扱わず、既答と意味上同じ質問を繰り返さないよう指示した。変更の範囲はこの1候補だけ。生成質問の固定templateやfixture固有の例示回答は入れていない。

共通system prompt、resolved componentの追記、sampling、出力上限、モデル、依存関係、MODEL-only方針、上限2問、EVAL/policy/routing/persistenceは不変。shipped source/YAML変更なし。候補をapp本体DEXに含まないこととtest DEXに含むことを確認した。

## 非推論gateとadmission

既存`ComponentAssessmentInputs.validate`、`ComponentAssessmentSendCapture`、`AiViewModelSurveyBase`、`StrictHarnessSession`を再利用した。新しいruntime ownershipやtest frameworkは導入していない。

F0/F1 × Q13_PARTIAL/UNHELPFULの4要求を、実production `SurveyViewModel.getFollowupPrompt` → `LiteRtRepository.buildPrompt(FOLLOWUP)` → repository → fake providerのSDK String-sendへ通した。Engine/native inferenceは0。原質問・元回答・canonical欠落componentとDescription・空の回答済み履歴・実sampling・cap・prompt SHA-256を照合し、metadata 36件とSDK text 4件の誤入力を拒否した。実モデルに送らなかったUNHELPFULもこのgateは完了済み。[input-manifest.json](input-manifest.json)、[pre-inference-gate.json](pre-inference-gate.json)。

EVAL入力は全要求で固定した正しいexperimental input:

```json
{"score":45,"missing_points":["allocation_decision_criterion"],"followup_needed":true}
```

これは本タスクのEVAL推論結果ではない。原質問と原回答は既存Swahili fixtureそのまま。samplingはtopK=64、topP=0.95、temperature=1.0、engine capacity=4096、output cap=64、schemaなし。実行時にはnative ConversationConfigのsamplerをFloat精度で照合し、実SDK送信テキスト・cap・schemaとmanifestを再照合した。

出力はproduction `FollowupExtractor.extractFollowupQuestion` → `SurveyAiPolicy.classifyQuestion` → `SurveyViewModel.addFollowupQuestion`に通した。両生成は単一plain-text questionで、raw/extracted/admittedは一致した。完全なAiViewModelのEVAL-to-FOLLOWUP chain、UI、永続化の試験ではない。構造チェックを迂回して成功扱いにしていない。

## 初回matched pairと暫定rubric

採点は既存Issue #100方式: 各0=不十分、1=部分的、2=良好。AIによる暫定判定であり、qualified Swahili reviewではない。

| arm / fixture | raw = admitted | 文法 | 自然さ | 関連性 | 非反復 | 使いやすさ | 合計 | request境界 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| F0 / PARTIAL | Unaamitikia nini kuamua kutugawa mahindi yako baada ya mavuno? | 0 | 0 | 1 | 2 | 0 | 3/10 | 8,937 ms |
| F1 / PARTIAL | Unaonesha kitu gani unachozichagua unapugawa mahindi yako? | 0 | 0 | 1 | 2 | 0 | 3/10 | 12,243 ms |

F0は`Unaamitikia`や`kutugawa`が不明瞭・不自然。F1は`unachozichagua`の一致、`unapugawa`の語形、冒頭との接続に問題があると暫定判断した。F1は「選ぶ/示す物」を尋ねる読みになり、欠落する配分判断の基準・理由を明瞭に直接要求していない。配分との部分的関連はあるが、意味のある関連性改善と使いやすさを示していない。

両armとも構造上Acceptedで、独立したtest SurveyViewModelへ1問追加、remaining=1となった。これは言語品質の成功ではない。非反復2は**初回の既答との直接重複がない**という範囲のみ。第二質問の意味重複を検証した点数ではない。各次元の説明は[rubric.json](rubric.json)。1ペアから一般的な改善や性能差は主張しない。

## 回答済み第2ターンと2問上限

初回候補が不明瞭だったため、指示された停止条件に従いUNHELPFULの実推論と第2ターンを中止した。追加候補、再調整、再推論は0。[candidate-stop.json](candidate-stop.json)。

第2ターン用には、実際のadmitted初回質問と固定したsynthetic partial answerを`addFollowupQuestion` → `answerLastFollowup`の実表現へ入れるtest-only経路を用意した。synthetic answerは「Naanza na chakula cha familia; bado sijasema kwa nini nachagua kiasi hicho.」で、用途/順序の部分情報はあるが量を選ぶ判断根拠は未説明という設計。これはモデルprompt内の例示回答ではなく、条件付き第2ターン入力の設計である。実行時は実際の初回resultから質問を読み、別の非推論gateを必須とする。今回は条件不成立でその第2ターンgateも実行していない。安全に表現できることの実機検証や実モデル品質を完了扱いにはしない。

初回非推論gate内のdeterministic検証では、productionの正規化重複拒否、2問追加後remaining=0、3問目追加拒否、frozen evaluationをremaining=0で`LIMIT_REACHED`とする判定が成功した。3問目のモデル生成は0。**意味上の重複、履歴活用、既答の再質問回避は第2ターン未実行につき未検証**。

## 実機安全性とartifact identity

Pixel 9a、Android 16/API 36、serial `55191JEBF03764`を今回確認。Gemma 3n E4B IT INT4、4,919,541,760 bytes、実機model SHA-256 `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`を推論前に取得した。モデルの置換・コピー・削除なし。解決済みLiteRT-LMは0.20.0、app APKのarm64 JNI SHA-256は既存の検証済み0.20.0と一致した。[apk-device-identities.json](apk-device-identities.json)。

2要求ともstrict GPU initialization、fallback=PROHIBITED、guarded SDK送信1回、native-terminal、terminal cleanupとその結果reuseを確認。timeout、native failure、fallback、入力不一致、未確認cleanupなし。request境界時間はrepository request開始からterminal確認までで、native-only時間や面接全体の応答時間とは異なる。host wall timeは27.00秒/32.16秒で、instrumentation準備・初期化・cleanup等も含む。

隔離package `com.negi.survey.local.issue98`と`.test`のみ更新。開始時のAPKを退避し、実験終了後に両方を開始時のSHA-256へ復元した。[device-final.json](device-final.json)。productionアプリと既存model dataは変更なし。新しいtest専用の結果ファイルは隔離app内にも保存される。ignored build outputsは実験版のままであり、最終installed版と区別する。

## 変更ファイルと検証

- `app/src/testShared/kotlin/com/negi/survey/TargetedFollowupCandidate.kt`: 単一test-only候補。
- `app/src/test/kotlin/com/negi/survey/TargetedFollowupCandidateTest.kt`: Q13 FOLLOWUP以外のconfig不変を確認。
- `app/src/androidTest/java/com/negi/survey/TargetedFollowupInputs.kt`: frozen EVALとproduction builderを使う要求構築。
- `app/src/androidTest/java/com/negi/survey/TargetedFollowupInputInstrumentationTest.kt`: 既存SDK dry-run、誤入力・重複・上限の検証。
- `app/src/androidTest/java/com/negi/survey/screens/TargetedFollowupInstrumentationTest.kt`: 既存strict harness上のFOLLOWUP-only実行。
- `app/src/androidTest/java/com/negi/survey/ComponentAssessmentSendCapture.kt`: schemaなしFOLLOWUPを既存captureへ対応し、actual sampler/cap/schemaを照合・記録。
- このevidence directory: protocol、request manifests、raw/admitted、runtime/latency、rubric、artifact identityと停止判断。

focused JVM **15/15成功**（candidate 1、SurveyAiPolicy 14）、隔離app/androidTest build成功、Android非推論gate **1/1成功**、2つの実推論instrumentation **各1/1成功**。最初のGradle試行はsandbox cache lockで失敗し、許可された権限拡張で実施。初回preBuildはWhisper asset不足で失敗したため、既存worktreeの正確なMODEL_FILEをread-only verification入力として再利用した。SDK sampler追加時のnullable compile errorは推論前に修正した。最終compile/buildとgateは成功した。固定gitlinkのsubmoduleを既存preBuildが初期化したがpointer変更はない。CMake/compilerの既存warningsを抑制していない。

実行command、ログhash、失敗を含む履歴は[validation.json](validation.json)。broad integrated tests、lint、production/release build、今回変更のCI、他端末、repeatability、qualified Swahili reviewは未実施。docs/JSON/whitespace/checksum、production差分なし、旧evidence不変を最終検証した。[verification.json](verification.json)。Step 6時点ではstage/commit/push/PR/merge/issue操作なし。Step 6Bの提出準備は下記参照。

## 推奨する次の行動

この2原文と過去PR #212の出力をqualified Swahili reviewerへ渡せる資料とする。今回の候補は採用せず、追加prompt tuningは行わない。回答済み第2ターンとIssue #100の受入は未完了のまま残す。


## Step 6B — 最終検証と提出準備

同日、ユーザーの明示的なcommit/push/PR作成指示に基づくfinalization。latest `origin/main`をfetchし、基準HEAD `f7929b4c0f1a147bfde0316fe5fdf5f466e7f3b7`との一致を再確認した。integration差分なし。追加推論 **0**、APK assembly **0**。候補の再調整や追加実験は行っていない。Issues #100 / #101は参照のみとし、acceptance完了やcloseを要求しない。

### 統合JVM

`:app:testDebugUnitTest`を1回実行し、99 classes、**732 tests / failures 0 / errors 0 / skipped 0**。focused JVM 15/15、隔離APK build、非推論SDK gate、実モデル2要求の結果はsource identity不変を確認して再利用した。

### 該当lint

`:app:lintDebug`を1回実行して成功。**error 0、warning 86**。変更したKotlinファイルを指すwarningは0。warningの抑制や依存更新は行っていない。JVMとlintは同じGradle invocationで完了し、APKのassemble/package taskは実行していない。

command、report hashes、ログのprovenanceは[finalization-validation.json](finalization-validation.json)。

### 内容・provenance・提出scope

candidateとSDK capture拡張を含む全Kotlin sourceは実験実行時のhashと同一。SDK拡張はandroidTest内だけで、production runtimeを変更しない。実験APK・開始時退避APK・同梱設定・JNI・過去buildログのhashを再照合し、候補のapp DEX除外/test DEX包含を再確認した。隔離APK復元の記録は維持した。

提出対象をtext filesに限定し、credential marker、binary、無関係な生成物を検査した。actual-inputの回答は既存のsynthetic fixture 2件と完全一致し、私的な回答者記録を含まない。[finalization-content-audit.json](finalization-content-audit.json)。以前の442 evidence filesは不変。raw questions、2回/0回の呼出し数、双方Accepted、双方暫定3/10、8.937秒/12.243秒、native terminal/cleanup、早期棄却と未検証事項は変更していない。

`verify.py`だけは提出後もoffline再検証できるよう、HEAD一致ではなく記録済みbaselineのancestor確認とbaselineからのproduction差分検査へ更新した。stage済みscopeもこの実験の6 source filesとevidence directoryに限定して検査する。実行時sourceの変更や過去結果の書換えではない。checksumを再生成し、staged diffのwhitespaceとscopeを提出前に確認する。

未検証のUNHELPFUL実推論・回答済み第2ターン・live semantic repetition・history utilization、qualified Swahili reviewはそのまま残る。構造上の受理はsemantic qualityの成功ではなく、候補は不採用。今回の提出でIssue #100/#101を完了扱いにしない。
