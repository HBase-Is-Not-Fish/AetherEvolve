# 执行观测（0.0.8.0）

> 适用核心：`0.0.8.0` ｜ 入口：登录后打开 `/#/observability`（左侧菜单“执行观测”）｜ 许可：Apache License 2.0

本版新增面向用户的**执行观测页**。目标不是再做一个“Token 图表”，而是让你从一次执行的目标开始，沿着真实的持久化主键看到：它属于 ReAct 还是 DAG、是否仍在运行、预算用了多少、模型是否锁定、工具是否真的进入宿主、复核结论是什么、模型实际看到的持久化消息、O0 事件是否写入，以及数据本身是否健康。

本页只展示服务端已有事实：ReAct 运行文件、DAG 任务视图、工具调用记录、SQLite Token 账本、O0 事件与健康。没有采集的字段明确写“未采集/未上报/未读取”，不会补成 0。页面之外的 API 读写语义保持不变。

## 1. 页面一屏有什么

入口“执行观测”默认显示“运行总览”，顶部固定三条信息带：

- **KPI**：执行总数（ReAct / DAG 拆分）、模型 Token（请求数、估算成本、ReAct 占比）、工具调用（成功与异常）、O0 事件（事件数、最新 `localSeq`、schema 版本）。
- **数据水位**：O0 是否就绪、Token 账本是否可用、活跃与需关注执行数、最后刷新时间。
- **采集边界**：逐消息 token 未采集；O0 不回填历史；成本只按已定价请求估算，未定价不显示为 0。

下面三个分页：

| 分页 | 内容 |
|---|---|
| 运行总览 | 合并 ReAct 运行与 DAG 任务；可按类型、状态、目标/ID/模型/复核结论筛选；单击任一行打开只读详情抽屉。 |
| 工具调用 | 服务端按状态/工具名/任务 ID 筛选的调用摘要；点“详情”查看参数、输出、错误与对应 O0 事件。 |
| O0 事件与健康 | O0 事件总量/水位/schema/摄取失败/已知缺口，以及最新优先的事件列表；payload 可逐条展开。 |

右上角可切换自动刷新（关闭 / 5 秒 / 10 秒 / 30 秒）或立即刷新。自动刷新时浏览器隐藏页不请求；详情抽屉开启时会跟随刷新，但不会重置你当前打开的分页。某个数据源失败时，该块显示失败原因，其他块继续展示已成功读取的事实。

## 2. ReAct 运行详情

点击 ReAct 行打开详情，标题区显示目标、当前状态、阶段、复核结论与 `runId`。以下内容来自 `/api/v1/react/runs/{runId}`：

### 2.1 预算与真实用量

- **Act 模型轮次**：`roundCount / limits.maxRounds`。
- **Act 工具尝试**：`toolCallCount / limits.maxToolCalls`。预算不足时整轮记 `not_executed`，不会执行半个副作用。
- **活动耗时**：`elapsedMs / limits.timeoutMs`。暂停期间不计活动超时。
- **Review 轮次/工具尝试**：`review.roundCount / maxReviewRounds`、`review.toolCallCount / maxReviewToolCalls`。
- **真实用量**：所有 Act 与 Review 轮次模型/上游上报的 `usage` 合计（prompt / completion / total / cached / reasoning）。未上报的轮次显示“用量未上报”，不计作 0。
- 达到上限时预算条会变色；实际停止原因与 `error` 原文显示在“执行详情”顶部。

### 2.2 最终回答与终态复核

- “最终回答”使用与 Chat Lite 相同的**无 `v-html` 安全 Markdown** 渲染，并标注来源（Act 草稿已复核 / Review 修订）。
- 没有最终回答时明确显示当前状态、停止原因，不把草稿伪装成完成结果。
- “终态复核”显示 `review.status`、`verdict`、`reason`、`recheckPossible`、可用只读工具与复核计数。若复核失败或没有复核，不会显示为已完成。
- 若草稿与最终回答不同，可展开“复核前草稿回答”对照。

### 2.3 Act / Review 时间线

每轮一张卡片，展示：

