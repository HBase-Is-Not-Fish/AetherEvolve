# 0.0.2.0 公开验收测试

本版在 0.0.1.0 的 Java 插件宿主上新增**任务 DAG 内核**：节点/依赖/状态、本地并行汇合、SQLite 检查点、重启续跑、运行中增删/替换未执行节点。环境、构建、API见 [getting-started](../../docs/getting-started.md)。

## 1. JUnit（含旧版累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期：**17 tests, 0 failures, 0 errors, 0 skipped**。

- `AetherEvolveIntegrationTest`（5）：0.0.0 HTTP/鉴权/文件/exec回归。
- `PluginHostIntegrationTest`（8）：0.0.1 插件宿主、热配置、热升级/降级、共存/冲突、依赖、取消/超时、类加载隔离、卸载。
- `DagTaskIntegrationTest`（4）：菱形并行重叠/join；运行中revise添加/替换/移除；坏图/已执行节点保护；缺工具失败不拖垮核心。
- `com.example.fixture.*` 为测试插件夹具，不是发布插件。

## 2. 打包产物 HTTP 冒烟

先构建并生成示例插件（见[快速开始](../../docs/getting-started.md)）：

```powershell
.\mvnw.cmd -B -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.2.0\http-smoke.ps1
```

沿用0.0.1公开HTTP回归并更新版本为`0.0.2.0`；覆盖health/version、401、登录、上传/SHA、exec/幂等/超时、内置工具、插件refresh/enable/invoke/热配置/disable/uninstall。

## 3. DAG 专项冒烟（含真实杀JVM重启）

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.2.0\dag-smoke.ps1
```

脚本自行启动隔离临时实例并检查：

| 场景 | 预期 |
|---|---|
| 菱形并行汇合 | left/right(delay) Attempt 时间区间重叠，join依赖两者完成后成功并产出文件 |
| 运行中改图 | gate运行中提交revise：remove未执行节点不运行；replace生效新定义；add在其依赖完成后运行；revision递增 |
| 杀JVM重启续跑 | 先执行一次有副作用command并确认成功；kill -Force整个JVM；重启同一jar同workRoot：succeeded节点只保留一次Attempt且副作用文件未重复；运行中的只读delay归unknown后安全重试；最终任务succeeded、后续节点完成 |

`ui-smoke.cjs`沿用真实Chrome Vben工作台回归（version+运行时长本地tick，不轮询HTTP）：

```powershell
node tests\v0.0.2.0\ui-smoke.cjs http://127.0.0.1:8080
```

## 4. 验证边界

- JUnit/HTTP/DAG smoke 可公开重复；内部证据、跨VM与审核部署记录在`internal/evidence/`（不随公开仓发布）。
- 0.0.2只做确定性DAG内核：节点`tool`（调用已有工具）与`delay`（只读等待）。没有模型自动生成DAG/ReAct/跨机调度/聊天界面。
- 恢复是“尽力保存的检查点”：运行中Attempt遇JVM中断先归`unknown`；只读/ensure安全节点自动重试，有副作用unknown节点不自动重复，任务blocked留给后续重观察/重规划。未确认的副作用绝不冒充成功。
- `NODE_ALREADY_EXECUTED`保护running/succeeded节点不被remove/replace；终态任务不可revise。
