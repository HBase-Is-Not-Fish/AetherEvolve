# Java 进程内插件开发与使用（0.0.2.0）

> 适用核心：`0.0.2.0` ｜ 插件 API：`0.1` ｜ 许可：Apache License 2.0
> 本版只实现受信任的 **Java 进程内 `ToolProvider`** 插件。完整公共契约见 [PLUGIN_STANDARD.md](PLUGIN_STANDARD.md)；字段未来兼容按 `apiVersion` 管理。

## 1. 本版能做什么

- 把插件版本目录放进 `<workRoot>/plugins/<pluginId>/<pluginVersion>/`，运行中 `refresh` 发现并校验；
- 显式启用后注册工具；多个插件按工具名**共存追加**，工具被调用时才执行该插件代码；
- 同插件可保留多个版本，不重启 JVM 热升级/降级；失败候选保留旧活动版本；
- 停用/卸载撤销该插件的工具与在途调用；工具调用和终态结果持久记录；
- 无插件或全部插件坏掉时，核心文件/命令/健康 API、以及内置工具照常工作。

**不在 0.0.2**：进程外/跨语言插件、MCP、除 `ToolProvider` 外的槽位、UI 管理页、市场安装、沙箱。Java 进程内插件能执行任意代码，只应安装你信任的插件。

## 2. 目录与清单

```text
<workRoot>/plugins/<pluginId>/<pluginVersion>/
  taiyan-plugin.json
  lib/
    your-plugin.jar        # 可多个 jar；自带独有依赖
```

示例见仓库 [`examples/plugins/echo-tool/taiyan-plugin.json`](../../examples/plugins/echo-tool/taiyan-plugin.json)：

```json
{
  "manifestVersion": 1,
  "id": "org.example.echo-tool",
  "name": "Example Echo Tool",
  "version": "1.0.0",
  "apiVersion": "0.1",
  "coreRange": ">=0.0.2 <0.1.0",
  "entrypoints": { "java": { "kind": "in-process", "mainClass": "org.example.echo.EchoToolPlugin" } },
  "slots": ["ToolProvider"],
  "configSchema": {
    "type": "object",
    "properties": { "prefix": { "type": "string", "default": "echo:" } }
  },
  "license": "Apache-2.0"
}
```

- `id` 为小写反向域式永久标识；`version` 是插件自己的 SemVer；目录名必须与清单 `id/version` 一致。
- `apiVersion` 本版只接受 `"0.1"`；`coreRange` 支持 `>= <= > <` 与 2–4 段数字版本，如 `>=0.0.2 <0.1.0`。
- `slots` 只支持 `"ToolProvider"`；也可写 `{"slot":"ToolProvider","keys":["工具名",...]}`，此时注册工具名集合必须与 `keys` 精确一致。
- `configSchema` 支持 JSON Schema 子集：`type`（object/string/number/integer/boolean/array）、`properties`、`required`、`default`、`minimum`、`maximum`、`enum`、`items`。其他关键字会让清单判不合法，不静默忽略。
- `dependencies` 可选：`{ "required": ["其他插件ID"], "optional": ["..."] }`。缺必需依赖或出现环拒绝启用；可选依赖缺失不阻止启用（记录但本版不注入服务）。
- 只把目录放进去 **不会执行或启用** 插件。校验通过后状态是 `validated`，需显式 `enable`。

## 3. Java API（`com.zhiyong.HuJing.AetherEvolve.plugin.api`）

编译插件只需 `target/aether-0.0.2.0-plugin-api-0.1.jar`；API 只依赖 JDK，不暴露 Spring/Jackson/SLF4J。

| 类型 | 作用 |
|---|---|
| `TaiyanPlugin` | `start(PluginContext)` 注册/初始化；`stop()` 释放自己的资源 |
| `PluginContext` | `pluginId/pluginVersion/config/logger/usage/executor/register(ToolProvider)` |
| `ToolProvider` | `descriptor()` + `invoke(ToolInvocation, CancellationToken)` |
| `ToolDescriptor` | 工具名、描述、inputSchema、`read/ensure/sideEffect`、默认/最大超时、是否幂等 |
| `ToolInvocation` | `toolCallId/toolName/arguments/taskId/attemptId/idempotencyKey` |
| `ToolResult` | `succeeded/failed/timedOut/canceled/unknown`，`output`、错误、logRef、产物、usage 等 |
| `CancellationToken` | `isCancellationRequested()`、`onCancel(...)`、`throwIfCancelled()` |
| `Registration` | `close()` 可撤下本次注册；不手动关闭也会随插件撤销 |

- `PluginContext.config()` 返回当前有效配置只读快照。**每次调用重新读取**即可让同版本热配置在下次调用生效；宿主不自动迁移你缓存的值。
- `ctx.executor()` 返回本插件生命周期的受管执行器；停用/卸载会`shutdownNow`。建议插件不要自建无主线程。
- `ctx.logger()` 输出自动带插件 ID/版本；`ctx.usage().report(UsageReport)` 在 0.0.2 记入核心 INFO，完整 Token 账本在 0.0.5。
- 登记不等于执行；只有对应工具被实际 invoke 才进入插件代码。工具表键名必须全局唯一，内置工具不可被插件同名覆盖。

## 4. 构建示例插件

先构建核心（见[快速开始](../getting-started.md)），再在仓库根：

```powershell
# Windows PowerShell（加载 JDK 后）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
```

