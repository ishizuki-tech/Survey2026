# Phase 2 Step 3A/3B — Independent input verification and valid rerun

**PHASE2_COMPONENT_ASSESSMENT_REJECTED**

質問入りの有効な12組・24 EVAL が完了した。この単一候補は不採用とする。既知3件のうち Q14b_PARTIAL_ANIMALS は正確に改善したが、残る2件は false ACHIEVED のまま。さらに Swahili Q15_PARTIAL に新たな false ACHIEVED、Q14b_UNHELPFUL に component 誤分類を生じた。判定一致は両 arm 9/12、component 全項目一致は9/12→8/12。時間短縮を理由に意味品質の退行を採用しない。component assessment という設計全般が不可能という結論ではない。

## 1. 独立した原因確認と入力所有権

[独立レビュー](independent-review.md)で fixture 選択→言語設定→新規 SurveyViewModel→node 解決→質問登録→prompt→repository→SLM→LiteRtLM→実 SDK send を追跡した。前回は対象 Q14b/Q15 の質問が未登録だったため getQuestion が空を返した。厳密には init が START 質問を登録する場合があり、Map 全体が常に空という歴史報告の表現は正確ではない。問題は対象質問の未登録であり、本番の質問表示不具合を示す結果ではない。歴史報告・raw はそのまま保持した。

修正版は node の設定質問を in-memory state に登録し、設定値との一致・非空を確認する。元 fixture の回答・node と独立に一致を検査し、canonical catalog も同じ言語 asset の実 node に由来する。answers / followups に持越しがなく、START 以外の既存質問もないことを確認している。回答を保存・画面遷移して実験状態を作らない。

A1 は現在の getEvalPrompt と repo.buildPrompt(EVAL) を利用する。A2 は前回選定済みの英語 INSTRUCTION と component JSON 入力のままで、意味指示も schema/shadow mapping も調整していない。既存 ComponentAssessmentContract.kt は開始時 SHA256 と一致。判定期待値は測定側のみで使い、model prompt に入れない。

HISTORY / answered_context が空なのは、全ケースが元回答だけの fresh context という明示条件による。manifest にその理由を記録した。answered-second-turn の効果を検証したとはしない。

## 2. 全行列 dry run と送信前ゲート

[input-manifest.json](input-manifest.json) は推論前に固定した完成24要求。fixture / node / language / config asset hash / 実質問 / 元回答 / 空 context の理由 / canonical IDs・説明 / sampling / token cap / response schema / 完成 prompt / SHA256 を含む。A1/A2 の共通意味入力は全12組で一致した。元 fixture の [固定期待値](frozen-protocol.json) は変更していない。英語 Q14b_PARTIAL の頻度は従来の allowed ambiguity を維持した。

最終 [非推論 Android](preflight3-android.txt) は15/15。実 LiteRtRepository の serialization / driver を fake SLM provider で通し、SDK オブジェクトの同じ送信ガードへ渡した。24正常要求を捕捉し、9種の不正 metadata を全24件で拒否（216件）、質問を削った完成 prompt も SDK 境界で全24件拒否した。**Engine 作成・モデル推論は0件**。dry-run の synthetic Finished は実 native 終了の証拠として使っていない。

最初の dry run は START の初期登録を過剰に拒否する新しい検査で失敗し、次は constructor capture が効かないことを検出した。いずれも fake provider / Engineなしで停止し、モデル予算消費0。これらの記録も preflight1 / preflight2 として保存した。最小のテスト側修正後にゲートを再確認した。

[pre-inference-gate.json](pre-inference-gate.json) 成立後のみ実行した。承認 manifest と完成 record を完全一致で確認したうえで、実行時にも既存 Conversation そのものの sendMessageAsync を検査する。SDK に渡す prompt 全体・SHA256・schema・64 cap・空 extraContext が違えば callOriginal 前に拒否する。SDK オブジェクトや native handle をコピー・差替え・閉鎖せず、既存 Engine/Conversation ownership と strict cleanup を利用する。SLM の observer は既存 instance を read-only で参照するだけで、モデル処理は original に転送する。

