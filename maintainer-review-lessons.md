# Floci maintainer 與 review bot 的審查規則

整理自作者在 floci-io/floci 的 PR #10593、#10764、#10763、#10948、#11021（全部已 merge）的所有 review、inline comment、issue comment 與後續 commit，另抽樣其他貢獻者的 CloudFormation PR #9940、#8772、#7718、#8620、#10429 的 maintainer 意見。

2026-12-17 補充：作者之後的 PR #11056、#11148、#11149、#11155、#11156、#11182、#11194、#11214、#11245、#11256、#11342，其他貢獻者的 #11278、#11280，以及 main 上 CloudFormation 的新慣例 #11289、#11367。被退回的 PR（#11194、#11214、#11245）的教訓集中在第七節，**開始任何新 PR 前先讀第七節**。

2026-12-21 補充：guardrail 系列 #11574（ApplyGuardrail，6 輪以上才 approve）、#11710（not-found 訊息與 grounding follow-up）、#11576（Converse guardrail，開 review 前自查與 Codex review 抓到的問題）。教訓集中在第十節，**寫任何 guardrail 或「照 AWS 行為」的 PR 前先讀第十節**。

欄位說明：「來源」是 comment 或 review 的連結；「誰提」是 maintainer 或 bot 名稱；「結果」是作者或貢獻者的處理方式：接受（有 commit 修正）、拒絕附理由（bot 標成 dismissed）、延後（另開 PR）。

使用方式：開 PR 前逐條自查；bot 提出同類問題時，先看這裡的前例怎麼回。

---

## 一、測試

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| T1 | 測試不要用固定 sleep（Java 的 `Thread.sleep`、shell 腳本的 `sleep N` 都算），改等可觀察的狀態：Awaitility、marker 檔、對方真的收到第一筆輸出 | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6273295610 、 https://github.com/floci-io/floci/pull/10593#pullrequestreview-6278849171 | maintainer | 接受 |
| T2 | 逾時類測試不要在牆鐘上等 deadline 過去；讓元件透過 `LongSupplier` 讀時間（照 `EmrClusterStorage` 的 `nanoTime`），測試直接把時鐘撥過 deadline | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6284866643 | maintainer | 接受 |
| T3 | 重複的測試 helper 只留一份（`assertProcessGone`、`converseAsync`、`systemProfileArn()`、stream 測試的 `write`），連 inline 的同樣寫法也要改走 helper | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6291360124 、 https://github.com/floci-io/floci/pull/10763#pullrequestreview-6312860112 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866777940 、 https://github.com/floci-io/floci/pull/10948#discussion_r4902704676 | maintainer、Qodo | 接受 |
| T4 | 測試 fixture 要先把狀態寫好（例如 pid 檔），才發出讓測試往下走的訊號，否則會有 race 造成 flaky | https://github.com/floci-io/floci/pull/10593#discussion_r4866804918 | Copilot | 接受 |
| T5 | 不要另外新增 Quarkus test profile（每個 profile 都會再起一個 Quarkus app），併入 `ScopedServiceSettingsProfile`；加進去的設定在 Windows 上不能讓其他測試啟動失敗 | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6273295610 、 https://github.com/floci-io/floci/pull/10593#discussion_r4867322487 | maintainer、Greptile | 接受 |
| T6 | CloudFormation 整合測試用 `CfnStackWaits.createStack/updateStack/deleteStack/output` 與 `CfnRequests.cfn`，不要自己寫等待與清理 | https://github.com/floci-io/floci/pull/9940#pullrequestreview-6143771276 、 https://github.com/floci-io/floci/pull/7718#pullrequestreview-5822387954 、 https://github.com/floci-io/floci/pull/8620#pullrequestreview-5927712043 | maintainer | 接受 |
| T7 | Floci 在 `CreateChangeSet` 內就完成 change set，不要輪詢；用 `CfnStackTestSupport.createUpdateChangeSet` 與 `replacement` | https://github.com/floci-io/floci/pull/9940#pullrequestreview-6144053301 | maintainer | 接受 |
| T8 | 每一種拒絕或 rollback 順序都要有測試（例如前一次更新已 commit、下一次被拒時，rollback 不能回到更早的狀態） | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5976784003 | maintainer | 接受 |
| T9 | 每個被接受的 bot bug 修正都附一個回歸測試，並在回覆裡寫出測試名稱 | https://github.com/floci-io/floci/pull/10593#discussion_r4866777951 、 https://github.com/floci-io/floci/pull/10948#discussion_r4902704679 | Qodo（作者回覆的慣例） | 接受 |
| T10 | 改動影響多個 operation 時，新測試要同時鎖住「改了的」和「沒改的」（例如 InvokeModelWithResponseStream 改送 `modelTimeoutException`，ConverseStream 仍是 `modelStreamErrorException`） | https://github.com/floci-io/floci/pull/10948#pullrequestreview-6320046671 | maintainer | 接受 |
| T11 | 比較「操作前後狀態沒變」時，要在操作前先把值存起來。記憶體 storage 的 `get` 回傳的是存著的同一個物件，拿 `created` 跟操作後讀回來的物件比較，等於自己跟自己比 | https://github.com/floci-io/floci/pull/11403#discussion_r4964311928 | Greptile | 接受 |
| T12 | 測試的 mock 只在背景 thread 啟動前 stub 一次；之後要改回傳值就用 `AtomicReference` 之類讓 answer 去讀，不要在別的 thread 還在呼叫同一個 mock 時重新 `when(...)`。Mockito 的 `addAnswer` 會讀兩次共用的 `invocationForStubbing`，answer 可能被掛到別的 thread 的呼叫上，不會丟例外。修 flake 時，連「同樣的 race 會讓測試因為錯的原因通過」的相鄰測試也一起修，maintainer 會肯定 | https://github.com/floci-io/floci/pull/11478 | maintainer（核准時肯定） | 接受 |

