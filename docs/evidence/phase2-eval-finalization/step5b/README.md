# Phase 2 Step 5B — Finalize EVAL experiment evidence

2026-12-04。A3とB1を棄却済み候補として保存し、このEVAL architecture / semantic-contract実験系列を終了する。追加EVAL最適化、A4、FOLLOWUP実装は含めない。production EVALとdefault-disabled A1 capabilityは維持する。

## 提出scopeとproduction隔離

baseline HEAD / 確認時latest mainは `35cd35a59911ab5d10d760a4aea0f9a175547670`。既存branch `codex/ai-evidence-assessment` を使い、新worktreeは作らない。mainとの差分によるintegration conflictはない。

active Kotlin差分はtest-onlyの7ファイル：

- `EvidenceAssessmentContract.kt` / `EvidenceAssessmentContractTest.kt`：棄却したA3のprompt/schema、duplicate-aware Unicode provenance validatorとtests。現在のproduction/inference callerから参照されない。
- `AnimalsSemanticCandidate.kt` / `AnimalsSemanticCandidateTest.kt`：指定されたB1の二言語catalog-only overrideと元fixture・prompt差分検証。
- `ComponentAssessmentInputs.kt` / `ComponentAssessmentInputInstrumentationTest.kt` / `ComponentAssessmentInstrumentationTest.kt`：PR #215の入力・SDK guard・strict lifecycle基盤を再利用するB0/B1分岐。新しいtest frameworkは作らない。

production source、shipped YAML、依存、モデル設定、native/build policyに差分はない。production出力上限は64で、A3用の256-token production seamは撤去済み。`executed-source/` 内の旧seamは当時のtext snapshotであり、実行source setには入らない。

testSharedはGradleでtest/androidTestだけに追加される。既存Step5A隔離APKのhashを再照合し、6つの実験クラス名がtest APK DEXには存在しapp APK DEXにはないことを確認した。ordinary production APKの新規buildはしていない。[production-exclusion.json](production-exclusion.json)。

## 実行済み結果と未実行範囲

|実験|実行数|対照→候補|request-boundary latency|早期停止理由|
|---|---:|---|---|---|
|A3|2 EVAL|A1 false ACHIEVED → A3 shadow FAILURE|13,592 → 16,468ms|raw状態はanimals=M、frequency=Sで正しいが、missingにも非空証拠を付けた。契約不正を改善と数えない|
|B1|2 EVAL|B0 false ACHIEVED → B1 false ACHIEVED|13,690 → 15,999ms|両方ともanimalsを誤ってsupplied扱い。frequencyは正しい|

合計 **4 real-model EVAL、FOLLOWUP 0**。いずれもSwahili Q14b_PARTIAL_FREQUENCYの一回ずつのpairであり、両実験間はbudget256/64等が異なる別比較。A3の残りpilot/extended計14件、B1のCOMPLETE/英語計6件は未実行。COMPLETE回帰なし、一般的な意味品質・言語parity改善、latency優位性を主張しない。

両実験の完成manifest、actual SDK prompt/schema/hash/cap、元fixture、native terminal、session cleanupを再照合した。4 SDK送信、4 native terminals、4 session cleanup CONFIRMED、afterClass REUSED。strict GPU/fallback禁止、timeout/native error/未確認cleanup/unsafe retryなし。新規推論は0。

## 証拠の保存と現在のidentity

[Step4B](../../phase2-evidence-assessment/step4b/README.md) と [Step5A](../../phase2-semantic-contract/step5a/README.md) の90ファイルを開始時bytesのまま保持し、それぞれ46・40 checksum entriesを全照合した。さらにbaselineに記録された以前の224・392ファイルを照合した。raw/manifest/SDK-send/trace・rejectionを上書きしていない。

A3のsourceは保存済みexecuted-sourceを優先して268件、B1は現source272件のidentityを確認した。A3の当時のAPKとinstalled hash記録は相互一致するが、同じ出力pathは後続buildに再利用されている。現在のAPK bytesを歴史A3 artifactと呼ばない。B1の2 APKは現在のbytesで再hashでき、既存artifact evidenceを再利用する。歴史verify.pyは当時のcheckout/outputを前提とするため変更せず、今回の [verify.py](verify.py) は各stageの所有source/identityを区別する。

checksumが参照する5つの歴史`.log`はUTF-8の検証証拠として明示的にstageする。cached whitespace検査はGradleの末尾spaceとpatch contextのspace-only行を検出した。raw bytesとhashを維持するため、`.gitattributes`には当該6 logs（今回のvalidation logを含む）と1 patchだけの `-whitespace` を追加した。sourceや他の証拠に検査除外を広げていない。

## 新規validationと再利用

新規：

- `:app:testDebugUnitTest` **731/731、98 classes、failure/error/skip0**。integrated JVMは1回のみ。
- `:app:lintDebug` **error/fatal0、warning86**。lintは1回のみ。
- owning source/artifact identity、input/terminal/cleanup、checksum、production exclusion、credential/binary/synthetic-answer scan、diff/cached whitespace検査。

command: `./gradlew :app:testDebugUnitTest :app:lintDebug --no-daemon -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false`。Java17と既存SDK、既存Whisper modelをread-only検証入力に使用。モデルをコピー・変更せず、APK buildやreal-model inferenceは行っていない。[validation.json](validation.json)、[validation.log](validation.log)。

再利用：A3実行時focused JVM26/26、撤去後24/24、非推論Android6/6（全16要求dry runを含む）。B1 focused JVM15/15、全8要求dry runのAndroid1/1、隔離APK build/install identities。これらを今回再実行したとはしない。現在のretained testsは新規731 suiteにも含むが、撤去済みcap testは歴史snapshotだけである。

提出対象の97 source/evidenceファイルをUTF-8・binary/credential pattern検査し、問題なし。24 planned answer recordsは既存合成fixture literalと一致した。モデル、APK、keystore等のbinaryやprivate respondent recordを提出しない。端末serial/local pathはartifact identityとして保存する。pattern scanは全secret形式の不存在を保証しない。[content-scan.json](content-scan.json)。

## 提出gateと残る限界

production挙動変更なし、過去証拠保持、両候補棄却の明記、最終JVM/lint成功を確認し、具体的なblocking correctness/safety defectは見つからなかった。test/evidence-onlyのcombined PRとして提出する。

qualified Swahili/domain review、held-out semantic acceptance、answered-second-turn / FOLLOWUP quality、live navigation、energy/memory/E2E resource acceptanceは未完了。false ACHIEVEDは未解決で、FAILUREやschema/provenance適合を意味改善と扱わない。

関連Issues #98、#99、#101。Issues #98–#101は確認時すべてopenで、この提出ではclose・metadata更新をしない。merge/auto-mergeを行わない。今後はqualified language/domain reviewへ既存結果を渡し、追加EVAL architecture実験をこの系列で継続しない。