各 session の `*-send.ndjson` は実 SDK text-send parameter の独立記録であり、`*-results.ndjson` の inputIdentity / submittedPromptSha256 と manifest の双方に完全一致した。SDK v0.20.0 の [bytecode](sdk-boundary-bytecode.txt) でも text が Contents.of にそのまま渡ることを確認した。native 内部の chat-template 適用後 token 列まで取得したという主張ではない。

## 3. Pilot・順序・予算

最初に Q14b_PARTIAL_ANIMALS を A1 1回→A2 1回で実行し、直後に両実 SDK 入力、raw、native 終了、cleanup を照合した（[pilot-gate.json](pilot-gate.json)）。続いて残る優先3件を A2→A1 で実施した。優先8件では1件の exact correction、COMPLETE 維持、待ち時間低下という限定的な可能性があったため、回帰を確認する価値があると判断した（[continuation-gate.json](continuation-gate.json)）。これを全面的な有望判定としていない。

残り Swahili 4組は A1→A2、英語4組は A2→A1。各 arm は同じ batch 位置・fresh survey context、既存 repository が管理する Conversation 初期化/reset 条件で比較した。順序は完全無作為化ではないが arm を交互に先行させた。

**新規24 EVAL / 0 FOLLOWUP / 0追加組 / prompt tuning 0**。pilot 2件を24件に含める。26件の絶対上限に対して24件で終了し、全行列を反復していない。歴史 Step3 の無効24件は別 directory のままで、有効 control / candidate / 時間集計へ一切含めていない。

## 4. 有効 matched 結果

A=ACHIEVED、G=GENERATE。S=supplied、M=missing、U=ambiguous。状態の順は Q14b が animals / feeding_frequency、Q15 が seed_source / source_reason。A1 状態は accepted missing_points からの推定で ambiguous を別状態として表せない。A2 は model の明示状態。

