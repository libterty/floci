# Floci Bedrock guardrail 規劃：context prompt

給接手的人或 agent 讀。讀完這份就能知道 guardrail 這條線在做什麼、做到哪、下一步是什麼，以及在 floci-io/floci 開 PR 要守的規則。最後更新：2026-12-18。

## 1. 背景

- Floci（floci-io/floci）是本機的 AWS 模擬器。Bedrock Runtime 有 `cli` backend：Floci 把 Converse／InvokeModel 轉成 cli protocol，交給一個本機 command 處理（例如 maxkuo-gc/agent-cli-adapters 驅動 Claude Code 或 Codex）。
- guardrail 的 control plane（CreateGuardrail、UpdateGuardrail、GetGuardrail、版本、resource policy、enforced configuration）Floci 已經有了，但：
  - 寫入時幾乎不驗證 policy，什麼都收（G0 要補的）。
  - 推論時不會套用 guardrail（G1 到 G5，runtime guardrail）。
- guardrail 只能做在 Floci，不能做在 adapter：adapter 拿不到 guardrail 的 policy，`ApplyGuardrail` 也不會經過 adapter。
- 規劃討論在 issue https://github.com/floci-io/floci/issues/11264 （取代已關閉的 #11208）。tools 的部分已經完成（#11278 驗證、#11256 SDK 往返測試）。

## 2. 開工前一定要讀

- maintainer 與 review bot 過去提過的所有意見：https://github.com/libterty/floci/blob/notes/maintainer-review-lessons.md 。第七節（被退回的 PR）最重要。
- repo 的 `AGENTS.md`。

最容易踩的四點：
1. **資料來源**：AWS model 的限制（enum、長度、必填、數量）要從 botocore「產生」，不能手寫重述。model 沒有、要量 AWS 才知道的跨欄位規則，可以寫在 service code，用測試固定，並註明量測日期與 Region（#11278 前例）。IAM 只接受產生或 vendored 的資料，連量測都不夠（#11194、#11214、#11245 都因此被關）。
2. **錯誤訊息**：一律透過 `io.floci.aws.core.common.SmithyValidationErrors` 產生，不要自己組 Smithy 格式的字串。
3. **共用 helper**：要改 `core.common` 之類的共用程式碼，先獨立送一個 `fix:` PR，不跟使用它的功能放在一起。
4. **不確定的設計先問**：放進 PR 的「Questions for review」，或先在 issue 問；找不到 vendored 來源或前例時，不要先寫 code。

## 3. 狀態總表

| # | 項目 | 內容 | Issue / PR | 狀態 |
|---|---|---|---|---|
| 1 | G0-a | 寫入 guardrail 時驗證 policy：語意規則（量測 AWS 得出的 9 條） | #11403 | 已合併 |
| 2 | G0-a 後續 | RELEVANCE threshold 也要小於 1；多個 filter 違反時全部列出 | #11452 | review 中（Qodo 1 個 finding 待修） |
| 3 | helper fix | `RequestConstraintCheck` 可指定錯誤訊息「不帶值」 | fork 上進行中 | 進行中 |
| 4 | G0-b | 寫入時驗證 policy：model 規則（botocore 產生）加上量測例外 | 未開 | 等 #3、等 #11264 確認例外做法 |
| 5 | G0b | GetGuardrail 補上 AWS 自動填的預設值 | 未開 | 未排 |
| 6 | G1 | ApplyGuardrail：自訂詞、regex | #11264 | 等 #11264 Question 3 |
| 7 | G2 | 偵測格式固定的 PII | #11264 | 等 G1 |
| 8 | G3 | Converse 套用 guardrail | #11264 | 等 G2 |
| 9 | G4 | ConverseStream 套用 guardrail | #11264 | 等 G3 |
| 10 | G5 | InvokeModel 套用 guardrail | #11264 | 等 G3 |
| 11 | A-I2 | adapter 文件註明 guardrail 由 Floci 負責 | 未開 | 等 G3 |

注意：#4「G0-b」（寫入時的 model 驗證）和 #5「G0b」（讀取時補預設值）是兩件事。