## 二、程式風格（AGENTS.md 會被引用）

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| C1 | 用 pattern-matching `instanceof`（`instanceof ObjectNode node`），不要先 `isObject()` 再轉型 | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6273295610 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866814263 | maintainer、Greptile | 接受 |
| C2 | 刻意吞掉的例外，變數命名 `ignored`，旁邊註解說明為什麼安全；不能 `catch (IOException e) { return false; }` | https://github.com/floci-io/floci/pull/10593#discussion_r4881940577 | Greptile | 接受（maintainer 核准時特別肯定） |
| C3 | 同一段邏輯只放一處：OS／路徑判斷、Base64 檢查、`tool_calls` 組裝、錯誤訊息文字、`messages`／`tools` 驗證；優先搬到既有 class（例如 proxy 的 `BedrockOpenAiTranslator`）共用 | https://github.com/floci-io/floci/pull/10593#discussion_r4866777932 、 https://github.com/floci-io/floci/pull/10763#pullrequestreview-6301845764 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888289362 、 https://github.com/floci-io/floci/pull/10948#discussion_r4902704660 、 https://github.com/floci-io/floci/pull/8772#pullrequestreview-5946081120 | maintainer、Qodo | 接受 |
| C4 | 解析 JSON request body 要用 `FAIL_ON_TRAILING_TOKENS`（照 `AwsJsonController`），物件後面接垃圾要回 400 | https://github.com/floci-io/floci/pull/10763#discussion_r4888312531 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888289380 | Copilot、Qodo | 接受 |
| C5 | 文件與任何內容都不能有 em dash，改用冒號、逗號或句號 | https://github.com/floci-io/floci/pull/10763#discussion_r4889423319 | Greptile | 接受 |
| C6 | 刪掉某個 matcher 或 helper 的最後一個使用處時，一起刪掉它的 import。checkstyle 不檢查沒用到的 import，所以要自己用 `grep` 確認 | https://github.com/floci-io/floci/pull/11390 | maintainer | follow-up（#11409） |

