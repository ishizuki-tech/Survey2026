# Phase 2 Step 5A — Targeted animals semantic clarification

**PHASE2_SEMANTIC_CANDIDATE_BLOCKED**。2026-12-04（America/Los_Angeles）。消費予算 **0/8 EVAL、FOLLOWUP 0**。必要な隔離APK buildが自動承認レビューで拒否されたため、入力gate・モデル実行へ進んでいない。意味品質による候補棄却ではない。

## Baselineと保持

HEAD / local origin/main / live mainは `35cd35a59911ab5d10d760a4aea0f9a175547670`。branch `codex/ai-evidence-assessment`。最新mainとの差分はなく、production source・shipped YAMLはHEADと一致する。既存A3 sourceと全過去evidenceを [baseline.json](baseline.json) のhashで保持・照合する。別worktree、stage、commit、push、PR、merge、issue変更はない。

Pixel 9a `55191JEBF03764` / Android16 API36への接続を確認し、既存Gemma3n E4B IT INT4のSHA256は `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4` と一致した。モデル・production survey dataは変更しない。今回は推論がないため、runtime completion/cleanupやlatencyの新規実測結果はない。

## 単一候補

`AnimalsSemanticCandidate` はin-memoryのSurveyConfigコピーで、Q14bのcanonical `animals` 説明だけを変更する。B0は元config、B1は以下の指定文言をそのまま使う。

English:

> Types of animals the respondent actually feeds white maize. A generic mention of livestock or an unresolved reference does not identify the animal types.

Swahili（暫定）:

> Aina za wanyama ambao mhojiwa huwalisha mahindi meupe. Kutaja mifugo kwa ujumla au kutumia kiwakilishi kisicho na rejea wazi hakutaji aina za wanyama.

新たなwording最適化、architecture、schema、score、token-cap seamはない。既存のSurveyViewModel.getEvalPromptとrepository.buildPrompt(EVAL)を使う。質問、evaluation target、他component、sampling、engine容量、64 output-token cap、FOLLOWUP設定は維持する。productionへ候補を適用していない。

## Fixture・比較計画

[frozen-protocol.json](frozen-protocol.json) に4fixtureと期待値を凍結した。英語PARTIAL_FREQUENCYは既存 `englishAnswers` の `I give them white maize every day.` が利用でき、新訳は作成していない。Swahiliは `Nawapa mahindi meupe kila siku.`。両者ともanimals=missing、feeding_frequency=supplied、GENERATE。COMPLETEは両component supplied、ACHIEVED。期待値は変更していない。qualified language/domain reviewは依然未実施。

|fixture|B0|B1|component正解・false ACHIEVED・COMPLETE回帰|
|---|---|---|---|
|sw Q14b_PARTIAL_FREQUENCY|未実行|未実行|未評価|
|sw Q14b_COMPLETE|未実行|未実行|未評価|
|en Q14b_PARTIAL_FREQUENCY|未実行|未実行|未評価|
|en Q14b_COMPLETE|未実行|未実行|未評価|

最初はsw PARTIAL_FREQUENCY pairのみ。B1が正しいGENERATEと両component状態を出さなければ停止する。次はsw COMPLETE、最後にenの2pair。上限8 EVAL、FOLLOWUP0、retry0、候補追加0。B0も正解の場合は互換性と比較改善を区別する。FAILUREを改善と数えない。Q15/UNHELPFUL/PARTIAL_ANIMALS/一般的language parityへの効果は主張しない。

## 実装・focused validation

- `app/src/testShared/kotlin/com/negi/survey/AnimalsSemanticCandidate.kt`: 固定候補、configコピー、既存fixture選択。
- `app/src/test/kotlin/com/negi/survey/AnimalsSemanticCandidateTest.kt`: config全体の復元一致、production EVAL promptの説明1箇所だけの差、sampling一致、回答・期待状態の保持。
- `ComponentAssessmentInputs.kt`: PR #215のcanonical検査を維持し、B0/B1のprompt生成に設定コピーを使用。
- `ComponentAssessmentInputInstrumentationTest.kt`: 同じfake-provider/SDK guardで全8要求を検査する分岐を準備。catalogのanimals説明と対応するprompt以外の差を拒否する。
- `ComponentAssessmentInstrumentationTest.kt`: 同じstrict GPU/terminal cleanupを使うB0/B1分岐と独立evidence directoryを準備。

focused JVM **15/15成功**：新規候補2、既存catalog2、constrained contract8、admission3。実行commandは `:app:testDebugUnitTest --tests '*AnimalsSemanticCandidateTest' --tests '*ComponentAssessmentCatalogTest' --tests '*ConstrainedEvalContractTest' --tests '*ConstrainedEvalAdmissionTest' --no-daemon -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false`。Java17/既存Android SDKを利用し、既存Whisper assetは検証時のread-only入力として指定。コピー・モデル変更はない。[focused-jvm.json](focused-jvm.json)、[focused.log](focused.log)。

Android harnessのcompile/実行、APK identity、新規SDK-send capture、全8要求のAndroid入力gateは**未確認**。JVM成功をこれらの代用にはしない。integrated JVM、broad lint、production buildは行っていない。

## 実行blockerと次の行動

今回の依頼attachmentの第4節は “Run necessary focused tests” と “Build and verify the isolated APKs” を明示している。一方、自動承認レビューは2回とも「Step 5AではAPK buildは禁止」として、`:app:assembleDebug :app:assembleDebugAndroidTest` を含むcommandを実行前に拒否した。前タスクのread-only監査と今回の許可が食い違って解釈された可能性はあるが、レビュー内部の原因は断定しない。

拒否を迂回せず、許可されたfocused JVMだけを実施した。必要なAPKを作成・検証できないため、古いAPKを今回のsourceとして流用せず、推論を開始しない。[gate-status.json](gate-status.json)。

次は隔離APK buildの許可についてユーザーの再確認を得てblockerを解消する。その後、focused結果とsource identityを確認し、隔離APK build/install/hash照合、全8要求の非推論gate、実SDK cap64を確認してから指定pilotへ進む。現時点では候補の品質・latency・runtime安全性の合否は未評価。