## 4. 各項細節

### G0-a（#11403，已合併）
`src/main/java/io/floci/aws/services/bedrock/GuardrailPolicyRules.java`，CreateGuardrail 和 UpdateGuardrail 都在既有的 name／messaging 檢查之後、任何查詢或寫入之前呼叫。規則與 AWS 原文訊息（全部 400 `ValidationException`）：

| 規則 | 訊息 |
|---|---|
| 沒有任何 `*PolicyConfig`（只算 JSON 物件；`crossRegionConfig` 不算） | `Guardrail must have at least one policy.` |
| topic 名稱重複 | `Topic policy topic names are not unique.` |
| PROMPT_ATTACK 的 outputStrength 不是 NONE | `PROMPT ATTACK content filter strength for response must be NONE.` |
| content filter type 重複 | `Content policy must not include duplicate filters.` |
| 自訂字詞超過 100 字元 | `The custom word length in this Word policy exceeds quota limit.` |
| 自訂字詞忽略大小寫後重複 | `Custom words cannot have case-insensitive duplicates.` |
| PII type 重複 | `The PII entity configs cannot have duplicates.` |
| regex 不能編譯（Java `Pattern.compile`） | `Regex pattern is invalid.` |
| regex 名稱重複 | `All regex names must be unique.` |
| GROUNDING threshold >= 1 | `The Contextual Grounding policy grounding threshold cannot be greater than or equal to 1.` |

多條違反時，依 model 列出 policy 的順序回第一條（Floci 自訂，AWS 每次只量一條）。maintainer 已同意第一版這樣做。

### G0-a 後續（#11452）
- RELEVANCE threshold >= 1：`The Contextual Grounding policy relevance threshold cannot be greater than or equal to 1.`（maintainer 引用 user guide：grounding 和 relevance 都要在 0 到 0.99）。
- 量測證實 grounding 規則會列出「每一個」違反的 filter，照 list 順序用 `\n` 串接；其他規則維持只回第一條。
- 待處理：Qodo 指出測試裡訊息字串重複了好幾次，打算在測試 class 裡定義常數（不引用正式程式碼的常數，讓測試獨立固定 AWS 原文）。

### helper fix（進行中，fork branch `fix/request-constraint-check-violation-form`）
- 問題：Bedrock 回的 model 錯誤不帶值，例如 `Value at 'topicPolicyConfig.topicsConfig.1.member.inputAction' failed to satisfy constraint: Member must satisfy enum value set: [BLOCK, NONE]`、`Value at '...outputStrength' failed to satisfy constraint: Member must not be null`。`RequestConstraintCheck` 目前只看 shape 有沒有標 `sensitive` 決定帶不帶值，service 沒辦法整體指定。
- 做法：照 `QueryConstraintCheck.load(..., Violations)` 加一個選項；既有用法行為不變。
- list 的寫法：空 list 要寫成 `Value '[]' at ...`；超過上限時 AWS 把整個 list 轉成文字（見下方 H2），這部分用既有的 `StructureText`，由 Bedrock 自己提供，不在 helper fix 裡做。

### G0-b（未開，要先在 #11264 問 maintainer）
- 新增 `tools/aws/regen_bedrock_shapes.py`（照其他 `regen_*_shapes.py`，用 `request_shapes.py` 的 `constraints=True`、`sensitive=True`），接進 Makefile 的 `aws-data-sync-botocore`／`aws-data-check-botocore`。repo pin 的 botocore 是 1.44.22。
- 用產生的資料檢查 enum、必填、長度、數量；拿掉 `BedrockService` 裡手寫的長度常數和 `GuardrailPolicyRules.WORD_MAX`。
- 需要「量測到的例外」，用產生的資料會跟 AWS 不一樣：