## 三、行為正確性與 AWS 相容

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| P1 | 照 AWS 文件的限制驗證輸入，且在任何副作用（啟動 command、建立資源）之前回 400：固定值欄位、數值範圍、Base64、非字串參數、空內容、`tool_choice` 沒有 tools | https://github.com/floci-io/floci/pull/10763#discussion_r4888312375 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888312482 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888269852 、 https://github.com/floci-io/floci/pull/10763#discussion_r4897009213 | Copilot、Greptile、Qodo | 接受 |
| P2 | 呼叫端提供的欄位不能在轉換時默默丟掉（例如 `messageStop.additionalModelResponseFields`）；非字串值也不能默默變成空值 | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6273295610 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866788461 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888269863 | maintainer、Greptile、Copilot | 接受 |
| P3 | 每個 operation 用它自己 model 裡的例外成員，不要沿用另一個 operation 的；Javadoc 與文件要一起改 | https://github.com/floci-io/floci/pull/10948#pullrequestreview-6319602746 | maintainer | 接受 |
| P4 | 用權威資料決定行為（model ID、control plane 存的資料），不要靠 request 內容猜（拿掉 `anthropic_version` fallback，profile ARN 經 control plane 解析） | https://github.com/floci-io/floci/pull/10763#pullrequestreview-6301845764 | maintainer | 接受 |
| P5 | 取消與 deadline 檢查要在每一條路徑都跑，包括「一開始就拿到 slot」的情況 | https://github.com/floci-io/floci/pull/10593#discussion_r4866804858 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866788450 | Copilot、Greptile | 接受 |
| P6 | Floci 的設計前提（developer 自己的 command 是可信的、本機使用）可以拿來拒絕 bot 的資源耗盡或資訊外洩建議，但要在 thread 寫清楚理由 | https://github.com/floci-io/floci/pull/10593#discussion_r4866777995 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866778059 | Qodo | 拒絕附理由（bot 標成 dismissed，maintainer 未反對） |
| P7 | 其他 backend 也沒做的跨服務功能（例如 guardrail 套用）不用在單一 PR 補，回覆說明會是跨服務的獨立改動 | https://github.com/floci-io/floci/pull/10763#discussion_r4888289368 | Qodo | 拒絕附理由 |
| P8 | bot 宣稱的錯誤路徑要先實測再決定修不修：Qodo 說巢狀 regex 會 `StackOverflowError` 變 500，實測 Java 25 的 `Pattern.compile` 會轉成 `PatternSyntaxException`，回覆附實測數據即可 | https://github.com/floci-io/floci/pull/11403#discussion_r4964331531 | Qodo | 拒絕附理由 |
| P9 | 「至少要有一個 X」這類存在檢查，要跟實際存進去的邏輯一致（只存 JSON 物件，就只把物件算成存在），否則型別錯的值能通過檢查卻被存成空 | https://github.com/floci-io/floci/pull/11403#discussion_r4964331488 | Qodo | 接受 |

## 四、CloudFormation provisioner

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| CF1 | 舊版 Floci 用 stub 建立的資源，下一次 update 要用 `CfnResourceDispatcher.isStub` 判斷並改成 create | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5822387954 | maintainer | 接受 |
| CF2 | 必填成員、型別、key 檢查不要手寫重述 schema：把型別加進 `regen_cfn_property_types.py`，走 `CfnPropertyTypes.HandlerReader`；conditional create-only 用 `regen_cfn_create_only.py` vendor | https://github.com/floci-io/floci/pull/8620#pullrequestreview-5925458255 、 https://github.com/floci-io/floci/pull/7718#pullrequestreview-5822387954 | maintainer | 接受 |
| CF3 | 是否 replacement 用 `ctx.changes(...)` 判斷，跟 change set preview 用同一份資料，不要比對自己存的副本 | https://github.com/floci-io/floci/pull/9940#pullrequestreview-6143771276 | maintainer | 接受 |
| CF4 | 屬於服務本身的驗證（例如數值範圍）放在 `<Svc>Service`，直接 API 呼叫也能套用；缺成員用 `CfnPropertyTypes.modelValidation` 報 | https://github.com/floci-io/floci/pull/9940#pullrequestreview-6143771276 | maintainer | 接受 |
| CF5 | tag snapshot 與 rollback bookkeeping 用 `CfnRollback.putTagSnapshot`／`updateSnapshot`／`snapshotTags`，不要手寫；三份以上相同的 cleanup 邏輯要抽共用 helper | https://github.com/floci-io/floci/pull/8772#pullrequestreview-5946081120 、 https://github.com/floci-io/floci/pull/8620#pullrequestreview-5925458255 | maintainer | 接受 |
| CF6 | 清掉前一次 update 留下的 snapshot 要放在 provision 方法最前面，否則被拒的 update 會把前一次已 commit 的 update 一起 rollback | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5976784003 | maintainer | 接受 |
| CF7 | vendored 的 `cfn-property-types.json` 衝突時，rebase 後用 make target 重新產生，不要手動 merge | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5976784003 | maintainer | 接受 |
| CF8 | `replay` rollback 只用在真的有 update 到同一個 physical id、且先前屬性沒有 dynamic reference 的情況，並用測試證明 rollback 後的狀態 | https://github.com/floci-io/floci/pull/10429#pullrequestreview-6229158377 | maintainer（核准時說明的條件） | 接受 |

