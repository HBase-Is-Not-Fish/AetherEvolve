# 从源码构建、运行与验证（0.0.8.0）

本文说明太衍 AetherEvolve `0.0.8.0` 的当前可运行范围。它是早期开发版本，不是生产发行版或稳定安装包。本版在累计的 Token 账本/计价/分析页、O0 执行观测地基、Chat Lite、模型成本/性能星 Auto 路由与最小 ReAct 闭环之上，新增 **执行观测页（`/#/observability`）**：一屏查看 ReAct 运行、DAG 任务、工具调用、真实持久化上下文与逐轮实际 usage、O0 事件与数据健康；ReAct 详情支持暂停/恢复/取消并展示预算、Act/Review 时间线与只读终态复核。逐消息 token 未采集，字符数不等于 token，消息不是逐轮完整 prompt 快照。Chat Lite 页面仍未接入工具；不包含动态 DAG 规划、Prompt Manifest/Worker 运营台、长期记忆、摘要式上下文压缩、MCP 或商业版多用户 RBAC。详见[执行观测](observability.md)与[最小 ReAct 闭环](react.md)。

## 1. 环境要求

| 工具 | 要求 |
|---|---|
| Java | JDK 25 或更新（源码按 `--release 25` 编译；Windows 开发用 JDK 27，Ubuntu 验证用 OpenJDK 25） |
| Maven | 仓库自带 Maven Wrapper（固定 Maven 3.10.3）；也可用 PATH 上的 Maven 3.9.11/3.10.x |
| Node.js | 22.x（Vben v5.7.0 的上游约束为 `^22.18.0 || ^24.0.0`） |
| pnpm | 10.x |
| 浏览器 | 做 UI 冒烟时用 Playwright 可启动的 Chromium，或本机 Chrome |

```powershell
java -version
mvn -version
node --version
pnpm --version
```

在 Windows PowerShell 或 Linux shell 中，以下命令都从本仓库根目录执行。

## 2. 构建

先安装 Vben 工作区依赖并构建管理台：

```powershell
pnpm --dir web install --frozen-lockfile
pnpm --dir web run build:antd
```

然后运行后端自动测试并打包可执行 jar：

```powershell
.\mvnw.cmd -B test
.\mvnw.cmd -B -DskipTests package
```

Linux/macOS 将 `.\mvnw.cmd` 换成 `./mvnw`。也可以用公开构建脚本（需要 `pnpm`、`node` 已在 PATH；脚本自动优先使用 Maven Wrapper）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1
```

Linux 等价脚本为 `scripts/build.sh`：

```bash
bash scripts/build.sh
```

`mvn package` 会把 `web/apps/web-antd/dist` 的前端静态文件以及 `THIRD_PARTY_NOTICES.md`、`licenses/MIT-Vben.txt` 一起打进 `target/aether-0.0.8.0.jar`。`web/node_modules`、`web/apps/web-antd/dist` 和 `target/` 都是构建产物，不提交到源码仓库。

官方构建脚本会在构建前清理旧的 `web/apps/web-antd/dist` 与 `target/`，避免多次工作树构建的历史哈希静态资源累积进 Jar；手工反复 `mvn package` 时若希望得到同样干净的产物，请先清理这些构建目录（或使用 `scripts/build.ps1` / `scripts/build.sh`）。

同一个 package 还会产出 `target/aether-0.0.8.0-plugin-api-0.1.jar`（只含纯 JDK 的插件 API），供 Java 插件开发者编译使用。

## 3. 运行

```powershell
java -jar target/aether-0.0.8.0.jar --server.address=127.0.0.1 --server.port=8080
```

浏览器打开 `http://127.0.0.1:8080/`。

默认管理员是公开的开源样板账号：

- 用户名：`AetherEvolve`
- 密码：`123456`

可在启动参数中设置工作根目录（上传文件、`.aether/logs/operations/` 日志、模型目录/偏好、Token/DAG 库以及 `.aether/chat/chat.sqlite` 聊天历史都在这里）：

```powershell
java -jar target/aether-0.0.8.0.jar --server.address=127.0.0.1 --server.port=8080 --aether.work-root=D:\aether-work
```

不传 `aether.work-root` 时默认使用进程当前工作目录。

## 4. 当前 API（前缀 `/api/v1`）

以下接口中，`/health`、`/version`、`/auth/login` 不需要登录；其余需要请求头 `Authorization: Bearer <accessToken>`。