```sh
# Linux / macOS
sh examples/plugins/echo-tool/build.sh
```

脚本用 `javac --release 25` 针对 SDK jar 编译，产出：

```text
examples/plugins/echo-tool/build/org.example.echo-tool/1.0.0/
  taiyan-plugin.json
  lib/echo-tool-1.0.0.jar
```

## 5. 热安装、配置、升级、停用、卸载

以下以默认 `workRoot`、示例插件为例；所有管理/工具 API 都要求现有登录 Bearer token（公开 health/version/login 除外）。

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

# 运行中安装：复制完整版本目录（<workRoot>/plugins/...），然后刷新发现
Invoke-RestMethod "$base/api/v1/plugins/refresh" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"prefix":"[demo] "}}'
Invoke-RestMethod "$base/api/v1/tools" -Headers $auth

$body = @{ arguments = @{ message = 'hello' } } | ConvertTo-Json -Depth 6
$call = Invoke-RestMethod "$base/api/v1/tools/example.echo/invoke" -Method Post -Headers $auth -ContentType 'application/json' -Body $body
$call.status           # succeeded
$call.output.message   # [demo] hello
$call.toolCallId
Invoke-RestMethod "$base/api/v1/tool-calls/$($call.toolCallId)" -Headers $auth

# 同版本热配置：不重载 classloader，下一次工具调用读到新配置
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"prefix":"[changed] "}}'

# 热升级/降级：新版本目录先复制好并 refresh，再 enable 指定 version
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/versions/2.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{}'
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{}'

# 停用当前活动版本（新调用不可用；重新 enable 会重新加载）
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/disable" -Method Post -Headers $auth

# 卸载某个版本：若活动先停用，再删除该版本目录并留 tombstone
Invoke-RestMethod "$base/api/v1/plugins/org.example.echo-tool/versions/1.0.0" -Method Delete -Headers $auth
```

`Invoke-RestMethod` 对 HTTP 4xx 抛异常；需要读取错误码时从异常响应体取 `error.code`。也可用 curl/任何 HTTP 客户端，协议相同。

### 版本与回退语义

- 升级先在新 classloader 里加载并`start`新版；成功后一次切换到新 generation 注册表，再撤销旧版。新版清单不合法/启动抛错/工具名冲突时旧 active 保持；返回`PLUGIN_START_FAILED`或冲突码。
- 同一插件升级并不覆盖用户配置；旧配置对新 schema 非法时启用失败，需显式传合法新配置。
- 停用/升级允许暴力中止在途调用：读/ensure调用返回`canceled`，有副作用调用可能`unknown`，不会伪报成功。任务级DAG检查点续跑是0.0.2范围；本版可用调用记录查询结果，再启用插件并发起新调用。
- 已启用版本与有效配置持久化在 `<workRoot>/.aether/plugins/state.json`；工具调用记录在 `<workRoot>/.aether/tool-calls/<toolCallId>.json`。核心重启会尝试恢复已启用版本，坏插件不阻止核心启动。
- `GET /api/v1/plugins`列出发现/校验/active/failed/disabled状态与原因；`tombstones`记录卸载。`DELETE`只接受`<workRoot>/plugins`下的版本目录，删除不可恢复。

## 6. 内置工具与自定义工具的边界

无插件也会提供四个核心保底工具：`system-info`、`file-read`、`file-write`、`command`（均为 `owner=core,builtin=true`）。外部插件是 additive：多个插件的工具同时在表中，调用谁才执行谁；插件名冲突只拒绝后启用的整个候选，不撤销内置/原插件；停用其中一个不影响其他。

0.0.2只支持`ToolProvider`；没有无保底槽位需要调用空实现。排他/有序链由后续真实槽位按统一标准接入。

## 7. 调用结果、取消与日志

- 成功：`status=succeeded, ok=true, output=...`；业务/插件错误：`failed`，超时：`timedOut`，取消：`canceled`，有副作用结果不明：`unknown`。
- 大输出只带有限预览并标`truncated/outputBytes`，完整输出保存到工作根内相应日志路径（`logRef`）。
- `POST /api/v1/tools/{name}/invoke`的`timeoutMs`超出工具上限会被夹到`timeoutMaxMs`；负值拒绝。请求可选`Idempotency-Key`，宿主记录并传入插件；`command`保持原有幂等语义，通用跨重启幂等账本本版不承诺，`sideEffect`未知不自动重试。
- 每次调用开始与终态都写持久记录；`log.info`记录`tool.invoked`、owner/版本、参数、结果/错误、耗时；`ctx.logger()`和`ctx.usage()`也进入同一宿主日志。

## 8. 本版已知限制

- Java插件是受信任代码，不是安全沙箱；只装你信任的来源。无签名验证、权限隔离、资源配额。
- 插件依赖必须自带在自身`lib/`；宿主Spring/Jackson/Logback等实现默认不向插件暴露。同一库不同版本分别放各自插件的lib可隔离；共享单例服务以后作为明确公共SPI开放。
- 仅支持JDK25+运行的Java进程内插件；不提供Python/Node/Go运行时或远程插件。
- `stop()`/在途调用以协作取消为主；阻塞不响应中断的恶意/坏插件可能让该调用线程自然存活，但宿主会按时记录终态继续服务，不阻塞管理操作。GC立即回收classloader不作承诺。
- 当前登录仍是开源样板单管理员/Bearer开发认证，不要将管理API暴露公网。