## 五、文件與 PR 描述

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| D1 | PR 描述結構（maintainer 直接核准的版本）：Summary（Follows #N 或範圍來源）＋行為條列、Checked end to end（真實工具與版本）、編號的 Questions for review、AWS Compatibility（引用 AWS 文件並列出每個測試類別涵蓋什麼）、Checklist 附全綠 CI run 連結 | https://github.com/floci-io/floci/pull/10948 、 https://github.com/floci-io/floci/pull/10764 （PR body） | 作者寫法，maintainer 核准 | 接受 |
| D2 | 有疑問的設計選擇放進 Questions for review；bot 提到同一點時回覆「這是第 N 題，留給 maintainer」，maintainer 會在 review 裡逐題回答 | https://github.com/floci-io/floci/pull/10948#discussion_r4902704687 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888289396 | Qodo（作者回覆） | maintainer 決定後再改 |
| D3 | 範圍外的事另開 PR；maintainer 會在核准時標「(follow-up, separate PR)」。bot 說「需求沒做完」時回覆是刻意的分段 | https://github.com/floci-io/floci/pull/10593#pullrequestreview-6292442772 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866777925 、 https://github.com/floci-io/floci/pull/10763#discussion_r4888289349 | maintainer、Qodo | 延後 |
| D4 | 文件要寫清楚限制與前提：CORS 要加 expose headers、新舊 SDK 的 retry 行為差異、container 要 bind loopback、Testcontainers 預設 backend | https://github.com/floci-io/floci/pull/10764#discussion_r4888259583 、 https://github.com/floci-io/floci/pull/10764#discussion_r4888259601 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866778075 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866778080 | Qodo | 接受 |
| D5 | 行為改了之後，Javadoc、文件、錯誤表格都要同步改成跟程式一致 | https://github.com/floci-io/floci/pull/10948#pullrequestreview-6319602746 | maintainer | 接受 |
| D6 | 文件裡的範例要實際驗證（例如 botocore 的 `max_attempts` 是重試次數，要用 `total_max_attempts`） | https://github.com/floci-io/floci/pull/11021#discussion_r4907202304 | Greptile | 接受 |
| D7 | PR 描述不能有 AI 工具署名或相關 HTML comment | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5976784003 | maintainer | 接受 |
| D8 | 有對應 issue 就用 `Closes #N` 連結；新功能最好先在 issue 對齊範圍（#10593 依 #9975、#7718 依 #7717） | https://github.com/floci-io/floci/pull/10593#issuecomment-7552370340 、 https://github.com/floci-io/floci/pull/7718#pullrequestreview-5822387954 | github-actions bot、maintainer | 接受 |

