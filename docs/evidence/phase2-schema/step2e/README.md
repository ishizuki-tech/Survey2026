# Phase 2 Step 2E — C1 correction and focused submission verification

2026-12-03。R1 / R2 / C1: **VERIFIED_FIXED**。production sourceを変更せず、C1の解析・共有corpusだけを修正した。commit/PR提出は最終staged gate後に行う。

## Exact correction and historical relationship

Step 2BのPython `NumericLiteral` は数値lexemeを保存する `str` 派生型だった。`isinstance(x,str)` は数値tokenにもtrueとなるため、`missing_points:[1]` を文字列配列として報告した。

修正版は [analyze.py](analyze.py)。decoderの実JSON文字列だけを `type(x) is str` で抽出する。配列全体の型判定と、実文字列だけからのunknown/duplicate ID抽出を分離し、mixed配列でもKotlinの既存実装に一致させた。duplicate IDの順序もKotlinの初出順に合わせる。scoreには引き続きNumericLiteral→Decimalを用い、精度・元表記を保持する。同一の誤ったstring型判定は修正版の他の箇所にはない。Kotlin側は `JsonPrimitive.isString` でありhelperの修正は不要。

旧 [Step 2 analyzer](../step2/analyze.py)、[Step 2B analyzer](../step2b/analyze.py) は、当時の解析内容を表すhistorical evidenceとしてbyte-for-byte保存した。現在の訂正済み解析にはこのStep 2E版を用いる。旧ファイルを無言で置換していない。

[verification.json](verification.json) はStep 2Cと一致するproduction 4ファイルhash、全64 historical evidenceファイルの保持、元artifactとsourceの照合、R1/R2/C1のfocused gateを記録する。既存ファイルの変更は `ConstrainedEvalContractTest.kt` の新しいcorpus検証1メソッドのみ。新しい解析・派生結果はこのdirectoryのみ。

## Shared Kotlin/Python corpus

[配列17ケース](array-cases.json)、[Kotlin実測結果](kotlin-array-results.json)、[Python実測結果](python-array-results.json)。両言語は同一JSON vectorの期待値と比較し、さらに全結果JSONが一致することを確認した。

対象: 空配列、既知ID、未知ID、数値らしい文字列、整数/小数/指数数値、boolean、null、配列、object、既知文字列＋数値、重複既知ID、未知文字列＋数値、重複＋数値、数値＋数値文字列、複数重複IDの初出順。

各caseでstring-array type、unknown IDs、duplicate IDs、declared schema、raw contractを独立に検証する。実JSON文字列のunknown IDsはmixed配列でも保持し、非文字列tokenをunknown string IDへ変換しない。重複IDはschemaにuniqueItemsを指定していないためschema/raw適合と独立に報告する。production policyとsemantic判定をこのstructural metricへ混ぜない。

旧 [数値score17ケース](../step2b/numeric-cases.json) は変更なし。Kotlinの既存テストと新Python解析で全件再確認した。[数値派生結果](numeric-results.json)。BigDecimal/Decimalによる整数性検査、95 / 95.0 / 9.5e1 / 95.5、string/boolean/null/missing、範囲外、微小な非整数差、指数表記を保持した。**共有34ケースが成功**。一般的なJSON Schema engineや、未検証keywordのnative enforcementを意味しない。

## Reanalysis of original real-model records

元16 EVALを読み取り、[comparison.json](comparison.json) を派生生成した。[analysis-relationship.json](analysis-relationship.json) と解析末尾のassertで元Step 2およびStep 2Bのaggregate/latencyとの一致を確認する。

| Metric | A0 | A1 |
| --- | ---: | ---: |
| EVAL（元実験） | 8 | 8 |
| declared schema compliance | 6/8 | 8/8 |
| raw-contract compliance | 6/8 | 8/8 |
| expected decision / component agreement | 3/8 | 5/8 |
| false ACHIEVED | 3 | 同じ3 |
| unnecessary FOLLOWUP | 0 | 0 |
| additional FOLLOWUP（元実験） | 1 | 3 |

元16出力には数値のmissing_points要素がないため、C1訂正で実験集計は変わらない。16 EVAL＋4 FOLLOWUP、20 native終端、比較6 cleanupの元記録を保持する。EVAL中央値8.5265→10.1625秒（+1.636秒、+19.19%）、Swahili subset +20.56%も元ログの値であり再計測ではない。performance acceptanceは未完了、Swahiliの意味的false ACHIEVED3件も未解決。

元のreal-model experiment APK、Step 2最終再build APK、Step 2B corrected APKは各元identity記録で区別したまま。Step 2B corrected APKで元実験を実行したとは主張しない。新model inferenceは0件。

## New versus reused validation

新規: `:app:testDebugUnitTest --tests '*ConstrainedEvalContractTest'` **8/8成功**。この中で元数値17と新配列17を検証した。[validation.json](validation.json)。Python corpus・原証拠再解析・結果一致・checksums・diffも新規確認。

再利用: Step 2B focused **109/109**、integrated **715/715**、非推論Android **27/27**、lint **0 errors / 86 warnings**、isolated/ordinary debug builds・artifact確認。production、shared helper、Android sourceおよび既存APK hashが同じであることを確認した。715/715は**拡張後のcorpusを含む新規integrated実行ではない**。今回APK build、Android test、integrated JVM再実行、lint再実行は行っていない。新しいcorpus検証はJVM test sourceだけであり、APK再buildの必要はない。

## Focused gate and limitations

- R1はStep 2CのVERIFIED_FIXEDを継続。production architectureの再設計・再レビューは行わない。
- R2/C1は17 score＋17 arrayの両言語一致、実装の型判定確認でVERIFIED_FIXED。既知の未解決measurement defectなし。
- default-disabled、既存production caller、prompt/sampling/catalog/parser/scoring/admission/routing/dependencyは不変。
- 元Step 2/2Bのchecksum manifestを含む全64ファイルを保持し、このdirectoryには別manifestを置く。
- native provider initialization failure、native configuration-transition cancellation、実native replacement/recoveryのcoverageは依然限定的。fake-providerの結果をnative検証と呼ばない。
- individual schema keyword enforcementは完全には確認していない。performance/resource acceptanceおよびhuman/domain/language acceptanceは未完了。

最終staged scopeと現在のmain互換性を確認した上で、default-disabled実験capabilityの独立PR提出へ進む。Issues #98/#101はrelated workのみ、#98–#101の解決・closeやdefault activationは含めない。
