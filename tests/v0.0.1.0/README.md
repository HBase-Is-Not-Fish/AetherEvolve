# 0.0.1.0 公开验收测试

本版在 0.0.0.0 HTTP 基线上新增受信任的 Java 进程内 `ToolProvider` 插件宿主。运行环境、构建和 API 见 [docs/getting-started.md](../../docs/getting-started.md)，插件写法见 [Java 插件指南](../../docs/plugins/JAVA_PLUGIN_GUIDE.md)。

## 1. JUnit（含0.0.0回归）

```powershell
.\mvnw.cmd -B -o test
```

`src/test/` 包含：

- `AetherEvolveIntegrationTest`：0.0.0原有真实HTTP回归（5个测试）。
- `PluginHostIntegrationTest`：真实随机端口启用插件、调用、热配置、热升级/降级、共存/冲突、依赖、取消/超时记录、同库不同版本类加载隔离、卸载（8个测试）。
- `com.example.fixture.*` 是只用于测试的插件/夹具，不是发布插件。

当前预期：**13 tests, 0 failures, 0 errors, 0 skipped**。Windows与Ubuntu均可用同一套源码/测试（脚本按OS选择shell）。

## 2. 运行打包产物的 HTTP 冒烟

先按[快速开始](../../docs/getting-started.md)构建并生成示例插件：

```powershell
.\mvnw.cmd -B -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.1.0\http-smoke.ps1
```

也可传`-JarPath`、`-Java`、`-PluginPackage`指定打包jar/JDK/已编译的示例插件包目录。脚本自己用随机本地端口和临时工作根启动/停止服务，不污染常驻部署。

脚本覆盖：

| 用例ID | 场景 | 预期 |
|---|---|---|
| TY-V000001-01 | 0.0.0基线 | health/version `0.0.1.0`、Vben内置页面、401边界、登录、上传/错误校验、下载SHA、exec退出码7/幂等/超时与日志 |
| TY-V000001-02 | 无外部插件+内置工具 | `GET /tools`含`system-info/file-read/file-write/command`，`system-info`真实输出且owner=core |
| TY-V000001-03 | 复制后refresh但不启用 | 示例插件状态validated、工具目录未出现`example.echo`；只有显式enable才生效 |
| TY-V000001-04 | 启用+调用+持久记录 | enable后工具出现，owner=org.example.echo-tool；invoke真实返回`[smoke] hello`/插件版本；`GET /tool-calls/{id}`状态succeeded |
| TY-V000001-05 | 同版本热配置 | enable同version带新prefix，下一次invoke返回新prefix，原Java服务进程PID未变/未重启 |
| TY-V000001-06 | 停用+卸载 | disable后工具消失、调用404；DELETE后版本目录删除，tombstone有记录 |

`ui-smoke.cjs`沿用0.0.0的真实Chrome Vben工作台回归；0.0.1没有新增前端页面，修改版本号后应仍通过：

```powershell
node tests\v0.0.1.0\ui-smoke.cjs http://127.0.0.1:8080
```

## 3. 本版验证边界

- JUnit/HTTP smoke 是公开可重复验证；内部证据、跨VM部署与预检记录在`internal/evidence/`（不随公开仓发布）。
- 0.0.1只验证Java进程内`ToolProvider`，不把跨语言进程外插件/MCP/UI插件/模型槽位/DAG写成已实现。
- 在途取消/超时在0.0.1只保证有终态记录且不会伪报成功；从DAG检查点续跑属于0.0.2。
- 具体成功数、环境与release资产SHA以各版本内部验收记录为准；运行失败先看脚本日志和`<workRoot>/.aether/tool-calls/`。
