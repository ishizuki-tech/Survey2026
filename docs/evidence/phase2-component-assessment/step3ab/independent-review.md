# Step 3A — Independent input-path review

前回の失敗は、対象 node の質問が未登録の新規 ViewModel に対して getQuestion を呼んだことにある。init は START の質問を登録する場合があるため、質問 Map 全体が常に空という過去報告の表現は厳密ではない。Q14b/Q15 の未登録 lookup が orEmpty() により空文字となり、getEvalPrompt の QUESTION と A2 JSON の question にそのまま入ったのが実際の機序。歴史報告・raw 24件は修正せず、今回の品質・latency 集計に含めない。

確認経路:

1. FixtureLanguage.resolve は指定 configAsset と FIXTURE_LANGUAGE の対応を検証する。selectFixtures と ComponentAssessmentFixtures は既存回答・node・期待値を保持する。
2. Base setup は fromAssetsStrictValidated で対象言語をロード。slmConfigAssetName=null で他 overlay を入れず、既存 buildSlmRuntimeConfig と GPU override で Model を作り、strict GPU initialize を行う。
3. ComponentAssessmentInputs.prepare は同じ asset を独立に再読込して config 全体と比較し、元 fixture とも比較する。対象 node から質問・canonical catalog を取得する。
4. 新規 in-memory SurveyViewModel の質問は START のみを許容し、対象質問の未登録・answers と followups の空を確認する。setQuestion で対象質問を登録し、getQuestion が設定値と完全一致することを検査する。goto / answer commit / 保存は実行しない。
5. A1 は既存 getEvalPrompt と repo.buildPrompt(EVAL)。catalog は既存 getEvalPrompt が付加する。A2 は前に選定した同じ INSTRUCTION と JSON builder。候補意味指示は変更しない。元回答は fixture の元文字列を直接渡し、別回答状態を参照しない。
6. HISTORY は新規 ViewModel の空 answered followup list に由来する。A2 の answered_context も空。意図的に answered-second-turn を対象にしない matrix であり、欠落との区別を contextReason に記録する。
7. 全24 finished request を Android fake-provider dry run で生成し、同言語・fixture の A1/A2 で node / asset / hash / 質問 / 回答 / context / catalog / sampling / budget が一致することを assert した。
8. 実行時は dry-run manifest の該当行と完成 record を完全一致で検査してから repo.request に渡す。
9. AiRepository は CRLF 正規化、末尾改行除去、120,000文字の cap を適用して cappedPrompt を SLM.runInference に渡す。今回の完成 prompt は既に正規化済みで cap 未満。SLM は input と format を LiteRtLM に転送する。
10. LiteRtLM は input.trim() を effectiveText に用いる。物理 Pixel は emulator-prefill-sweep の分岐対象外。既存 SDK send は maxOutputToken=64 と responseFormat を渡す。
11. test-only observer は SLM.runInference の既存 runtime instance を read-only reflection で取得し、その同じ Conversation オブジェクトに MockK の sendMessageAsync 検査を付ける。コピー・差替え・handle の閉鎖・Engine生成・Conversation再生成を行わない。SDK text-send 直前で prompt 全体、schema、64 cap、空 extraContext を検査し、実行時だけ callOriginal する。画像・音声の入力も拒否する。終了後 observer を解除し、既存 strict teardown が cleanup を所有する。
12. 実 SDK 0.20.0 classes.jar bytecode で、文字列 overload が Contents.of(text) にそのまま渡すことを確認した。実 native 呼出しに向かうアプリ側最後の SDK text parameter を捕捉する。native 内部の chat-template token 列を読み出したという主張ではない。

単独 builder の結果だけで判定しない。dry run は実 LiteRtRepository の gate/normalize/driver を通し、SLM provider を fake にして同じ SDK send guard に到達させる。fake は Engine を生成せず、guard の forwarding=false で native 実行しない。ここでの synthetic Finished はモデル native 終了の証拠ではなく、dry-run orchestration 用に限定する。モデル実行時には実 Finished と既存 strict native-terminal observer、generation identity、cleanup を併用する。

dry run は24要求で9種の不正 metadata（計216）を同じ submit 前 validate 経路で拒否し、さらに全24で実質問を削った prompt を SDK 境界で拒否した。正しい送信 artifact は24。質問・回答・catalog は host が歴史出力ではなく元 fixture protocol / 現 source asset と照合し、SDK hash と completed prompt hash の一致を確認した。

dry-run 開発中の2失敗を保存: preflight1 は START の初期質問を過度に拒否した検査、preflight2 は constructor capture の不成立を発見した。両方とも fake provider / Engineなしで停止し、実モデル予算消費0。修正後 preflight3 は15/15（dry run 1 + contract6 + configuration3 + repository5）。候補 prompt・sampling・本番 source は変更していない。

pre-inference-gate.json の成立後にのみ pilot へ進んだ。pilot の両 actual SDK capture と inputIdentity が manifest と一致し、各 native completion と cleanup が成功したことを確認してから残る優先 fixture へ進んだ。