- 阶段、轮次、轮次状态、耗时、`callId`；
- `routing`（锁定调用显示 `locked · 显式模型锁定`；未锁定/其他状态按原值显示）、provider/model 与实际模型（若不同会额外标注）；
- 该轮实际 usage；`usage=null` 显示“用量未上报”；
- 模型的 reasoning（可展开）、中间文本回答、轮次错误；
- 每次**工具尝试**：工具名、状态、是否真正进入工具宿主（`invoked`）、`idempotencyKey`、耗时、开始/结束时间、工具调用 ID、O0 事件 ID、参数、观察（回写给模型的文本，标出是否截断）、错误、原始输出。

`not_executed`、`rejected` 等未真正执行的尝试仍会出现在时间线中，因为它们发生了；它们不会出现在工具调用的唯一记录与工具调用列表中。暂停后的 pending 工具恢复才执行；进程退出时仍在 `running` 的工具标 `unknown`，不会自动重试。

### 2.4 暂停、恢复、取消

详情标题下方提供控制按钮，直接调用现有 ReAct API：

- **暂停（安全点）**：仅在运行中可用；当前在途模型/工具结束后到安全点，进入 `paused`。按钮请求后状态可能短暂为 `pausing`，页面会提示并在后台刷新直至稳定。
- **恢复**：仅 `paused` / `interrupted`（或接口标记 `resumable`）可用；继续使用剩余预算，已完成的模型轮次与工具不重跑/不重放。
- **取消**：非终态运行可用；不再开始后续步骤。在途调用可能留下最后一个已发生事实；取消是幂等的。
- 已终态运行不再显示控制按钮，只能查看事实。

按钮不会强迫中断在途调用；它们是请求，最终状态以服务端运行记录为准。控制失败时显示错误原文，不更改本地乐观状态来伪装成功。

## 3. 上下文浏览器

“上下文”分页把 ReAct 持久化的 `messages` 与 Review 的 `messages` 分开浏览，支持 Act / Review 切换和按角色过滤（system / user / assistant / tool）。

- **消息构成**：每个角色的消息数、内容字符数、占比条。
- **持久化消息**：按原始顺序展示角色、name、`tool_call_id`、内容预览与字符数；展开后可看完整 content（安全 Markdown）与 `tool_calls` 原始结构。
- **逐轮实际上报 usage**：按阶段逐轮列出 provider/model、路由状态、prompt / completion / total / cached / reasoning；某轮缺失时明确写“用量未上报”。
- 每轮实际 usage 会在 Act / Review 切换时重新聚合，不混在一起。

**边界必须说清**：

1. 逐消息 token 数没有采集——模型/上游只上报每轮 usage 合计；这里的字符数是持久化 `content` / `tool_calls` 文本长度，不含协议元数据，**不是 token 数**。
2. 消息列表是运行结束时的持久化内容，不是每一轮请求的逐字节 prompt 快照；没有记录每轮完整 prompt manifest。
3. Review 阶段的 system prompt 与工具定义也不作为逐消息 token 统计呈现。

## 4. DAG 任务详情

点击 DAG 行打开“DAG Graph”“工具调用”“O0 事件”三个分页：

- **DAG Graph（核心视图）**：按当前计划的 `dependsOn` 关系绘制真正的节点框 + 有向箭头图，而不是把节点表叫作 Graph：
  - 分层拓扑布局：依赖在左、下游在右；每层显示 `Stage 0..N` 纵向分层带、节点数与每层成功/运行/重试等待/异常进度。单节点也如实显示为一个框且不伪造依赖边。
  - 关系类型：同时支持 `1:1` 链、`1:N` 扇出、`N:1` 汇合、`N:N` 交叉和孤立节点；页面显示每类节点计数，选中节点显示其关系类型、直接入/出边数以及传递祖先/后代数。
  - 多 Stage 与跨层边：跨越多层的边在中间 Stage 插入虚拟中转点布线，不会用一条直线穿过中间节点框；`intake -> release` 这类跳过层的控制依赖会沿中转点逐段到达目标。
  - 多子图：按只读依赖边计算连通分量并着色/标注（子图 A、B…；无任何边的节点标为独立节点）；每个分量在每层内保持连续块，不把多个子图混成一张难以分辨的网。
  - 交叉与端口：同层采用重心法多次扫描减少边交叉；同一节点的多条出边/入边分散到右/左边缘的不同锚点，扇出与汇合不再叠成一条线。
  - 节点框：显示标题、节点 ID、状态（颜色 + 色条 + StatusPill）、kind、工具名、耗时；发生过重试的节点显示 `尝试 N`。节点很多时图可缩放/平移，不挤成不可读的小字。
  - 有向边：从依赖节点的右边缘连到下游节点的左边缘，带箭头；边表示**控制依赖**（下游等依赖 `succeeded`），不是数据流/Shuffle 管道，本版不携带数据分区或数据边指标。