## 六、流程

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| PR1 | 每個 bot thread 都回覆：修了就寫 commit sha 與新測試名；不修就寫理由（bot 會標成 dismissed） | https://github.com/floci-io/floci/pull/10593#discussion_r4866777932 、 https://github.com/floci-io/floci/pull/10593#discussion_r4866777988 | 作者慣例 | maintainer 在 review 中確認「all six points are in」 |
| PR2 | 每輪 maintainer review 後，用一則 comment 逐點回報對應的 commit，並附 CI run 連結 | https://github.com/floci-io/floci/pull/10593#issuecomment-7574955900 、 https://github.com/floci-io/floci/pull/10593#issuecomment-7607652271 | 作者慣例 | maintainer 下一輪直接核對 |
| PR3 | main 前進造成衝突時 rebase，force-push 簽章過的 commit（**作者自己的規則優先：PR 開了之後不 force-push，改用 merge 或新 commit；要 rebase 先問**） | https://github.com/floci-io/floci/pull/7718#pullrequestreview-5976784003 | maintainer | 接受 |
| PR4 | 同時最多 2 個 open non-draft PR、總共最多 4 個（PR template checklist） | https://github.com/floci-io/floci/pull/10764 （PR body checklist） | PR template | 遵守 |
| PR5 | review 期間的修正可以是獨立的 `fix(...)`／`test(...)` commit（#10948、#10763 都有）；upstream 用 squash merge，最後以 PR 標題為準，所以 PR 標題要涵蓋整個範圍 | https://github.com/floci-io/floci/pull/10948 、 https://github.com/floci-io/floci/pull/10763 | 觀察 | 不適用 |
| PR6 | 測試或抽共用的後續清理，maintainer 會建議另開 PR，不擋這次 merge | https://github.com/floci-io/floci/pull/8772#pullrequestreview-5949169694 、 https://github.com/floci-io/floci/pull/8620#pullrequestreview-5927712043 | maintainer | 延後 |
| PR7 | 一個 PR 被 approve 時，maintainer 常附「(follow-up, separate PR)」。照做時另開 PR，標題用同一個 scope，內文第一句寫「Follow-up to #N, as suggested in its review」 | https://github.com/floci-io/floci/pull/11342 、 https://github.com/floci-io/floci/pull/11156 、 https://github.com/floci-io/floci/pull/11148 | maintainer | 接受（#11182、#11155、#11390） |
| PR8 | fork 上跑 CI 時，fork PR 的標題也要是 Conventional Commits（不能加 `[fork CI]` 前綴），內文要有完整的 PR template 段落，否則 PR Hygiene 失敗。改完標題要開新的 run（rerun 會沿用舊的事件內容） | libterty/floci#48 | CI | 接受 |

## 七、資料來源與「誰決定行為」（三個被退回 PR 的教訓）

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| S1 | IAM 的表格只接受產生的資料：botocore、Service Reference、fetcher vendor 進來的 AWS 頁面，以及 `MEASURED`（只限 Service Reference 沒列出的 type）。任何手寫的表（例如 `UNCHECKED_OMISSIONS`）都不行，量測結果本身也不夠 | https://github.com/floci-io/floci/pull/11194 、 https://github.com/floci-io/floci/pull/11214 | maintainer | PR 關閉 |
| S2 | 產生器裡「讀了 botocore 的 pattern、但一次改掉所有 namespace 某一列」的規則（`with_id_or_arn_through`）也算手寫 | https://github.com/floci-io/floci/pull/11214 | maintainer | PR 關閉 |
| S3 | service 不能自己決定 request 作用在什麼資源上：`StoredResourceArns` 只能回答表格問的問題，不能自己判斷 id 的 type；`BedrockService` 裡的分支也不能決定 Converse 作用的 ARN | https://github.com/floci-io/floci/pull/11214 、 https://github.com/floci-io/floci/pull/11245 | maintainer | PR 關閉 |
| S4 | main 上已經有的寫法不代表可以照抄：maintainer 明說 destination-Region expansion 是同一種反模式，不要延伸 | https://github.com/floci-io/floci/pull/11245 | maintainer | PR 關閉 |
| S5 | AWS 文件寫的行為，要走 vendored 頁面（照 `fetch_bedrock_runtime_required_actions.py` 的做法，#10547），不是寫成程式裡的分支 | https://github.com/floci-io/floci/pull/11245 | maintainer | PR 關閉 |
| S6 | 開 IAM 相關 PR 前，先寫出它依據哪一個 vendored 來源或 MEASURED 可用的 type；找不到就先在 issue 問，不要先寫 code | 上面三個 PR 的總結 | 作者 | 規則 |
| S7 | 一般 API 驗證（非 IAM）可以把量測到的跨欄位規則寫在 service code，用測試固定；但 model 的限制（長度、pattern、enum、數量）要從 botocore 產生，錯誤訊息一律透過 `core.common.SmithyValidationErrors`（`lengthOutOfRange`、`pattern`、`validationException`）產生，不要自己組 Smithy 的訊息字串 | https://github.com/floci-io/floci/pull/11278 | maintainer | 接受 |
| S8 | 同一個 package 裡重複的 400 `ValidationException` 小工具（`invalid(String)`、`InvokeModelBodies.invalid`、`BedrockTokenCounter` 內建的那個）收成一個 package 層級的 helper | https://github.com/floci-io/floci/pull/11278 | maintainer | follow-up |
| S9 | 已經有共用的轉換工具就用它：布林值讀 `JsonBooleanCoercion.named`（SES v2、KMS 已經在用），存的是 Bedrock 會存的值，request 保留原樣 | https://github.com/floci-io/floci/pull/11148 、 https://github.com/floci-io/floci/pull/11155 | maintainer | 接受 |
| S10 | 檢查的先後順序照量測結果排，並在 PR 寫出量到的順序 | https://github.com/floci-io/floci/pull/11148 、 https://github.com/floci-io/floci/pull/11155 | maintainer（核准時肯定） | 接受 |
| S11 | 同一條規則（例如 profile 的 scope）只寫在一個 helper，control plane、IAM 展開和 runtime 都走它，避免彼此不一致 | https://github.com/floci-io/floci/pull/11156 | maintainer（核准時肯定） | 接受 |
| S12 | 會回 400 的查詢與驗證要放在串流開始之前，確保錯誤比任何 bytes 先送出 | https://github.com/floci-io/floci/pull/11156 | maintainer（核准時肯定） | 接受 |
| S13 | 新欄位只在適用時出現（例如只有 application profile ARN 才帶 `profileModelIds`），現有的 command 完全不受影響 | https://github.com/floci-io/floci/pull/11149 | maintainer（核准時肯定） | 接受 |
| S14 | 一個功能在不同 backend 盡量一致：cli 加了 header，stub 也該從它的假資料帶同樣的 header | https://github.com/floci-io/floci/pull/11342 | maintainer | follow-up（#11390） |
| S15 | 同一個 service 的錯誤格式不一定處處一致（Bedrock 有的 list 超過上限會寫出整個 list，有的不會），所以「寫不寫值」要照每個 shape 或 list 個別決定，不要整個 check 一起決定。判斷前先查 AWS 的 evaluation suite（https://github.com/aws/aws-emulator-evaluation-suite ，`behavioral/<service>/` 底下有 AWS 實際回應的紀錄），可以當成量測之外的證據 | https://github.com/floci-io/floci/pull/11462 | maintainer | follow-up |
| S16 | 共用 helper 加新選項時，預設值要讓既有使用者完全不變（`StructureText.quotes` 預設 true，EventBridge V2 不受影響），並用一個簡單的 lambda 測試鎖住這個預設；選項要以 list 自己的 shape 名稱為 key，不用 element 的，兩個同樣結構的 list 才能分開決定 | https://github.com/floci-io/floci/pull/11473 | maintainer（核准時肯定） | 接受 |

