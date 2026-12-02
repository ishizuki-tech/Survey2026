# Issue #98 Step 2 — strict harness 実装可否と A0 停止記録

## A. Baseline 確認

- Worktree `/private/tmp/Survey2026-issue-98-component-id-eval`、branch `codex/issue-98-component-id-eval`。
- HEAD / `git fetch origin` 後の origin/main: `036febd19c6328975c85af3946ad9729f3edb696`。tracked diff なし。
- Step 1 報告を最初に読み、変更せず保持。SHA-256 `b44f0aa827b1e1858d6bfa178212b5537219431c1ab7c83d1b85779bc0ab6f42`。
- Production YAML / production code / native / Gradle の差分なし。元の Issue #186 worktree を変更していない。

## B. blocker と解消可否

Step 1 の harness 問題は、`AiViewModelSurveyBaseTest.kt:625-688` の外側 fallback と、callback cleanup 待機結果の未検査である。

今回、直接関係する初期化経路を調べ、**外側 fallback を止めても禁止された CPU fallback を防げない**ことを確認した。

1. Harness → `SLM.initializeIfNeeded`（`SLM.kt:667-696`）→ `LiteRtLM.initializeIfNeeded` → `initialize` の順に実行される。
2. `LiteRtLM.kt:2724-2741` 自体が GPU Engine の `initialize()` 例外を捕捉する。既存の所有権・破棄確認を経て、同 `2798-2812` で CPU config、CPU Engine の生成と初期化を実行する。外側 harness に失敗が返る前に行われる。
3. 初期化 API の引数（同 `2029-2042`, `3313-3328`）に内部 fallback を拒否する選択肢はない。model sampling/config の変更でもこの GPU 分岐を無効化できない。
4. `onInitializationRequired` は初期化前の通知（同 `3417-3419`）。GPU は許可し、失敗後の CPU だけを拒否する callback ではない。
5. 既存 `InitializationTestHooks`（同 `823-832`）には GPU 失敗と CPU 構築の間の制御 seam がない。publication 後のチェックでは CPU の実行を防げない。
6. `NativeLifecycleTestHooks.beforeNativeClose`（同 `815-821`）で例外を投げる案は採用しない。`closeNativeDetached:1514-1533` では native `close()` 自体が実行されなくなり、close failure / poison を作る。これは安全な fallback 拒否インターフェースではなく cleanup の妨害になる。

**解消できる部分と残る制約:** 既存 `SLM.forceCleanUpAndWait` → `LiteRtLM.forceCleanUpAndWait:4250-4356` は callback 版より強く、native termination 待機と teardown を行い、未確認状態は例外にする。`retireGenerationAndWait:4373-4388` も teardown join、旧 generation 非常駐、HEALTHY 状態を検査する。したがって「trustworthy cleanup API が一切ない」とは判断しない。ただし、これらの API は先行する内部 CPU fallback を禁止するものではない。

外側 harness だけに strict flag を追加しても要件を満たすと表示できない。production/native integration の変更、別 Engine 実装、native close の故意の失敗は今回の許可範囲から外れるため、**strict mode は実装せず、推論前に fail closed とした**。実際の GPU failure、timeout、native crash が起きたという意味ではない。

## C. 変更ファイルと範囲

- 追加: `docs/issue-98-component-id-eval-step2.md`（本報告のみ）。
- Step 1 報告は保持。harness、fixture、production、parser、policy、sampling、質問、Whisper、依存関係は無変更。
- `ISSUE98_STRICT_RUNTIME` は未実装・未使用。実装済みと誤認するダミーの flag や、実コードを検証しない fake-only test は追加しなかった。
- stage / commit / push / PR / GitHub 書込なし。

## D. focused safety regression

実装前提が満たせないため、新規 safety tests は **NOT_RUN**。要求された8項目（GPU成功、timeout時fallback禁止、GPU失敗時fallback禁止、cleanup待機失敗、cleanup未確認、推論timeout、正常進行、既定挙動保持）の実装 acceptance は **0/8 検証済み**。PASS としない。

Step 2 で実行したチェック:

- `git fetch origin`、branch / HEAD / origin/main 確認: 成功。
- `git diff --exit-code HEAD -- app nativelib gradle`: 成功、差分なし。
- YAML と Step 1 報告の SHA-256 確認: Step 1 と一致。
- `git diff --check` と本報告の whitespace 検査: 成功。
- Step 2 は documentation-only の最終差分なので Gradle build / instrumentation APK build / lint / JVM suite を再実行していない。

Step 1 の focused JVM 17/17、統合 JVM 677/677、APK build 成功、lint 0 errors / 85 warnings は**前ステップの結果**。今回新たに実行した結果ではない。

## E. Device / model preflight

- 読取コマンド: `adb -s 55191JEBF03764 get-state` と shell の `getprop` / `pm list packages` / `stat`。
- 接続 `device`、Pixel 9a、Android 16 / API 36 を再確認。
- production `com.negi.survey` と既存の他 issue test packages を確認。`com.negi.survey.local.issue98` / `.test` は一覧に存在しない。新規 package の空きはあるが、runtime safety が未成立のため install しなかった。
- 既存 Gemma path `/sdcard/Download/Survey2026Models/gemma-3n-E4B-it-int4.litertlm`、4,919,541,760 bytes を今回 stat で確認。
- Step 1 のモデル SHA-256 は `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。Step 2 では再 hash していないため、今回の完全な byte identity 確認とは区別する。
- LiteRT-LM 0.20.0 での実行互換性と実効 sampler の実機観測は未検証。strict mode が有効な実行計画を作れず preflight 不成立。
- install / uninstall / clear-data / model copy・replacement・download / Whisper 呼出し / 初期化 / 推論は **すべて0件**。

## F. A0 results

| Fixture | Expected missing IDs | Observed IDs | Parse / Admission / latency | Result |
|---|---|---|---|---|
| Q14b COMPLETE | ∅ | 未観測 | 未実行 | BLOCKED |
| Q14b PARTIAL animals supplied | feeding_frequency | 未観測 | 未実行 | BLOCKED |
| Q14b PARTIAL frequency supplied | animals | 未観測 | 未実行 | BLOCKED |
| Q14b UNHELPFUL | animals, feeding_frequency | 未観測 | 未実行 | BLOCKED |
| Q15 COMPLETE | ∅ | 未観測 | 未実行 | BLOCKED |
| Q15 PARTIAL source supplied | source_reason | 未観測 | 未実行 | BLOCKED |
| Q15 PARTIAL reason supplied | seed_source | 未観測 | 未実行 | BLOCKED |
| Q15 UNHELPFUL | seed_source, source_reason | 未観測 | 未実行 | BLOCKED |

A0 **0/8**、追加 UNHELPFUL 反復 **0/2**、追加 FOLLOWUP / re-EVAL **0件**。raw EVAL、score、followup_needed、sampling実測、semantic omission / parser / ID-format / admission の現行結果はない。A1 / A2 は未着手。

## G. 残る制約と証拠

既存 API だけで今回要求された GPU-only strict execution を構成できない。現在の component-ID 欠陥の有無は判定できない。元の production fallback の正当性・一般的安全性を否定する調査ではなく、今回のより厳しい「fallback を一切開始しない」実験条件との不一致である。

Step 2 の独立証拠は `/private/tmp/issue98-step2-evidence/preflight.json` と `source-evidence.txt`（現行ソースの行番号付き抜粋）。Step 1 の証拠は変更せず保持。

## H. 次の一手

**次の作業範囲として、既存初期化の内部 CPU fallback だけを拒否できる opt-in test seam の最小追加を明示的に許可した上で、その seam と harness strict mode の call-count / ordering regression を実装・検証する。** 既定 production 挙動を維持し、成功確認後に初めて A0 を実行する。

最終分類: `ISSUE98_HARNESS_STILL_BLOCKED`

```text
## codex/issue-98-component-id-eval...origin/main
?? docs/issue-98-component-id-eval-step1.md
?? docs/issue-98-component-id-eval-step2.md
```
