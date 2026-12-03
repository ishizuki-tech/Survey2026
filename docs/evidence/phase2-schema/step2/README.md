# Phase 2 Step 2 — constrained EVAL comparison

2026-12-03。分類: **PHASE2_SCHEMA_CANDIDATE_PROMISING**。

構造・canonical ID 遵守に限定した有望な実験結果。production default 有効化、意味品質受入、Issues #98–#101 の解決を推奨する結果ではない。既存の Swahili component 見落としは残る。latency は境界的で、追加の性能検証が必要。

## Baseline / scope

- HEAD / live GitHub main: `6e7ba689d403291b617755c9ebb0a9537847a231`。開始時 worktree は clean。既存 PR #210–#213 と repository-relative evidence を再利用した。
- Pixel 9a `55191JEBF03764`、Android 16/API 36、Gemma 3n E4B IT INT4、LiteRT-LM 0.20.0。strict GPU、CPU fallback 禁止。
- [identities.json](identities.json): 実験 APK、AAR、native library、config/source、モデルの同一性。
- [device-verification.json](device-verification.json): **比較中の実インストール APK** の SHA-256、解除/awake、OS、stay-awake 設定。端末 model は実験前に run-as sha256sum で確認し、書込み・置換なし。
- original stay-awake=15、終了時も15。設定変更なし。production package/data/model、Whisper、ASR は使用・置換していない。

## API / schema feasibility

[api-source-evidence.json](api-source-evidence.json) に公式 v0.20.0 Kotlin/native 実装と、同 tag の BUILD が参照する LLGuidance 1.9.1 documentation の参照・抜粋を保存した。

- `ConversationConfig.enableResponseFormat` は LLGuidance provider を作成する設定へ JNI で伝達される。
- `ResponseFormat.json` は JSON 構文の受理段階。呼出し成功だけで schema keyword 支持・token 制約の実効性を証明しない。
- `sendMessageAsync(responseFormat=...)` は schema/type を JNI の `decoding_constraint` に渡す。Conversation は provider から constraint を作成し、LLGuidance grammar と token mask を利用する。
- キャッシュされた実 AAR/classes.jar に API があること、arm64 native に provider/grammar 実装文字列があることを確認。native は strip 済みで、`llg_compute_mask` symbol 文字列は見つからなかった。symbol 不在を実装不在と解釈していない。
- 実機 A1 8件で当該 schema が受理され、安全に native 完了。英語2組では同じ prompt/config の説明文 ID が canonical enum ID へ変化した。アプリの後処理で prose を ID に置換していない。明示 format と provider 初期化を native へ渡す経路、および実出力差が、生成時制約を使用した根拠。

| Feature | 設定 / 確認範囲 |
| --- | --- |
| object/properties/required | 必須3 field、object を指定。公式支持＋実機 schema 受理・全8出力遵守 |
| integer/boolean | score integer、flag boolean。全8出力遵守 |
| integer bounds | score minimum=1/maximum=100。公式支持、当該 schema 受理。上下限を破ろうとする独立 probe は未実施 |
| array items enum | node ごとの既存 catalog ID。英語2組で A0 の prose 違反が A1 の canonical ID に変化 |
| additionalProperties | false。全8出力に追加 field なし。production policy は追加 field を許容するが、実験 validator は configured compact contract を別計測 |
| uniqueItems | 対応を確認できず、schema に含めない。重複 ID は独立計測と既存 policy で検出。schema 遵守だけで重複なしと主張しない |

全 keyword の独立した adversarial enforcement test を行ったとは主張しない。今回の観測だけから各制約の単独効果や一般的な schema 支持率は推定できない。公式 converter は property 順序を schema 順に固定する。lenient 設定は用いていない。score/missing/flag の意味的整合ルールは schema に追加せず、既存 Kotlin policy に残した。Schema が正しくても不足リスト空＋高 score の誤判定を防げない。

## Experimental integration / ownership

production-source 変更は `slm/ExperimentalEvalFormat.kt`、`AiRepository.kt`、`SLM.kt`、`LiteRtLM.kt` のみ。

