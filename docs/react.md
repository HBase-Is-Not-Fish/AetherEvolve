# 最小 ReAct 闭环（0.0.7.0）

> 适用核心：`0.0.7.0` 起；`0.0.8.0` 增加“执行观测”页 ｜ 状态：API 级最小实现 + 运行观测/控制页面 ｜ 许可：Apache License 2.0
> 本页说明 0.0.7.0 新增的有界 ReAct 运行器：模型锁定、工具循环、预算、暂停/恢复/取消、恢复与终态复核。它复用现有模型接入、工具宿主、Token 账本与 O0 执行观测。

## 1. 它是什么、不是什么

- **是**：一次运行创建时固定 provider/model，由模型在允许的工具中选择；宿主真实执行工具、把观察写回对话、再让模型决策；直到模型给出最终回答或触发硬预算。最终回答还会经过一轮**只读工具复核**。
- **不是**：不是完整聊天工作台/工具卡片 UI，不是动态 DAG 规划器，不是长期记忆或摘要式上下文压缩，不提供多 Agent/自进化。这些属于后续版本。
- 模型无关：运行器不含模型名判断；provider/model 由创建请求指定（默认 `basalt-local` / `Qwen3.8-Flash-Next`，可在 `application.properties` 的 `aether.react.default-provider` / `aether.react.default-model` 调整）。**一次运行内始终锁定同一目标，不自动改投或重试其他模型**；每次模型调用都在调用记录中留下 `routing.status=locked`、`routing.router=explicit:model-lock`。
- 0.0.7.0 只有 HTTP API；0.0.8.0 起可在“执行观测”页（`/#/observability`）打开 ReAct 运行详情，查看预算、时间线、上下文与 O0 事件，并在详情中暂停/恢复/取消；HTTP API 仍是完整控制面。见[执行观测](observability.md)。

## 2. API

所有 `/api/v1/react/**` 接口都需要登录后的 `Authorization: Bearer <token>`（与现有 API 相同）。

| 方法 | 路径 | 说明 |
|---|---|---|
| `POST` | `/api/v1/react/runs` | 创建并异步启动一次运行；返回 `{ok:true, run:{...}}` |
| `GET` | `/api/v1/react/runs?limit=50` | 最近运行摘要（`limit` 1..200） |
| `GET` | `/api/v1/react/runs/{runId}` | 运行详情；`runId` 形如 `react-<uuid>` |
| `POST` | `/api/v1/react/runs/{runId}/pause` | 请求暂停；安全点生效 |
| `POST` | `/api/v1/react/runs/{runId}/resume` | 从 `paused` 或 `interrupted` 恢复 |
| `POST` | `/api/v1/react/runs/{runId}/cancel` | 取消（幂等；已终态直接返回当前视图） |

### 2.1 创建请求

```json
{
  "goal": "请调用 system-info 查询当前节点真实的 Java 版本与操作系统，并把读数写进最终回答。",
  "provider": "basalt-local",
  "model": "Qwen3.8-Flash-Next",
  "allowedTools": ["system-info"],
  "limits": {
    "maxRounds": 8,
    "maxToolCalls": 12,
    "timeoutMs": 600000,
    "maxReviewRounds": 3,
    "maxReviewToolCalls": 4,
    "requireReviewRecheck": true
  },
  "sessionId": "可选归因会话ID"
}
```

| 字段 | 必填 | 默认/说明 |
|---|---|---|
| `goal` | 是 | 非空，最多 20000 字符；作为首条 user 消息 |
| `provider` | 否 | 默认 `basalt-local`（服务属性可改）；创建后固定 |
| `model` | 否 | 默认 `Qwen3.8-Flash-Next`（服务属性可改）；创建后固定 |
| `allowedTools` | 否 | **省略** = 当前所有 `ToolKind.read` 工具（默认只读，不含 `file-write`/`command`）；**显式数组** = 精确工具名集合（可包含写/命令等有副作用工具）；**`[]`** = 不允许任何工具。未知工具名返回 400 `REACT_REQUEST_INVALID` |
| `limits` | 否 | 部分覆盖；见下表。未知字段/类型错误返回 400 `REACT_REQUEST_INVALID` |
| `sessionId` | 否 | 归因到模型调用/O0/账本的 sessionId |

