# Issue #98 Step 1 — EVAL component-ID 調査結果

## A. Baseline

- 調査日: 2026-12-02（America/Los_Angeles）。
- Worktree: `/private/tmp/Survey2026-issue-98-component-id-eval`。
- Branch: `codex/issue-98-component-id-eval`。
- HEAD / 最終 fetch 後 origin/main: ともに `036febd19c6328975c85af3946ad9729f3edb696`。開始時 clean、main との差分なし。merge/rebase/reset なし。
- Production build #188 は依頼上の識別子。公開 APK と今回のローカル APK の同一性は主張しない。
- 現行 `gradle/libs.versions.toml:43`: LiteRT-LM 0.20.0。resolved dependency graph の追加確認は未実施。
- whisper.cpp は既定 gitlink `96ec4d9823e9d0211944172da35f9f29134af990`（v1.9.6）を初期化。ポインター変更なし。
- 実機: Pixel 9a、Android 16 / API 36、ADB serial `55191JEBF03764`。接続と SDK/model property を確認。
- 既存モデル: `/sdcard/Download/Survey2026Models/gemma-3n-E4B-it-int4.litertlm`、4,919,541,760 bytes。
- モデル SHA-256: `2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`。先頭 `LITERTLM` と format version bytes を読取確認。実行互換性は未検証。
- Swahili YAML SHA-256: `8dc233b93569de815ad36257019e2418839c3351a77e87bb84f8421eff33cc32`。
- English YAML SHA-256: `9c6e8f8959b7d5bd7370bc1dc9af4833d8b81a8c2f9e025bb0ec5dbddab171d2`。
- Q14b/Q15 の静的 sampling 解決値: SW temperature=1.0 / top_k=64 / top_p=0.95、EN temperature=0.0 / top_k=1 / top_p=0.0。max_tokens=4096。両言語とも Q14b/Q15 phase override なし。SW Q11 のみ既存 EVAL=0.0 / FOLLOWUP=0.3 を保持。
- 上記は設定とコードからの解決値。実機 SamplerConfig への適用観測は未実施。
- ローカル target APK: `com.negi.survey.local.issue98` / versionCode=1 / versionName=0.0.1。SHA-256 `f2d0d01989fb3b38ec17e1207fd1dae4cfcadcc3b9b8a96e30c7e8a6b4c8c21e`。
- 最終 test APK: `com.negi.survey.local.issue98.test`。SHA-256 `f897f3041519a1e6a383f4e7b5217ed47c9bdf6cad14d55671d642b8a2d63649`。ともに未インストール。

## B. Findings