| 方法与路径 | 用途 |
|---|---|
| `GET /health` | 节点健康状态、workRoot、os、应用启动时刻`startedAt`与`uptimeMs`、主机启动时刻`serverBootAt`与`serverUptimeMs`（主机开机时间取不到时为null） |
| `GET /version` | 名称、`coreVersion: 0.0.8.0`、JDK、OS |
| `POST /auth/login` | JSON `{ "username": "AetherEvolve", "password": "123456" }`，返回 `accessToken`、`tokenType`、`expiresIn` |
| `POST /auth/logout` | 注销当前内存 token |
| `GET /auth/me`、`GET /auth/codes`、`GET /user/info` | Vben 管理台使用的当前管理员信息 |
| `PUT /files?path=...` | 流式上传原始请求体；必须带 `X-Aether-SHA256`、`X-Aether-Size`；成功后才原子替换目标文件 |
| `GET /files?path=...` | 下载文件，响应带 `Content-Length`、`X-Aether-SHA256`、`ETag` |
| `POST /exec` | JSON `{ "script": "...", "workdir": ".", "timeoutMs": 300000 }`；必须带 `Idempotency-Key`；返回 `operationId`、`status`、`exitCode`、stdout/stderr 预览、字节数、日志路径、`timedOut`、`killed` |
| `GET /operations/{operationId}` | 查询已执行操作的结果 |
| `GET /plugins` | 已发现/校验/启用的 Java 插件、安装版本、状态与工具 |
| `POST /plugins/refresh` | 扫描 `<workRoot>/plugins/` 新目录并校验；**不会自动启用** |
| `POST /plugins/{id}/versions/{version}/enable` | 启用/热升级/降级到指定版本；可带JSON `{"config":{...}}` 校验/热更配置 |
| `POST /plugins/{id}/disable` | 停用 active 版本，撤销工具并取消在途调用 |
| `DELETE /plugins/{id}/versions/{version}` | 卸载该版本：在用时先停用，再删目录并留 tombstone |
| `GET /tools` | 内置+插件工具目录（owner、kind、inputSchema、超时、是否内置） |
| `POST /tools/{name}/invoke` | JSON `{"arguments":{...},"timeoutMs":n?}`，可选 `Idempotency-Key` 头；统一 ToolCall 结果 |
| `GET /tool-calls?limit=&status=&taskId=&toolName=` | 工具调用只读摘要列表（最新优先，最多 200 条）；按状态/工具名/任务 ID 精确筛选，返回 total/returned/counts/skippedFiles；摘要不含 output/logRef/artifacts，完整记录仍走单条接口 |
| `GET /tool-calls/{toolCallId}` | 查询持久化的工具调用状态/结果/错误（含终态） |
| `POST /tasks` | 创建 DAG 任务：JSON `{goal,nodes,autoStart?,maxParallelism?}`；默认自动启动 |
| `GET /tasks`、`GET /tasks/{taskId}` | 任务摘要/详情：状态、当前计划版本、节点依赖/状态/结果、重试策略（maxAttempts/backoff/retryUnsafe）、Attempt 列表、重试/并发指标 |
| `POST /tasks/{taskId}/start` | 启动一个 `autoStart:false` 创建的 created 任务 |
| `POST /tasks/{taskId}/cancel` | 协作式取消任务；pending/retry_wait 立即 canceled，运行中节点被中断（sideEffect 可能为 unknown），最终任务 canceled + `TASK_CANCELED` |
| `POST /tasks/{taskId}/retry`、`POST /tasks/{taskId}/nodes/{nodeId}/retry` | 人工重开 failed/blocked/canceled 任务并重置未成功节点；有副作用/unknown 时需 `confirmUnsafe:true`，否则 409 `RETRY_UNSAFE_CONFIRMATION_REQUIRED` |
| `GET /tasks/{taskId}/checkpoints?limit=20` | 检查点快照历史；滚动保留最近 50 个；启动恢复会读取校验并修复缺失的 node_states |
| `POST /tasks/{taskId}/plan/revise` | 运行中/创建后改图：JSON `{reason,add:[NodeSpec...],remove:[nodeId...],replace:[NodeSpec...]}`，只允许 pending/ready 节点 |
| `GET /tasks/{taskId}/events` | 任务事件：task.created、node.started/succeeded/failed、plan.revised、task.succeeded/failed 等 |
| `GET /observability/overview?mode=light\|pro` | 节点可观测：CPU/内存/磁盘占用、磁盘IO/网络IO速率；`tokens` 为 SQLite 账本的真实总计摘要。light建议5秒，pro建议1秒 |
| `GET /observability/tokens?granularity=minute\|hour\|day\|week\|month\|year\|total&limit=&providerId=&model=&taskId=&sessionId=&feature=&caller=` | 多粒度Token分析：summary、连续时间桶、动态模型序列、byModel/byTask/bySession/byFeature/byCaller与价格来源；缺失usage为null，不伪造0 |
| `GET /execution/events?taskId=&sessionId=&callId=&toolCallId=&type=&cursor=&limit=&order=` | O0执行观测事件：按任务/会话等过滤，`limit` 1..200、`cursor` 为边界 `localSeq`；`order=asc`（默认）按本机 localSeq 升序、`cursor` 为上一页最后一条；`order=desc` 最新优先、`cursor` 为早于该条；每条带 schemaVersion、linkage/unlinkedFields，不声称跨节点全序；非法 order 400 `EXECUTION_ORDER_INVALID` |
| `GET /execution/timeline?taskId=&sessionId=` | 从事件重建操作组（dag_attempt/tool_call/model_call/unlinked）；started无终态显示 unknown/terminal_missing；无开始但有终态标 startMissing；每次按需重算 |
| `GET /execution/health` | 事件契约/总数/最新 localSeq/schema 版本、事件写入失败计数与最近失败元数据、已知缺口；失败日志不可读时明确 available=false，不伪装 0 失败 |
| `GET /models` | 模型源总览：内置/自定义配置（含明文 `apiKey` 与明文提示）、发现到的模型能力（含 `costStars`/`performanceStars` 与来源）、已注册的插件 `ModelProvider` 与 `routing` 摘要 |
| `POST /models/providers` | 新增自定义 OpenAI 兼容源，或按已有 `id`（含内置 `basalt-local`）编辑：`{id,displayName?,type:"openai-compatible",baseUrl,apiKey?,fallbackBaseUrls?,timeoutMs?,enabled?}`；**apiKey 明文保存与返回** |
| `PUT /models/providers/{id}`、`DELETE /models/providers/{id}` | 更新（`{id}`可省略）或删除模型源；自定义源可编辑/删除，内置 `basalt-local` 可编辑但不可删除（`409 BUILTIN_MODEL_PROVIDER`） |
| `POST /models/providers/{id}/discover?refresh=true` | 探测 `GET {baseUrl}/models`；主地址失败时依次尝试回退地址，缓存模型能力 |
| `PUT /models/providers/{id}/model-preferences` | 部分更新单个模型的偏好：`{modelId,selected?,contextLength?,multimodal?,costStars?,performanceStars?}`；`contextLength`/`multimodal` 为 `null` 回到自动识别值，`costStars`/`performanceStars` 为 `null` 回到默认 5/5（1..10 整数），`selected` 控制是否加入聊天 |
| `GET /routing`、`PUT /routing` | 读取/部分更新内置 Auto 复杂度路由：`{enabled?,maxSimpleChars?,maxSimpleMessages?,complexIfTools?,complexIfImages?,complexKeywords?}`；返回 `builtinRouter`（配置/阈值/关键词/启用）与 `activePluginRouter`；非法/未知字段 400 `ROUTING_CONFIG_INVALID` 并保留旧配置 |
| `POST /react/runs` | 创建并异步启动最小 ReAct 运行：`{goal,provider?,model?,allowedTools?,limits?,sessionId?}`；默认锁定 `basalt-local / Qwen3.8-Flash-Next`，默认只读工具；返回 `{ok,run}` |
| `GET /react/runs?limit=50`、`GET /react/runs/{runId}` | ReAct 运行列表/详情：列表额外返回 `total`/`returned`/`limit`/`counts`（按状态全量计数）与每个运行的 `usage` 真实用量聚合（未上报轮次不按 0 计）；详情含状态、阶段、限制、轮次、工具调用、消息、草稿/最终回答、复核结论、耗时与错误 |
| `POST /react/runs/{runId}/pause`、`/resume`、`/cancel` | 安全点暂停、从 paused/interrupted 恢复、取消（幂等）；已终态运行只读返回/409，详见[ReAct 文档](react.md) |
| `POST /models/chat?provider=...` | OpenAI 兼容 chat 请求：`{model,messages,tools?,tool_choice?,stream?,routing?: "auto"|"locked",...}`；`routing=auto` 才执行内置/插件路由，省略或 `locked` 锁定手选模型；`provider` 可省略时按已发现模型匹配，额外字段除 `routing` 外全部透传。响应带 `routing` 元数据。可选归属头 `X-Aether-Task-Id`、`X-Aether-Session-Id`、`X-Aether-Feature`、`X-Aether-Caller` 只供宿主记账，不转发上游 |
| `GET /model-calls?limit=20`、`GET /model-calls/{callId}` | 最近的模型调用摘要/单次完整记录（请求、响应、usage、价格快照、归属、`routing`、错误与状态） |
| `POST /model-calls/{callId}/cancel` | 取消正在进行的模型调用 |
| `GET /chat/conversations`、`POST /chat/conversations` | 列出/创建当前单用户的服务器聊天会话摘要（标题、消息数、最后预览），不返回图片正文 |
| `GET /chat/conversations/{id}`、`DELETE /chat/conversations/{id}` | 读取（含有序消息与图片附件）或删除当前用户的会话 |
| `POST /chat/conversations/{id}/turns` | 原子追加用户消息与助手占位：`{content,attachments,model,providerId}`；模型必须已勾选“加入聊天” |
| `PATCH /chat/conversations/{id}/messages/{messageId}` | 部分更新助手消息（内容、思考、状态、callId、耗时、usage、错误等）；用户消息不可更新 |
| `GET /pricing` | 内置价目表、币种、tablePolicy 与当前 activePluginPolicy（无插件为 null） |
| `PUT /pricing` | 更新内置价目表 `{currency?,rules:[{providerId,modelPattern,promptPerMillion,completionPerMillion,note?}]}`；账本已有记录后禁止跨币种切换 |
| `GET /updates` | 更新中心状态：当前/活动/上一版本、已暂存候选、上次失败、历史与格式能力 |
| `POST /updates/upload` | multipart：`file`（.zip）、可选`sha256`、`activate=true|false`；校验→独立JVM预验→暂存/激活 |
| `POST /updates/download` | JSON `{url,sha256?,activate?}`；从GitHub/CDN下载.zip后走同一校验/预验流程 |
| `POST /updates/activate` | JSON `{version,sha256?,autoRestart?}`；激活已暂存候选（可升级/降级/重装） |
| `POST /updates/rollback` | 预验并切回上一版本，随后由supervisor重启 |

文件路径可以是相对工作根目录的路径，也可以是绝对路径。上传长度或 SHA-256 不符分别返回 `422` 和 `SIZE_MISMATCH` / `CHECKSUM_MISMATCH`；上传临时文件失败不会破坏旧文件。