- 交互：适应宽度、缩小/放大（Ctrl/⌘ + 滚轮亦可）、拖拽空白区域平移、点击节点高亮其入边/出边并显示选中摘要（子图、关系类型、依赖/下游数、传递祖先/后代数、耗时、超时预算、尝试/自动上限、下次重试时间、Attempt ID）；节点详情与下方表格联动。未知/缺失依赖、重复节点/依赖或循环依赖会降级展示并显式警告，不伪造成最优雅的布局。
  - 图中展示的是当前计划 revision（`GET /tasks/{taskId}` 返回的节点视图）；旧 plan 仍保存在 SQLite 历史中，但不混入当前图。
- 概览卡：计划版本、并行上限、节点成功数、Attempts 数、重试次数、当前运行节点、最新检查点、创建/完成时间。
- **节点明细**：Graph 下方的字段补充表（标题/ID、类型、状态、依赖、工具名、耗时、尝试/自动上限、Attempt ID、结果）；点击表行与 Graph 选中节点联动。
- **Attempts**：序号、节点、状态、开始/结束、错误、Attempt ID。
- 任务工具调用：按 `taskId` 过滤的工具摘要，可打开工具详情。
- O0 事件：按 `taskId` 查询，最新优先。

### 4.1 取消、重试与退避（单机 DAG 内核）

- **取消任务**：`POST /api/v1/tasks/{taskId}/cancel`。未开始节点（pending / retry_wait）立即变为 `canceled`；运行中的节点线程被中断：`delay` 与只读/ensure 工具记为 `canceled`，被中断的 sideEffect 工具记为 `unknown`（不会假定没有产生副作用）。所有运行中节点结束后任务变为 `canceled`，`error.code=TASK_CANCELED` 并列出未成功/unknown 节点。取消是协作式的：不响应中断、仍占用超时预算的工具会让任务停留在 `canceling`，界面显示取消中；重复取消幂等，已成功/失败/阻塞任务不可取消（409）。
- **自动重试与退避**：节点可选 `maxAttempts`（1..20）、`retryBackoffMs`（0..60000）、`retryBackoffMaxMs`（0..600000）、`retryUnsafe`。默认：`delay`、`read`、`ensure` 节点 `maxAttempts=3`，sideEffect 工具默认 1（不自动重试）；显式 `retryUnsafe=true` 且未给上限时 sideEffect 默认 2。第 n 次失败后按 `base × 2^(n-1)` 计算等待并受最大退避约束，节点进入持久化的 `retry_wait`，到期才启动下一次 attempt；Attempts 历史逐次保留。自动重试覆盖 `failed` 与 `unknown`（`unknown` 需安全节点或显式 `retryUnsafe`）；`canceled` 不自动重试。进程重启后 `retry_wait` 的到期时间仍在，恢复路径会继续调度；被重启打断的只读/ensure 节点沿用“分类为 unknown 后安全重排”的规则，不能确认安全性的节点保持 unknown，等待人工处置。
- **人工重试**：`POST /api/v1/tasks/{taskId}/retry`（任务级）或 `POST /api/v1/tasks/{taskId}/nodes/{nodeId}/retry`（节点级，重置该节点及其未成功的下游）。仅 failed / blocked / canceled 任务可重开；节点级要求所选节点为 failed / unknown / canceled 且依赖已成功。若重置集合中有 `unknown` 节点或曾尝试过的 sideEffect 节点，必须带 `confirmUnsafe=true`，否则返回 409 `RETRY_UNSAFE_CONFIRMATION_REQUIRED`；界面会弹出二次确认。重开会清空任务错误、把重置节点恢复为 pending、保留 Attempts/事件/检查点历史。`maxAttempts` 是节点的自动重试总预算；人工重试是操作者显式动作、不补充自动预算，因此界面列为“尝试 / 自动上限”。
- **检查点**：每 50 个检查点保留一个滚动窗口。启动恢复读取最新检查点的 taskId/planId/revision/节点状态，校验后记录 `task.checkpoint_verified`，若发现与规范化状态不一致则记录 `task.checkpoint_mismatch` 并重建；若当前 plan 有缺失的 `node_states` 行，会从检查点快照补齐并记录 `node.recovered_from_checkpoint`。规范化 `node_states` / `attempts` 仍是主状态：快照只做校验与缺失修复，不会用旧值覆盖更新的结果。页面概览显示最新检查点，API 可读取快照历史。