- 不変の schema String を持つ明示 request オプション。従来 overload は null を渡し default-disabled。
- repository は明示 EVAL phase 以外の format を拒否。非対応 Repository は format を黙って捨てず例外にする。
- `enableResponseFormat` は既存の `ConversationConfig` snapshot/equality に入るため、非互換 Conversation を warm reuse しない。既存の Conversation replacement を利用し、新規 lifecycle 経路は追加していない。
- schema は request ごとに送信する。FOLLOWUP では format=null。実測 timeline でも schema=none を確認。callback、gate、run ownership、native safe-point、cleanup は既存経路。
- 既存の正常終了後 reset は default の Conversation に戻る。そのため A1 の次回 EVAL には provider 初期化/Conversation replacement の費用が入り、境界 latency に含まれる。最適化のため lifecycle を変更していない。

テスト変更は既存 fixture runner、testShared `ConstrainedEvalContract.kt`、JVM `ConstrainedEvalContractTest.kt`。catalog から schema を作り、raw 構造遵守を production policy と分離する。通常 matrix と既存 component 別 matrix を統合して指定8 fixture を選ぶ。入力・期待値の変更なし。

## Primary A0/A1 results

[comparison.json](comparison.json) に raw 出力参照、各 field/type、unknown/duplicate ID、schema compliance、parser/policy、component/decision、latency を記録。[analyze.py](analyze.py) で端末なしに再集計できる。

| Metric | A0 | A1 |
| --- | ---: | ---: |
| EVAL | 8 | 8 |
| raw schema compliance | 6/8 | 8/8 |
| canonical ID validity | 6/8 | 8/8 |
| expected decision match | 3/8 | 5/8 |
| expected component correctness | 3/8 | 5/8 |
| false ACHIEVED | 3 | 3 |
| unnecessary FOLLOWUP（fixture 判定） | 0 | 0 |
| additional FOLLOWUP calls | 1 | 3 |
| invalid JSON / fence / missing required field / wrong field type | 0 | 0 |
| duplicate IDs | 0 | 0 |

- English Q14b_PARTIAL と Q15_PARTIAL: A0 は説明文 ID による FAILURE、A1 は既存 canonical ID で GENERATE。構造失敗の解消により expected decision が回復した。意味理解が改善したという独立証拠ではない。
- English Q16_PARTIAL: 両群 GENERATE、`destination_reason`。Q15_COMPLETE: 両群 ACHIEVED。
- Swahili Q14b_PARTIAL_ANIMALS、Q14b_PARTIAL_FREQUENCY、Q15_PARTIAL_REASON: 両群とも missing=[]、score 93/95、ACHIEVED。期待は GENERATE。全3件の component 見落としが残り、新規 false ACHIEVED はない。
- Swahili Q14b_COMPLETE: 両群 ACHIEVED。
- English Q14b_PARTIAL は `sometimes` の頻度十分性が曖昧なため、元の required/allowed ID 判定を維持した。exact missing set の完全一致扱いはしていない。他の component fixture は元期待で比較。
- A1 Q14b FOLLOWUP は animals と frequency を一文にまとめる。追加質問不要の fixture で生成したものではないが、一対象への絞込み・文章品質の受入を意味しない。Swahili の qualified review、answered-second-turn は未実施。

全16 EVAL は同じ実験 APK bytes。比較に historical A0 は用いていない。各 arm は新規 instrumentation process、同じ strict initialization と正常 reset、各 fixture は fresh survey。実行順序は source order を保持し、両群で一致。英語初回 Q14b は各 arm 単独 session、残り3件は各 arm 別 session。Swahili は各 arm 4件 session（COMPLETE が source order で先頭）。英語残りは A0→A1、Swahili は A1→A0。無作為化・同時比較ではない。

