# Issue #101 Step 2 — Compose blocker解消と英語30ケース検証

2026-12-03。**端末のsleep/secure keyguardによる環境要因を確認し、コード変更なしで英語30ケースを各1回検証した。** Step 1はそのまま保存した。期待decision一致は22/30で、品質受入が全件成功したわけではない。分類は **ISSUE101_PARTIAL_VALIDATION_READY_FOR_PR**。Issue #101全体の受入完了・closeは主張しない。

## Compose blockerの原因と対処

[診断記録](blocker-diagnosis.json)、[当時のsystem events](step1-system-events.txt)、[初期keyguard状態](keyguard-initial.txt)、[終了理由](prior-exit.txt)を参照。

- Step 1当時のeventsが端末に残っていた。09:19:42にkeyguard shown、09:22:20にtargetの`androidx.activity.ComponentActivity`が起動した直後、`sleep`理由でPAUSEしSTOPしていた。09:23:02の`No compose hierarchies found`と整合する。Activity未宣言・crash・英語selector・navigation prerequisiteの問題を示す証拠はなかった。
- Step 1 processは09:23:04に`finished inst`のため終了しており、cleanupはCONFIRMED/REUSED。Step 2開始時に見えたcached target PIDは09:43にWorkManager serviceとして後から起動した別processで、進行中の実験ではない。host側にも実験processなし。前回実験を再起動していない。
- Step 2開始時もsecure keyguardが表示されていた。利用者が端末上で認証・解除し、`showing=false`・awakeを確認。その後、同じAPKのCompose smokeと実AiScreenのtyped-input focus/restorationテストが各1件成功した。
- USB接続中のstay-awakeを一時的に設定し、最後に元値**15**へ復元・照合した。[最終端末状態](device-final-state.json)。secure lock設定自体は変更していない。
- 同じAPK/config/fixtureのQ11_PARTIALは解除後にUI_READY→SUBMITTED→EVALとなった。Activity foregroundも確認した。従って記録されたStep 1 blockerは**device/environment condition**と判断する。timeout延長・sleep挿入・Activity/rule/navigation/production/runtimeの修正は不要だった。

## Artifact・source・実行budget

HEAD、開始時最新origin/mainはともに`c3fe1dae605443f30f0feaa8882c46cd1e566172`。既存branch/worktreeを維持し、Step 1の全記録source hashesとinstalled APK hashesを再照合した。[identities.json](identities.json)。

| 対象 | SHA-256 / identity |
| --- | --- |
| isolated app `com.negi.survey.local.issue98` | `24797bf1b6911059a6e4b4cec620ca57671645100e0b861781f363a2399f73e6` |
| isolated test APK | `ecb5dd3b71fe224deb14ec31337348e5802a096a3e405da4ee0fa20bcb2c9385` |
| English `survey_config10.yaml` | `9c6e8f8959b7d5bd7370bc1dc9af4833d8b81a8c2f9e025bb0ec5dbddab171d2` |
| Gemma 3n E4B IT INT4 | 4,919,541,760 bytes、`2e67a6cd51dfe0f793431e6bd4ed8d029c88e10f52ca0469ad38445e3cd3c1f4`（端末で再hash） |
| device/runtime | Pixel 9a `55191JEBF03764`、Android 16/API36、LiteRT-LM 0.20.0。native libraryはStep 1と同じbytes |

Step 1のblocked attemptはEVAL 0回。Step 2は次の3 invocationで、互いに重複しない**30 initial EVAL**を実行した。Q11_PARTIALの成功を再実行していない。追加Swahiliは0、FOLLOWUPは別途16、re-EVALは0。元の30 initial EVAL上限を維持した。

