# Phase 2 Step 5A — Targeted animals semantic clarification

**PHASE2_SEMANTIC_CANDIDATE_REJECTED**。2026-12-04（America/Los_Angeles）。最初のSwahili PARTIAL_FREQUENCY pairでB1もfalse ACHIEVEDとなり、**2/8 EVAL、FOLLOWUP 0**で停止した。COMPLETEと英語の残り6件は実行しない。追加候補、wording最適化、retry、sampling実験は0。

## Baseline・再開・保持

HEAD / local origin/main / 確認時live mainは `35cd35a59911ab5d10d760a4aea0f9a175547670`、branchは `codex/ai-evidence-assessment`。現在のproduction source、shipped YAML、依存はHEADと一致する。A3 sourceと過去evidenceを含む既存392ファイルは開始時hashと一致した。別worktree、stage、commit、push、PR、merge、issue変更はない。

初回は自動承認レビューが隔離APK buildを2回拒否して停止した。その時点の報告・gate・verification・checksumは [blocked-checkpoint/](blocked-checkpoint/) に保存した。その後ユーザーが隔離APK build/install、8要求の非推論gate、最大8 EVALを明示的に再承認し、以前のno-build制限を今回の実行について上書きした。再開時のsource identityは既存15/15 JVM検証時から不変。semantic audit、候補準備、JVMを再実行せず、隔離APK buildから再開した。[resume.json](resume.json)。

## 実際の単一候補

`AnimalsSemanticCandidate` がin-memoryのSurveyConfigコピーで、Q14bのcanonical `animals` 説明だけを変更する。B0は既存A1＋元catalog、B1は同じA1＋次の指定文言をそのまま使う。

English:

> Types of animals the respondent actually feeds white maize. A generic mention of livestock or an unresolved reference does not identify the animal types.

Swahili（暫定、qualified review未実施）:

> Aina za wanyama ambao mhojiwa huwalisha mahindi meupe. Kutaja mifugo kwa ujumla au kutumia kiwakilishi kisicho na rejea wazi hakutaji aina za wanyama.

productionのSurveyViewModel.getEvalPrompt → repository.buildPrompt(EVAL)を使う。canonical IDs、質問、evaluation targets、他component、EVAL contract、decision policy、sampling、engine容量、64 output-token cap、FOLLOWUP設定は変更しない。候補はtest-onlyであり、production YAMLを書き換えていない。

## Fixture・入力gate

[frozen-protocol.json](frozen-protocol.json) は推論前の4fixtureと期待値を保存する。同ファイルの未実行statusは凍結時点の歴史記録であり、現在のgate状態は [pre-inference-gate.json](pre-inference-gate.json) / [gate-status.json](gate-status.json) に示す。

英語PARTIAL_FREQUENCYは既存 `englishAnswers` の `I give them white maize every day.` を使用でき、新訳は作っていない。Swahiliは `Nawapa mahindi meupe kila siku.`。両言語ともanimals=missing、feeding_frequency=supplied、GENERATEを期待する。両COMPLETEは全supplied、ACHIEVED。fixture期待は変更していない。

全8要求のfake-provider / SDK guard dry runは **1/1 Android test成功**。72不正metadataと8空質問を送信前に拒否。host側でも質問、回答、言語、config hash、catalog、schema、sampling、context、cap64、完成prompt hashを照合した。B0/B1の完成promptはanimals説明1箇所の置換だけで一致し、それ以外の意味入力は同一。native推論はこのgateでは0。[input-manifest.json](input-manifest.json)、[preflight-send.ndjson](preflight-send.ndjson)、[preflight-android.txt](preflight-android.txt)。

## Per-fixture結果

S=supplied、M=missing。A1には独立したstatus出力がないため、状態は有効なmissing_pointsから推定する。

|fixture|固定期待 animals/frequency・判定|B0|B1|全component一致 B0/B1|
|---|---|---|---|---|
|sw Q14b_PARTIAL_FREQUENCY|M/S・GENERATE|S/S・ACHIEVED|S/S・ACHIEVED|0/1・0/1|
|sw Q14b_COMPLETE|S/S・ACHIEVED|未実行|未実行|未評価|
|en Q14b_PARTIAL_FREQUENCY|M/S・GENERATE|未実行|未実行|未評価|
|en Q14b_COMPLETE|S/S・ACHIEVED|未実行|未実行|未評価|

質問: `Ni wanyama gani unawalisha mahindi meupe, na mara ngapi?`

回答: `Nawapa mahindi meupe kila siku.`

B0/B1はともに以下のrawを返した。

```json
{"score":95,"missing_points":[],"followup_needed":false}
```