初期選択実装の誤りで `Q14b_PARTIAL` が component matrix に存在せず、最初の invocation が選択段階で終了した。GPU 初期化と cleanup は正常、**EVAL/FOLLOWUP=0**。`feasibility-A1-en-*` と `preflight-selection-error.txt` はその失敗証拠。選択テストを追加して修正した。修正後 `first-A1-en` の1 EVAL を feasibility と primary matrix の両方に再利用した。不要な再推論はない。

主比較だけで構造差と意味上の限界を確認できたため、任意の追加2 matched pair は実施しなかった。合計 **16 EVAL + 4 FOLLOWUP = 20 native requests**。EVAL 上限20に対して16、追加反復0。

## Latency / resources

| EVAL request boundary median | A0 | A1 | Difference |
| --- | ---: | ---: | ---: |
| Primary 全8件/arm | 8.5265 s | 10.1625 s | +1.636 s / +19.19% |
| English 4件/arm | 9.226 s | 10.698 s | +1.472 s / +15.95% |
| Swahili 4件/arm | 7.9065 s | 9.532 s | +1.6255 s / +20.56% |

暫定20%に対し全体は直下、Swahili subset は超過。性能受入完了とはしない。各 fixture の絶対差も comparison に保存。BEGIN request→CONFIRMED request の wall-clock で、Conversation 準備と native 終端後 reset を含む。native-only token timing、累積 followupObservedElapsedMs と区別する。追加 FOLLOWUP が発生した2件では survey 全体の待ち時間も増える。

[resources.json](resources.json): 単発 dumpsys meminfo は A0 PSS 4,023,512 KB、A1 4,429,921 KB。fixture/phase を揃えておらず、peak・因果的増分・資源受入の証拠にしない。採取自体の測定負荷もあり得る。token count、thermal、power は未取得。値を推定していない。

## Runtime / final validation

- 比較6 sessions 全て strict GPU、native terminal 20/20、cleanup CONFIRMED、afterClass REUSED。CPU fallback/native crash/timeout/unresolved cancellation/unconfirmed cleanup の観測なし。
- 初期 fixture 選択失敗も cleanup CONFIRMED/REUSED。unsafe state の再試行なし。
- [validation.json](validation.json): focused JVM **44/44**、integrated JVM **710/710**（93 classes、failure/error/skip=0、最終実装後1回）、lint **0 errors / 86 warnings**。追加コードに起因する lint warning は検出なし。旧85件との差には既存依存の newer-version 警告等があり、依存更新/抑制はしていない。
- 最終 isolated app/test builds と通常 production debug build 成功。最初の build は無視対象の bundled Swahili ASR asset 不在で失敗し、既存 builder の同一 asset を host 上で再利用して既存検証を通した。native/submodule は既存 gitlink を初期化しただけで pointer 変更なし。
- [final-artifacts.json](final-artifacts.json): 最終 APK hash と test-helper DEX 非混入。実験 APK と最終再ビルド APK の hash は異なる。対象 source/config の SHA-256 が同じであることを照合し、実験 artifact と最終 artifact を混同していない。
- 最終 isolated APK を端末へ更新後、[非推論 Android 検証19/19](final-deterministic-instrumentation.txt) 成功（StrictInfrastructureTest 14、EnglishFixtureTest 4、Compose 1）。最終 APK で追加の実モデル推論は行っていない。
- 通常 production debug APK はビルド/DEX 検査のみ。production package への install、CI、release/signing、別端末検証は実施していない。

## Retention / next action

最小 default-disabled seam、schema/validator/tests、compact evidence を保持する。production YAML/prompt/sampling、モデル・依存、parser、scoring/admission、FOLLOWUP 上限、routing は変更なし。staging/commit/push/PR/Issue metadata/merge なし。Issues #98–#101 は open のまま。

構造化 EVAL は限定的に有望だが、全体 +19.19%、Swahili +20.56% の費用を伴う。default adoption 前に、より十分な matched latency/resource 評価と対応 schema の境界テストが必要。今回再現した3件の意味的 false ACHIEVED には、次段階で全 component 明示評価と Kotlin decision の限定比較が適切。今回 component-state 実装はしていない。

分類: **PHASE2_SCHEMA_CANDIDATE_PROMISING**。