[Issue #98](https://github.com/ishizuki-tech/Survey2026/issues/98) を読取確認した。過去の Q14 prose ID と Q15 `seed_source` 省略はそれぞれ 2/2 の記録だが、現在の HEAD の欠陥を意味しない。

`HISTORICAL_RAW_EVIDENCE_UNAVAILABLE`: 指定された `build/real-model-validation/20261008T194133Z/results.ndjson` は、この worktree と元リポジトリの同相対パスのどちらにも読み取り可能なファイルがない。追加の履歴復旧は行わなかった。

production path の限定確認:

1. `survey_config_sw_10.yaml:218` / `survey_config10.yaml:211`: Q14b catalog は `animals`, `feeding_frequency`。Q15 は `seed_source`, `source_reason`。質問文と意味は一致。
2. `SurveyConfigLoader.kt:320`: question-specific EVAL 解決。`SurveyViewModel.kt:1022` は original answer、answered history を展開し、canonical catalog を追記。`AiRepository.kt:812` は global EVAL system contract と結合する。
3. `AiViewModel.kt:565` → `SurveyViewModel.kt:1076` → repository request → `LiteRtLM.kt:1975`: optional phase temperature を SamplerConfig に渡す。top_k/top_p は model config を使う。
4. `AiViewModel.StepSnapshot.raw` を既存 runner が保持し、`SurveyAiPolicy.kt:44` の strict object parser と `evaluateAdmission` に渡す。実モデル raw 出力は今回はない。
5. `SurveyAiPolicy.kt:89-153`: score 型・範囲、missing_points 型、canonical membership と重複、followup consistency を検査。ID は trim/lowercase と空白・hyphen・underscore の形式正規化のみ。未知 ID や prose を canonical ID として救済しない。
6. 有効な subset の admission は欠落成分の網羅を保証しない。例えば低 score + `["source_reason"]` が GENERATE でも、必要な `seed_source` の semantic omission は検出できない。

静的に catalog 解決や prompt 組立の欠陥は確認できなかった。過去の記述はモデル出力側の ID-format failure / semantic omission と整合するが、raw evidence がないため独立再解析や現在の再現確認はできない。

### 実機実行を止めた根拠

既存 `AiViewModelSurveyBaseTest.kt:625-688` は GPU 初期化の `Throwable` を捕捉し CPU 初期化を行う。`initializeModelBlocking:709-725` の timeout もこの catch 対象である。fallback 前の `forceCleanUpBlocking:337-354` は待機成功を Boolean で返すが、呼出側 `647-658` は false を検査しない。cleanup 例外もログ後に続行する。`afterClass:318-331` も同 Boolean を検査しない。

したがって、この既存 runner のままでは今回指定の「timeout／cleanup 不確実時は停止、unsafe state の自動 retry 禁止」を保証できない。**これはソース上の安全条件不適合であり、今回クラッシュや timeout が発生したという意味ではない。** 本タスクの限定された fixture 選択変更だけでは init fallback は制御できないため、共有 harness の lifecycle 挙動を変更せず、インストール前に実機実行を停止した。

既定 shell runner `tools/run-real-slm-validation.sh` は `com.negi.survey.local` を更新する設計で、そのままは使用しなかった。既存パッケージ一覧を読み、専用候補 `com.negi.survey.local.issue98` と `.test` は未インストールと確認した。実際の install / uninstall / clear-data / inference / Whisper 呼出しはすべて **0 件**。モデルのダウンロード・置換もない。production app と他 issue のインストールを保持した。

## C. Comparative Results

`—` は未実行であり PASS ではない。期待 IDs は集合として示す。

| Candidate | Fixture | Expected IDs | Observed IDs | Parse | Admission | EVAL latency | Result |
|---|---|---|---|---|---|---|---|
| A0 | Q14b COMPLETE | ∅ | — | — | — | — | BLOCKED |
| A0 | Q14b PARTIAL animals supplied | feeding_frequency | — | — | — | — | BLOCKED |
| A0 | Q14b PARTIAL frequency supplied | animals | — | — | — | — | BLOCKED |
| A0 | Q14b UNHELPFUL | animals, feeding_frequency | — | — | — | — | BLOCKED |
| A0 | Q15 COMPLETE | ∅ | — | — | — | — | BLOCKED |
| A0 | Q15 PARTIAL source supplied | source_reason | — | — | — | — | BLOCKED |
| A0 | Q15 PARTIAL reason supplied | seed_source | — | — | — | — | BLOCKED |
| A0 | Q15 UNHELPFUL | seed_source, source_reason | — | — | — | — | BLOCKED |

A0 matrix 実行 **0/8**、UNHELPFUL 追加反復 **0/2**。合格率は算出不可。COMPLETE の score 90–100 / false / ACHIEVED、incomplete の score 1–89 / true / GENERATE、raw ID order・重複、follow-up 回答後の unresolved set 減少はすべて未検証。EN fixed-text controls も未実行。

既存 UNHELPFUL 入力は `RealLiteRtAiFollowupFlowInstrumentationTest.kt` に保持されている:

- Q14b: `Mahindi meupe ni chakula kizuri, kwa watu na kwa mifugo.`
- Q15: `Mbegu nzuri ni muhimu ili upate mavuno mazuri.`

歴史的 raw artifact がないため、2026-10-08 に使った exact input と同一とは断定しない。

## D. Selected Change

変更ファイルは本報告 `docs/issue-98-component-id-eval-step1.md` のみ。production YAML、parser、admission policy、sampling、FOLLOWUP、routing、native code、依存関係は変更していない。

試作した opt-in fixture 選択コードは、実機実行の前提が満たせず未採用とし、自分の変更だけを戻した。最終の既存 runner は HEAD と同じ。A1 と A2 は、A0 の現行欠陥を確認できないため未着手。baseline 合格や候補不改善を根拠とする NO_CHANGE 判定ではない。

ビルド準備として元リポジトリの既存 ignored ASR asset 2 個を、この worktree の空の assets/models にコピーした。元ファイルや未コミットコードには触れていない。CV14 model は既存の mandatory verify task で size/hash 検証済み。ダウンロードなし。これらと生成 APK は ignored のまま残し、stage しない。

## E. Regression Results

共通環境: `JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home ANDROID_HOME=/Users/negi/Library/Android/sdk`。

Focused JVM と隔離 APK build:

```bash
./gradlew :app:testDebugUnitTest \
  --tests 'com.negi.survey.config.PhaseSamplingConfigTest' \
  --tests 'com.negi.survey.vm.SurveyAiPolicyTest' \
  :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon \
  -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 \
  -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false
```

- **PASS 17/17**（PhaseSamplingConfigTest=3、SurveyAiPolicyTest=14、failure/error/skip=0）。
- assembleDebug / assembleDebugAndroidTest 成功。最初の APK は未採用の test-only selection を含むが未インストール。後述の最終検証で既定 runner を再ビルド。
- 最初の sandbox 実行は Gradle cache lock で失敗。通常ビルドアクセスで解消。続いて mandatory ASR asset 不在で失敗し、既存ローカル asset コピー後に成功。検証 task の bypass なし。
- 手動で verify script を repository root から起動した確認は相対パス不一致で失敗。正しい module cwd を使う Gradle verify task が成功している。

最終の統合 JVM / lint / 既定 runner build（1 回）:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest --no-daemon \
  -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 \
  -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false
```

- **PASS 677/677**（88 classes、failure=0 / error=0 / skipped=0）。focused 17 件を含む。
- lintDebug **成功、error=0 / warning=85**。既存警告はそのまま。詳細 ID 別件数は evidence の lint-summary.json に保存。
- 既定 runner の assembleDebugAndroidTest 成功。APK はインストールしていない。
- ビルド警告: 既存 Kotlin の unused expression / redundant Elvis、deprecated jvm-default / SOFT_INPUT_ADJUST_RESIZE、JDK/ByteBuddy Unsafe/CDS。CMake IPO/LTO capability check の gold linker 不対応と WHISPER_EXTRA 未使用もあったが native と最終ビルドは成功。設定変更・警告抑制なし。
- `git diff --check` と追加報告の whitespace check 成功。最終差分は本報告 1 ファイルのみ。
- 最終 `git fetch origin` 成功、origin/main は HEAD と同じ。関連する統合差分なし。

既存 catalog / strict parser / normalization / duplicate / unknown ID / score consistency のテストを再利用。EN/SW catalog は `SurveyConfigConditionalNavigationTest`、Q11 phase sampling は `PhaseSamplingConfigTest` でカバーする。新しい production 設定を採用していないため新規 regression test は追加していない。production 全体の `git diff HEAD -- app/src/main` は空であり、無関係 node も変更なし。

ローカル証拠: `/private/tmp/issue98-evidence/` の preflight.json、Gradle logs、test counts、lint 集計、APK hash。raw EVAL は存在しない。CI、release signing、公開 APK、実機 acceptance、実モデル言語品質の PASS は主張しない。

## F. Remaining Risks

現行モデルの ID omission の有無と頻度は未測定。小標本で baseline が通っても間欠障害の否定にはならない。runtime 互換性、actual sampling、answered-follow-up の解消、英語 control は未検証。#99 semantic evaluation、#100 Swahili follow-up quality、#101 comprehensive parity、#185/#208 ASR、#201 native lifecycle は本調査で変更・受入していない。

## G. PR Readiness

改善を支持する比較 evidence がないため production 修正の PR 準備完了ではない。commit message / PR title / description の提案は READY 条件未達のため省略。commit / stage / push / PR / GitHub comment / issue mutation は実施していない。

## H. Next Action

**実モデル fixture harness に、timeout 後の fallback 禁止と cleanup 完了確認を満たす test-only 実行モードを別途整備・検証し、その後、未変更 A0 の8ケース＋2反復を実行する。** production runtime の変更や CPU sampling へのすり替えは行わない。

最終分類: `ISSUE98_BLOCKED_WITH_EVIDENCE`

```text
## codex/issue-98-component-id-eval...origin/main
?? docs/issue-98-component-id-eval-step1.md
```
