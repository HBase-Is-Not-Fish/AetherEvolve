# 0.0.5.1 公开验收测试

本版在 0.0.5.0 的 SQLite Token 账本、PricingPolicy 与分析页基础上新增 **O0 统一执行观测地基**：版本化事件信封、`execution_events` 追加式 schema v3、DAG Attempt/工具/模型开始与终态事件、只读游标/时间线/健康 API、`unknown`/`unlinked` 诚实语义及事件写入失败日志。它不重写 Token 账本、计价、DAG 状态或分析页；详细契约见 [execution-observability](../../docs/execution-observability.md)、[getting-started](../../docs/getting-started.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **48 tests, 0 failures/errors/skipped**：

- HTTP 基座 5
- 任务 DAG 5
- Java 插件宿主 11
- 更新包检查器 `ReleasePackageInspectorTest` 5
- 更新/可观测集成 `UpdateAndObservabilityIntegrationTest` 2（版本、真实主机指标、light5s/pro1s、overview Token 摘要）
- GitHub 发现 `GitHubReleaseServiceTest` 2
- 模型连接器 `OpenAiCompatibleProviderTest` 4
- 模型 API `ModelApiIntegrationTest` 5（明文配置、调用记录、视觉脱敏、模型槽位、归因、取消/失败账本）
- Token 账本 `TokenLedgerPersistenceTest` 2（重开、幂等、七粒度、未知/未定价、同模型跨源消歧）
- 计价策略 `PricingServiceTest` 2（默认 Basalt 0 价、规则校验/持久化/币种锁定、改价不改历史）
- 执行事件存储 `ExecutionEventStoreTest` 2（schema v3 与 Token v2 共存重开、重复 eventId 幂等、写入失败日志且不复制 payload）
- 执行观测集成 `ExecutionObservabilityIntegrationTest` 3（真实 DAG→Attempt→工具→结果、模型 callId/sessionId 与 Token 账本并行、无归属 unlinked、started 无终态 unknown、游标分页）

## 2. 打包产物 HTTP / DAG / 执行观测重启冒烟

先构建/打包并生成示例插件：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.1\http-smoke.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.1\dag-smoke.ps1
python -X utf8 tests\v0.0.5.1\execution-restart-smoke.py
```

预期 HTTP smoke **22/22**、DAG smoke **3/3**，均用 `java -jar target/aether-0.0.5.1.jar` 临时 workRoot 验证；HTTP smoke 新增 O0 直接工具调用的 `tool.call.started/completed` 事件、`taskId/sessionId=null` 与 `linkage=unlinked`、`/execution/health` contract schema 1 与 schema v3。`execution-restart-smoke.py` 用真实打包 jar 运行真实 DAG 工具链，停止并重启同一 workRoot 后核对同一 task 的 4 个事件、事件 ID/顺序/状态、时间线操作与直接工具 unlinked 事件保持一致，输出 `EXECUTION_RESTART_SMOKE_OK`。不访问真实 Basalt 或外网；真实模型事件由 JUnit 内注册的 `ModelProvider` fixture 验证。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `target/aether-0.0.5.1.jar` 与 `target/aether-0.0.5.1-supervisor.jar`：

```powershell
python -X utf8 tests\v0.0.5.1\update-smoke.py
```

脚本在临时目录启动真实 supervisor，生成仅用于测试的 synthetic successor jar（版本 `0.0.5.2`，不是发布物）和坏包（`0.0.5.3`）等；验证 baseline 指针、legacy zip、坏哈希/截断/插件预埋拒绝、上传升级 `0.0.5.1→0.0.5.2`、回滚、URL 升级、本地降级、启动失败自动退回 `0.0.5.1`（`lastFailed=0.0.5.99`）。成功输出 `UPDATE_SMOKE_OK`；只在临时目录运行，不访问 GitHub/公网。

## 4. Vben 真实 Chrome smoke

```powershell
node tests\v0.0.5.1\ui-smoke.cjs http://127.0.0.1:8080
```

验证 0.0.5.1 工作台；About“统一执行观测地基 O0”摘要与依赖列；`#/analytics` 保留主机观测和 Token ECharts 仪表板（3 个 canvas、7 个粒度、动态模型、无“后续接入”占位）；`#/system/update` 控件及上传/执行/下载/uptime。O0 本身不新增页面或运营台 UI。

## 5. 边界

- 只安装 `core` zip；`plugin`/`plugin-library` 规范已预埋但返回 501。
- O0 只新增版本化事件/只读查询/health；不自动回填 0.0.5.0 之前的 Token、模型调用、工具调用或 DAG 历史。DAG 任务当前没有 sessionId 事实，DAG 事件显示 unlinked；带归属头的模型调用真实覆盖 sessionId。
- 事件不复制完整提示词、工具 arguments/output、SK 或 Authorization；模型源 `apiKey` 仍按发起人当前策略在配置/保存/API 中明文返回（企业版才隐藏/加密）。
- 无上下文/Prompt Manifest、Worker/租约/epoch、完整 DAG 运营台、多 Agent、集群、审计导出或完整运营台 UI；这些是 O1–O5 后续范围。
- 真实 Basalt 与 Token 账本/计价/图表的 0.0.5.0 验收证据仍保留在 `internal/evidence/`；本版回归不改变其口径。