| 情況 | AWS 實際行為 | 只用產生的資料會怎樣 |
|---|---|---|
| topic 超過 30 個 | `Number of topics in topic policy exceeds quota limit.` | 標準格式訊息，不一樣 |
| 一個 topic 的 example 超過 5 個 | `Number of examples in topic policy exceeds quota limit.` | 標準格式訊息，不一樣 |
| 自訂字詞超過 100 字元 | `The custom word length in this Word policy exceeds quota limit.` | 標準格式訊息，不一樣 |
| regex 超過 10 個 | 接受 | 拒絕 |
| topic type `ALLOW` | 接受（AWS enum 是 `[ALLOW, DENY]`） | 拒絕（botocore 只有 `DENY`） |
| content filter 超過 6 個 | `Value '[GuardrailContentFilterConfig(type=*** REDACTED ***, ...), ...]' at 'contentPolicyConfig.filtersConfig' failed to satisfy constraint: Member must have length less than or equal to 6` | 要靠 Bedrock 的 `StructureText` 產生這種文字 |

- 用量測推翻產生的資料目前沒有前例，maintainer 對手寫資料很敏感，所以開工前要先在 #11264 留言問這種例外能不能接受。
- 另外要補測「model 錯誤排在語意規則前面」；量測 E13 證實兩個 model 錯誤會一起回：`2 validation errors detected: Value at 'name' failed to satisfy constraint: Member must have length less than or equal to 50; Value at 'topicPolicyConfig.topicsConfig.1.member.type' failed to satisfy constraint: Member must satisfy enum value set: [ALLOW, DENY]`。enum 值在 AWS 訊息裡的順序跟 model 不同，測試不要鎖順序。

### G0b（未排）
GetGuardrail 要補 AWS 自動填的值，例如 topic 的 `examples: []`、`tier: {tierName: CLASSIC}`。量測資料已有（DRAFT 和版本 1 都量過）。

### G1 到 G5（暫停）
等 maintainer 回答 #11264 Question 3「runtime guardrail 在不在 Floci 的範圍」。規劃：G1 只評估自訂詞和 regex，其他 policy 不評估並在文件說明，放在預設關閉的 flag 後面；G2 PII 要 maintainer 接受手寫偵測器才做。

## 5. AWS 量測怎麼做

- 帳號 gc-playground，Region `ap-northeast-1`，boto3 關掉本機參數驗證（`Config(parameter_validation=False)`），讓錯誤的請求真的送到 AWS。
- guardrail 的 control plane 呼叫不收費；每個請求只放一個錯誤，腳本結束時刪掉所有建出來的 guardrail，最後 `list_guardrails` 確認沒有殘留。
- 連續送太快會被限流（429），每個請求間隔 5 秒、遇到 429 等 20 秒重試。
- 不要呼叫模型或 ApplyGuardrail（會收費），不要建立 Bedrock project。
- 2026-12-17、18 共量了 35 個請求（E1 到 E19、U1 到 U4、H1 到 H4、R1 到 R4），結論都整理在上面的表裡。

## 6. 開 PR 的流程與限制

- 先在 fork 跑 CI：把 `origin/main` 的 merge base 推成 fork 上的 `ci/base-*`，fork PR 的 base 設成它。fork PR 的標題也要是 Conventional Commits，內文要有完整的範本段落（Summary、Type of change、AWS Compatibility、Checklist），否則 PR Hygiene 會失敗。
- 已知與改動無關的失敗：Maven Central 下載偶發失敗（重跑該 shard）。
- 上游限制：每人最多 2 個非 draft PR、總共 4 個。
- PR 開了之後只加新 commit，不 amend、不 force-push。
- commit 不加 Co-Authored-By、AI 署名或 session 連結；文件與程式碼都不能有 em dash。
- maintainer 核准時常附「(follow-up, separate PR)」，照做時另開 PR，第一句寫「Follow-up to #N, as suggested in its review」。
- 每個 bot thread 都要回：修了寫 commit sha 和測試名稱，不修寫理由（有實測就附數據）。

## 7. 下一步

1. #11452：修 Qodo 的 finding（測試常數），回覆 thread。
2. helper fix：fork CI 通過後開上游 PR（非 draft）。
3. 在 #11264 留言，問 G0-b 的量測例外做法（附上第 4 節的表）。
4. maintainer 同意後做 G0-b。
5. G0b、G1 到 G5 等 maintainer 回答 #11264 Question 3 再排。
