# Step 3C — Focused submission review

提出ゲート: **PASS**。A2 は本番採用を棄却した状態のまま保存する。入力契約と実 SDK 送信照合の基盤、および有効・無効両データセットを standalone test/evidence PR として提出する。production source / YAML / dependencies / policy / sampling / runtime ownership の変更はない。

7つの追加テストファイルを全て確認した。component schema / streaming duplicate-key rejection / shadow decision は testShared のみ、catalog 検査は JVM test のみ、input preparation / dry-run provider / SDK capture / EVAL runner は androidTest のみ。本番 caller はこれらを参照せず、A2 の shadow decision を production admission、navigation、persistence に渡す経路はない。不正・不完全な assessment は FAILURE であり、score は合成しない。実 SDK observer は既存 object をその場で検査し、モデル実行では original を呼び、Engine や handle の所有権・cleanup を変更しない。

質問・回答・言語・node・catalog は現 YAML と元 fixture source に一致する。A1 は既存 EVAL prompt builder、A2 は同じ単一候補を使う。期待値は測定記録のみにあり、prompt へ渡さない。全24完成要求が推論前 manifest に存在し、actual SDK prompt/schema/hash は各送信記録と完全一致した。同一 fixture の A1/A2 sampling / context / token cap は一致し、output cap は64である。元実験の空質問は全24件を明示的に無効扱いとして維持し、品質・latency集計に含めない。

[verify.py](verify.py) は歴史を書き換えず、チェックサム、stageに対応する保存済みsource/APK、新規rawとSDK記録、現config、validation identityを独立照合する。[verification.json](verification.json) に結果を保存した。

|確認項目|結果|
|---|---|
|無効 Step3|24 EVAL、valid matched pair0、raw全て空質問|
|有効 Step3AB|12 matched pairs、24 EVAL、FOLLOWUP0|
|実 native 終了 / session cleanup|24/24 / 8/8|
|期待判定一致 A1/A2|9/12 / 9/12|
|全component一致 A1/A2|9/12 / 8/12|
|false ACHIEVED A1/A2|3 / 3|
|request-boundary median A1/A2|11430ms / 7452ms|

Q14b_PARTIAL_ANIMALS は改善、Q14b_PARTIAL_FREQUENCY と Q15_PARTIAL_REASON は未改善。Swahili Q15_PARTIAL に新たな false ACHIEVED が現れ、Q14b_UNHELPFUL の animals も誤分類した。COMPLETE4件と英語4件の判定は維持された。約34.8%の中央値短縮はこの限定的な EVAL-only 実験の観測であり、本番の性能保証ではない。判定一致数が同じことを意味品質改善の根拠にしない。

最終source identityと実験APK identityが現在も一致するため、724/724 integrated JVM、15/15非推論Android、lint error0（既存warning86）を再利用する。今回は追加のGradleテスト、Android実行、モデル推論、APKビルドを行っていない。新規 isolated app と保存済み ordinary app のDEXに実験クラスがないことを再確認した。historical source identityは実行時snapshot、historical APK identityは保存済み実行artifactに対応し、再利用された出力pathの新しいartifactと混同しない。

開始時151ファイルのsource/evidence hashと、既存Step3/Step3AB checksum manifestsは一致した。参照される以前のschema evidenceもhashを照合した。証拠はtextのみで、model/APK/credentialなどのbinaryは含めない。token/private-keyパターン検査を実施し、全回答は既存の合成fixture literalと一致した。私的な実回答者レコードや無関係な生成ファイルは見つからなかった。開発機のローカルpathや端末識別情報はartifact identityとして残している。

具体的なblocking correctness/safety defectは見つからなかった。反射・MockKを使う手動実験用の境界であり、将来のSDK変更時にも無条件に適用可能とは主張しない。各fixture一回、非held-outの対象集合、Swahili/agronomy review未実施、answered-second-turn / FOLLOWUP / native内部token列 / end-to-end資源性能の未検証という既存の限界を維持する。候補意味指示は変更せず、A3やproduction activationは含めない。

このreview snapshotはcommit/push/PR作成前の提出ゲートを記録する。以前のstep3/step3ab内にある「commit等なし」の記述は各実験完了時点の歴史記録であり、提出に伴い上書きしない。Issues #98–#101はこの提出によって解決・自動クローズしない。

提出時の staged whitespace 検査は、歴史 SDK bytecode 証拠の末尾空行1件を検出した。raw bytes を変更せず、.gitattributes に当該1ファイルだけの -whitespace 属性を追加した。sourceや他の証拠に検査除外を広げていない。
