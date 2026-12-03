# Phase 2 Step 2B — review corrections

2026-12-03。分類: **PHASE2_SCHEMA_CORRECTIONS_READY_FOR_REVIEW**。

R1: **FIXED**。R2: **FIXED**。修正済み default-disabled seam の最終独立レビューを推奨する。PR 作成・commit・push はしていない。新たな実モデル推論は **0件**。component-state 評価は実装していない。

## Baseline and preservation

開始時 HEAD、branch、live GitHub main は `6e7ba689d403291b617755c9ebb0a9537847a231` / `codex/ai-quality-phase2`。Step 2 の未commit実装と証拠を引き継いだ。[開始状態](initial-status.txt)、[開始時53ファイルのhash](initial-hashes.json)。Step 2A の同チャット内レビュー R1/R2 と、[元報告](../step2/README.md) を根拠とする。

[original-evidence-integrity.json](original-evidence-integrity.json) のとおり、元 Step 2 directory の **46ファイル（45 evidence＋SHA256SUMS）を全て byte-for-byte 保持**。元 raw 16 EVAL、historical comparison、README、checksum manifest を書き換えていない。旧 Step 2 最終 isolated APK の既存コピー2件も元hashと一致する。新しい解析・集計はこの directory に置く。

## R1 — actual admission boundaries

- `LiteRtRepository` は受け取った tools list を防御的にコピーし、その同じ snapshot を初期化/resetに用いる。EVAL phase と tools 非併用を **callbackFlow作成前**に検査する。reject時はcollector登録・request ID・gate・native initializationへ到達しない。
- `LiteRtLM.initialize` / `initializeIfNeeded` も tools を snapshot 化し、context取得・runtime状態変更より前に拒否する。実際の `buildConversationConfig` でも同じ制限を適用する。
- direct `runInference` はcallerの別tools引数を信用せず、実際の `conversationConfigSnapshot` を検査する。constrained要求では、initialized/config-enabled/empty-toolsを事前確認し、run所有権取得前にも session/state lock 内で再検査する。constrained要求によるlast-use更新・idle-cleanup取消はこの検査後に置く。非対応設定でauto-initや無制約送信へ切り替えない。
- ordinary null-format要求のtools受付、SDKのautomaticToolCalling既定値、production defaultは維持する。toolsを無効化して通す実装ではない。schema Stringは不変、mutable global experiment flagは追加していない。

`ConstrainedEvalAdmissionTest` は **実 Repository.request** に対し ordinary+tools / constrained+no-tools のcold flow取得、constrained+toolsの即時拒否、caller側listの増減がsnapshotを変更しないこと、FOLLOWUP拒否、reject後のeligible要求を検証する。

`ConstrainedEvalConfigurationTest` はモデル/Engineを作らず、実低レベルentryの拒否を検証する。context未アクセス、実config factoryでのtools保持・enabled差のequality、direct sendでの実snapshot参照、native object未アクセス、run state/map不変を確認する。private mapへのfake instance挿入はテスト内だけで、finallyで取り除く。

## R2 — independent metrics and exact numeric semantics

`ConstrainedEvalContract.measure` と [analyze.py](analyze.py) は次を別々に扱う。

1. JSON構文の妥当性（NaN/Infinity/leading-zero等の非JSON表記を除外）。
2. 今回宣言した限定schemaへの適合（必須field、型、score整数値/1–100、canonical enum、additionalProperties）。
3. raw contractへの適合（整数値に加え、scoreの小数点なし表記・Int範囲）。
4. production policy admission（既存Kotlin policy。offlineの実験再解析は元記録のdecisionを保持）。
5. semantic correctness（元fixtureのdecision/component期待を保持）。

KotlinはBigDecimal、Pythonは元の数値lexemeを保持してDecimalに変換し、数学的整数性と範囲を検査する。binary浮動小数への丸めで整数判定しない。boolean/string/nullは数値扱いしない。production parser/scoring/admissionは変更していない。このvalidatorは一般的なJSON Schema engineや全parser挙動の再実装ではない。