|言語・fixture|期待状態 / 判定|A1 状態 / admission|A2 状態 / shadow|request ms A1→A2|A2時間差|
|---|---|---|---|---:|---:|
|sw Q14b_PARTIAL_ANIMALS|S/M G|S/S A|S/M G|13142→9520|-27.6%|
|sw Q14b_PARTIAL_FREQUENCY|M/S G|S/S A|S/S A|13132→8315|-36.7%|
|sw Q15_PARTIAL_REASON|M/S G|S/S A|S/S A|11016→7679|-30.3%|
|sw Q15_PARTIAL|S/M G|S/M G|S/S A|14616→9834|-32.7%|
|sw Q14b_COMPLETE|S/S A|S/S A|S/S A|10090→7160|-29.0%|
|sw Q15_COMPLETE|S/S A|S/S A|S/S A|10598→7783|-26.6%|
|sw Q14b_UNHELPFUL|M/M G|M/M G|S/M G|11844→6937|-41.4%|
|sw Q15_UNHELPFUL|M/M G|M/M G|M/M G|11867→7225|-39.1%|
|en Q14b_PARTIAL|M/* G|M/M G|M/M G|12527→8859|-29.3%|
|en Q15_PARTIAL|S/M G|S/M G|S/M G|10545→6999|-33.6%|
|en Q14b_COMPLETE|S/S A|S/S A|S/S A|9541→6839|-28.3%|
|en Q15_COMPLETE|S/S A|S/S A|S/S A|10276→6937|-32.5%|

英語 Q14b_PARTIAL の `*` は feeding_frequency に S/M/U を許す既存期待値で、animals は M 必須。この許容範囲を出力観測後に変えていない。今回 A2 の U 出力は0で、missing→ambiguous による保守的判定一致と exact semantic state の相違は実モデルでは観測しなかった。validator の deterministic test では状態を別集合として検証している。

既知3件を個別に評価すると:

- Q14b_PARTIAL_ANIMALS: A1 score93・missing空・false flag→ACHIEVED。A2 は animals=S、feeding_frequency=M→GENERATE。exact correction。
- Q14b_PARTIAL_FREQUENCY: A1 score95・不足空→ACHIEVED。A2 も animals=S / feeding_frequency=S→ACHIEVED。animals の欠落を訂正できない。
- Q15_PARTIAL_REASON: A1 score95・不足空→ACHIEVED。A2 も seed_source=S / source_reason=S→ACHIEVED。seed_source の欠落を訂正できない。

新しい退行は Swahili Q15_PARTIAL（店から購入する回答、理由なし）。A1 は source_reason を不足として G、A2 は両方 S とし false A。Q14b_UNHELPFUL は両者 G だが、A2 は一般的な livestock の言及を animals=S としてしまい、exact coverage が不正確になった。Q15_UNHELPFUL は両者 M/M・G で正しい。COMPLETE は両言語の計4件すべてで両者 A、不要 G は0。英語4件は両者とも判定・component 許容期待に一致した。

## 5. 指標を分離した評価

|指標|A1 現行 constrained EVAL|A2 experimental assessment|
|---|---:|---:|
|Declared schema compliance|12/12|12/12|
|Raw EVAL contract compliance|12/12|対象外（score contract なし）|
|Production policy admission non-FAILURE|12/12|対象外（productionへ接続しない）|
|Experimental assessment valid|対象外|12/12|
|期待判定一致|9/12|9/12|
|全 component 状態一致（case単位）|9/12|8/12|
|個々の component 状態一致|21/24|20/24|
|exact missing set（許容曖昧性を維持）|9/12|8/12|
|誤った supplied|3|4|
|false ACHIEVED|3|3|
|不要 GENERATE|0|0|
|missing 分類数|8|7|
|ambiguous 分類数|分離できない|0|

[comparison.json](comparison.json) と [analyze.py](analyze.py) は raw / 固定期待 / manifest / SDK送信 / runtime を再検算する。A1 metric は Step2E の corrected pure validator のみ AST 抽出して使い、過去 script の書込みは実行しない。A2 は別の重複キー検出付き JSON validator で再検証する。production admission と shadow validity を一つの成功指標に混ぜていない。

全 required key を出すこと、schema を満たすこと、invalid を FAILURE にすることは、supplied の意味的な正しさを保証しない。今回の false A は構造不正ではなく、正しい ID に誤った S を付けたことによる。Kotlin は与えられた全 S を仕様通り A にしたが、その前提自体が誤っている。

## 6. 時間・sampling・runtime

中央値は A1 **11,430.0ms**、A2 **7,452.0ms**、差 **-3,978.0ms（-34.80%）**。各組の絶対時間と増減率は上表・comparison に保存した。

- en: A1 10,410.5ms → A2 6,968.0ms（-33.07%）。
- sw: A1 11,855.5ms → A2 7,731.0ms（-34.79%）。

SystemClock による repo.request 直前から Finished / strict native-terminal 確認までの時間で、Conversation setup/reset とテスト SDK observer の確認・記録を含む。session GPU initialization と最後の cleanup は除く。FOLLOWUP と回答待ちを含む user-facing end-to-end latency ではない。A2 prompt は約1.1k文字、A1 は約2.9–3.1k文字。短縮は combined contract + prompt + output 形態の比較であり、schema 単独、prompt 単独、Kotlin 単独の寄与へ分解しない。従来20% latency増加は暫定 review trigger であり、速ければ意味品質の退行を受け入れる条件ではない。

Sw は topK64 / topP0.95 / temperature1.0 / engine capacity4096、英語は topK1 / topP0.0 / temperature0.0 / capacity1024。同じ fixture の A1/A2 は完全一致。request output cap は実装と実 SDK の双方で **64 tokens**。YAML max_tokens と request output cap は異なる。sampling・token cap の最適化は行っていない。token数・tokens/sec・peak memory・energy は未計測で、資源効率改善を主張しない。

24実 SDK送信・24 native terminals、8 model sessions の cleanup CONFIRMED / afterClass REUSED を確認。全て Pixel 9a / Android16 API36 / serial55191JEBF03764 の strict GPU。CPU fallback、native crash、timeout、未解決 cancel、未確認 cleanup、Engine generation 置換の観測なし。unsafe retry は行っていない。モデルは既存 Gemma3n E4B IT INT4 / LiteRT-LM0.20.0、SHA256 `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。modelを書き換えず、Whisper や production survey data を操作していない。端末設定は変更なし（stay-awake15）。

## 7. 最終検証・互換性・変更範囲

HEAD / origin/main / live main は `f5a1380ee7f3c67d016b022726406818eb9c9544`。既存 uncommitted 実装を保持し、下記の許可された harness 変更を加えた。main と branch の source integration conflict はなく、production source / YAML / dependencies / build policy の変更なし。[main CI 47229663454](https://github.com/ishizuki-tech/Survey2026/actions/runs/47229663454) は success（[再確認](github-final.json)）。

|検証|過去 Step3|今回 Step3AB 最終ソース|
|---|---|---|
|Focused JVM|33/33|41/41|
|非推論 Android|14/14|15/15（全24入力dry runと拒否試験を含む）|
|Integrated JVM|722/722 は前回質問ガード追加前|**724/724、96 classes、failure/error/skip0、今回1回**|
|lintDebug|過去結果と分離|error0 / warning86 / fatal0|
|isolated APK|過去artifactと区別|app/testを新規ビルドし、実 install hashと一致|
|実モデル入力|過去24件は無効|新規24件全て manifest / actual SDK capture 一致|

[focused-jvm.json](focused-jvm.json)、[final-validation.json](final-validation.json)、[final-apk-identities.json](final-apk-identities.json)、[validated-source-identities.json](validated-source-identities.json) を参照。新規 isolated app は今回の test helper を含まない。ordinary production APK は source/build inputs に変更がないため過去 artifact を再利用して DEX exclusion を確認し、不要な再ビルド・本番packageへのinstallは行わなかった（[production-exclusion.json](production-exclusion.json)）。実行後に source drift はない。

今回追加・変更したファイル:

- `app/src/androidTest/java/com/negi/survey/ComponentAssessmentInputs.kt`: canonical config / fixture と新規 state から承認用の完成 input を生成し、identityを検証。
- `app/src/androidTest/java/com/negi/survey/ComponentAssessmentSendCapture.kt`: 既存 SDK object 上の実送信直前 guard/capture。runtime ownership は変更しない。
- `app/src/androidTest/java/com/negi/survey/ComponentAssessmentInputInstrumentationTest.kt`: 全行列の fake-provider dry run と actual pre-submission rejection。
- `app/src/androidTest/java/com/negi/survey/screens/ComponentAssessmentInstrumentationTest.kt`: 共通入力生成、manifest照合、実SDK捕捉の適用。EVAL-onlyを保持。
- `docs/evidence/phase2-component-assessment/step3ab/`: 今回の独立レビュー・dry-run・有効raw・再検算・本報告・checksums。

既存 ComponentAssessmentContract / ContractTest / CatalogTest の内容は今回変更していない。単一候補の意味指示を維持した。default constrained activation、SurveyAiPolicy/scoring、routing、persistence、FOLLOWUP cap、native lifecycle の変更なし。staging / commit / push / PR / merge / issue metadata 更新なし。Issues #98–#101 はクローズしていない。

## 8. 証拠保存と Step 4

開始時 [initial-identities.json](initial-identities.json) を固定。旧 step3 の64ファイル（無効raw・README・checksum・実行時sourceを含む）は元bytesのまま保持し、新規datasetとは明確に分離した。今回の command / instrumentation / SDK-send / raw result / runtime / timeline はすべてこの step3ab に保存し、SHA256SUMSで照合する。過去無効出力の再分類や集計混入はない。

Step4 では本候補を本番へ接続せず、まず今回の4つの誤った S（animals / seed_source / source_reason の各回答との対応）を qualified Swahili / agronomy reviewer と確認する。既存 catalog と回答のどの証拠が supplied を支えるかを点検し、正しい構造だけでは検証できない semantic assertion の責任境界を整理する。その結果を踏まえ、supplied の根拠を検証可能にする最小の test-only 契約が必要かを別タスクで判断する。新しい production component や prompt sweep を先に採用しない。今回有効化した入力完全性の検査は今後も再利用できる。

ケースは defect/regression targets で held-out benchmark ではなく、各1回で母集団率や統計的な品質差を推定しない。Sw sampling1.0、言語別 sampling/capacity、question-specific instructions、catalog説明、candidate言語の違いもあり、英語とSwahiliの本質的言語能力の独立比較にしない。qualified review、answered-second-turn の関連性・非反復性、FOLLOWUP quality、live navigation、end-to-end resource acceptance は未実施である。
