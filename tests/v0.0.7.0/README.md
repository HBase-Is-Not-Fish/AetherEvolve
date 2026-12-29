# 0.0.7.0 公开验收测试

0.0.7.0 新增**最小 ReAct 闭环（API 级）**：锁定 provider/model、工具执行与观察回写、轮次/工具/活动时间硬预算、安全点暂停/恢复/取消、进程重启中断恢复与只读工具终态复核；默认只暴露只读工具（有副作用工具需显式 `allowedTools`），没有 ReAct 专用页面、Chat Lite 未接入工具。详细契约见 [最小 ReAct 闭环](../../docs/react.md)。本 README 同时保留 0.0.6.0 引入的模型成本/性能星、Auto 复杂度路由与 Chat Lite 回归说明。

本版在累计的 Token 账本、O0 执行观测地基与 Chat Lite（0.0.5.2）之上新增 **模型成本/性能星与 Auto 复杂度路由样板**：

- 模型编辑弹窗新增 **成本** 与 **性能** 两个 1–10 星滑块，全部模型默认 **5/5**；用户按实际登记最便宜/最强，其他模型保持 5 即可。`PUT /api/v1/models/providers/{id}/model-preferences` 接受 `costStars`/`performanceStars`（1..10 整数，`null` 清除手动值回 5/5）；`model-preferences.json` 版本升为 3（旧文件无星级按默认 5/5）。
- 聊天页模型下拉框新增 **Auto · 按复杂度自动路由**。**手选具体模型即锁定**（请求省略 `routing` 或 `routing=locked`，内置/插件路由都不运行，`routing.status=locked`）；选 Auto 时请求带 `routing: "auto"`。
- 内置 Auto 复杂度路由（无需插件；`GET/PUT /api/v1/routing` 热更新配置）：确定性启发式按 tools、图片、文本总字符数（默认 >2000）、消息数（默认 >6）与复杂意图关键词区分 simple/complex；**simple 取候选成本星最低，complex 取候选性能星最高**；并列偏好性能/成本，再偏好默认目标；**全 5/5 或并列时保持默认目标，不随机改投**。同一 `basalt-local` 源里的多个模型也按此选择；候选为全部启用配置源中已拉取模型清单的模型。
- 新增单 active 排他的 `ModelRouter` 插件槽与官方参考样例 [`examples/plugins/complexity-router-sample`](../../examples/plugins/complexity-router-sample/README.md)（`taiyan.official.complexity-router` 1.0.0）：只读取宿主复杂度提示与候选星级，按同样规则选最便宜/最强；插件异常/1000ms 超时/非法未知目标回退**内置复杂度决策**，停用后恢复内置；第二个路由插件返回 `409 MODEL_ROUTER_OCCUPIED`。路由只是可选样板，锁定模型、内置 Auto 或自定义插件均由用户选择。
- 实际选中的 provider/model 用于请求、INFO 日志、调用记录、Token 账本、计价与 O0 事件；`routing` 元数据（`status`、`router`、请求/默认/实际目标、`changed`、`complexity`/`complexityReason`、`reason`、`fallbackReason`）进入 `/api/v1/models/chat` 响应、`/api/v1/model-calls/{callId}` 与 O0 payload；聊天页助手消息收到最终响应后显示实际模型/provider。
- Chat Lite 能力保留：多轮聊天、SSE 流式/停止、服务器 SQLite 历史、Ctrl+V/拖拽/文件多选图片（单条最多 6 张）、安全 Markdown、输入预算发前裁剪与省略提示；模型源添加/编辑/删除、内置 Basalt 可编辑不可删、拉取后由用户逐项“加入聊天”。