## 八、文件

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| DOC1 | Floci 的文件保持通用：cli backend 是任何 command 都能實作的 protocol，不寫特定 adapter 的版本或推薦某個工具；那些放在 adapter 自己的 README | https://github.com/floci-io/floci/pull/11280 | maintainer | 接受（改成刪除範例，另開 #11327） |
| DOC2 | 第一次貢獻或沒人要求的功能，先開 issue 說明範圍，PR 用 `Closes #N` | https://github.com/floci-io/floci/pull/11280 | maintainer | 接受 |

## 九、CloudFormation 的新慣例（main 已改，舊 branch 要跟上）

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| CF9 | 被取代資源由誰記錄，改由 `replacement-policy.tsv` 每個 type 一列決定，大多數是 `engine`（dispatcher 自己記），provisioner 不再呼叫 `ReplacementCleanup.record(...)`。`CfnSchemaCoverageTest` 鎖住 `provisioner` 的數量，只能變少 | https://github.com/floci-io/floci/pull/11289 、 https://github.com/floci-io/floci/pull/11367 | maintainer | main 的慣例 |
| CF10 | 改到共用 helper（例如 `CfnPropertyTypes`）要另外先送一個 `fix:` PR，不和使用它的新功能放在同一個 PR | #11049 的處理、#11250 的決定 | 作者 | 規則 |

## 十、照 AWS 行為實作（guardrail 系列的教訓）