限制（都有硬上限，防止弱模型/死循环持续占用 LLM 或重复副作用）：

| 限制 | 默认 | 范围 | 含义 |
|---|---:|---|---|
| `maxRounds` | 8 | 1..50 | act 阶段模型决策轮数 |
| `maxToolCalls` | 12 | 0..200 | act 阶段工具**尝试**总数（含未知工具/参数无效/被拒绝的调用；`not_executed` 不计） |
| `timeoutMs` | 600000 | 1000..3600000 | **活动运行时间**总预算（act + review；暂停期间不计时） |
| `maxReviewRounds` | 3 | 1..10 | 复核阶段模型轮数 |
| `maxReviewToolCalls` | 4 | 0..50 | 复核阶段只读工具尝试数 |
| `requireReviewRecheck` | true | boolean | act 阶段确实调用过工具且复核阶段有只读工具时，复核必须先实际执行至少一个只读工具才能接受结论 |

工具名会做 **OpenAI 函数名安全别名映射**（把 `.` 等字符转为 `_` 并保证唯一）；模型返回的别名会解析回真实工具名（兼容带点的插件工具）。`allowedTools` 默认只读；要允许写文件/执行命令等副作用工具，必须显式列入 `allowedTools`。

### 2.2 轮询与取消

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

$body = @{
  goal = '请调用 system-info 查询当前节点真实的 Java 版本与操作系统，并把读数写进最终回答。'
  provider = 'basalt-local'
  model = 'Qwen3.8-Flash-Next'
  allowedTools = @('system-info')
  limits = @{ maxRounds = 5; maxToolCalls = 3; timeoutMs = 900000; maxReviewRounds = 4; maxReviewToolCalls = 3 }
} | ConvertTo-Json -Depth 8
$created = Invoke-RestMethod "$base/api/v1/react/runs" -Method Post -Headers $auth -ContentType 'application/json' -Body $body
$runId = $created.run.runId
$run = Invoke-RestMethod "$base/api/v1/react/runs/$runId" -Headers $auth
$run.run.status          # running / pausing / paused / canceling / canceled / completed / limited / timeout / failed / interrupted
$run.run.roundCount
$run.run.toolCalls

