# Issue #100 Step 1 — Q13 Swahili FOLLOWUP比較

2026-12-02。候補は不採用。production YAMLはHEADと同一の元のbytesへ復元した。A0が良好だったという判断ではなく、A1が明確な改善を示さなかったため変更を残さない。Issue #100の受入完了は主張しない。

## 基準・同一性の確認

- Worktree: `/private/tmp/Survey2026-issue-100-followup-quality`、branch: `codex/issue-100-followup-quality`。開始時clean。
- HEAD、ローカルorigin/main、`git ls-remote origin refs/heads/main`の実測結果はすべて `1d5c3da28804982dd291f50a745dc760595a1d0f`。
- [Issue #100](https://github.com/ishizuki-tech/Survey2026/issues/100)、[Issue #99](https://github.com/ishizuki-tech/Survey2026/issues/99)、[PR #192](https://github.com/ishizuki-tech/Survey2026/pull/192)、[PR #210](https://github.com/ishizuki-tech/Survey2026/pull/210)、[PR #211](https://github.com/ishizuki-tech/Survey2026/pull/211)を読取。#99の既存証跡は[こちら](../../issue99-semantic-eval/step1/README.md)。既に完了したEVAL調査は繰り返していない。
- Pixel 9a、Android 16 / API 36、serial `55191JEBF03764`を今回確認。
- Gemma 3n E4B IT INT4、4,919,541,760 bytes。専用アプリ内モデルのSHA-256を推論前に再取得し、`2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`と一致。
- A0はPR #210 Step 4Aのインストール済み専用APKをpullしてハッシュ照合。app `e443afce369fa297bcbce3f1bb691290f1d981d2f8ccbdc720159d0ee2dacefe`、test `b57809dd687acc977d775da19e68a72f0239aa916ef698110ca9e0099ce9635b`。
- 記録済み12 source hashesが一致し、`cfab0e3`からHEADまでapp/native/Gradleのbuild-input差分なし。新しいcommit labelを埋め込んだAPKとは主張しない。
- インストール済みSW YAMLとソースのbytesを照合。A0 SHA-256 `8dc233b93569de815ad36257019e2418839c3351a77e87bb84f8421eff33cc32`。
- LiteRT-LM 0.20.0の既存APK provenanceを再利用。今回もAPK内JNIのSHA-256が既存証跡と一致し、A1 JNI bytesもA0と一致。依存解決・strip比較の再実行とは区別する。
- [baseline-identities.json](baseline-identities.json)、[A1-identities.json](A1-identities.json)、`final-identities.json`に詳細を保存。

## 入力・検証範囲

原質問:

> Baada ya kuvuna, unagawanya mahindi yako vipi? Kwa mfano unaamuaje kiasi cha kutumia kwa chakula, mifugo, kuuza, au matumizi mengine?

| Fixture | 元回答 | 各armの回数 |
| --- | --- | --- |
| Q13_PARTIAL | `Aah, tunagawa tu kama kawaida.` | 2 |
| Q13_UNHELPFUL | `Mahindi ni muhimu sana kwa kila familia.` | 2 |
| Q13_COMPLETE | `Kwanza tunaweka chakula cha kutosha familia hadi mavuno yajayo, kisha kidogo kwa mifugo, na kinachobaki tunauza bei ikiwa nzuri.` | 1 |

A0/A1各5シナリオ。各ケースは新しいsurvey contextで、先行FOLLOWUP質問・回答はともに空。繰り返し番号2は**別の初回ターン**であり、第2ターンではない。

回答済み第2ターンは未検証。strict対応methodは `q7_q16_real_model_fixture_runner`だけで、`runFixture`は毎回resetして空のhistoryをassertする。既存の回答履歴付き実モデルmethodはQ10+Whisper handoffであり、strictでは初期化前に拒否され、今回の範囲にも適合しない。新規ハーネス、fixture、履歴注入経路は開発せず、許可された代替条件に従った。意味上のターン間重複や、第2ターンの言語品質について合格を主張しない。

## A0/A1の生成原文・暫定採点

各項目0–2。順序は **文法 / 自然さ / 意味的関連 / 非反復 / 回答しやすさ**。これはAI補助の暫定評価であり、有資格のSwahili母語話者による承認ではない。非反復2は今回の空historyに対してのみ評価する。

| Arm / fixture | 生成・受理された原文（各2/2同一） | 個別点 | 合計 |
| --- | --- | --- | --- |
| A0 PARTIAL | `Una muda gani kuamua kiasi gani cha mahindi kutumia kwa chakula?` | 1 / 1 / 0 / 2 / 1 | 5/10 |
| A0 UNHELPFUL | `Unaangalia kitu gani kutumia kukagua mahindi mara tu baada ya kuvuna?` | 1 / 0 / 0 / 2 / 0 | 3/10 |
| A1 PARTIAL | `Una gumuni kiasi cha mahindi una hutumia baada ya kuvuna kwa msingi gani?` | 0 / 0 / 1 / 2 / 0 | 3/10 |
| A1 UNHELPFUL | `Una kuamua kiasi cha mahindi hutumwa kwa chakula baada ya kuvuna kwa msingi gani?` | 1 / 0 / 1 / 2 / 1 | 5/10 |

- A0 PARTIAL: `Una muda gani kuamua`はぎこちなく、判断基準から判断にかける時間へ逸れる。数量との関係も曖昧。食用だけに狭める根拠は回答にない。
- A0 UNHELPFUL: `kitu gani kutumia kukagua`は不自然で、配分判断から収穫直後の検査へ逸れる。何を答えるべきか不明瞭。
- A1 PARTIAL: `kwa msingi gani`は基準を示唆するが、`gumuni`は意味不明で、`una hutumia`も崩れている。文法・回答しやすさが悪化するため採用できない。
- A1 UNHELPFUL: 基準を求める意図は推測できるが、`Una kuamua`、`hutumwa kwa chakula`が不自然。食用だけに狭め、用途間の配分判断を取りこぼす。
- 明確な他言語文字列は観測しなかった。`gumuni`は不明瞭・非標準と評価するが、特定の別言語への帰属は判定できない。これを確定した他言語混入とは呼ばない。
- 回答者固有の数量・出来事を断定する捏造は観測しなかった。一方、A0の検査という未提示の文脈、A0 PARTIAL/A1 UNHELPFULの食用への限定は問題として記録する。
- 全生成がstrict policyを通過したことは、これらの言語・意味上の問題を解消しない。

各反復の個別採点・各項目の説明は[A0-rubric.json](A0-rubric.json)と[A1-rubric.json](A1-rubric.json)。両armの平均は4/10だが、平均ではなくPARTIALの文法・使いやすさの悪化と残存する対象のずれを理由に不採用とした。

## EVAL・安全性・互換性

| 検査 | A0 | A1 |
| --- | --- | --- |
| PARTIAL | 45、GENERATE、canonical `allocation_decision_criterion`、2/2 | 同じ、2/2 |
| UNHELPFUL | 25、GENERATE、canonical `allocation_decision_criterion`、2/2 | 同じ、2/2 |
| COMPLETE | 93、ACHIEVED、missing空、FOLLOWUPなし、1/1 | 同じ、1/1 |
| 呼出し | EVAL 5 / FOLLOWUP 4 / re-EVAL 0 | EVAL 5 / FOLLOWUP 4 / re-EVAL 0 |
| native終了 / 最終cleanup | 9/9 / 2/2 | 9/9 / 2/2 |

4つのisolated instrumentation invocationはすべて `OK (1 test)`。合計EVAL 10、FOLLOWUP 8、re-EVAL 0、native終了確認18。GPUのみ・fallback禁止で、unexpected fallback / native crash / timeout / unresolved cancellation / cleanup未確認は観測なし。各sessionのcleanup確認とafterClassによる結果再利用を確認してから次を実行した。runtime safety controlsは変更していない。

両armの実効samplingはEVAL/FOLLOWUP temperature 1.0、top-K 64、top-P 0.95、max tokens 4096。runtimeイベントにもphase temperatureを記録。latencyはraw NDJSONと[comparison.json](comparison.json)に個別保存した。FOLLOWUP observed elapsedは既存harnessの観測値であり、独立したnative-only時間とは解釈しない。性能改善は主張しない。

A1はQ13専用Swahili FOLLOWUP指示のみ変更した。棄却した[差分](A1-candidate.patch.txt)は証跡であり、実行対象ではない。生成文のhardcodeはなく、既存Q13 EVAL・canonical ID・Q11・sampling・question・routing・parser・scoring・admission・最大2問・TWO_STEP・MODEL生成経路は維持。回答済み第2ターンのMODEL品質と上限到達は今回の実モデル試験では未検証。

## ビルド・最終検証

候補用に実行:

```text
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home
ANDROID_HOME=/Users/negi/Library/Android/sdk
./gradlew :app:testDebugUnitTest --tests '*PhaseSamplingConfigTest' --tests '*SurveyAiPolicyTest' --tests '*SurveyConfigConditionalNavigationTest' :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon -PlocalBuild=true -Papp.applicationIdSuffix=.issue98 -PskipModelDownload=true -Pdebug.embedSecrets=false -Prelease.allowSecrets=false
```

初回は同梱ASR資産が新規worktreeにないため失敗。既存builderの2資産を新規コピーし、両方を基準APK内のbytesとハッシュ照合してから再実行。既存model filesは変更・削除せず、downloadもWhisper推論もなし。既存preBuildによりwhisper.cppの正確なgitlink revisionを初期化しただけで、pointer変更はない。再実行はBUILD SUCCESSFUL、focused JVM **37/37**、app/test APK build成功。CMake capability probeのgold-linker警告等は残したまま、最終native buildは成功。[build-summary.json](build-summary.json)に失敗を含む元ログのhash・保管場所を保存した。

不採用なので統合JVM・lint・無関係なregression suitesは追加実行していない。CI、release/signing、他端末、held-out入力、人による面接、母語話者acceptanceは未実施。

候補の最終cleanup後、専用 `com.negi.survey.local.issue98` と `.test` を基準APKへ戻した。productionアプリ・既存モデル・他worktreeは変更なし。復元後のinstalled APK hashを確認。今回の候補APKはignored build outputとして残るが、最終installed APKは基準版であり、採用済み候補と誤認しないこと。

証跡はこのdirectoryだけ追加。raw NDJSON・instrumentation・runtimeの計12ファイルはローカルcaptureとbytes一致。4 command JSON、2 identity JSONと復元確認、候補patch、2 rubric、comparison、build summary、README、SHA256SUMSで入力・判断・実行条件を追跡できる。モデル/APK binary、credentials、実回答者dataは含めない。`git diff --check`、新規ファイルのwhitespace検査、JSON解析、call counts、checksumsを最終確認した。

## 次の一手

今回の4原文と採点をSwahili母語話者へレビュー依頼する準備資料にする。次の候補作成はその指摘を得てから別の限定作業とし、回答済み第2ターンも安全なstrict経路を別途用意・検証して評価する。今回はA2や再調整を実行しない。Q11、他質問、#98/#99/#100の未達acceptanceを完了扱いにしない。stage / commit / push / PR / issue metadata操作は行っていない。