[共通17ケース](numeric-cases.json) をJVMテストとPythonの両方で検証。[Python結果](numeric-results.json)。Kotlinは同じ各期待値と実production policyをassertする。

| score | Schema | raw contract | production policy（他fieldはmissing空、flag=false） |
| --- | --- | --- | --- |
| 95 | 適合 | 適合 | ACHIEVED |
| 95.0 | 適合 | 不適合 | FAILURE |
| 9.5e1 | 適合 | 不適合 | FAILURE |
| 95e0 | 適合 | 適合 | ACHIEVED |
| 1e0 | 適合 | 適合 | FAILURE（score低＋missing空） |
| 95.5 | 不適合 | 不適合 | FAILURE |
| "95" / true / null / score欠落 | 不適合 | 不適合 | FAILURE |
| 0.0 / 101 / 101.0 / -1e0 | 不適合 | 不適合 | FAILURE |
| 小数部が極小でも非zeroの3ケース | 不適合 | 不適合 | FAILURE |

実テストで、現行 kotlinx.serialization 1.11.0 の `intOrNull` が小数点なしの指数表記を受け付けることを確認した。最初のvectorの `1e0` 不許容という仮定は訂正した。raw contract と policyの合否も同一概念ではなく、低score/他field整合性はpolicyだけで判定する。任意の巨大指数等に対するlegacy parserの丸め挙動までraw metricで再現するという主張はしない。

## Corrected original comparison

[comparison.json](comparison.json) は元16 EVALだけを再解析した派生結果。[analysis-relationship.json](analysis-relationship.json) は元aggregate各fieldとlatencyが同じであることをassertした記録。

| Metric | A0 | A1 |
| --- | ---: | ---: |
| EVAL（historical） | 8 | 8 |
| declared schema compliant | 6/8 | 8/8 |
| raw-contract compliant（今回独立追加） | 6/8 | 8/8 |
| canonical IDs valid | 6/8 | 8/8 |
| expected decision / component match | 3/8 | 5/8 |
| false ACHIEVED | 3 | 同じ3 |
| unnecessary FOLLOWUP | 0 | 0 |
| additional FOLLOWUP（historical） | 1 | 3 |

元16出力は全てscoreが通常整数表記なので、R2訂正で元集計は変わらない。Schema=6/8→8/8の改善と、Swahiliの意味的欠陥3件の残存を保持する。元EVAL境界中央値8.5265→10.1625秒、+19.19%（Swahili subset +20.56%）も再計測ではなく元ログの派生値。元memory snapshotの非同条件性・全keyword enforcement未検証も変わらない。修正後APKのモデル品質/性能結果として転記しない。

## Lifecycle coverage and limits

[最終非推論Android transcript](android-final.txt) の新規8件のうち、Repository5件は **実driver、gate、flow、error/finalization経路** を動かし、SLMだけfakeにする。Engine/modelは初期化せずJNI messageを送らない。

| Scenario | 今回の検証範囲 |
| --- | --- |
| provider/configuration initialization failure | fake SLM initを失敗させ、実driverのinit-error、送信0、reset0、後続要求成功 |
| schema rejection / synchronous submission exception | fake SLM送信境界で例外、実driverのexceptionとerror保存、誤ったnative-terminatedなし、後続schema B成功 |
| cancellation during configuration | fake initをdeferredで停止、collector取消、gate保持、init返却後に後続要求、old未送信・schema漏れなし |
| unconstrained→constrained / A→B / EVAL→FOLLOWUP / ordinary default | 実driverから渡るenablement/schema、reset、順序を検査。FOLLOWUP format null |
| Conversation compatibility | 実SDK ConversationConfig factory/equalityでenablement差を検査。schemaはrequest別でconfigに保持されない |
| alternate entry bypass | 実direct initializerと実direct sendのsnapshot-based拒否を検査 |
| existing ownership protections | focused JVMでIssue201、NativeLifecycleCoordinator、publication handoff、strict runtimeの既存回帰を実行 |