# 暂停（安全点生效）、恢复、取消
Invoke-RestMethod "$base/api/v1/react/runs/$runId/pause" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/react/runs/$runId/resume" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/react/runs/$runId/cancel" -Method Post -Headers $auth
```

创建接口立刻返回（运行在后台执行）；轮询 `GET` 直到 `terminal=true`。`run` 详情包含：状态/阶段、限制、实际模型/provider、`roundCount`、`toolCallCount`、`elapsedMs`、act 的 `rounds` / `toolCalls` / `messages`、`draftAnswer`、`finalAnswer`、`finalAnswerSource`、`stopReason`、`error`，以及 `review` 对象（含 `status`、`verdict`、`reason`、`roundCount`、`toolCallCount`、`recheckPossible`、`availableTools`、`rounds`、`toolCalls`、`messages`）。`terminal` 为终态；`resumable` 只有 `paused`/`interrupted` 为 true。

## 3. 运行状态与循环语义

**act 阶段**

1. 初始消息 = 系统提示 + `goal`；每轮把可用工具的 OpenAI `tools` 定义发给模型（锁定 provider/model，不传 `routing=auto`）。
2. 模型返回 `tool_calls` 时：若 `已用工具尝试 + 新调用数 > maxToolCalls`，本轮**一个也不执行**（全部记 `not_executed`），运行 `limited / MAX_TOOL_CALLS`；否则逐个真实执行并写回 `role=tool` 观察。
3. 模型不调用工具并给出最终文本 → 保存为 `draftAnswer`，进入 `review`。空内容 → `failed / EMPTY_FINAL_ANSWER`。
4. 达到 `maxRounds` 仍未给出最终回答 → `limited / MAX_ROUNDS`（不进入复核，不把草稿当完成）。
5. 模型调用失败 → `failed / MODEL_ERROR`；**不换模型、不自动重试**。

**工具执行**

- 调用 `ToolInvocationService`（与 DAG/直接工具调用同一宿主/记录/O0 机制），每次尝试有稳定 `idempotencyKey = react:<runId>:<act|review>:r<round>:<modelToolCallId>`。
- 工具成功、失败、超时、被拒绝、未知工具、参数不是合法 JSON 对象，都会形成**观察内容**交给模型（上限 8000 字符，超出截断并标注）；运行继续在预算内决策。模型看到的 `tool` 消息带 `tool_call_id` 和实际读到的输出/错误。
- **有副作用工具**：`allowedTools` 显式列出才可用；已完成/失败/取消的工具记录不会因暂停恢复或进程重启而再次调用。`not_executed`、`pending`、`running`、`succeeded`、`failed`、`timedOut`、`canceled`、`unknown`、`rejected` 是工具记录的可见状态；`invoked` 表示是否真的进入了工具宿主。

**暂停 / 恢复 / 取消 / 超时**

- `pause`：`running → pausing`，worker 在安全点（当前模型调用或当前工具调用结束并持久化后、下一个调用开始前）进入 `paused`。暂停不会打断在途模型/工具调用，因此不会浪费已经发生的调用；暂停期间不启动新调用、不消耗活动时间预算。
- `resume`：只接受 `paused` / `interrupted`；从持久化的消息、轮次、待执行工具记录继续。已完成的模型轮不重跑，已完成的工具不重放，paused 时处于 `pending` 的工具才会在恢复时执行。`running/pausing/canceling/completed/failed/limited/timeout/canceled` 返回 409 `REACT_RUN_NOT_RESUMABLE` 或 `REACT_RUN_ALREADY_ACTIVE`。
- `cancel`：请求中断当前模型/工具调用并停止启动后续步骤；终态 `canceled / CANCELED`。取消是幂等的；暂停态可直接取消。被中断的副作用工具若结果无法确认，会如实记 `unknown`，不会自动重试。
- `timeout`：活动时间 watchdog 到时后取消当前调用，终态 `timeout / TIMEOUT`；暂停期间 watchdog 已取消，恢复时按剩余活动预算继续。
- 进程退出/重启：启动扫描非终态的 `running`/`pausing`/`canceling` 运行并标 `interrupted`（`canceling` 可标 `canceled`）；其中处于 `running` 的工具调用标 `unknown`，补一条工具观察，**绝不自动重放**；尚未得到模型响应的轮次会被丢弃，恢复后会重新请求该轮。已完成模型/工具记录保持原样。

**终态复核（review）**

- 草稿最终回答出现后，用**同一个锁定的 provider/model** 开始独立复核对话；上下文包含原 goal、草稿与 act 阶段工具证据摘要，并明确提示环境可能已经变化。
- 复核阶段只暴露 `allowedTools` 中 `ToolKind.read` 的工具；写/ensure/sideEffect 工具不会暴露且即使模型调用也会被拒绝。
- 复核模型必须返回**唯一 JSON 对象**：`{"verdict":"pass","reason":"..."}` 或 `{"verdict":"revise","reason":"...","finalAnswer":"..."}`。
  - `pass` → 最终回答采用草稿（`finalAnswerSource=assistant`），`review.status=passed`，`review.verdict=pass`，运行 `completed / FINAL_ANSWER`；
  - `revise` → 必须带非空 `finalAnswer`，采用复核修订版（`finalAnswerSource=reviewer`），`review.status=revised`，运行 `completed / FINAL_ANSWER`；
  - JSON 无效/字段不合法/修订缺少答案 → 追加格式纠正消息并消耗下一轮复核；超过 `maxReviewRounds` → `failed / REVIEW_INVALID`，**不把未复核草稿标为最终完成**；
  - 需要重新复核时（`requireReviewRecheck` 为 true、act 实际调用过工具、复核阶段有只读工具），若复核未实际执行只读工具就给出结论 → 追加“先用只读工具复核”的反馈并继续；超过轮次 → `failed / REVIEW_RECHECK_REQUIRED`；
  - 复核工具预算不足 → `failed / REVIEW_TOOL_BUDGET_EXHAUSTED`。

## 4. 持久化、归因与可观测性

- 每个运行一个原子更新的 JSON 文件：`<workRoot>/.aether/react/runs/<runId>.json`。包含状态/阶段/限制、消息、轮次、工具记录、草稿/最终答案、复核结论、错误与计时；进程重启后可读取恢复。
- 每轮模型调用复用 `/api/v1/models/chat` 背后的 `ModelService`，所以自动获得：`/api/v1/model-calls/{callId}` 调用记录（`attribution.feature=react`、`taskId=runId`、`sessionId`、`routing.status=locked`）、Token 账本（`feature=react`、`taskId=runId`）、O0 `model.call.started/completed`。
- 每次工具调用复用 `ToolInvocationService` 的记录与 O0 `tool.call.started/completed`，关联 `taskId=runId`（同 `toolCallId` 可在 `/api/v1/tool-calls/{toolCallId}` 查询）。
- 运行自身也会写 O0：`react.run.started/paused/resumed/completed/failed/canceled/timeout/limited/interrupted`（`taskId=runId`、`correlationId=runId`、payload 含 phase/stopReason/roundCount/toolCallCount/reviewStatus/reviewVerdict 等）。
- 查询示例：`GET /api/v1/observability/tokens?granularity=total&feature=react&taskId=<runId>`、`GET /api/v1/execution/events?taskId=<runId>&limit=200`。

## 5. 错误码与冲突

| HTTP/码 | 场景 |
|---|---|
| 400 `REACT_REQUEST_INVALID` | goal 缺失/过长、未知工具、limits 字段/类型/范围错误、allowedTools 非数组等 |
| 404 `REACT_RUN_NOT_FOUND` | runId 不存在 |
| 409 `REACT_RUN_TERMINAL` | 对已终态运行请求暂停 |
| 409 `REACT_RUN_NOT_RUNNING` | 暂停一个当前不在运行的运行 |
| 409 `REACT_RUN_NOT_RESUMABLE` | resume 一个非 `paused/interrupted` 运行（如 running/terminal） |
| 409 `REACT_RUN_ALREADY_ACTIVE` | 运行正在执行时再次 resume |
| 200（幂等） | 已暂停时再次 pause；已终态时 cancel（返回当前视图） |

## 6. 已知边界

- 0.0.8.0 起 ReAct 有执行观测页/运行详情（不是聊天工具卡片）；Chat Lite 页面仍不暴露工具/ReAct。观测页不提供 Prompt Manifest、逐轮完整 prompt 快照或逐消息 token 计数。
- 不做动态 DAG 改图/规划、长期记忆、上下文压缩、MCP、多 Agent、自进化闭环；也不做模型自动重试。
- 工具输出会进入模型消息与运行 JSON（观察有 8000 字符截断但记录可能更长）；不要用有副作用工具或不可信插件处理不信任输入。
- Java 进程内插件与工具是受信任代码，不是沙箱；只安装信任的插件。
- 若模型/上游持续只调用工具，运行会在 `maxRounds` / `maxToolCalls` / `timeoutMs` 停止；停止状态与原因如实保存在运行与 O0 中。