Vben工作台右下角显示两段实时运行时长：**太衍已运行**（本次Spring Boot进程启动至今）和**服务器已运行/本机已运行**（当前操作系统开机至今，Linux读`/proc/stat`的`btime`，Windows取`Win32_OperatingSystem.LastBootUpTime`；取不到显示未知/隐藏）。打开页面时自动读取**一次**health，点“检查健康”才再请求一次；之后每秒只在本机用已取得的`uptimeMs`/`serverUptimeMs`加本地时钟差重新格式化显示（`setInterval(() => now = Date.now())`），**不发送HTTP请求、不轮询服务器**。

`/exec` 在 Windows 使用 `powershell.exe -NoProfile -NonInteractive -Command`，在 Linux 使用 `/bin/sh -lc`。stdout/stderr 完整写入工作根目录下 `.aether/logs/operations/<operationId>.stdout.log` / `.stderr.log`，响应只带64KiB预览（超出时头尾各半并标注截断）。超时会强制结束进程及可枚举子孙进程。相同 `Idempotency-Key` 相同请求重放返回原结果，不重复执行；同键不同请求返回 `409 IDEMPOTENCY_CONFLICT`。

### Java 插件与内置工具（0.0.1.0引入，0.0.3.0保留）

- 本版只支持受信任的 **Java 进程内 `ToolProvider`**（additive/共存追加）。插件包放 `<workRoot>/plugins/<id>/<version>/`，内含 `taiyan-plugin.json` 和 `lib/*.jar`；放进去后调用 `/plugins/refresh`，再显式 `/enable`。不重启 JVM 可热升级/降级/停用/卸载。
- 无插件时核心照常；内置工具固定提供 `system-info`、`file-read`、`file-write`、`command`，`owner=core`、不可被插件卸载或同名覆盖。
- 启用版本+配置持久化在 `<workRoot>/.aether/plugins/state.json`，工具调用记录在 `<workRoot>/.aether/tool-calls/`。插件崩溃/启动失败/清单不合法不会拖垮核心；插件同库不同版本由各自 classloader 隔离。
- 插件是受信任代码，不是沙箱；0.0.8.0 支持的槽位为 `ToolProvider`、`ModelProvider`、`PricingPolicy` 与 `ModelRouter`。本版不提供进程外/跨语言插件、UI插件、MCP等其他槽位。`ModelRouter` 为单 active 排他，仅对 `routing=auto` 的调用生效，插件异常/超时/非法目标回退内置复杂度决策；手选锁定模型不经过路由。完整清单、API、示例与操作步骤见[插件文档](plugins/README.md)和[Java 插件指南](plugins/JAVA_PLUGIN_GUIDE.md)。

### 任务 DAG 内核（0.0.2.0 引入，0.0.8.0 补齐单机产品级能力）

- 节点 `kind` 支持 `tool`（`toolName`、`arguments`、可选 `timeoutMs`）与 `delay`（`durationMs`），每个节点有稳定 `id`、可选 `title`、`dependsOn[]` 与重试策略（`maxAttempts`、`retryBackoffMs`、`retryBackoffMaxMs`、`retryUnsafe`）。提交时校验 DAG 无环、依赖存在、id 合法、依赖不重复。
- 任务状态：`created → running → succeeded | failed | blocked`，新增中间态 `canceling` 与终态 `canceled`；节点状态：`pending`（依赖满足时对外显示 `ready`）→`running`→`succeeded|failed|canceled|unknown`，并可进入 `retry_wait`。每次实际执行产生不可变 Attempt 记录。
- 引擎按 `maxParallelism` 并发启动依赖已成功的节点；所有依赖汇合后 Join 才启动。节点成功必须来自真实工具结果/等待完成，不靠自报。
- **持久化**：`<workRoot>/.aether/state.sqlite`（SQLite WAL）保存 tasks/plans/nodes/node_states/attempts/events/checkpoints；0.0.8.0 以幂等 `ALTER TABLE` 添加 `node_states.next_attempt_at` 与 `node_states.error_json`，并记录 schema migration 2。节点每次开始/终态、retry_wait、计划修订、取消、人工重开、任务终态都在同一事务更新状态、事件和检查点。
- **自动重试与退避**：`delay`/`read`/`ensure` 默认 `maxAttempts=3`，sideEffect 默认 1；显式 `retryUnsafe=true` 才允许 sideEffect 自动重试（未给上限时默认 2）。第 n 次失败后按指数退避进入持久化 `retry_wait`，到期才启动下一次 attempt；`canceled` 不自动重试。重试策略字段对 0.0.2.0 起保存的旧 spec JSON 可缺省反序列化。
- **取消**：运行中节点线程被中断；pending/retry_wait 立即 canceled；sideEffect 工具被中断记为 unknown，不自动重试。取消是协作式的，不响应中断的工具受自身超时预算约束，任务停留在 `canceling`；重复取消幂等。
- **人工重试**：任务级重开重置所有未成功节点；节点级重置所选节点及其未成功下游，且要求依赖已成功。若重置集合包含 unknown 或曾尝试过的 sideEffect 节点，必须 `confirmUnsafe=true`。Attempts/事件/检查点历史保留。
- **重启续跑与检查点**：核心启动后接手 created/running/canceling 任务。先读取最新检查点校验 task/plan/revision/节点状态并记录验证事件；缺失的 node_states 行从快照补齐；不一致时重建检查点。规范化 node_states/attempts 为主状态，旧快照不覆盖更新结果。上次停在 `running` 的 Attempt 归为 `unknown`（不冒充成功）；`delay`/`read`/`ensure` 节点重置为 pending 重试，已完成节点不重做；有副作用且无法确认的节点保持 unknown，任务置 `blocked` 等待人工处置。`retry_wait` 的到期时间在重启后继续生效。
- **运行中改图**：`POST /tasks/{taskId}/plan/revise` 每次生成新的PlanRevision；旧计划标记superseded但保留定义与Attempt历史。允许 remove/replace 当前状态仍`pending`的未执行节点，add新节点；运行中/已成功/失败/unknown节点不可remove/replace（返回409 `NODE_ALREADY_EXECUTED`；任务终态不可改409 `TASK_NOT_REVISABLE`）。新增id不能复用本任务历史id（409 `DAG_NODE_ID_REUSED`）。
- 节点调用工具时宿主传递稳定幂等键 `dag:<taskId>:<nodeId>`；`command`保持既有进程内幂等，`read`/`ensure` 工具可在恢复时安全重试。0.0.8.0 的范围是**产品级单机 DAG 内核**，仍不做模型自动生成 DAG、跨机 Worker/租约、数据流边/分区/Shuffle 或 Exactly-once 副作用，也不冒充 Spark/Flink/Tez 级分布式数据流引擎。

示例（Windows PowerShell，默认地址）：

```powershell
$body = @{
  goal = 'diamond demo'; autoStart = $true; maxParallelism = 4
  nodes = @(
    @{ id = 'left';  kind = 'delay'; durationMs = 500; dependsOn = @() },
    @{ id = 'right'; kind = 'delay'; durationMs = 500; dependsOn = @() },
    @{ id = 'join'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/join.txt'; content = 'joined' }; dependsOn = @('left','right') }
  )
} | ConvertTo-Json -Depth 12
$task = Invoke-RestMethod "$base/api/v1/tasks" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Invoke-RestMethod "$base/api/v1/tasks/$($task.taskId)" -Headers $headers
```

### 模型接入基座（0.0.4.0）