**未検証:** 実SDK provider grammar compile失敗、実Engine/Conversation生成失敗時のnative allocation解放、native Conversation作成中のcancel、実native replacement/reuse、実SDK送信途中の例外・late callback。このStepではfake境界と既存coordinatorテストを超えるnative統合を主張しない。これらを全て非推論で直接検証するには追加のSDK/native injectionが必要になるため、新lifecycle frameworkやproduction redesignは追加しなかった。全schema keywordのnative enforcementも未検証。

fakeで発行したcleanup callbackや`native-terminated`文字列は、実モデルnative終端観測ではない。例外/未送信/取消要求に対して同文字列を誤って成功報告しないことをテストする。

## New validation / development corrections

[validation.json](validation.json)、[focused-results.json](focused-results.json)、[final-artifacts.json](final-artifacts.json)、[device-final.json](device-final.json)。

- focused JVM **109/109**。R1/R2および既存lifecycle関連。
- 最終修正後 integrated JVM **715/715**、94 classes、failure/error/skip=0。最終版に対して1回。先行する同production/JVMソースの715-pass実行後、Android-only teardown失敗が判明したため、最終Android修正後に再検証したこともvalidationに記録（Step全体では2回）。
- lint **0 errors / 86 warnings**。
- 最終 isolated app/test とordinary debug build成功。production packageにinstallしていない。
- 最終 isolated APKで非推論Android **27/27**（新規8＋既存19）。
- 通常/隔離app APKのDEXにtest helpersがないことを検査。実インストールAPKのhashを最終artifactに照合。端末Gemmaモデルhashも不変。端末設定変更なし。
- `git diff --check`、元証拠hash/manifest、Step2B JSON/リンク、新manifestを検証。

開発途中の失敗も省略しない。最初のJVM fixtureはGraphを欠きコンパイル失敗、修正した。Repository異常系をJVMで動かすと既存Android Handler初期化に当たるため、driverテストをAndroidへ移した。その後の非推論Android8件は一度成功したが、27件での最終確認時に **logging mock解除と非同期診断jobの競合** が発生した。[失敗transcript](android-teardown-failure.txt)、[Java crash記録](android-teardown-crash.txt)。

これはMockK stub不在のJava例外であり、モデル推論/native crashではない。テストは実isolated loggingを使い、Repository所有scopeをcancel/joinして全job終了後にSLM fakeを解除するよう訂正した。固定sleep、retryで隠していない。訂正後の最終27件が上記成功結果。最初の8-passは[開発時結果](android-development-pass.txt)としてのみ保持する。

## Final scope / readiness

Step2B production差分は `AiRepository.kt` のtools snapshotと入口拒否、`LiteRtLM.kt` の初期化/direct-send/config受付ガード、`ExperimentalEvalFormat.kt` の共通tools制限。SLM adapterのStep2からの追加修正なし。

test差分は `ConstrainedEvalContract.kt` と既存 `ConstrainedEvalContractTest.kt` のmetric/数値検証、および新規 `ConstrainedEvalAdmissionTest.kt`、Android `ConstrainedEvalRepositoryTest.kt`、`ConstrainedEvalConfigurationTest.kt`。派生証拠はこのdirectoryのみ。元Step2ファイルに修正なし。

TWO_STEP、既存prompt/sampling/catalog、production parser/scoring/admission、FOLLOWUP上限/動作、routing、native lifecycle ownership、LiteRT-LM 0.20.0、default-disabledを維持する。上記native統合の未検証範囲を明記した最小実験seamとして、最終独立レビューを受ける準備はできた。default採用・意味品質受入・Issues #98–#101解決は主張しない。

commit/staging/push/PR/merge/Issue metadata操作なし。Issues #98–#101はopenのまま。

最終分類: **PHASE2_SCHEMA_CORRECTIONS_READY_FOR_REVIEW**。