| # | 規則 | 來源 | 誰提 | 結果 |
|---|------|------|------|------|
| G1 | 寫任何錯誤路徑或回應欄位前，先把 evaluation suite 的 `wire/<service>/*.json`（逐字的 request/response 紀錄）和 `behavioral/` 都 grep 過一遍，逐條對齊。#11574 多跑好幾輪，就是因為只看 `behavioral/`、用猜的：路徑的判斷順序（先 identifier 再 version）、`INVALID_GUARDRAIL_ID` 的訊息、`No action.`、`output`、`blockedResponse`、regex 免費單位，maintainer 都是拿 `wire/` 的紀錄來指正 | https://github.com/floci-io/floci/pull/11574#pullrequestreview-6428003120 、 https://github.com/floci-io/floci/pull/11574#pullrequestreview-6430259212 | maintainer | 接受 |
| G2 | model 的限制（union、pattern、長度、enum）不手寫重述，也不寫沒有出處的錯誤訊息（例如自創的 "Member must have exactly one member set"）。產生器缺功能就在產生器加 opt-in（`request_shapes.py` 的 `union=True`），訊息用 API Reference 的原文 | https://github.com/floci-io/floci/pull/11574#issuecomment-7868989650 | maintainer | 接受 |
| G3 | 已經有的共用元件先找再寫：`core.common.DeadlineCharSequence`（regex 回溯保護）、`RequestConstraintCheck.StandardMessages`（只改一個方法時繼承它，不要整份轉發）、`core.common` 的 event stream encoder/decoder。新寫一份同功能的 class，maintainer 一定會要求併回去 | https://github.com/floci-io/floci/pull/11574#pullrequestreview-6423382894 、 https://github.com/floci-io/floci/pull/11574#pullrequestreview-6426520765 | maintainer | 接受 |
| G4 | 測試 fixture 也只留一份：新測試要建 guardrail、寫 policy 時，先找既有測試的 builder（`BedrockEnforcedGuardrailFixtures`），把重複的搬到共用 fixture，並讓原本那幾個測試也改用它。順手把 maintainer 沒點名的第三份也收進來，maintainer 核准時會肯定 | https://github.com/floci-io/floci/pull/11710#pullrequestreview-6434711916 、 https://github.com/floci-io/floci/pull/11710#pullrequestreview-6439150703 | maintainer | 接受 |
| G5 | 只實作有紀錄的行為。沒紀錄的情況（例如 INPUT 缺 grounding source、缺 query）不要猜一個拒絕；文件要把「AWS 有錄到」和「Floci 自己的選擇」分開寫，沒錄到的不能寫得像事實 | https://github.com/floci-io/floci/pull/11574#pullrequestreview-6430259212 、#11710 的 INPUT 問題 | maintainer、作者自查 | 接受 |
| G6 | 行為改變會影響現有使用者時（例如原本被忽略的 `guardrailConfig` 開始套用），tracker 或 issue 承諾過的開關要照做：#11576 先拿掉 `guardrails.enabled`，Qodo 指出跟 #11264 寫的「behind a flag that is off by default」不一致，最後恢復成預設關閉。要改承諾前先問 maintainer，不要在 PR 裡自己改掉。開關關閉的路徑要有測試鎖住 | https://github.com/floci-io/floci/pull/11576 （Qodo） | Qodo、使用者 | 接受 |
| G7 | 遮罩（ANONYMIZE）不是封鎖：兩者 ApplyGuardrail 都回 `GUARDRAIL_INTERVENED`，要用 `blockedResponse` 區分。輸入被遮罩時，模型要讀遮罩後的文字繼續回答，不能把遮罩後的問題當成答案 | #11576 Codex review | Codex | 接受 |
| G8 | 資源存在與否、請求形狀的檢查要在呼叫 backend 前完成，跟輸入有沒有文字無關（只有圖片也要先拒絕）。串流的 HTTP 200 一旦送出，之後的錯誤要轉成 event stream 的 exception frame，不能讓 client 收到斷掉的串流 | #11576 Codex review、自查 review | Codex、code-reviewer | 接受 |
| G9 | 串流在檢查完成前失敗時，只送出 exception，不能把還沒檢查的內容送給 client。測試要涵蓋「受限文字 delta 之後接 exception」，不能只測 `messageStart` 接 exception | #11576 Codex review | Codex | 接受 |
| G10 | 新功能會碰到前一個 PR 加的拒絕規則時要一起想：#11710 讓 OUTPUT 缺 grounding source 被拒，Converse 的輸出檢查就要帶上輸入的 `grounding_source`/`query`，沒有就在呼叫模型前拒絕，不能等模型跑完才回 400 | #11576 自查 review | code-reviewer | 接受 |
| G11 | 回覆 maintainer 的 review 時，留言開頭要 tag 對方（`@pgermosen`）。事後編輯補 tag 不一定會通知，要另貼一則。回覆維持 2 到 3 句：commit sha、改了什麼、證據 | #11710 | 使用者 | 規則 |
| G12 | 每次 push 前跑一輪獨立 review，一次修完再 push，不要讓 bot 一輪抓一個（#11574 因此多了好幾輪） | #11574 | 使用者 | 規則 |
| G13 | 修一個 bug 時，不能讓原本正常的輸入變差。#11782 為了擋 URL 帳密外露，加了「host 後面只能接清單內字元」的檢查，結果 URL 後面接反引號、全形句號、不換行空格、em dash、Markdown 連結時整段不再遮罩。reviewer 當時列成 nit、docs 也寫了，maintainer 仍要求改回「只拒絕 `@` 或非 port 的 `:`」。行為退步就算有文件說明也要修，並用測試鎖住原本正常的情況 | https://github.com/floci-io/floci/pull/11782 | maintainer | 接受 |
| G14 | AWS 文件的前提條件清單本身就是依據：`bedrock:GetGuardrail`、`bedrock:RenderPrompt` 都只出現在 inference prerequisites，Service Reference 沒列，maintainer 仍要求照清單檢查。不要因為 Service Reference 沒列就把文件寫明的權限留給 maintainer 決定 | https://github.com/floci-io/floci/pull/11791 | maintainer | 接受 |
| T13 | 測試裡的字串不要寫成 `localhost:` 或 `127.0.0.1:` 加四位數 port。`ParallelLocksInventoryTest` 只看原始碼文字，會把這種字串當成測試要開連線，要求加 `@ResourceLock(ParallelLocks.PORTS)`，CI 就失敗（#11782 的 `http://localhost:8080: up`）。只是當文字用時，換成 `example.com` 之類的 host；真的會開連線才加 lock | https://github.com/floci-io/floci/pull/11782 | CI | 接受 |