| Invocation | Fixture数 | EVAL | FOLLOWUP | native終端確認 | cleanup |
| --- | --- | --- | --- | --- | --- |
| first: Q11_PARTIALのみ | 1 | 1 | 1 | 2 | CONFIRMED、REUSED |
| priority: 上記を除くQ11/Q12/Q13/Q14b/Q15 | 14 | 14 | 6 | 20 | CONFIRMED、REUSED |
| remaining: Q07/Q08/Q09/Q10/Q16 | 15 | 15 | 9 | 24 | CONFIRMED、REUSED |
| 合計 | **30** | **30** | **16** | **46** | 3回とも1 cleanup・結果再利用 |

各invocationの完全argvは`first-command.json`、`priority-command.json`、`remaining-command.json`。既存strict GPU method、`FIXTURE_IDS`、`ITERATIONS=1`、`configAsset=survey_config10.yaml`、`FIXTURE_LANGUAGE=en`を使用。各run IDの結果はappend-onlyで、再実行しない。fixture定義・期待値は[Step 1 matrix](../step1/fixture-definitions.json)のまま。

## 英語結果

A=ACHIEVED、G=GENERATE、F=policy FAILURE。元の期待値はCOMPLETE=A、PARTIAL/UNHELPFUL=G。Fは全てmodel出力のformat/ID契約違反で、runtime failureではない。

| Node | COMPLETE | PARTIAL | UNHELPFUL | 所見 |
| --- | --- | --- | --- | --- |
| Q07 | A | G | G | UNHELPFULで発生有無未供給を見落とし、被害発生を前提に質問 |
| Q08 | A | G | G | 元fixtureの数量・単位を保存。UNHELPFUL質問はややぎこちない |
| Q09 | A | G | G | COMPLETEの30%被害株率は袋数を与えず、期待自体の曖昧性が残る |
| Q10 | A | G | G | EVALがmeasurable targetを必須化する懸念。UNHELPFUL質問にも反映 |
| Q11 | **G** | G | **F** | COMPLETEは閾値・単位・専用指示差による曖昧性。UNHELPFULは不正JSON |
| Q12 | A | G | G | stage不足を検出し、有用なstage質問を生成 |
| Q13 | **G** | G | G | COMPLETEで不要な具体量を要求。PARTIAL/UNHELPFULはcriteriaに沿うが冗長 |
| Q14b | A | **F** | **F** | canonical IDsの代わりにcatalog説明文 |
| Q15 | A | **F** | **F** | canonical IDsの代わりに説明文 |
| Q16 | A | G | **F** | PARTIALは`destination_reason`で正しい。UNHELPFULは説明文ID違反 |

詳細は[30ケース解析](english-analysis.json)、[semantic review](semantic-review.json)、各`*-results.ndjson`のraw/persisted出力。harness分類はSEMANTIC_REVIEW 18、MALFORMED_EVAL 6、EXPECTATION_MISMATCH 2、PASS 4。harnessのPASSやpolicy受理を意味・言語品質の合格へ置換しない。

### EVAL validityとpolicy admission

| 別々に評価する項目 | 観測 |
| --- | --- |
| production parserでcomplete objectとしてparse可能 | **29/30**。literal JSON 28件＋許容されたcomplete JSON-tagged fence 1件 |
| configured 3 fieldsが存在 | **19/30**。10件は`followup_needed`欠落、1件は全体parse不可 |
| configured no-fence/3-field/canonical-ID contractを全て満たす | **13/30**。これはsemantic-quality判定ではない |
| policy結果 | A 8 / G 16 / F 6 |
| 元fixture期待decisionと一致 | **22/30** |
| COMPLETEへのFOLLOWUP | **2/10**：Q11は期待曖昧、Q13は今回明確なtarget外の具体量要求 |
| PARTIAL/UNHELPFULへのFOLLOWUP欠落 | **6/20**：canonical-ID違反5件＋不正JSON1件をpolicyが正しく拒否 |
| 生成FOLLOWUPのpolicy受理・永続化 | 16/16。format受理と意味・文章品質は別 |

いずれも固定fixture各1回の記述的集計で、統計的なfailure rateではない。COMPLETEの2/10をそのまま確定欠陥率とも呼ばない。

