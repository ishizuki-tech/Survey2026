# Phase 2 Step 3 — Explicit Component Assessment

**PHASE2_COMPONENT_ASSESSMENT_BLOCKED_WITH_EVIDENCE**

有効な意味品質比較は **0組**。24件の実モデル EVAL はすべて実行したが、質問文が空だったため主比較から全件除外する。以下の出力・判定・待ち時間は無効な実行の記録であり、改善率、回帰受入、候補採用の根拠にはしない。進捗報告で述べた改善・回帰も、この入力検査で有効性を撤回した。

## 入力完全性の失敗と修正

初回ハーネスは、各 fixture ごとに新しい in-memory SurveyViewModel を作り、そのまま getQuestion(nodeId) を呼んだ。現在の実装は questions を空の Map で初期化し、未登録キーには空文字を返す。画面遷移・setQuestion を行っていないため、A1 の `Question:` と A2 の `question` がともに空だった。A1 の目標説明と両 arm の component catalog は存在したが、実際の質問を使う条件を満たさない。これは今回追加したテストハーネスの誤りであり、本番質問表示の欠陥を示す証拠ではない。

独立 Python 検算で、実行記録の question と実行前に固定した YAML の question を比較して発見した。回答、catalog、期待値を後から変更していない。[frozen-protocol.json](frozen-protocol.json)、[input-integrity-failure.json](input-integrity-failure.json)、[comparison.json](comparison.json) に全24件の差異を記録した。

修正後は YAML の実質問を in-memory ViewModel に setQuestion で登録し、getQuestion がその文字列と一致し空欄でないことを両 arm の送信前に検査する。候補 prompt builder 自体も空質問を拒否する。host 側も固定質問・回答・期待値との一致を検査する。元の不具合を再現する JVM テストでは、初期 getQuestion が空であること、登録後に両 arm の入力へ実質問が入ることを12 fixture 全部で確認する。質問登録は transient state のみで、回答保存・画面遷移は行わない。

修正版の実モデル推論は **0件**。24件の主予算を使用済みであり、全行列を再実行していない。任意の追加1組も使用しなかった。残る最大2件では12組の比較を復元できない。

## Baseline・ソース・成果物