- **槽位与插件**：`plugin-api` 新增 `ModelProvider.invoke(ModelRequest, ModelStreamListener, CancellationToken)`、`ModelProviderDescriptor`、`ModelRequest`/`ModelResponse`/`ModelChoice`/`ModelToolCall`/`ModelUsage` 与流式监听器；`PluginContext.register(ModelProvider)` 与 `ToolProvider` 共用按代提交、失败回滚、禁用/卸载撤销的生命周期。插件清单 `slots` 支持 `ModelProvider`；只注册模型提供方、不注册工具的插件也可启用。路由、Anthropic 等厂商协议留给后续官方/社区插件，内核不硬编码。
- **完整 OpenAI 兼容连接器**：非流式与 SSE 流式 chat；`messages`/`tools`/`tool_choice` 保留标准 OpenAI JSON 形状（含 `image_url` 等图片 content parts）；流式 `reasoning_content`、文本增量、`tool_calls` 分片按 index/id 聚合、末尾 usage 块；请求 `options` 无字段白名单地透传（`max_tokens`、`temperature`、`reasoning_effort`、`stream_options` 等）。`stream=true` 时默认补 `stream_options.include_usage=true`（已有则尊重调用方）。`GET /models` 发现映射上下文长度、输入模态、推理档位、状态等能力元数据，未知字段保留在 metadata。
- **内置 Basalt Local 示例源**：`id=basalt-local`、`type=openai-compatible`，默认 `baseUrl=http://192.168.88.1:18080/v1`（开发机 LAN 地址，Ubuntu VM 可访问），回退 `http://127.0.0.1:18080/v1`，占位 `apiKey=basalt-local`。可用启动参数覆盖：`--aether.models.basalt.base-url=...`、`--aether.models.basalt.fallback-url=...`、`--aether.models.basalt.api-key=...`。在 Ubuntu 审核实例上不要把主地址改回 loopback；只有同一台主机才是本机。其他标准 OpenAI 兼容云源用 `POST /api/v1/models/providers` 配置，厂商专有 SK 源以后由插件提供。
- **明文配置（早期调试点）**：按发起人 0.0.4.0 期间的决定，自定义源保存在 `<workRoot>/.aether/models/providers.json`，`apiKey` 明文保存；`GET /models` 也返回明文 `apiKey` 和 `apiKeyPlaintextNotice`，便于调试，不做加密/KMS。共享机器上请限制 workRoot 权限；不要因为支持明文就把无关的真实生产密钥写入日志或公开仓库。
- **真实调用**：`POST /api/v1/models/chat` 的 body 就是标准 OpenAI chat 请求，额外 `provider` 或查询参数指定源；省略时按已配置源发现到的模型 id 自动匹配（插件提供方需显式指定名称）。非流式返回 `{ok,callId,durationMs,response,usage}`。流式（`stream:true`）返回 SSE：`start`、`text_delta`、`reasoning_delta`、`tool_call_delta`、`response`、`done`、`error` 事件，每行 `data:` 为 JSON；最终 `response` 带完整归一化响应和 usage。
- **调用留痕**：每次调用生成 `mc-...` callId，写入 `<workRoot>/.aether/model-calls/<callId>.json`，记录从 running 到 succeeded/failed/canceled 的终态、请求（含 messages/tools/options）、响应、usage、错误细节和耗时。后端在 INFO 日志写 `model.chat.request` 与 `model.chat.response`，包含模型输入文本与输出；图片 data URL 在日志/记录中替换为 `<data-url omitted sha256=... bytes=...>`，不记录 base64 本体。
- **错误归一**：上游 400/401/403/404/429/5xx 映射为 `MODEL_BAD_REQUEST`、`MODEL_AUTH_FAILED`、`MODEL_RATE_LIMITED`、`MODEL_UPSTREAM_ERROR` 等 `error.code`；details 带 `upstreamStatus`/`upstreamCode`/`upstreamType`/`upstreamParam`。超时 `MODEL_TIMEOUT`、连接失败 `MODEL_CONNECTION_FAILED`、取消 `MODEL_CANCELED`、响应无法解析 `MODEL_INVALID_RESPONSE`。错误不会伪造成功，也不会替换调用记录。