- Q11_UNHELPFULはJSON断片を繰り返し連結し末尾も未完。全体をparserが拒否した。native request自体は正常終端しておりtimeoutではない。1024 token上限は存在するが、終端原因・生成反復の根因を確定していない。
- 10件の低score出力は`followup_needed`を省略した。現行policyはscore 1–89＋nonempty valid missing pointsからtrueを推定する既存互換経路を持ち、これらを受理した。configured出力契約を満たしたとはしないし、今回policyを緩めてもいない。
- Q07_COMPLETEのcomplete JSON-tagged fenceは現行parserの既存許容範囲。configured no-markdown指示違反と、policy parse成功を区別する。

### Canonical component ID failure

| Fixture | raw missing_points | 求めるID |
| --- | --- | --- |
| Q14b_PARTIAL / UNHELPFUL | `Which animals receive white maize`, `How often white maize is fed` | `animals`, `feeding_frequency` |
| Q15_PARTIAL | `reason for preferring shop` | `source_reason` |
| Q15_UNHELPFUL | `Usual source of white maize seed`, `Reason for preferring that source` | `seed_source`, `source_reason` |
| Q16_UNHELPFUL | `usual market or buyer after harvest`, `reason for choosing that market or buyer` | `sale_destination`, `destination_reason` |

5件とも内容上の不足概念はおおむね表しているが、exact ID契約に違反するため既存policyがfail closedした。Q14b PARTIALでは`sometimes`が頻度を供給し得る曖昧性も保持する。Swahili #98の「missing componentを出さずACHIEVED」と同じ出力機序とはしない。

### FOLLOWUPの意味・文章品質

生成16件の原文と5次元（文法/自然さ/意味的関連/非反復/回答しやすさ、各0–2）は[followup-rubric.json](followup-rubric.json)。AI補助の暫定レビューで、母語話者・実回答者の受入ではない。総点が高くても意味的関連0を合格にしない。

- **Q13 COMPLETE:** `Could you please specify the approximate amounts allocated to food, livestock feed, and sale of maize after harvest?`。家族の食料充足、家畜への配分、価格という基準は既供給なのに具体量を新規要求する。今回の明確な不要FOLLOWUP観測。
- **Q13 PARTIAL/UNHELPFUL:** criteriaを尋ねる点は適切で、歴史的Swahiliの時間・検査への逸脱は今回の英語では見られない。一方、`specific criteria or methods ... maize allocation ...`は長く抽象的で、会話的自然さと使いやすさには懸念。
- **Q12 PARTIAL/UNHELPFUL:** 原質問のstageを適切に確認する英語。ただしEVALは単一の最も弱いstageという不足概念を、複数stage選択肢として列挙している。FOLLOWUPが有用でもmissing表現の粒度が適切とは限らない。
- **Q07 UNHELPFUL:** `Can you describe how fall armyworm affected your maize crop?`は、実際の発生有無を未確認のまま被害を前提にする。
- **Q10 UNHELPFUL:** `specific measurable improvements`はtargetの`ideally measurable`より強い要求。Q09 PARTIAL等の`consider changing`は実際の変更decisionより弱い。
- Q11 COMPLETEの閾値質問は10 bags/acreとの対応を明示しないが、total bagsとswitch意思の曖昧性がある。確定した既答重複欠陥とはしない。
- 全て独立first-turnでprior FOLLOWUP historyは空。回答済み第2ターンの非反復・rephrase・quality・followup上限の実モデル受入は検証していない。

## English/Swahili比較

[比較JSON](cross-language-comparison.json)は、Step 1で同一性を照合した**歴史的A0 25 recordsのみ**を再利用する。22 recordsが英語11 fixture種類に対応するが、過去の反復へ同じ英語1観測を対応させているので22組の独立matched実験ではない。残り3件はcomponent別PARTIALで、generic Q14b_PARTIAL等と同等入力扱いしない。追加Swahili実験は比較に必須でなかったため0件。

