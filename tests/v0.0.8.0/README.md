# 0.0.8.0 公开验收测试

0.0.8.0 新增**执行可观测性**：

- 新增“执行观测”页（`/#/observability`）：一屏显示执行总数、模型 Token、工具调用、O0 事件四组 KPI 与数据水位；运行总览合并 ReAct 运行和 DAG 任务，支持按类型/状态/目标/模型/复核结论筛选；详情抽屉展示预算、Act/Review 时间线、终态复核、最终回答、上下文与 O0 事件。
- ReAct 详情带暂停（安全点）/恢复/取消按钮，直接调用既有 ReAct API；最终回答使用与 Chat Lite 相同的无 `v-html` 安全 Markdown。DAG 详情展示真正的节点框 + 有向箭头 DAG Graph（Stage 分层带与逐层进度、1:1/1:N/N:1/N:N 关系计数、多子图着色、跨层边虚拟中转点、边缘多端口、重心法减少交叉、状态色条、耗时/重试信息、缩放/拖拽/适应、点击节点高亮关联边并显示祖先/后代）、节点明细、Attempts、任务工具调用与 O0 事件，并提供取消、任务级/节点级人工重试（副作用二次确认）与最新检查点信息。
- **上下文浏览器**：按 Act/Review 与角色查看真实持久化的 messages，展示 role、name、`tool_call_id`、content、`tool_calls`、消息/字符构成和逐轮实际上报 usage。页面与文档明确声明：逐消息 token 未采集；字符数不等于 token；消息是运行结束时的持久化记录，不是逐轮完整 prompt 快照。
- 工具调用新增只读摘要列表 `GET /api/v1/tool-calls?limit=&status=&taskId=&toolName=`：最新优先、精确筛选、返回 `total`/`returned`/`counts`/`skippedFiles`；摘要不含 output/logRef/artifacts，完整输出仍走 `GET /api/v1/tool-calls/{toolCallId}`。
- O0 事件新增 `order=desc` 最新优先读取（`cursor` 为早于该条的上界），页面据此展示最新事件；`/api/v1/execution/health` 的摄取状态、失败详情与已知缺口成为页面的一等公民。
- ReAct 列表新增 `total`/`returned`/`limit`/`counts` 与真实 `usage` 聚合（未上报轮次不计为 0）。