配置一个自定义源的示例（把 `example-key` 换成测试/包周期 key；本版会明文保存和返回）：

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$headers = @{ Authorization = "Bearer $($login.accessToken)" }
$provider = @{
  id = 'my-openai-compatible'; displayName = 'My OpenAI-compatible source'
  type = 'openai-compatible'; baseUrl = 'https://example.invalid/v1'; apiKey = 'example-key'
  fallbackBaseUrls = @(); timeoutMs = 300000; enabled = $true
} | ConvertTo-Json -Depth 8
Invoke-RestMethod "$base/api/v1/models/providers" -Method Post -Headers $headers -ContentType 'application/json' -Body $provider
Invoke-RestMethod "$base/api/v1/models/providers/my-openai-compatible/discover?refresh=true" -Method Post -Headers $headers
```

调用内置 Basalt Local（自动匹配模型；`reasoning_effort=none` 只是示例，按模型实际能力选择）：

```powershell
$chat = @{
  model = 'Qwen3.8-Flash-Next'
  messages = @(@{ role = 'user'; content = 'Reply with exactly: pong' })
  max_tokens = 16; temperature = 0; reasoning_effort = 'none'
} | ConvertTo-Json -Depth 8
Invoke-RestMethod "$base/api/v1/models/chat" -Method Post -Headers $headers -ContentType 'application/json' -Body $chat
```

图片输入使用标准 OpenAI 形状（示例省略读取图片的代码；不要把 base64 写进日志或提交）：

```json
{"model":"Qwen4-35B-A3B","messages":[{"role":"user","content":[{"type":"text","text":"Read the code in the image."},{"type":"image_url","image_url":{"url":"data:image/png;base64,<BASE64>"}}]}]}
```

0.0.4.0 的逐次调用 JSON 继续保留用于排障；0.0.5.0 起，provider 已解析的调用在成功/失败/取消时额外强制写入 SQLite Token 账本，不再只依赖逐次文件。0.0.6.0 新增 Auto 复杂度路由样板与 `ModelRouter` 插件槽；0.0.7.0 新增最小 ReAct API（锁定 provider/model、工具循环、预算、暂停恢复/取消、终态只读复核；默认只读工具），0.0.8.0 新增“执行观测”页（ReAct/DAG/工具/真实上下文与逐轮 usage/O0 事件/健康一屏查看与控制，见[执行观测](observability.md)），**但 Chat Lite 页面仍未接入工具/ReAct，完整运营者聊天工作台/动态 DAG 规划仍未实现**；Chat Lite（0.0.5.2 引入，0.0.6.0/0.0.7.0 延续）提供服务器历史、图片输入、安全 Markdown 与 Auto/锁定模型选择。实测两模型的能力见公开测试与项目验收记录；无图/无工具能力的上游应按其 `/models` 真实声明与错误处理，不应把示例模型的声明外推成所有上游都支持。

### Auto 复杂度路由样板与模型成本/性能星（0.0.6.0）

- **不是唯一机制**：聊天页右下角下拉框在已加入聊天的模型上方提供 **Auto · 按复杂度自动路由**；**手选具体模型即锁定**，请求不带 `routing=auto`，内置与插件路由都不运行（调用记录 `routing.status=locked`、`router=explicit:model-lock`）。用户可全程锁定一个模型来控制性能/成本，也可选择 Auto 使用内置策略或自定义 `ModelRouter` 插件。
- **模型成本/性能星**：每个模型在“编辑模型”弹窗登记两个 1–10 星滑块（成本星越高=越贵，性能星越高=越强）；**全部模型默认 5/5**，不预设哪个贵/强；API `PUT /api/v1/models/providers/{id}/model-preferences` 支持 `costStars`/`performanceStars`（1..10 整数，`null` 回默认 5），`GET /api/v1/models` 返回有效值与来源（`manual`/`default`）。星级是路由偏好，不影响 Token 计价；持久化在 `model-preferences.json`（版本 3）。
- **内置 Auto 路由**（`builtin:complexity`，零插件即生效、仅 `routing=auto` 时）：确定性启发式——有 tools → 复杂；有图片 → 复杂；文本总字符数 > `maxSimpleChars`（默认 2000）→ 复杂；消息数 > `maxSimpleMessages`（默认 6）→ 复杂；用户文本命中复杂意图关键词（默认如“分析/设计/证明/推理/重构/调试/step by step/analyze/debug”等）→ 复杂；否则简单。**简单选成本星最低的候选，复杂选性能星最高的候选**；并列依次偏好更高性能/更低成本、默认目标、候选顺序；**全 5/5 或并列时保持默认目标，不会随机改投**。同一 `basalt-local` 源里的多个模型也按此选择；候选是全部启用配置源中已拉取清单的模型（另加默认目标本身），不限制于“加入聊天”的模型。
- **配置热更新**：`GET/PUT /api/v1/routing` 读取/更新 `enabled`、`maxSimpleChars`、`maxSimpleMessages`、`complexIfTools`、`complexIfImages`、`complexKeywords`；文件 `<workRoot>/.aether/routing/router.json`。非法/未知字段返回 `400 ROUTING_CONFIG_INVALID` 并保留旧值；下一次调用生效。`{"enabled":false}` 时 Auto 保持默认目标（`routing.status=direct`、`router=builtin:single-source`）。
- **可替换插件槽**：`ModelRouter` 单 active 排他；官方参考样例 `examples/plugins/complexity-router-sample`（`taiyan.official.complexity-router` 1.0.0，`mode=normal|throw`）只读取宿主复杂度提示与候选星级，按同样规则选最便宜/最强；插件异常、1000ms 超时或非法未知目标回退**内置复杂度决策**（`routing.status=fallback`、`fallbackReason` 记插件原因、`reason` 记内置决策）。停用插件恢复内置 Auto；第二个路由插件返回 `409 MODEL_ROUTER_OCCUPIED`。插件看不到提示词/图片正文/工具参数/SK。
- **记录与归属**：`/api/v1/models/chat` 响应（非流式顶层、SSE `response`）、`GET /api/v1/model-calls/{callId}` 与 O0 `model.call.*` payload 都带 `routing`（`status` 为 `locked|direct|unchanged|routed|fallback`，含 `router`、请求/默认/最终目标、`changed`、`complexity`/`complexityReason`、`reason`、`fallbackReason`）。实际 provider/model 用于转发、INFO 日志、Token 账本、计价与 O0；聊天页助手消息收到最终响应后显示实际模型/provider。
- **边界**：自动路由只是确定性样板，不计算真实价格/速度、不解析语义难度；不重试被路由目标的上游失败（失败按既有模型错误返回并记录实际目标，避免重复计费/重复流式输出），不保存跨请求熔断/健康度状态；更复杂策略留给后续官方/社区插件。路由转到未“加入聊天”的模型属于设计约定（加入聊天只控制手动下拉框）。

### 最小 ReAct 闭环（0.0.7.0）

- **入口与锁定**：`POST /api/v1/react/runs`（`goal` 必填；`provider`/`model` 可选，默认 `basalt-local` / `Qwen3.8-Flash-Next`；`allowedTools` 可选；`limits` 可选）。一次运行内 provider/model 固定，所有模型调用都是锁定直连（`routing.status=locked`），不自动切模型、不自动改投；创建后可用 `GET /react/runs/{runId}` 轮询。默认只暴露 `ToolKind.read` 工具（`system-info`、`file-read` 等）；显式 `allowedTools` 才允许 `file-write`/`command` 等有副作用工具。
- **有界循环**：模型选择工具 → 宿主实际执行 → 观察回写 → 再决策。工具失败/超时/未知工具/坏参数作为观察继续（不编造结果）；`maxRounds`（默认 8）、`maxToolCalls`（默认 12，按尝试计，预算不足时整轮不执行任何工具）、`timeoutMs`（默认 600000，活动时间）与复核轮次/工具预算均有硬上限。模型调用失败本次运行为 `failed`，不自动重试/换模型。
- **暂停 / 恢复 / 取消 / 中断**：`pause` 在安全点（当前在途调用完成并持久化后）进入 `paused`，不打断在途调用、不计暂停期活动时间；`resume` 只接受 `paused`/`interrupted`，从持久化消息与工具记录继续，不重跑已完成模型轮、不重放已完成工具；`cancel` 请求中断当前调用并停止后续步骤（终态 `canceled`）。进程重启会把 nonterminal 运行标 `interrupted`；崩溃时 `running` 工具标 `unknown` 并补观察，不会自动重试。
- **终态复核**：act 给出草稿后，用同一锁定模型进入复核阶段；复核只暴露只读工具，并被要求重新观察环境后输出唯一 JSON：`{"verdict":"pass",...}` 或 `{"verdict":"revise","finalAnswer":"...",...}`。`pass` 接受草稿；`revise` 必须给出完整修订答案；无效 JSON/未按要求重新只读复核超过预算则 `failed`（`REVIEW_INVALID` / `REVIEW_RECHECK_REQUIRED`），**未复核草稿不会标为最终完成**。
- **记录与归因**：每轮模型调用进入 `/api/v1/model-calls/{callId}`、Token 账本（`feature=react`、`taskId=runId`）与 O0 `model.call.*`；工具调用进入既有工具记录与 O0 `tool.call.*`；ReAct 自身写 `react.run.*`。运行持久化在 `<workRoot>/.aether/react/runs/<runId>.json`。完整字段、默认值、错误码与示例见[最小 ReAct 闭环](react.md)。

### 执行观测页（0.0.8.0）

- **入口**：登录后打开 `/#/observability`（“执行观测”菜单）。页面只读展示既有事实；ReAct 详情中的暂停/恢复/取消按钮直接调用现有运行 API。
- **视图**：顶层 KPI（执行总数、模型 Token、工具调用、O0 事件）与数据水位/采集边界；运行总览合并 ReAct 与 DAG，可按类型/状态/目标/ID/模型/复核结论筛选；工具调用分页支持状态/工具名/任务 ID 精确筛选，摘要列表→详情；O0 事件与健康分页支持最新优先、payload 展开、摄取失败与已知缺口。
- **ReAct 详情**：预算条、真实 usage 聚合、最终回答（安全 Markdown）与终态复核、Act/Review 时间线、暂停/恢复/取消；上下文分页按角色展示持久化消息与字符构成、逐轮实际上报 usage，并明确标注逐消息 token 未采集、字符数不是 token、消息不是逐轮完整 prompt 快照。
- **DAG 详情**：真实 DAG Graph（节点框/有向箭头、Stage 分层与逐层进度、1:1/1:N/N:1/N:N 关系计数、多子图标注、跨层边虚拟中转、边缘多端口、缩放/拖拽/适应）、节点明细（尝试/自动上限）、Attempts、检查点、重试/并发指标、任务工具调用与 O0 事件；提供取消、任务级/节点级重试及副作用二次确认，但不在页面改图或删除任务。
- **边界**：工具摘要列表不含完整输出；O0 不回填历史；本页不是 Prompt Manifest、Worker/租约或完整 DAG 运营台。详细说明见[执行观测](observability.md)。

### Chat Lite 体验预览（0.0.5.2 引入，0.0.6.0 延续）