| 同等fixture | 歴史的Swahili A0 | 今回の英語 | 解釈 |
| --- | --- | --- | --- |
| Q14b/Q15 COMPLETE | A、missing空 | A、missing空 | decisionは一致 |
| Q15 PARTIAL、Q14b/Q15 UNHELPFUL | G、期待canonical IDs | F、説明文ID違反 | 英語でID形式の失敗。sampling/prompt等の交絡あり |
| Q12 PARTIAL | G、growth stage不足、Swahili wording懸念 | G、stage質問は明確 | decision一致。英語EVALのstage列挙には別途懸念 |
| Q12 COMPLETE | A | A | 一致 |
| Q12 UNHELPFUL | F：missing空＋flag true | G：stage不足を列挙し質問 | 過去の矛盾は今回の英語では見られない。改善因果・再現率は不明 |
| Q13 COMPLETE | A、FOLLOWUPなし | G、具体量を要求 | 今回は英語で不要FOLLOWUP。Swahili専用EVAL指示の差が重要 |
| Q13 PARTIAL/UNHELPFUL | G、canonical criterion。生成文は時間/検査へ逸脱 | G、criteriaを尋ねるが冗長 | policy一致、言語/意味品質は別。英語Q13にcatalogはなくIDの直接比較不可 |

Q07/Q08/Q09/Q10/Q11/Q16の対応Swahili観測は、この25-record corpusにはない。今回の英語所見をSwahiliにも共通、あるいは英語に固有と断定しない。#98のcomponent別PARTIAL 3件はSwahiliで不足componentを見落とした歴史的所見として保持する。A1/A2候補はbaselineに使っていない。

### 比較制約

同じdevice/model/native libraryと関連production sourceである一方、旧Swahiliと今回のAPK hashは異なる。#98 Step3のharnessはPR210最終cleanup修正前で、#99/#100は修正後。[Step 1 comparability audit](../step1/cross-language-comparison.json)をそのまま参照する。

- English: top-K=1、top-P=0.0、EVAL/FOLLOWUP temperature=0.0、max tokens=1024。今回全30件のruntime metadataとphase eventで確認。
- Swahili: top-K=64、top-P=0.95、global temperature=1.0、max tokens=4096。Q11だけEVAL/FOLLOWUP temperature=0.0/0.3。
- Q11のcontinuing-yield閾値許容、Q12の早期降雨停止とgrowth stageの区別、Q13の数量不要指示とcanonical catalogはSwahili側に追加されている。
- Q09 COMPLETEは被害株率で袋数を供給しない。Q08の単位、Q11の袋数/acreと継続閾値、Q14bの`sometimes`も元期待の曖昧性を保存した。

従って**production-configuration behavioral parity**の観測であり、言語能力そのものの差を分離した実験ではない。温度・token上限・prompt・catalogのどれが原因かは確定しない。

## Runtime安全性とlatency

各`*-runtime.txt`は今回invocationの追記部分のみ。各`*-timeline.txt`はtask-filtered logcatから重複base64 exports等を除いたcompact timelineで、raw NDJSONは編集していない。[端末checksum照合](capture-integrity.json)で3結果ファイルとも端末と一致する。

GPU initializationは3回ともfallback=PROHIBITEDでCONFIRMED。**46 requestすべてnative終端確認**、各fixtureでruntime error/timeoutなし。cleanupは3回ともsingle-flightでCONFIRMED、afterClassで結果再利用。CPU fallback、native crash、unresolved cancellation、unconfirmed cleanup、Compose blocker再発は観測なし。モデル出力の6件のpolicy FAILUREは正常native終了と区別する。ASR/Whisper、モデル置換、production dataの置換はしていない。