本套件同时保留 0.0.7.0 最小 ReAct、0.0.6.0 模型成本/性能星与 Auto 复杂度路由、0.0.5.2 Chat Lite、0.0.5.1 O0、0.0.5.0 Token 账本回归。详细说明见 [执行观测](../../docs/observability.md)、[最小 ReAct 闭环](../../docs/react.md)、[聊天与模型源](../../docs/chat-and-models.md) 与 [getting-started](../../docs/getting-started.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **86 tests, 0 failures/errors/skipped**。0.0.8.0 新增/更新：`ReActHostIntegrationTest` 14 项（在 0.0.7.0 的 13 项锁定 ReAct/预算/暂停恢复/取消/复核/中断恢复测试之上，增加运行列表 usage 聚合与状态计数）；`PluginHostIntegrationTest` 12 项（新增工具调用摘要/状态/工具/任务筛选、摘要不含 output、缺失任务返回空集合）；`ExecutionObservabilityIntegrationTest` 4 项（新增 `order=desc` 最新优先分页、cursor 与非法 order 400）；`DagTaskIntegrationTest` 11 项（原 5 项并行/改图/失败/恢复回归之上，新增运行中取消、created 取消后任务级重开、自动重试与退避/默认安全策略、瞬时故障自愈、unknown 副作用二次确认人工重试、检查点修复缺失 node_states、扇出/扇入/跨层边/多子图执行）。其余为累计回归：路由/星级/锁定（`RoutingHostIntegrationTest`）、模型 API、Chat Lite 服务器历史/图片、SQLite Token 账本/价目表/分析 API、O0 事件/时间线/健康、DAG 并行/改图/恢复、插件槽与热升级、更新包发现/校验/回退等。

## 2. 打包产物 HTTP / 路由 / DAG / 执行观测重启冒烟

先构建/打包并生成示例插件：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\complexity-router-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.8.0\http-smoke.ps1
python -X utf8 tests\v0.0.8.0\routing-smoke.py
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.8.0\dag-smoke.ps1
python -X utf8 tests\v0.0.8.0\execution-restart-smoke.py
```

预期 HTTP smoke **22/22**、路由 smoke 输出 `ROUTING_SMOKE_OK`、DAG smoke **3/3**；`execution-restart-smoke.py` 输出 `EXECUTION_RESTART_SMOKE_OK`。均使用 `target/aether-0.0.8.0.jar` 与临时 workRoot，不访问真实 Basalt 或外网。`routing-smoke.py` 自带本机 OpenAI 兼容 stub，验证默认全 5/5 并列不随机、手选锁定、成本/性能星 Auto 选择、阈值/关键词热更新与校验、官方 `complexity-router` 插件的正常路由/`mode=throw` 回退内置/停用恢复、调用记录/O0/Token 账本按实际目标归属。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `aether-0.0.8.0.jar` 与 supervisor：

```powershell
python -X utf8 tests\v0.0.8.0\update-smoke.py
```

在临时目录生成 synthetic `0.0.8.1` 后继和坏包 `0.0.8.2` 等，验证 baseline `0.0.8.0`、升级/回滚/URL 升级/降级/启动失败自动退回；输出 `UPDATE_SMOKE_OK`，不访问 GitHub/公网。

## 4. Vben 真实 Chrome smoke

### 4.1 基线回归

```powershell
node tests\v0.0.8.0\ui-smoke.cjs http://127.0.0.1:8080
```

验证登录、工作台、上传/执行/下载、更新中心、About 的 `0.0.8.0` 版本与“执行可观测性”摘要、`#/analytics` 的 3 个 ECharts canvas/7 个粒度/动态模型、无旧占位文案。

### 4.2 模型配置页（自包含 stub，不依赖真实模型）

```powershell
node tests\v0.0.8.0\models-ui-smoke.cjs http://127.0.0.1:8080
```

在 0.0.5.2 的模型源/拉取/选择/上下文滑块回归基础上，新增验证成本与性能星滑块初始为 5/5、拖动后标签同步（成本 2/10、性能 9/10）、保存后紧凑行摘要显示“成本 2/10 · 性能 9/10”、刷新/重开弹窗持久化、后续只改上下文时星级保留；同时保留内置 Basalt 可编辑不可删、添加/删除自定义源、128K 最小值/预设/300K 简写/64K 拒绝/Auto、图片输入、拉取不自动加入且不丢偏好等检查。成功输出 `UI_MODELS_SMOKE_OK`。

### 4.3 聊天页（自包含 stub）

```powershell
node tests\v0.0.8.0\chat-ui-smoke.cjs http://127.0.0.1:8080
```

在既有回归（未选模型不出现于手动下拉框、多轮上下文、流式/停止、模型切换、头像左右、Markdown/XSS、粘贴/拖拽多图、服务器历史恢复、输入上限 16K 时省略两条较早消息而服务器保留 4 条）之外，新增验证模型下拉框中存在“Auto · 按复杂度自动路由”选项；测试仍显式选择具体模型进行发送，从而锁定该模型并绕过内置/插件路由。

### 4.4 执行观测页（自包含 stub 与真实数据）

```powershell
node tests\v0.0.8.0\observability-ui-smoke.cjs http://127.0.0.1:8080
```

脚本启动一个临时 OpenAI 兼容 stub，通过真实 HTTP API 创建：一条锁定 `obs-ui-model` 的 ReAct 运行（Act 调用真实 `system-info` 后给出最终回答，Review 重新读取后返回 JSON pass，因此产生真实工具调用、Token 账本与 O0 事件）、一个执行 `system-info` 节点的 DAG 任务，以及一次不带任务归因的直接工具调用。然后用真实 Chrome 登录并核对：

- 执行观测页 KPI、数据水位、采集边界文案与运行总览；按类型过滤、按目标搜索；
- ReAct 详情：预算条、预算/usage 文案、最终回答 `OBS_UI_FINAL_ANSWER`、终态复核 `pass`、初始工具的“已进入宿主”、Act/Review 时间线与锁定模型标记、已终态时不再显示控制按钮；
- 上下文分页：持久化消息、Act/Review 切换、角色/字符构成、`tool_calls`、逐轮实际上报 usage，以及“逐消息 token 未采集/字符不是 token/不是逐轮完整 prompt 快照”的边界声明；
- 运行 O0 分页含 `react.run.completed`、`model.call.completed`、`tool.call.completed`；**13 节点 / 14 条有向边 / 5 Stage / 3 子图的复杂 DAG**：验证节点框数量、每条边的 from/to 方向与可绘制路径、箭头数量、Stage 分层带、五类关系计数（1:1=7、1:N=2、N:1=1、N:N=2、孤立=1）、三个连通分量的 A/B/C 标注、跨层边 `intake->release` 的多段虚拟中转布线、点击 `intake` 后 4 条出边高亮与 `1:N 扇出`、点击 `publish` 后 4 条关联边高亮与 `N:N 交叉`、祖先 5/后代 2、适应宽度、节点明细/Attempts/检查点/相关工具；另外用真实 UI 完成“失败任务重试后恢复成功”（环境修复后 file-read 成功）和“运行中任务取消”（canceled + TASK_CANCELED），并验证确认对话框与刷新后的状态；工具详情可跳回关联 DAG；工具页服务端筛选（不存在的工具名显示诚实空态）、清空筛选、详情（参数/输出/O0 事件，并验证 HTTP 200 但顶层 `ok=false` 的失败 `file-read` 记录仍能打开并显示 `FILE_NOT_FOUND`）；O0 健康卡与最新事件搜索。

成功输出 `UI_OBSERVABILITY_SMOKE_OK`。可选的第三参数为截图路径/前缀；脚本会生成主页面及 ReAct 概览/上下文/事件、DAG、工具、工具列表、O0 事件等截图，便于人工复核。脚本会清理本次创建的临时模型源，但保留已生成的运行/任务/工具记录供检查。

以上 UI 脚本可用 `AETHER_BROWSER_PATH` 指定真实 Chrome，未设置时使用 Playwright 默认 Chromium。脚本要求页面/API 已启动并已有默认样板管理员 `AetherEvolve/123456`；聊天脚本建议在干净的测试 workRoot 上运行。

> `chat-ui-smoke.cjs` 会清理/使用其临时源；仍建议用干净工作根或专用测试实例运行，避免旧会话影响首次发送后的上下文消息数。

## 5. 边界与真实模型

- 路由/星级/锁定边界：默认全 5/5 时 Auto 保持默认目标，不随机；只有用户登记差异后最便宜/最强才明显；手选模型全程锁定（`routing.status=locked`）；Auto 由内置确定性启发式与星级选目标，可被单 active 插件替换，插件故障回退内置决策；上游目标失败不自动改投，不维护跨请求熔断状态；路由候选不限于“加入聊天”的模型。
- 复杂度/星级是偏好与保守启发式，不是精确 tokenizer、精确价格、性能基准或语义难度判断；Token 费用估算仍由 `PricingPolicy`/内置价目表负责。路由只接收形状元数据与复杂度提示，不向插件传递提示词正文、图片 data URL、工具参数或 SK。
- Chat Lite 的 streaming、取消、多轮历史、模型切换、服务器持久化、多图上传、安全 Markdown 与输入上限裁剪仍由自动化覆盖；真实 Basalt 的模型输出、两档路由、Token 账本/用量与 O0 归因需在内部验收中单独记录（见内部证据），不能用 stub 测试替代真实模型证明。
- 执行观测页以只读观测为主，提供 ReAct 暂停/恢复/取消与 DAG 取消/人工重试；不提供 Prompt Manifest、逐轮完整 prompt 快照、逐消息 tokenizer 计数、Worker/租约/epoch、集群级 DAG 调度/数据流、Shuffle/分区或审计导出；工具摘要扫描 JSON 文件，数量增长后无索引缓存。页面会在登录会话中显示工具参数/输出、模型回答与复核理由，请保护管理员凭据与 workRoot。
- 模型源 SK 按发起人当前策略明文保存/返回/显示（企业版前不做隐藏/加密/KMS）；只应使用测试或包周期 key。聊天历史及图片 data URL 也明文存于服务器 SQLite，请保护 workRoot。
- 单条最多 6 张图片、仅 PNG/JPEG/WebP/GIF，服务端限制单张解码 5MB、总计 18MB；没有独立附件存储、音视频或其他文件支持；开源版仍只有单用户（表/查询保留 `user_id` 接缝）。