- **聊天页（`/#/chat`）**：Vben 新增“聊天”入口，支持多轮文字/图片对话、SSE 流式输出、停止生成、新建/切换/删除会话、**服务器 SQLite 历史**、Token 用量/耗时显示和输入区右下角模型选择。用户消息头像在右，AI 响应头像在左。每轮把之前已完成的用户/AI 消息对放进 `messages` 再发送；没有工具调用、ReAct、DAG 编排（ReAct 运行可在“执行观测”页查看与控制），没有长期记忆或摘要式上下文压缩。历史存于 `<workRoot>/.aether/chat/chat.sqlite`，按 `user_id` 隔离（开源版当前只有 `AetherEvolve` 一个用户）；浏览器 localStorage 只保留模型键和活动会话 ID 等界面偏好，不再保存聊天内容或图片。
- **图片输入**：输入框支持 Ctrl+V 粘贴、拖拽到聊天区或“图片”按钮多选，单条最多 6 张 PNG/JPEG/WebP/GIF，可预览和移除；大图在浏览器内缩放/转 JPEG。发送时以 OpenAI `content` parts 发送 `image_url` data URL；图片随用户消息保存在服务器，模型调用记录仍对 data URL 脱敏。模型需自动识别或手动勾选“支持图片输入”。
- **Markdown 回复**：正文用安全的 Markdown → Vue VNode 渲染（不调用 `v-html`、无新增前端依赖），支持标题、粗体/斜体/删除线、行内与围栏代码、引用、列表、表格和安全链接/HTTP(S) 图片；原始 HTML 按字面显示，脚本不执行。
- **模型页（`/#/models`）**：用户可添加/编辑/删除自定义 OpenAI 兼容模型源（ID、显示名、Base URL、SK、回退地址、超时、启用）；内置 `basalt-local` 作为样板**可编辑但不可删除**，修改 SK、IP/端口和回退地址不需要改代码。点击“拉取模型清单”调用 `GET {baseUrl}/models` 后，新模型**默认不加入聊天**，用户需逐个勾选“加入聊天”；聊天页手动下拉框只显示已勾选的模型（Auto 可将其他已发现模型作为路由目标）。自动识别上下文长度与输入模态继续保留。
- **输入上下文与输出**：模型列表只保留紧凑摘要和“编辑模型”按钮；点击后打开弹窗，在弹窗内用**输入框 + 滑块**设置输入上下文、勾选图片输入、并登记成本/性能星。输入框支持 `256K`、`1M` 等简写或精确 token 数（留空=Auto，K=1024），滑块手动范围 `128K`–`2M`（拖动按 1K 微调），提供 `128K`/`256K`/`512K`/`1M`/`Auto` 预设，滑块与输入框双向同步。页面**不设置输出长度**，聊天请求也不写 `max_tokens`，避免异常截断。该输入上限用于发前裁剪：超过预算时从最早已完成的用户/助手消息对开始省略，当前消息不裁，服务器仍保留完整历史并显示省略提示；这是近似 token 预算，不是摘要式压缩。
- **明文 SK**：按早期版本策略，模型源 SK 在配置、保存、API 返回和页面中均为明文；企业版前不做隐藏/加密/KMS。只应使用测试/一次性/包周期 key。
- **持久化**：模型源在 `<workRoot>/.aether/models/providers.json`（含内置源覆盖）；拉取结果缓存在 `catalog.json`；选择、上下文、多模态与成本/性能星偏好在 `model-preferences.json`（版本 3，旧文件无星级按默认 5/5）。编辑源不会清空已选模型、能力偏好与星级，删除自定义源会清理其缓存与偏好；旧版预览已发现模型首次启动迁移为已选，新拉取模型默认未选。
- **聊天归因**：聊天请求带 `X-Aether-Session-Id`（服务器会话 ID）、`X-Aether-Feature: chat`、`X-Aether-Caller: vben-chat`，继续写入现有 Token 账本与 O0 `model.call.*` 事件。详细页面/API 说明见[聊天与模型源](chat-and-models.md)。
- **边界**：多模态只支持随消息发送图片 data URL（不含音视频/任意文件）；图片以 base64 存 SQLite，尚无独立附件存储；历史与图片按当前单用户保存，多用户 RBAC/SSO 尚未实现；模型源探测失败在页面报错，不伪造模型清单；没有摘要式长期记忆或多轮压缩。

### 极简 Token 记录与计价策略（0.0.5.0）

- **核心强制账本**：`<workRoot>/.aether/state.sqlite`（WAL）新增 `token_usage` 表（`schema_migrations.version=2`）。只要调用已解析到 provider，成功、失败、取消都写一行；provider 不存在或请求参数校验失败发生在解析之前，仍保留逐次调用 JSON，但不写入 Token 账本。`call_id` 是主键，`INSERT OR IGNORE` 保证重试/重放不重复计数。0.0.5.0 **不会自动导入**0.0.4.0 的逐次 JSON 文件。
- **未知不造假**：`prompt_tokens`/`completion_tokens`/`total_tokens`/`cached_prompt_tokens`/`reasoning_tokens` 可空；usage 缺失时保持 NULL，分析 API 返回 `null` 并计入 `usageUnknownRequests`。`total_tokens` 只有在服务方给出或输入+输出齐全时才填充。
- **归属维度**：账本记录 providerId/providerSource/model、feature、taskId、sessionId、caller、stream、status、errorCode、耗时、价格快照与 recordOrigin。`X-Aether-Feature` 缺省 `model-chat`，`X-Aether-Caller` 缺省 `AetherEvolve`，未提供的任务/会话保持 NULL；这些头不进入上游请求。分析 API 可按 providerId/model/taskId/sessionId/feature/caller 精确过滤。
- **计价策略槽**：`PluginContext.register(PricingPolicy)` 注册 `descriptor()` + `quote(PricingRequest)`；插件清单 `slots` 支持 `PricingPolicy`。全宿主同一时刻只允许一个 active 计价插件，第二个占用者以 `PRICING_POLICY_OCCUPIED` 拒绝，原策略保持；停用/卸载/失败回滚后恢复内置价目表。插件异常、1500ms 超时、非法/负成本、币种不符都回退内置且不抛出给模型调用。
- **内置价目表保底**：`<workRoot>/.aether/pricing/price-table.json` 持久化；默认 `currency=USD`，只有一条 `basalt-local` + `modelPattern="*"` 的 0 价规则（不写死任何模型名），未匹配的模型为 `unpriced`。规则按顺序匹配，providerId/modelPattern 支持 `*`。每次调用把当时的价格、策略来源、币种、fallback 与 note 一起写入账本；后续改价不回写历史。已有账本记录后，本版拒绝切换币种（`PRICING_CURRENCY_LOCKED`）。
- **分析 API**：`GET /api/v1/observability/tokens` 的 `granularity` 支持 `minute/hour/day/week/month/year/total`，默认 limit 分别为 60/24/30/12/12/5/1；总是生成连续空桶。返回 `summary`、`buckets[]`、动态 `models[]` 序列（requests/promptTokens/completionTokens/totalTokens/estimatedCost，与桶按索引对齐）、`byModel/byTask/bySession/byFeature/byCaller`、`pricing`；同一模型名跨来源时标注自动追加 providerId。聚合在每次请求时从 SQLite 重算，不在内存维护事实来源；时区默认系统时区，可用 `--aether.tokens.time-zone=Asia/Shanghai` 固定。
- **分析页图表**：Vben“概览→分析页”保留 CPU/内存/磁盘/IO 主机观测，同时用 ECharts 展示模型趋势、模型占比环图、输入/输出构成、KPI 与动态明细表；支持七种粒度、指标切换与自动刷新。模型名、图例、颜色序列与表格行完全来自 API，不硬编码模型清单；未定价/用量未知明确标注。
- **参考插件**：[`examples/plugins/pricing-sample`](../examples/plugins/pricing-sample/README.md) 只注册一个 `flat-pricing` `PricingPolicy`，支持 flat per-million 价格与故意 `throw` 的故障演示；构建脚本使用 `aether-0.0.8.0-plugin-api-0.1.jar`。

### 统一执行观测地基（O0，0.0.5.1 引入，0.0.6.0 延续）

- **契约**：新增 `schemaVersion=1` 事件信封、确定性 `eventId`、本地 `localSeq`、occurredAt/recordedAt、source/actor、session/task/planId/planRevision/node/attempt/callId/toolCallId、correlationId/causationId 与小型 payload/摘要/引用；缺失字段保持 `null`，API 逐项返回 `linkage=linked|unlinked` 与 `unlinkedFields[]`。
- **真实链路**：DAG Attempt 开始/终态、工具调用开始/终态均发出事件；工具执行上下文由 DAG 传入，并写入工具调用 JSON（task/plan/planRevision/node/attempt/session/correlation/causation）作为兼容附加字段。模型调用在 provider 解析成功后发出开始/终态事件，覆盖 `callId` 与归属 `sessionId/taskId`。模型事件不复制 usage/价格，Token 账本/计价与分析页口径不变。
- **存储**：`<workRoot>/.aether/state.sqlite` 追加 `execution_events` 表（schema 迁移 version=3），不改 DAG v1/Token v2 表；事件只追加，`event_id` 唯一，`INSERT OR IGNORE` 幂等；索引覆盖 task/session/type/correlation/toolCallId/callId。
- **只读 API**：`GET /api/v1/execution/events`（过滤+游标分页）、`/timeline`（每次从事件重建，started 无 terminal → `unknown/terminal_missing`）、`/health`（契约/schema/事件书写失败缺口）。均为 GET，沿用 Bearer 鉴权；0.0.8.0 新增只读“执行观测”页消费这些事件/健康接口（事件支持最新优先读取），Prompt Manifest/Worker/租约与完整运营台仍属于后续 O1–O5。
- **写入失败与脱敏**：事件 best-effort 写入，失败只记 WARN `execution.event.write_failed` 与 `<workRoot>/.aether/execution/ingest-failures.jsonl`，不改变模型/工具/DAG 结果；事件与失败日志不复制提示词正文、工具 arguments/output、SK 或 Authorization。模型源 `apiKey` 仍按当前明文调试策略配置/返回。
- **已知缺口**：0.0.5.0 之前的 token/model/tool/DAG 历史不自动回填；DAG 任务暂无 sessionId 事实（显示 unlinked），模型调用带归属头时真实覆盖；provider 解析前模型失败不产生 model 事件；上下文/Worker/完整 DAG 运营台/集群/审计导出未做。详细契约见[执行观测地基](execution-observability.md)。

