# 0.0.5.0 公开验收测试

本版在 0.0.1 插件宿主、0.0.2 DAG 内核、0.0.3 自更新/节点可观测、0.0.4 模型接入基座上新增：核心 SQLite Token 账本（provider 解析后的成功/失败/取消强制入账、usage 未知保留 null、callId 幂等）、按任务/会话/功能/调用者/来源归因、`PricingPolicy` 单 active 槽与内置持久价目表、七种时间粒度分析 API，以及 Vben“概览→分析页”的 ECharts 动态模型图表。说明见 [getting-started](../../docs/getting-started.md)、[插件指南](../../docs/plugins/JAVA_PLUGIN_GUIDE.md)、[PricingPolicy 参考插件](../../examples/plugins/pricing-sample/README.md)、[发布规范](../../docs/releases/RELEASE_STANDARD.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **43 tests, 0 failures/errors/skipped**：

- HTTP 基座 5
- 任务 DAG 5
- Java 插件宿主 11（原 ToolProvider/ModelProvider 回归 + `PricingPolicy` 单 active 占用、启用/停用回退、throw/超时/币种不符故障回退）
- 更新包检查器 `ReleasePackageInspectorTest` 5
- 更新/可观测集成 `UpdateAndObservabilityIntegrationTest` 2（真实主机指标、light5s/pro1s、overview 的 Token 块已接入真实空账本而非占位）
- GitHub 发现 `GitHubReleaseServiceTest` 2
- 模型连接器 `OpenAiCompatibleProviderTest` 4
- 模型 API `ModelApiIntegrationTest` 5（明文配置、调用记录、视觉 data URL 脱敏、插件模型槽位；归因头、强制记账、Pricing API 与多粒度分析过滤；新增流式取消落账，取消/失败不伪造 token）
- Token 账本持久化 `TokenLedgerPersistenceTest` 2（SQLite 关闭重开、重复 callId 幂等、七种粒度连续桶/空桶、未知 usage/未定价、过滤与动态分组；新增同模型跨来源自动消歧）
- 计价策略 `PricingServiceTest` 2（默认 Basalt 0 价、规则匹配/计算/校验/持久化、账本存在后币种锁定；单 active 占用与非法策略名）

## 2. 打包产物 HTTP / DAG 回归

先构建/打包并生成示例插件：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.0\http-smoke.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.0\dag-smoke.ps1
```

预期 HTTP smoke **21/21**、DAG smoke **3/3**。两项用直接 `java -jar target/aether-0.0.5.0.jar` 验证业务核心回归；HTTP smoke 覆盖模型总览/自定义明文源、`GET/PUT /api/v1/pricing` 默认值/规则更新/负价拒绝、空账本 `overview.tokens` 真实摘要、Token 分析七种粒度连续桶/动态模型列表以及非法粒度 400，不访问真实 Basalt 或外网。账本真实写入与重启保持由 JUnit、内部真实 Basalt 验收与 Ubuntu 常驻审核验证。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `target/aether-0.0.5.0.jar` 与 `target/aether-0.0.5.0-supervisor.jar`：

```powershell
python -X utf8 tests\v0.0.5.0\update-smoke.py
```

脚本在临时目录启动 **真实 supervisor**，生成仅用于测试的 synthetic successor jar（把编译后的版本常量替换为 `0.0.5.1`/`0.0.0.0`；不是发布物）和 zip 包，通过页面同款 HTTP API 验证：

1. supervisor baseline `0.0.5.0` 与 `state.properties` 活动指针；
2. **legacy `v0.0.0.0` zip 布局**（无 `aether-release.json`）可识别并独立预验，活动版本不变；
3. 截断 zip、整体 SHA 不符、清单 jar SHA 不符、插件预埋包均被拒，活动版本不变；
4. 上传 synthetic `0.0.5.1` → 预验 → 原子切换 → supervisor 自动重启 → `/version=0.0.5.1`；
5. `POST /updates/rollback` 自动重启回 `0.0.5.0`；
6. 本地 HTTP URL 下载 `0.0.5.1` → 升级（验证在线路径）；
7. 本地上传 `0.0.5.0` 包 → `mode=downgrade` → 自动重启回旧版；
8. 把活动指针指向启动必失败但 SHA 有效的候选，重启 supervisor → 自动回退并健康到 `0.0.5.0`，`lastFailed=0.0.5.99`。

成功末尾输出 `UPDATE_SMOKE_OK`；失败会打印 supervisor 日志尾部并退出非零。脚本只在临时目录运行，不调用真实 GitHub/公网。

## 4. Vben 真实 Chrome smoke

```powershell
node tests\v0.0.5.0\ui-smoke.cjs http://127.0.0.1:8080
```

用真实 Chrome 登录并验证：0.0.5.0 工作台；旧演示项隐藏；About“极简 Token 记录与计价策略”摘要和 **sqlite-jdbc 3.46.1.3** 依赖列；`#/analytics` 保留真实 CPU/内存/磁盘/磁盘 I/O/网络 I/O 面板，并验证 Token 分析区的粒度控件、动态模型图表容器或“调用模型后自动出现统计”空状态、未定价/未知提示不存在“后续接入”占位；`#/system/update` 在线 URL、本地上传、回退按钮。保留原有上传/执行/下载/uptime 断言。

## 5. 边界

- 0.0.5.0 只安装 `core` zip；`plugin`/`plugin-library` 规范已预埋但返回 501。
- 旧版包预验/可用，但旧版本自身没有更新中心；不要把它当常规长期降级目标。
- 检查点是尽力保存，更新也不承诺断电任意情况绝对安全；预验/自动回退覆盖启动阶段，健康运行后故障仍按原服务运维处理。
- 模型调用、逐次 JSON 记录、SQLite Token 账本、估算成本与多粒度分析已实现；动态多源路由（0.0.6）、运营者聊天工作台/ReAct 尚未实现。0.0.5 不自动导入 0.0.4 的逐次 JSON 到新账本；本版单币种，已有账本记录后拒绝切换币种。
- 公开测试用本地库/HTTP stub 验证连接器与账本，不依赖 Basalt、外部 SK 或网络；真实 Basalt 两模型与重启持久化验收见内部验收记录。
- 本版 API key 按发起人决定明文保存与返回（无加密/KMS）；测试只使用公开占位/一次性 key，不要把真实生产密钥写入日志或提交。
