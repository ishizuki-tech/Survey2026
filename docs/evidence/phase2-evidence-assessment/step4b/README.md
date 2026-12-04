# Phase 2 Step 4B — Evidence-grounded assessment A3

**PHASE2_A3_REJECTED**。2026-12-03（America/Los_Angeles）。最初のpilot pairで契約違反を確認し、**2 / 16 EVAL、FOLLOWUP 0**で停止した。COMPLETE pilot、priority、extended comparisonは未実行。候補1、prompt改訂0、A2再実行0、追加budget実験0。

## Baselineと検証範囲

開始時HEAD / origin/main / live mainは `35cd35a59911ab5d10d760a4aea0f9a175547670`、branchは `codex/ai-evidence-assessment`、worktreeはclean。[main CI 47265313159](https://github.com/ishizuki-tech/Survey2026/actions/runs/47265313159)はsuccess。PR #214/#215の基盤を再利用した。以前の無効Step 3出力と64-token A1/A2は今回のmatched集計へ含めない。

[baseline.json](baseline.json)は以前の全schema/component evidenceのhashを保存する。[verification.json](verification.json)は最終照合。以前のworktree/evidenceは保持した。stage、commit、push、PR、merge、issue変更は行わず、Issues #98–#101は変更していない。

## 実装と推論前ゲート

一つのevidence-first候補をtestSharedに実装した。canonical全ID、evidence/status、supplied/missing/ambiguous、strict duplicate-aware JSON、256 Unicode code point上限、空白のみ・不正surrogate・捏造・出典不一致・状態不整合を検査する。missingは空証拠、それ以外は非空の回答連続引用を必須とし、不正はshadow FAILURE。全suppliedのみshadow ACHIEVED、missing/ambiguousはshadow GENERATE。score合成やproduction admission/navigation/persistence/FOLLOWUP接続はない。

許可sourceは元回答と実際のanswered response本文のみ。質問・catalog・生成質問・期待値はsourceとして渡さない。JSON escape復号以外にUnicode正規化、trim、case folding、空白・改行・句読点置換を行わない。別sourceを連結して一致を作らない。Unicode White_Space集合を明記したblank検査を使う。現在の8fixtureはfresh contextでanswered historyなし。history適格性はdeterministic testのみであり、実モデルのsecond-turnを検証したとはしない。

一時的なproduction seamは `ExperimentalEvalFormat` のimmutable nullable `outputTokenCap` と要求単位の解決関数のみ。nullは既存の1–64 clamp、明示256は既存のEVAL-only format所有権を通る。FOLLOWUP/phaseなしをrepository admissionで拒否し、mutable global、SDK引数差替え、sampling/engine容量変更はない。実SDK observerは既存Conversationの引数を検査してoriginalへ転送する。

focused JVM **26/26**、隔離app/test APK build成功、非推論Android **6/6**。全16要求をreal repository→fake provider→SDK guardのdry runで確認し、144不正metadataと16空質問を拒否。manifestと元fixture/config/catalogをhostでも照合し、APKのinstall hashを照合した。[pre-inference-gate.json](pre-inference-gate.json)、[input-manifest.json](input-manifest.json)、[preflight-send.ndjson](preflight-send.ndjson)。Engine生成・推論はこのgateでは0。

今回の隔離APKはGemma EVAL専用でWhisper ASR assetを含まない。既存Whisper fileをbuild時の検証入力として読むだけにし、コピー・変更は行わなかった。ASR機能・production APKは検証対象外。コピーを含む最初のコマンドは自動承認レビューに拒否され、実行されていない。

## 実モデル結果

質問: `Ni wanyama gani unawalisha mahindi meupe, na mara ngapi?`

回答: `Nawapa mahindi meupe kila siku.`

固定期待: animals=missing、feeding_frequency=supplied、GENERATE。

|項目|A1|A3|
|---|---|---|
|実SDK cap|256|256|
|raw構造適合|yes|yes|
|モデルの状態|S/S（missing_pointsから推定）|M/S（raw明示）|
|有効assessment|A1既存admissionに適合|**invalid**|
|実験判定|ACHIEVED|FAILURE|
|期待判定一致|0/1|0/1|
|有効な全component一致|0/1|0/1|
|incorrect supplied|animals 1件|valid assessmentとしては評価不能。raw statusだけなら0件|
|false ACHIEVED|1|0。ただしFAILUREであり改善と数えない|
|unnecessary GENERATE|0|0。COMPLETE未実行|
|request-boundary latency|13,592ms|16,468ms|
|出力Unicode code points / UTF-8 bytes|56 / 56|190 / 190|
|実token数|未取得|未取得|
|native終了 / cleanup|確認|確認|

A3 raw:

```json
{"components": {"animals": {"evidence": "Nawapa mahindi meupe kila siku.", "status": "missing"}, "feeding_frequency": {"evidence": "Nawapa mahindi meupe kila siku.", "status": "supplied"}} }
```

animalsのmissingにも非空証拠を返したため、validatorは `Missing requires empty evidence` で拒否した。raw statusだけなら固定期待に合うが、契約を変更して救済しない。JSON切断、schema拒否、native障害ではない。[comparison.json](comparison.json)、両 `*-results.ndjson`、`*-send.ndjson` を参照。

2つの非空証拠はいずれも元回答全文と厳密一致する。頻度は `kila siku` により暫定的に関連・十分と判断する。一方、全文を引用しても動物の種類は特定できず、missingの非空証拠は契約不整合である。provenance一致は意味充足の証明ではない。qualified Swahili/agronomy acceptanceは未実施。

latency差は+2,876ms（約+21.2%）。既存と同じrepo.request直前からFinished/native-terminal確認までで、Conversation setup/reset等を含み、session GPU初期化と最終cleanupを除く。FOLLOWUPや回答待ちを含むuser-facing E2Eではない。各1件で統計的性能差を主張せず、energy、peak memory、tokens/secも未計測。

## Runtime safetyと停止

Pixel 9a / Android16 API36 / `55191JEBF03764`、LiteRT-LM0.20.0、Gemma3n E4B IT INT4。モデルSHA256は開始・終了とも `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。モデルとproduction survey dataは変更していない。端末stay-awake設定は15、変更なし。

2実SDK送信、2 native terminals、2 sessionsのterminal cleanup CONFIRMEDとafterClass REUSEDを確認。strict GPU、CPU fallback禁止、Engine generation identity維持、runtime errorなし。timeout、native failure、未確認cleanup、unsafe retryなし。samplingはsw topK64/topP0.95/temperature1.0、engine容量4096のまま。first pairの送信・結果・cleanup照合後、candidate-stopを保存し残り14件は実行していない。

## 保持・撤去と最終検証

実行時sourceは [executed-source/](executed-source/) と [executed-tracked.patch](executed-tracked.patch) に保存した。`validated-source-identities.json` とAPK identitiesは**実行時snapshot**を表す。撤去後のsourceで実験APKを作ったという主張ではない。binary/modelはevidenceへ保存しない。

今回のcap seamには、棄却した候補以外の独立した必要性・利益が確認できなかったため、**production 2ファイルと既存Android harness 4ファイルを開始時bytesへ戻した**。cap専用JVM testは実行snapshotに保存して現sourceから除いた。testSharedのA3 prompt/schema/validatorと5tests、text evidenceだけを保持する。SDK format factoryとrunner専用の構造計測switchも除去し、現在のstandalone契約はcap seamに依存しない。[retention.json](retention.json)。

撤去後focused JVMは **24/24成功**。production sourceと既存harnessがHEADと一致すること、実行時source/APK identities、以前のevidence hash、diff whitespaceを最終照合した。broad integrated JVM、lint、production build、COMPLETE/残りfixture、qualified human reviewは未実施。今回の小さなpilot結果からA3設計全般や一般的意味品質を断定しない。

次はA1を維持し、保存した契約違反と既知の意味誤分類をqualified Swahili/domain reviewへ渡す。ここでpromptを改訂・追加推論・cap再導入を自動実施しない。