本版仍不是完整聊天工作台/路由平台：Chat Lite 页面不含工具调用/ReAct，DAG 规划、长期记忆、摘要式上下文压缩、MCP、商业多用户 RBAC 尚未实现；Auto 路由是确定性样板，不做语义分类、实时成本/速度权重、健康度或跨请求熔断，也不重试被路由目标的上游失败。完整说明见 [聊天与模型源](../../docs/chat-and-models.md)、[getting-started](../../docs/getting-started.md) 与 [Java 插件指南](../../docs/plugins/JAVA_PLUGIN_GUIDE.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **77 tests, 0 failures/errors/skipped**。0.0.7.0 新增 `ReActHostIntegrationTest`（13 项）：锁定模型多步工具循环与终态只读复核、工具失败/坏参数/未知工具形成观察、真实副作用工具只执行一次（暂停恢复不重放已完成模型轮/工具、暂停不计活动超时）、取消阻断待执行副作用、轮次/工具预算（预算不足整轮不执行）、复核强制只读重检/修订/无效 JSON、活动超时、请求校验/冲突、进程重启恢复将 running 工具标 unknown 且不重放，并验证调用记录/Token 账本/O0 的 `feature=react`、`taskId=runId` 归因。0.0.6.0 新增 `RoutingHostIntegrationTest`（9 项）：锁定调用绕过内置/插件路由、单源内按成本/性能星 Auto 路由、默认全 5/5 并列保持默认目标、复杂度工具/图片/字符/消息/关键词信号与 `/api/v1/routing` 热更新/校验、星级编辑/清除/路由影响、插件替换内置与单 active 冲突、插件 throw/超时/非法/空决策回退内置复杂度决策、流式响应 `response` 事件带 `routing`、内置禁用时 Auto 直连；`ModelApiIntegrationTest` 补充成本/性能星默认 5/5、保存/清除、选择/上下文更新保留星级、重开持久化与旧偏好迁移；`ChatApiIntegrationTest` 补充助手消息 `model`/`providerId` 更新；`UpdateAndObservabilityIntegrationTest` 与 `GitHubReleaseServiceTest` 更新到 0.0.7.0 版本号。既有 55 项回归保留。

## 2. 打包产物 HTTP / 路由 / DAG / 执行观测重启冒烟

先构建/打包并生成示例插件：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\complexity-router-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.7.0\http-smoke.ps1
python -X utf8 tests\v0.0.7.0\routing-smoke.py
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.7.0\dag-smoke.ps1
python -X utf8 tests\v0.0.7.0\execution-restart-smoke.py
```

预期 HTTP smoke **22/22**、路由 smoke 输出 `ROUTING_SMOKE_OK`、DAG smoke **3/3**；`execution-restart-smoke.py` 输出 `EXECUTION_RESTART_SMOKE_OK`。均使用 `target/aether-0.0.7.0.jar` 与临时 workRoot，不访问真实 Basalt 或外网。`routing-smoke.py` 自带本机 OpenAI 兼容 stub，验证默认全 5/5 并列不随机、手选锁定、成本/性能星 Auto 选择、阈值/关键词热更新与校验、官方 `complexity-router` 插件的正常路由/`mode=throw` 回退内置/停用恢复、调用记录/O0/Token 账本按实际目标归属。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `aether-0.0.7.0.jar` 与 supervisor：

```powershell
python -X utf8 tests\v0.0.7.0\update-smoke.py
```

在临时目录生成 synthetic `0.0.7.1` 后继和坏包 `0.0.7.2` 等，验证 baseline `0.0.7.0`、升级/回滚/URL 升级/降级/启动失败自动退回；输出 `UPDATE_SMOKE_OK`，不访问 GitHub/公网。

## 4. Vben 真实 Chrome smoke

### 4.1 基线回归

```powershell
node tests\v0.0.7.0\ui-smoke.cjs http://127.0.0.1:8080
```

验证登录、工作台、上传/执行/下载、更新中心、About 的 `0.0.7.0` 版本与“最小 ReAct 闭环”摘要、`#/analytics` 的 3 个 ECharts canvas/7 个粒度/动态模型、无旧占位文案。

### 4.2 模型配置页（自包含 stub，不依赖真实模型）

```powershell
node tests\v0.0.7.0\models-ui-smoke.cjs http://127.0.0.1:8080
```

在 0.0.5.2 的模型源/拉取/选择/上下文滑块回归基础上，新增验证成本与性能星滑块初始为 5/5、拖动后标签同步（成本 2/10、性能 9/10）、保存后紧凑行摘要显示“成本 2/10 · 性能 9/10”、刷新/重开弹窗持久化、后续只改上下文时星级保留；同时保留内置 Basalt 可编辑不可删、添加/删除自定义源、128K 最小值/预设/300K 简写/64K 拒绝/Auto、图片输入、拉取不自动加入且不丢偏好等检查。成功输出 `UI_MODELS_SMOKE_OK`。

### 4.3 聊天页（自包含 stub）

```powershell
node tests\v0.0.7.0\chat-ui-smoke.cjs http://127.0.0.1:8080
```

在既有回归（未选模型不出现于手动下拉框、多轮上下文、流式/停止、模型切换、头像左右、Markdown/XSS、粘贴/拖拽多图、服务器历史恢复、输入上限 16K 时省略两条较早消息而服务器保留 4 条）之外，新增验证模型下拉框中存在“Auto · 按复杂度自动路由”选项；测试仍显式选择具体模型进行发送，从而锁定该模型并绕过内置/插件路由。

以上 UI 脚本可用 `AETHER_BROWSER_PATH` 指定真实 Chrome，未设置时使用 Playwright 默认 Chromium。脚本要求页面/API 已启动并已有默认样板管理员 `AetherEvolve/123456`；聊天脚本建议在干净的测试 workRoot 上运行。

> `chat-ui-smoke.cjs` 会清理/使用其临时源；仍建议用干净工作根或专用测试实例运行，避免旧会话影响首次发送后的上下文消息数。

## 5. 边界与真实模型

- 路由/星级/锁定边界：默认全 5/5 时 Auto 保持默认目标，不随机；只有用户登记差异后最便宜/最强才明显；手选模型全程锁定（`routing.status=locked`）；Auto 由内置确定性启发式与星级选目标，可被单 active 插件替换，插件故障回退内置决策；上游目标失败不自动改投，不维护跨请求熔断状态；路由候选不限于“加入聊天”的模型。
- 复杂度/星级是偏好与保守启发式，不是精确 tokenizer、精确价格、性能基准或语义难度判断；Token 费用估算仍由 `PricingPolicy`/内置价目表负责。路由只接收形状元数据与复杂度提示，不向插件传递提示词正文、图片 data URL、工具参数或 SK。
- Chat Lite 的 streaming、取消、多轮历史、模型切换、服务器持久化、多图上传、安全 Markdown 与输入上限裁剪仍由自动化覆盖；真实 Basalt 的模型输出、两档路由、Token 账本/用量与 O0 归因需在内部验收中单独记录（见内部证据），不能用 stub 测试替代真实模型证明。
- 模型源 SK 按发起人当前策略明文保存/返回/显示（企业版前不做隐藏/加密/KMS）；只应使用测试或包周期 key。聊天历史及图片 data URL 也明文存于服务器 SQLite，请保护 workRoot。
- 单条最多 6 张图片、仅 PNG/JPEG/WebP/GIF，服务端限制单张解码 5MB、总计 18MB；没有独立附件存储、音视频或其他文件支持；开源版仍只有单用户（表/查询保留 `user_id` 接缝）。