### 4.2 资源与调度边界

- 已有：进程内虚拟线程执行器、`maxParallelism`（1..32）并发上限、节点超时（交给工具层）、每节点持久化 attempt、重试退避、取消、人工重开、运行中改图（仅未执行节点）、SQLite 事务状态与检查点。
- 没有且不冒充：跨机 Worker、租约/心跳/epoch、资源队列与优先级/公平调度、CPU/内存隔离、数据流边/分区/Shuffle、跨机恢复、Exactly-once 副作用、自动重规划。节点间边仍只是控制依赖。
- DAG 详情页提供取消、任务级/节点级重试、检查点观察；仍**不提供**网页改图、删除任务、编辑历史 attempt 或直接重放工具。

## 5. 工具调用列表与详情

工具调用分页使用新的只读摘要接口 `GET /api/v1/tool-calls`，而完整记录仍走既有 `GET /api/v1/tool-calls/{toolCallId}`。

- 列表摘要**不含** `output`、`logRef`、`artifacts`，避免一屏把所有输出读入内存；状态、耗时、任务归因、参数与错误保留。
- 筛选参数均为精确匹配：`limit`（1..200）、`status`、`taskId`、`toolName`；未知状态/不存在的任务返回空集合。
- 返回 `total`、`returned`、`limit`、`counts`（按状态计数）、`skippedFiles`（无法解析的历史文件数量，只计数不推断内容）、`filters` 与 `calls`。
- 详情抽屉展示参数、输出、错误、artifact/usage、字节数/截断、幂等键、日志引用与 O0 事件；若带 `taskId` 且能定位到 ReAct/DAG 运行，可点“查看关联执行”跳转。
- 没有 `taskId` 的直接工具调用也会显示（关联任务写“未关联任务”），不伪造归属。
- 工具调用记录的顶层 `ok` 是**工具结果本身**：失败的调用可能 HTTP 200 且 `ok=false`。详情接口与页面仍把它当作一条正常记录打开，展示错误码/错误消息/O0 事件，不把它误报成 API 请求失败。

## 6. O0 事件与健康

- 页面顶部“数据水位”与“O0 事件与健康”分页读取 `/api/v1/execution/health`，显示事件总数、最新 `localSeq`、schema 版本、摄取日志可用性、写入失败次数、最近失败详情与已知缺口。
- 全局事件读取 `GET /api/v1/execution/events?order=desc`，按本机 `localSeq` 最新优先；单次最多载入 200 条，加载更早使用 `cursor`（降序时表示“早于该 `localSeq`”）。
- 事件列表展示类型、状态、关联 task/tool/call/node、未关联字段、payload 摘要；点击可展开完整 payload 与 eventId/source/schema。
- `unlinkedFields` 与 `unknown` 原样显示；不会把未知终态写成成功，也不会把未关联字段填成某个猜测值。
- 事件搜索只作用于已载入事件；需要全量检索时请直接用 API 的 `type`/`taskId`/`callId`/`toolCallId` 过滤与 cursor 分页。

## 7. 使用的 API

除非特别说明，所有接口都需要登录后的 `Authorization: Bearer <token>`，只读读取不更改事实。