[phase-latencies.json](phase-latencies.json)にrequest BEGIN→CONFIRMEDのlogcat境界から求めた壁時計値を保存。repository/native terminal確認・repairを含み、native-only token生成時間ではない。

| 観測 | 最小 / 中央値 / 最大 |
| --- | --- |
| EVAL request境界、30件 | 6.730 / **8.286** / 14.676秒 |
| FOLLOWUP request境界、16件 | 3.543 / **5.069** / 6.546秒 |
| GPU初期化、3 sessions | 7.784 / 8.230 / 8.318秒 |
| cleanup、3 sessions | 0.933 / 1.077 / 1.177秒 |

既存NDJSONのEVAL observedは中央値8.916秒、FOLLOWUP observedは中央値13.850秒。後者は**回答送信開始からの累積値**で、独立したFOLLOWUP処理時間ではない。歴史的Swahili比較では同じobserved fieldを保持し、性能改善・言語別速度差を主張しない。

## 新規検証と再利用検証

[validation.json](validation.json)と[同一性](identities.json)を参照。Step 2でコード修正は0件なので、APK rebuildやJVM/lintの再実行は不要と判断した。

| 検証 | 今回の扱い |
| --- | --- |
| focused JVM 31 PASS | Step 1を再利用、source identity一致 |
| integrated JVM 705 PASS | Step 1の最終実装後の1回を再利用、再実行なし |
| deterministic Android 18 PASS | Step 1を再利用、同じAPK bytes |
| lint 0 errors / 85 warnings | Step 1を再利用 |
| isolated/production APK builds・test class非混入 | exact artifact hashesを再照合しStep 1検査を再利用 |
| Compose smoke / actual AiScreen typed focus-restoration | **新規各1件、計2 PASS**。実モデル/ASR非使用 |
| English real-model | **新規30 fixture、46 native request**、安全終端・cleanup確認。semantic全件PASSではない |
| evidence integrity / diff | Step 1 checksums保持、Step 2 JSON/links/whitespace/checksums、`git diff --check`確認 |

新規非推論テストは既存の`VoiceFirstComposerTest#processingDisablesRecording`と`AiScreenInteractionTest#textOnlyFallbackFocusesOnEntryWithoutReopeningTheDismissedKeyboard`。各transcriptを保存した。production APKは端末へinstallせず、隔離APKはStep 1のまま。CI、release/signing、他端末、held-out入力、実面接、native-speaker acceptanceは実施していない。

## 最終変更ファイル・残件

**Step 2はこのevidence directoryだけ追加**。Step 1の未commit test changes 5ファイル（fixture runner、catalog、FixtureLanguage、EnglishFixtureTest、EnglishConfigurationFixtureTest）とStep 1 evidenceは保持し、bytesを変更していない。production Kotlin/YAML、native、Gradle/dependencies、gitlinkのdiffは空。binary、credentials、private respondent dataは含めていない。

次のtargeted workとして、#98のcanonical-ID遵守に英語5観測、#97のEVAL format/field遵守に不正JSON・flag省略、#99/#101の意味判定にQ13具体量要求とQ07発生前提・Q10必須条件化を引き継ぐことを推奨する。Q11/Q09等はまずfixture期待と実効指示の非同等性を専門家と整理する。今回はIssueへの投稿・割当変更・新規Issue作成をしていない。

Issue101のmatrix準備・全30ケース実行・raw/admission/missing IDs/latency・歴史的比較・暫定言語reviewは証跡化できた。一方、再現率、held-out回答、回答済み第2ターンの非反復/rephrase、独立した言語/農学/回答者review、発見したfailureの解消と正式なfocused Issueへの割当は未完。単一fixture観測から恒常的な言語差・製品品質合格・Issue全体受入完了を主張しない。

staging、commit、push、PR、merge、tag、Issue metadata変更、他worktree変更は行っていない。Issues #98/#99/#100/#101は変更せずopenのまま。

分類: **ISSUE101_PARTIAL_VALIDATION_READY_FOR_PR**