- HEAD / origin/main / live main: `f5a1380ee7f3c67d016b022726406818eb9c9544`。開始時 worktree は clean、branch は `codex/ai-component-assessment`。既存 worktree は保持。
- PR #214 merge 後の [main CI 47229663454](https://github.com/ishizuki-tech/Survey2026/actions/runs/47229663454) は終了時 **success**。[初期観測](ci-observation.json)では in_progress、[最終確認](ci-final.json)で success。
- 既存 AICore / SurveyAiPolicy / strict GPU / response-format seam と Issues #98–#101 の repository evidence、および [Step2E comparison](../../phase2-schema/step2e/comparison.json) を利用。本番ソース・YAML・catalog・dependencies・native lifecycle の変更なし。
- Pixel 9a / Android 16 / API 36 / serial 55191JEBF03764。isolated package `com.negi.survey.local.issue98`。本番 package に install していない。
- LiteRT-LM 0.20.0 / Gemma 3n E4B IT INT4、model size 4,919,541,760 bytes、SHA256 `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。既存の private model を再利用し、モデルファイルを書き換えていない。
- 実行 APK / ソースの hash は [identities.json](identities.json)、[source-identities.json](source-identities.json)、[device-preflight.json](device-preflight.json)。実際に install された app/test APK の hash が host 成果物と一致した。
- [executed-source/](executed-source/) は不具合を含む実行版4ファイルのスナップショット。実行前 SHA256 と一致を検証した。修正版とは区別する。[artifact-versions.json](artifact-versions.json) と [corrected-source-identities.json](corrected-source-identities.json) に最終版を記録。

## 実験契約と単一プロンプト

testShared の ComponentAssessmentContract が既存 catalog の canonical ID から JSON Schema を生成する。root は components のみ、全 ID を required とし、各値を supplied / missing / ambiguous に限定、root と nested object の additionalProperties は false。空 catalog・重複 catalog は拒否し、catalog のない node へ適用しない。

単一候補 [candidate-instruction.txt](candidate-instruction.txt) は、元回答・既存 answered context に明示された十分な証拠を supplied、関連情報なしを missing、関連情報はあるが不十分・不明確な場合を ambiguous と定義する。一般的な農業慣行から推測しない。実際の catalog の説明を利用し、fixture ID・期待判定・正解例は入力しない。実行後の意味的な prompt tuning は行っていない。修正は欠落した必須質問の受け渡しとガードのみ。

実験 shadow Kotlin は supplied / missing / ambiguous を別集合として保持し、unresolved = missing + ambiguous とする。全 supplied のみ ACHIEVED、unresolved があれば GENERATE、不正・不完全なら FAILURE。score の合成も production policy admission への変換も行わない。A1 だけが既存 SurveyAiPolicy の admission を記録する。FOLLOWUP の送信経路はこのテストにない。

## Native schema と parser の保証範囲

既存 integration は ConversationConfig.enableResponseFormat=true と request ごとの ResponseFormat.json(schema) を実 SDK/JNI に渡す。tools 併用拒否・明示 EVAL phase・null-format の本番既定は維持する。既存の [v0.20.0 API/native ソース証拠](../../phase2-schema/step2/api-source-evidence.json) と現在の production 呼び出し経路を確認した。今回 A2 の nested finite schema は実 SDK に受理され、12件とも valid な JSON object を出力して native 終了した。

ただし、観測された正常出力は全 keyword の native enforcement、重複キー禁止、全 status の生成を証明しない。実 native decoder が重複キーを生成不可能にする保証は独立には確立していない。Gson JsonParser と kotlinx Json の実 parser は重複キーを map 化すると最後の値を残すことを JVM と Android で確認した。候補 validator は Gson JsonReader の STRICT streaming で名前を map 化前に検査し、unicode escape 経由も含めた重複を拒否する。missing / unknown / duplicate keys、extra root property、型違反、不正 status、不完全 JSON、trailing JSON、markdown fence も FAILURE とする。安全保証はこの application-side 検査に置く。

## 無効実行の fixture 別記録

**全行の question が空。以下は有効な matched benchmark ではない。** A=ACHIEVED、G=GENERATE、S=supplied、M=missing。各2状態は Q14b では animals / feeding_frequency、Q15 では seed_source / source_reason の順。A1 状態は admission の missing_points からの推定で、ambiguous を表せない。A2 はモデルの明示状態。英語 Q14b_PARTIAL の頻度は既存 fixture の許容曖昧性を維持した。

|言語・fixture|固定期待状態 / decision|A1 出力状態 / decision|A2 出力状態 / shadow decision|EVAL ms A1→A2|差率（無効入力）|
|---|---|---|---|---:|---:|
|sw Q14b_PARTIAL_ANIMALS|S/M G|S/S A|S/M G|14453→8682|-39.9%|
|sw Q14b_PARTIAL_FREQUENCY|M/S G|S/S A|M/S G|9745→6861|-29.6%|
|sw Q15_PARTIAL_REASON|M/S G|S/S A|S/S A|10313→7239|-29.8%|
|sw Q15_PARTIAL|S/M G|M/M G|M/M G|14610→8334|-43.0%|
|sw Q14b_COMPLETE|S/S A|S/S A|S/S A|9731→6868|-29.4%|
|sw Q15_COMPLETE|S/S A|S/S A|S/S A|10404→7106|-31.7%|
|sw Q14b_UNHELPFUL|M/M G|S/M G|M/M G|11009→6827|-38.0%|
|sw Q15_UNHELPFUL|M/M G|S/M G|S/S A|10709→6997|-34.7%|
|en Q14b_PARTIAL|M/* G|M/M G|M/M G|13036→8288|-36.4%|
|en Q15_PARTIAL|S/M G|S/M G|S/M G|10423→7176|-31.2%|
|en Q14b_COMPLETE|S/S A|S/S A|S/S A|9532→6807|-28.6%|
|en Q15_COMPLETE|S/S A|S/S A|S/S A|9692→7044|-27.3%|

既知3対象の空質問出力では Q14b の2件が A1 A→A2 G、Q15_PARTIAL_REASON は両方 A だった。一方 Q15_UNHELPFUL は A1 G→A2 A。Swahili Q15_PARTIAL は両方とも提供済み seed_source を M とした。COMPLETE 4件と英語4件の出力判定は固定期待に一致したが、質問を含む正規入力での回帰確認とはしない。

参考集計も [comparison.json](comparison.json) の invalidRunDescriptiveSummary に明示して隔離した。A1 admission non-FAILURE 12/12 と A2 assessment-valid 12/12 は異なる指標。raw schema は各12/12、A1 raw-contract は12/12。固定期待との出力判定一致は9→10/12、component 全体一致は6→9/12、個々の component は18→20/24、誤った supplied は5→3。false ACHIEVED 相当の出力は3→2、不要 GENERATE 相当は両方0。A1 missing 推定7、A2 missing9、A2 ambiguous0。missing を ambiguous とする観測はなく、その conservative decision と exact state の差は今回実モデルでは評価できない。これらの数値を品質改善の成果とは扱わない。

## 時間・実行安全性・資源

各 run の command / instrumentation / raw NDJSON / runtime / filtered timeline を保存した。実行順は初期 Sw A1→A2、残り Sw A2→A1、英語 A1→A2。同じモデル・質問欄（誤って両方空）・回答・空 answered context・sampling・budget・GPU を各組で照合した。

- Sw: topK64、topP0.95、temperature1.0、engine max_tokens4096。
- English: topK1、topP0.0、temperature0.0、engine max_tokens1024。
- 両言語とも request output cap は **64 tokens**。現 production の hard cap と実 SDK 送信ログ24件で確認。YAML の max_tokens は engine/context capacity で、request output cap と区別する。token count / token throughput / peak memory / energy は未計測。
- request boundary は repo.request の直前から Finished と strict native-terminal 確認まで。Conversation 準備・reset を含み、session 初期 GPU initialization と最後の cleanup は含まない。FOLLOWUP を含む end-to-end latency ではない。
- 無効入力での中央値 A1 10,413.5ms、A2 7,075.0ms、差 −3,338.5ms（−32.06%）。Sw 10,556.5→7,051.5ms、English 10,057.5→7,110ms。性能採用の根拠にはしない。prompt 長や契約をまとめて変更しており、schema 単独・prompt 単独・Kotlin 単独の効果とも解釈しない。
- 歴史 A0 は別行列8件・中央値8,526.5ms（Step2E）。同時対照ではなく、今回の入力不備もあるため因果比較を行わない。従来20%閾値を今回の採用条件へ適用しない。
- **24 EVAL / 0 FOLLOWUP / 0追加組**。6 model sessions すべて strict GPU、24 native terminals と6 cleanup CONFIRMED / afterClass REUSED を確認。CPU fallback、native crash、timeout、unresolved cancellation、unconfirmed cleanup の観測なし。推論の自動 retry なし。
- Whisper を呼ぶテスト経路は実行していない。端末 stay-awake 設定は開始・終了とも15で変更なし。モデルの前後 hash は一致。本番アプリのデータやモデルファイルを変更していない。

## 検証と変更ファイル

1. `app/src/testShared/kotlin/com/negi/survey/ComponentAssessmentContract.kt`: schema / streaming validator / shadow decision / 単一 prompt / 固定 fixture 期待値。最終版では blank-question 拒否を追加。
2. `app/src/testShared/kotlin/com/negi/survey/ComponentAssessmentContractTest.kt`: schema・全 status・重複を含む不正出力・集合導出・prompt 情報境界、blank-question 拒否。
3. `app/src/test/kotlin/com/negi/survey/ComponentAssessmentCatalogTest.kt`: YAML 由来の12ケースの固定条件と、未登録質問の再現・両 arm への実質問登録の回帰検証。
4. `app/src/androidTest/java/com/negi/survey/screens/ComponentAssessmentInstrumentationTest.kt`: 既存 gate / strict cleanup を利用する EVAL-only orchestration。shadow decision は画面遷移・回答保存に接続しない。
5. この evidence directory: 生データ、実行時 source snapshot、修正後の検証、再集計、checksums、本報告。以前の evidence は変更なし。

検証をソース版ごとに区別する。

|対象|結果|意味|
|---|---|---|
|初回限定 JVM|31/31|[focused-jvm-results.json](focused-jvm-results.json)|
|実行版 isolated app/test build|成功|実機で24件を送信した APK。質問不備により意味比較無効|
|修正前 integrated JVM、1回|722/722、96 classes、skip/error0|[integrated-validation.json](integrated-validation.json)。最終質問ガード追加前の結果|
|修正前 Android deterministic|13/13|モデルなし。実 parser と既存 guards|
|最終修正後 限定 JVM|33/33、5 classes|[corrected-validation.json](corrected-validation.json)。質問欠落回帰を含む|
|最終修正後 test APK build / lint|成功 / error0、warning86|依存更新・warning抑制なし|
|最終修正後 Android deterministic|14/14|[android-deterministic-corrected-source.txt](android-deterministic-corrected-source.txt)。追加実モデル推論0|
|本番 APK 除外|成功|[production-exclusion.json](production-exclusion.json)。既存 ordinary APK を再利用し、新規 isolated app APK も実験 class を含まない|

最終修正後に integrated suite を繰り返していない。候補の有効性は blocked で、最終版を実モデル検証済み・本番採用候補として受け入れていない。最終限定 JVM / Android / lint は新しいガードに対して実施した。通常の production APK は再ビルドせず、Step2B の artifact hash と production build-input diff が空であることを確認した。修正後 test APK での real-model 結果を新たに主張しない。production source / scoring / routing / YAML / dependency / native lifecycle の差分はない。staging、commit、push、PR、merge、issue metadata 更新なし。Issues #98–#101 はクローズしていない。

## Step 4 への推奨と限界

最優先は、修正した harness の入力契約を独立レビューし、実質問・元回答・既存 context・catalog・sampling の送信直前完全性を検査すること。次に新たに明示された bounded budget の中で、同じ単一候補と12組を正しい質問で比較する。今回の無効データを根拠に prompt を調整したり、新しい production component を導入したりしない。

その有効比較ができるまで、explicit assessment が既知3件を直せるか、COMPLETE / UNHELPFUL を維持できるか、妥当な latency かは未解決。選択ケースは defect/regression 対象で held-out benchmark ではない。1回ずつの観測、Sw sampling、言語別 production 設定・catalog の違いがあり、言語能力の独立比較や一般品質の推定はできない。qualified Swahili / agronomy review、answered-second-turn の関連性・非反復性、FOLLOWUP 品質と end-to-end 資源評価も未実施。本番 default を有効化せず、shadow-only のままにする。