| G15 | 跨操作的行為（例如 guardrail）放在 service 層，包在 `backend().converse(...)` 外面，跟 Converse 一樣，backend 不知道它存在。#11924 第一版在 `BedrockBackend` 加了兩個 guardrail overload、在 `CliBackend` 複製了兩條 InvokeModel 路徑，maintainer 要求改成 `CliBackend` 只開放 body 翻譯，由 service 翻譯、用 `ConverseGuardrail` 包住呼叫、再翻回去。動手前先看同一個功能在相鄰操作是放在哪一層 | https://github.com/floci-io/floci/pull/11924 | maintainer | 接受 |
| G16 | guardrail 自己寫的答案：被攔下時拿掉 tool call，stop reason 是 `end_turn`（OpenAI 是 `stop`）；遮罩時保留模型的 stop reason 和 tool call。#11924 的串流被攔下時留著 `tool_use` 卻沒有 tool block，client 下一步會壞（Greptile P1，maintainer 也點名）。改動回答內容時，stop reason 要跟著內容一起檢查 | https://github.com/floci-io/floci/pull/11924 | Greptile、maintainer | 接受 |
| G17 | user guide 跟實際紀錄矛盾，或兩邊都沒紀錄時，先用 AWS 量測再決定，不要選一邊照做。#11924 的 user guide 說 body 沒有 `amazon-bedrock-guardrailConfig` 會報錯，langchain-aws 和 re:Post 的紀錄卻正常回答，實測 AWS 接受並檢查整段 prompt；tag 會被拿掉、suffix 不符的 tag 完全不檢查、`tagSuffix` 允許 `-` `_` 也都只有量測才知道。公司帳號的量測資料只留本機，PR 和文件只寫行為 | https://github.com/floci-io/floci/pull/11924 | 使用者 | 規則 |
| G18 | 串流已經為了檢查整段留住答案時，後面的轉換不要再複製一整份：收到完整 frame 就轉送（`AwsEventStreamDecoder.messages`），結束時剩半個 frame 要報 truncation，不能靜默丟掉 | https://github.com/floci-io/floci/pull/11924 | Qodo | 接受 |