両armとも構造適合・production policy admissionに有効だが、animalsを誤って充足扱いした。feeding_frequencyは正しい。期待判定一致0/1ずつ、incorrect suppliedはanimals 1件ずつ、false ACHIEVEDは1件ずつ。FAILUREやJSON切断ではない。unnecessary GENERATEは観測0だが、COMPLETE未実行なので回帰なしとはいえない。

B0も失敗しており、単なるcandidate compatibilityでも比較改善でもない。指定された「B1がanimals不足・frequency充足・GENERATEでなければ即停止」のgateに従い、残り6 EVALを使わない。[comparison.json](comparison.json)、[candidate-stop.json](candidate-stop.json)、両armのraw / SDK-send / runtime記録を参照。

## Latency・出力量

|項目|B0|B1|
|---|---:|---:|
|request-boundary latency|13,690ms|15,999ms|
|出力Unicode code points|56|56|
|UTF-8 bytes|56|56|
|実出力token数|未取得|未取得|

差は+2,309ms（約+16.9%）。repo.request直前からFinished/native-terminal確認までで、Conversation setup/resetとobserver処理を含み、session GPU初期化と最終cleanupは除く。各1件の観測で統計的latency差、energy、tokens/sec、peak memoryを主張しない。FOLLOWUPや回答待ちを含むuser-facing end-to-end測定ではない。

## Runtime safety

Pixel 9a `55191JEBF03764` / Android16 API36、LiteRT-LM0.20.0、Gemma3n E4B IT INT4。モデルSHA256は推論前・後とも `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。モデルとproduction dataに変更なし。stay-awake設定は15、変更なし。

実SDK送信2件はmanifestのprompt全文/schema/hash/cap64と一致した。strict GPU初期化（fallback禁止）、同一Engine generationのnative terminal 2件、2sessionのterminal cleanup CONFIRMEDとafterClass REUSEDを確認。CPU fallback、timeout、native failure、未確認cleanup、unsafe retryなし。samplingはsw topK64 / topP0.95 / temperature1.0、engine容量4096。英語の設定1024 / topK1 / topP0 / temperature0はdry runで照合しただけで、英語推論はしていない。

## 変更・validation

- `AnimalsSemanticCandidate.kt`: 固定文言、catalogだけのin-memory設定コピー、既存4fixtureの選択。
- `AnimalsSemanticCandidateTest.kt`: config全体の復元一致、production EVAL promptの説明1箇所だけの差、samplingと元fixture期待の保持。
- `ComponentAssessmentInputs.kt`: canonical検査を維持し、B0/B1を同じproduction prompt builderへ通す。
- `ComponentAssessmentInputInstrumentationTest.kt`: 既存PR #215のfake-provider/SDK guardで8要求と差分限定を検査。
- `ComponentAssessmentInstrumentationTest.kt`: 既存strict GPU/native cleanup runnerにB0/B1分岐と独立記録先を追加。

focused JVM **15/15**はsource identity不変のため再利用（候補2、既存catalog2、constrained contract8、admission3）。隔離app/test buildは新規成功。commandは `:app:assembleDebug :app:assembleDebugAndroidTest --no-daemon -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false`。Java17と既存SDK、既存Whisperファイルのread-only検証入力を使用し、モデルのコピーはない。この隔離APKはGemma EVAL用でWhisper ASR assetを含まず、ASRは対象外。

隔離package `com.negi.survey.local.issue98` / `.test`だけをinstall -rで更新し、install後のAPK hashはbuild出力と一致した。candidate class名はtest APK DEXに存在しapp APK DEXにはない。[apk-identities.json](apk-identities.json)、[installed-apk-identities.json](installed-apk-identities.json)、[artifact-exclusion.json](artifact-exclusion.json)。

実行後のsource/APK identityと過去証拠hash、production差分なし、whitespaceを最終照合した。integrated JVM、broad lint、ordinary production buildは行っていない。今回の変更はtest-onlyのまま保持する。A3 source/evidenceは変更しない。

## 限界・次の行動

単一の合成fixture、一回ずつのSwahili比較であり、一般的な意味品質・言語parityやQ15 / UNHELPFUL / PARTIAL_ANIMALSへの効果を推定しない。Swahili候補の自然さ・用語粒度とdomain acceptanceはqualified review未実施。内部モデル推論は観測しておらず、失敗の内部原因を断定しない。

この文言をproductionへ採用しない。既存production EVAL、default-disabled A1、64-token上限を維持し、今回の質問・回答・誤分類をqualified Swahili/domain reviewへ渡すことを推奨する。追加wordingやarchitecture、再試行を自動実施しない。