| 方法 | 路径 | 用途 |
|---|---|---|
| `GET` | `/api/v1/react/runs?limit=200` | 最近 ReAct 运行摘要、`total`、`returned`、`limit`、`counts`（按状态全量计数）；每个摘要带 `usage` 聚合（`calls`/`knownUsageCalls`/`unknownUsageCalls` 与各 token 字段，未上报轮次不伪装为 0） |
| `GET` | `/api/v1/react/runs/{runId}` | ReAct 完整详情：limits、rounds、toolCalls、messages、review、最终回答、错误等 |
| `POST` | `/api/v1/react/runs/{runId}/pause`、`.../resume`、`.../cancel` | 页面控制按钮；语义见 [ReAct 文档](react.md) |
| `GET` | `/api/v1/tasks`、`/api/v1/tasks/{taskId}` | DAG 任务列表与节点/Attempts/重试策略/指标详情 |
| `POST` | `/api/v1/tasks/{taskId}/cancel` | 协作式取消任务（pending/retry_wait 立即取消，运行中节点被中断） |
| `POST` | `/api/v1/tasks/{taskId}/retry`、`/api/v1/tasks/{taskId}/nodes/{nodeId}/retry` | 人工重试未成功节点；有副作用/unknown 时需 `confirmUnsafe=true` |
| `GET` | `/api/v1/tasks/{taskId}/checkpoints?limit=20` | 当前任务的检查点快照历史（滚动保留最近 50 个） |
| `GET` | `/api/v1/tool-calls?limit=&status=&taskId=&toolName=` | 工具调用摘要列表与筛选；`total`/`counts`/`skippedFiles` |
| `GET` | `/api/v1/tool-calls/{toolCallId}` | 单个工具调用完整记录 |
| `GET` | `/api/v1/execution/events?order=asc\|desc&...` | O0 事件；`order` 默认 `asc`，`desc` 最新优先；`cursor` 与 `order` 配对 |
| `GET` | `/api/v1/execution/health` | O0 契约、事件水位、摄取失败日志可用性、已知缺口 |
| `GET` | `/api/v1/observability/tokens?granularity=total` | SQLite Token 账本总计、成本与 `byFeature`（页面用于 ReAct 用量占比） |

`limit` 与 cursor 的细节见[从源码构建、运行与验证](getting-started.md) 的 API 表与 [O0 文档](execution-observability.md)。

## 8. 已知边界与非目标

- 本页以只读观测为主，但提供 ReAct 暂停/恢复/取消与 DAG 取消/人工重试；不从页面改配置、删除记录、改 DAG 图、重放工具或重试模型。
- 不提供 Prompt Manifest、逐轮完整 prompt 快照、逐消息 tokenizer 计数、Worker/租约/epoch、集群级 DAG 调度/数据流、数据分区/Shuffle、跨机容错或审计导出；这些仍属后续版本。
- O0 只记录产生后的事实，不回填 0.0.5.0 之前的历史；旧 Token/工具/DAG 记录可能存在于各自文件/SQLite 中，但未必有对应的 O0 事件。页面分别展示两者，不把无事件误判为没有执行。
- 工具摘要接口扫描工具调用 JSON 文件；文件数量增长后列表延迟会上升，本版未做索引缓存。遇到不可解析文件会记 `skippedFiles` 而不崩溃。
- 页面会在有权限的登录会话中展示工具参数/输出、模型回答与复核理由。请保护 workRoot 与管理员凭据。
- 自动刷新是浏览器轮询，不是 SSE/WebSocket 推送；刷新间隔与页面分区失败互不影响。
- 单机/单节点视图：`localSeq` 只表示本机顺序，不声称跨节点全序。

## 9. 验收与测试

- 后端 JUnit：`ExecutionObservabilityIntegrationTest` 覆盖 O0 最新优先与非法 order；`PluginHostIntegrationTest` 覆盖工具调用摘要列表、状态/工具/任务筛选、摘要不含 output 且详情仍完整；`ReActHostIntegrationTest` 覆盖运行列表的 usage 聚合与状态计数。
- 浏览器 smoke：`tests/v0.0.8.0/observability-ui-smoke.cjs` 用真实 Chrome 启动页面，核对 KPI、健康带、运行总览、ReAct 详情（预算、复核、时间线、上下文与 O0 事件）、DAG 详情、工具筛选/详情，以及数据为空时的诚实提示。
- 其他回归：`tests/v0.0.8.0/` 下的 HTTP、路由、DAG、执行观测重启、自更新、模型页/聊天页 UI 与 0.0.7.0 相同；旧版测试文档保留在各自目录。