### 版本化自更新与节点可观测（0.0.3.0，0.0.6.0延续）

- **Vben 菜单**：概览→分析页/工作台；系统→更新中心；项目→太衍（文档-太衍、Github-太衍）、Vben（文档-Vben、Github-Vben、**关于-Vben**、主题预览等）；关于-太衍(AetherEvolve)。演示→Ant Design Vue 已从菜单隐藏（`hideInMenu`）；旧 `views/dashboard/analytics` 模板数据已替换为真实服务器可观测页。
- **分析页**：默认轻量模式每5秒（可切Pro 1秒）请求`/api/v1/observability/overview`；CPU/内存/磁盘占用、磁盘读/写速率、网络接收/发送速率来自真实主机采样；Windows用系统性能计数器、Linux读`/proc/diskstats`与`/proc/net/dev`。首次采样或系统权限不可用时I/O速率显示`--`，不伪造。0.0.5.0 起 Token 区域改为从 `/api/v1/observability/tokens` 读取 SQLite 真实账本并用 ECharts 展示，不再显示“后续接入”占位。
- **更新中心**（`系统→更新中心`）：除手工输入 `.zip` 的 http(s) URL / 本地上传外，还提供 **GitHub Release 自动发现**：“检测最新版”会读取官方 Releases，列出自带编译zip的版本供下拉选择（选中自动填入URL/可用SHA-256并可下载安装）；仅更新说明+源码的轻量Release单独列出为可跳转链接，不冒充可安装编译包。可用“打开 Releases 页面”兜底，GitHub API不可达/额度用尽时仍可手工URL或CDN。可选填Release `SHA256SUMS`中的整体期望SHA-256。默认通过预验后自动切换并重启；也可取消“立即切换”只暂存，再在已暂存列表激活。
- **更新包规范**：完整规则见[发布包与自更新规范](releases/RELEASE_STANDARD.md)。新包顶层 `aether-evolve-X.Y.Z.A/`，推荐含 `aether-release.json`（schemaVersion1）及`lib/aether-X.Y.Z.A.jar`；旧v0.0.0.0/v0.0.1/v0.0.2 zip布局作为legacy core兼容，可被识别/预验。插件库包`kind:"plugin"|"plugin-library"`规范已预埋，0.0.3.0只校验并以501明确提示尚未启用。
- **更新过程**：整体SHA/清单/路径/大小验证 → 独立JVM临时端口/临时workRoot预验health+version → 预验通过才原子写`<updateRoot>/state.properties`（`active`/`previous`）→ supervisor收到退出码75后拉起新版本。新版本启动失败/超时/健康版本不符，supervisor自动切回`previous`并拉起旧版，已在0.0.3.0端到端验证（升级、重启、手动回退、URL升级、显式降级、启动失败自动回滚）。没有supervisor直接`java -jar`时只写指针并提示需手工重启。
- **路径/限额**：默认更新根`<workRoot>/.aether/updates`，可用`--aether.update.root=...`配置；zip≤180MiB，jar≤160MiB，只支持`.zip`自更新（`.tar.gz`仍为人工便携包）。URL仅允许http/https、拒绝userinfo、超时/非2xx/截断/清单或jar SHA不符都不切换活动版本。
- **启动器**：新版发行包`bin/aether-evolve*`改为启动`lib/aether-0.0.8.0-supervisor.jar`（附在fat jar旁边的独立tiny jar，不替代fat jar）；supervisor进程只做版本指针、启动子JVM、health/version确认与自动回退，不处理业务请求。生产系统服务应指向启动脚本/该supervisor，才能获得自动重启/回退；直接`java -jar aether-0.0.8.0.jar`仍可运行核心，但无自动重启。

## 5. 验证

### 自动测试

```powershell
mvn -B -o test
```

预期 **80 tests, 0 failures/errors**。0.0.8.0 执行观测新增：`ReActHostIntegrationTest` 增加运行列表 usage 聚合/状态计数（累计 14 项），`PluginHostIntegrationTest` 增加工具调用摘要/筛选/无 output 断言（累计 12 项），`ExecutionObservabilityIntegrationTest` 增加最新优先分页与非法 order 拒绝（累计 4 项）；其余为累计回归。0.0.7.0 新增 `ReActHostIntegrationTest`（13 项）：锁定模型多步工具循环与终态只读复核、工具失败/坏参数/未知工具形成观察、真实副作用工具只执行一次（暂停恢复不重放已完成模型轮/工具、暂停不计活动超时）、取消阻断待执行副作用、轮次/工具预算、复核强制只读重检/修订/无效 JSON、活动超时、请求校验与冲突、进程重启恢复将 running 工具标记 unknown 且不重放；并验证调用记录/Token 账本/O0 按 `feature=react`、`taskId=runId` 归因。0.0.6.0 新增 `RoutingHostIntegrationTest`（9 项）：锁定模型绕过内置/插件路由、单源内按成本/性能星 Auto 路由、默认全 5/5 且并列不随机、复杂度工具/图片/字符/消息/关键词信号与 `/api/v1/routing` 热更新/校验、星级编辑/清除/持久化与模型 API 迁移、插件替换内置/单 active 占用、插件 throw/超时/非法/空决策回退内置复杂度决策、流式与记录（调用记录/账本/O0/无提示词泄漏）、内置禁用时 Auto 直连；`ModelApiIntegrationTest` 补充星级默认 5/5、保存/清除与旧偏好迁移。0.0.5.2 第二轮已补充内置源编辑/不可删、模型选择默认关闭/部分更新持久化与旧数据迁移，并新增 `ChatApiIntegrationTest` 覆盖服务器历史/图片、按用户隔离、助手更新、拒绝未选模型/非法图片、删除与中断恢复。`src/test/` 里的 JUnit 集成测试会启动随机端口、隔离临时工作根目录，真实走 HTTP 登录、鉴权、文件上传/下载/SHA-256 拒绝、命令执行、幂等重放、超时强杀和日志保存；还测试插件清单校验、启用与热配置、热升级回退、多插件共存与冲突、依赖失败、在途取消/超时记录、`ModelProvider` 单槽插件启用/调用/撤销/强制记账、`PricingPolicy` 单 active 占用/停用回退/热配置/throw/超时/币种不符故障回退以及同库不同版本类加载隔离；DAG并行菱形汇合/运行中改图/已执行节点保护/缺工具失败隔离；SQLite 账本关闭重开持久化、重复 callId 幂等、七种粒度连续桶/空桶、未知 usage 与过滤、同模型跨来源自动消歧；价目表默认值/匹配/校验/币种锁定/持久化以及改价不改写历史快照；模型调用失败与流式取消均落账为诚实失败/取消且不伪造 token；O0 新增 execution_events schema v3/重开/重复事件幂等/写入失败日志，以及真实 DAG→Attempt→工具→结果、模型 callId/sessionId、unlinked、started 无终态 unknown、游标分页测试；更新包清单/legacy布局/坏哈希/路径穿越/插件预埋检查；0.0.4新增 OpenAI 连接器（发现/视觉/工具/SSE/usage/401归一）与模型 API 集成（明文配置、调用记录、视觉 data URL 脱敏、插件 ModelProvider 命名冲突、归因头/强制记账/分析 API）。Windows 与 Linux 使用各自系统 shell，测试脚本在运行时分平台；`examples/plugins/` 有可实际编译的 `ToolProvider`、`PricingPolicy` 与 `ModelRouter`（`complexity-router-sample`）示例。

### 打包产物 HTTP 冒烟

先打包好 `target/aether-0.0.8.0.jar`，然后：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.8.0\http-smoke.ps1
```

脚本会自己启动该 jar（随机本地端口、临时工作根目录），执行 HTTP 检查并在结束时停止进程、清理临时文件。退出码0表示全部通过。

Auto 复杂度路由与官方 `complexity-router` 示例插件冒烟（真实 jar + 临时 OpenAI 兼容 stub，验证默认全 5/5、锁定模型、Auto 按成本/性能星选最便宜/最强、官方插件启用/替换与 `mode=throw` 回退内置决策、单 active 占用）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\complexity-router-sample\build.ps1
python -X utf8 tests\v0.0.8.0\routing-smoke.py
```

DAG 专项冒烟（菱形并行、运行中改图、杀JVM重启续跑且已确认副作用不重复）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.8.0\dag-smoke.ps1
```

执行观测 O0 真实重启冒烟（启动真实 jar、跑真实 DAG→Attempt→工具链、停止并重启同一 workRoot 后核对事件/时间线）：

```powershell
python -X utf8 tests\v0.0.8.0\execution-restart-smoke.py
```

自更新端到端冒烟（Python3.9+；真实supervisor、legacy兼容、坏包拒绝、升级/回退/URL/降级/启动失败自动回滚）：

```powershell
python -X utf8 tests\v0.0.8.0\update-smoke.py
```

### Vben 浏览器烟测

确保 `web/node_modules` 已安装，服务已启动（例如 `http://127.0.0.1:8080`）：

```powershell
pnpm --dir web exec playwright install chromium
node tests\v0.0.8.0\ui-smoke.cjs http://127.0.0.1:8080
```

如果使用本机 Chrome，可设置环境变量 `AETHER_BROWSER_PATH` 指向 `chrome.exe`。脚本会用真实 Chromium 登录、验证新版菜单层级/演示项隐藏、About完整依赖、真实可观测面板、更新中心控件、健康、上传文件、执行默认脚本、下载并比较内容，最后退出0。可选第三参数为整页截图输出路径。

0.0.6.0 模型配置页与聊天页的自包含 UI 回归（脚本自行启动本机临时 OpenAI 兼容 stub，不依赖真实模型）：

```powershell
node tests\v0.0.8.0\models-ui-smoke.cjs http://127.0.0.1:8080
node tests\v0.0.8.0\chat-ui-smoke.cjs http://127.0.0.1:8080
```

前者验证通过 UI 添加模型源、拉取模型、自动识别上下文/多模态、内置 Basalt 可编辑不可删、拉取后不自动加入、紧凑模型行、编辑模型弹窗、滑块与输入框同步、128K 最小值与预设、`300K` 简写、低于 128K 拒绝、保存/刷新持久化、恢复自动、编辑源保留选择与偏好、删除自定义源，以及 **成本/性能星默认 5/5、拖动保存、刷新持久化与清除回默认值**；后者验证多轮上下文、流式输出、停止生成、模型切换、头像左右布局、右下角模型选择器（**Auto 默认选项与手选模型锁定**）、服务器历史（清空本地聊天状态仍恢复）、安全 Markdown、粘贴/拖拽多图和多图消息发送、输入上限裁剪而服务器保留完整历史。详见 [0.0.7.0 公开验收测试](../tests/v0.0.8.0/README.md)。

0.0.8.0 执行观测页的自包含 Chrome 回归（脚本自行准备临时 OpenAI 兼容 stub、真实 ReAct/DAG 数据与工具调用；不依赖真实模型）：

```powershell
node tests\v0.0.8.0\observability-ui-smoke.cjs http://127.0.0.1:8080
```

脚本会用真实 Chromium 登录，核对执行观测页的 KPI/数据水位、运行总览筛选、ReAct 详情（预算、复核、时间线、上下文与 O0 事件）、DAG 详情、工具列表/筛选/详情以及空数据边界提示。详见 [0.0.8.0 公开验收测试](../tests/v0.0.8.0/README.md)。

### ReAct 验收

ReAct 的详细 API、限制、暂停/恢复/取消与终态复核语义见[最小 ReAct 闭环](react.md)。自动测试命令 `mvn -B -o test` 已包含 `ReActHostIntegrationTest`；真实 Basalt（锁定 `Qwen3.8-Flash-Next`）验收走 `POST /api/v1/react/runs`，期望 `status=completed`、每轮 `routing.status=locked`、`toolCalls` 含真实 `system-info` 读数、`review.status=passed|revised`，并可在 `/api/v1/observability/tokens?feature=react&taskId=<runId>` 与 `/api/v1/execution/events?taskId=<runId>` 核对模型/工具/运行事件。

### 手工 cURL / PowerShell

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$headers = @{ Authorization = "Bearer $($login.accessToken)" }
Invoke-RestMethod "$base/api/v1/version" -Headers $headers
```

## 6. 当前边界与安全限制

- 这是 **0.0.8.0 早期开发版**：单管理员、内存 Bearer token、无完整 RBAC/SSO、无持久会话、无 TLS、无速率限制或多租户隔离。模型源 API key 按发起人当前调试策略**明文**保存/返回，不做隐藏/加密/KMS；企业版才做 SK 隐藏与加密。请限制 workRoot 访问；`/api/v1/models` 会回显明文 key。聊天历史及图片 data URL 也以明文保存在 `<workRoot>/.aether/chat/chat.sqlite`，需与模型源配置和日志同级保护。
- `/files` 可读写该进程有权限的任意路径；`/exec` 可执行任意命令/脚本，这是“接管服务器”的能力本身。**只能绑定 `127.0.0.1` 或可信内网**，绝不要把默认示例账号直接暴露到公网；默认密码仅用于开源样板演示，接入真实环境前必须替换。
- 日志按设计保存完整命令、输出与文件操作信息，可能含敏感内容，应限制工作目录和日志访问权限。
- 0.0.8.0 提供“执行观测”页查看/控制 ReAct 运行，但不是聊天工具卡片；Chat Lite 页面仍未接入工具/ReAct；默认只读工具，副作用工具需显式 `allowedTools`；复核只用只读工具；没有动态 DAG 规划/改图、长期记忆、上下文压缩或模型自动重试。Auto 路由仍是确定性复杂度/星级样板：没有学习型路由、成本/速度实时权重、健康度探测或跨请求熔断；不重试被路由目标的上游失败，不向路由插件传递提示词/图片正文/工具参数/SK。完整运营者聊天工作台、递归式自进化、自主改代码、集群或 MCP 等仍未实现；插件宿主只支持 Java 进程内 `ToolProvider`、`ModelProvider`、`PricingPolicy` 与 `ModelRouter`，UI 等其他槽位和跨语言插件不在本版。开源版聊天历史按 `user_id` 列隔离但只有单用户，多用户 RBAC 尚未实现。DAG检查点是尽力保存的恢复辅助，不代表外部世界状态绝对一致；Token 账本与价目表在 SQLite/定价文件中持久化，单币种且不自动导入 0.0.4 逐次 JSON。0.0.8.0 提供基于持久化消息的上下文查看与观测页；O0 历史记录不回填；Prompt Manifest/逐轮完整 prompt 快照、Worker/租约、完整 DAG 运营台、集群与审计导出未实现。
- Vben 管理台修改自 Vben Admin v5.7.0（MIT）。其版权与许可声明保留在源码、`licenses/MIT-Vben.txt`、`THIRD_PARTY_NOTICES.md` 和发行 jar 内。
