# Java 进程内插件开发与使用（0.0.6.0）

> 适用核心：`0.0.6.0` ｜ 插件 API：`0.1` ｜ 许可：Apache License 2.0
> 本版实现受信任的 **Java 进程内 `ToolProvider`、`ModelProvider`、`PricingPolicy` 与 `ModelRouter`** 插件。完整公共契约见 [PLUGIN_STANDARD.md](PLUGIN_STANDARD.md)；字段未来兼容按 `apiVersion` 管理。

## 1. 本版能做什么

- 把插件版本目录放进 `<workRoot>/plugins/<pluginId>/<pluginVersion>/`，运行中 `refresh` 发现并校验；
- 显式启用后注册工具；多个插件按工具名**共存追加**，工具被调用时才执行该插件代码；
- 同插件可保留多个版本，不重启 JVM 热升级/降级；失败候选保留旧活动版本；
- 停用/卸载撤销该插件的工具与在途调用；工具调用和终态结果持久记录；
- 通过 `ModelProvider` 槽位贡献自定义模型协议/连接器；内核自带的 OpenAI 兼容连接器不依赖插件；
- 通过 `PricingPolicy` 槽位替换费用估算算法；同一时刻只允许一个 active 计价插件，内置持久价目表始终作为故障回退；
- 通过 `ModelRouter` 槽位替换 **Auto 模式**的内置复杂度路由（单 active 排他）；内置 Auto 按模型成本/性能星在简单任务选最便宜、复杂任务选最强；手选具体模型默认锁定并绕过路由；不启用插件时内置 Auto 仍可用，插件异常/超时/非法决策自动回退内置决策；
- 无插件或全部插件坏掉时，核心文件/命令/健康 API、以及内置工具照常工作。

**不在 0.0.6.0**：进程外/跨语言插件、MCP、除 `ToolProvider`/`ModelProvider`/`PricingPolicy`/`ModelRouter` 外的槽位、UI 插件管理页、市场安装、沙箱。Java 进程内插件能执行任意代码，只应安装你信任的插件。

## 2. 目录与清单

```text
<workRoot>/plugins/<pluginId>/<pluginVersion>/
  taiyan-plugin.json
  lib/
    your-plugin.jar        # 可多个 jar；自带独有依赖
```

工具示例见仓库 [`examples/plugins/echo-tool/taiyan-plugin.json`](../../examples/plugins/echo-tool/taiyan-plugin.json)；计价策略示例见 [`examples/plugins/pricing-sample/taiyan-plugin.json`](../../examples/plugins/pricing-sample/taiyan-plugin.json)；路由样例见 [`examples/plugins/complexity-router-sample/taiyan-plugin.json`](../../examples/plugins/complexity-router-sample/taiyan-plugin.json)：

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
- `slots` 支持 `"ToolProvider"`、`"ModelProvider"`、`"PricingPolicy"` 与 `"ModelRouter"`；也可写 `{"slot":"ToolProvider","keys":["工具名",...]}`、`{"slot":"ModelProvider","keys":["提供方名称",...]}`、`{"slot":"PricingPolicy","keys":["策略名称",...]}` 或 `{"slot":"ModelRouter","keys":["路由名称",...]}`，此时实际注册键集合必须与该槽位的 `keys` 精确一致。声明了什么槽位就必须注册至少一个对应实现；只注册 `ModelProvider`/`PricingPolicy`/`ModelRouter`、不注册工具的插件合法。
- `configSchema` 支持 JSON Schema 子集：`type`（object/string/number/integer/boolean/array）、`properties`、`required`、`default`、`minimum`、`maximum`、`enum`、`items`。其他关键字会让清单判不合法，不静默忽略。
- `dependencies` 可选：`{ "required": ["其他插件ID"], "optional": ["..."] }`。缺必需依赖或出现环拒绝启用；可选依赖缺失不阻止启用（记录但本版不注入服务）。
- 只把目录放进去 **不会执行或启用** 插件。校验通过后状态是 `validated`，需显式 `enable`。

## 3. Java API（`com.zhiyong.HuJing.AetherEvolve.plugin.api`）

编译插件只需 `target/aether-0.0.6.0-plugin-api-0.1.jar`；API 只依赖 JDK，不暴露 Spring/Jackson/SLF4J。

| 类型 | 作用 |
|---|---|
| `TaiyanPlugin` | `start(PluginContext)` 注册/初始化；`stop()` 释放自己的资源 |
| `PluginContext` | `pluginId/pluginVersion/config/logger/usage/executor/register(ToolProvider)`、`register(ModelProvider)`、`register(PricingPolicy)` 与 `register(ModelRouter)` |
| `ToolProvider` | `descriptor()` + `invoke(ToolInvocation, CancellationToken)` |
| `ToolDescriptor` | 工具名、描述、inputSchema、`read/ensure/sideEffect`、默认/最大超时、是否幂等 |
| `ToolInvocation` | `toolCallId/toolName/arguments/taskId/attemptId/idempotencyKey` |
| `ToolResult` | `succeeded/failed/timedOut/canceled/unknown`，`output`、错误、logRef、产物、usage 等 |
| `CancellationToken` | `isCancellationRequested()`、`onCancel(...)`、`throwIfCancelled()` |
| `ModelProvider` | `descriptor()` + `invoke(ModelRequest, ModelStreamListener, CancellationToken)`；与工具共用按代提交/回滚/撤销生命周期 |
| `ModelProviderDescriptor` | `name`（唯一键）、`displayName`、`apiStyle`（默认 `openai-completions`）、`description` |
| `ModelRequest` | `model`、OpenAI 形状的 `messages`/`tools`/`toolChoice`、`stream`、原样透传的全部额外 `options` |
| `ModelResponse` | `id/model/provider/choices/usage`；`ModelChoice` 含 `content/reasoningContent/finishReason/toolCalls`，`ModelUsage` 含 prompt/completion/total/cached/reasoning tokens |
| `ModelStreamListener` | `onTextDelta`、`onReasoningDelta`、`onToolCallDelta(index,id,name,argumentsDelta)`；均有空实现 |
| `PricingPolicy` | `descriptor()` + `quote(PricingRequest)`；估算费用，异常/超时/非法结果/币种不符由宿主回退内置价目表 |
| `PricingPolicyDescriptor` | `name`（单策略内的唯一键）、`displayName`、`description` |
| `PricingRequest` | 宿主币种、providerId/providerSource/model 与可空的 prompt/completion/total/cached/reasoning tokens |
| `PricingQuote` | 与宿主币种一致的非负 promptCost/completionCost/totalCost 与可选 note；货币不是账单 |
| `ModelRouter` | `descriptor()` + `route(ModelRouteRequest)`；为 `routing=auto` 的调用选择最终 provider/model；异常/超时/非法决策由宿主回退内置复杂度决策；锁定调用不会进入插件 |
| `ModelRouterDescriptor` | `name`（单策略内唯一键）、`displayName`、`description` |
| `ModelRouteRequest` | 调用 ID、请求来源、形状元数据（`stream`/`hasTools`/`messageCount`/`imageCount`/`textChars`）、复杂度提示 `complexity`（`simple`/`complex`）、默认目标、候选目标；不包含提示词/图片正文或 SK |
| `ModelRouteCandidate` | `providerId`、`providerSource`、`model`、可空 `contextLength`、`multimodal`、`selectedForChat`、`costStars`（1–10）、`performanceStars`（1–10） |
| `ModelRouteDecision` | `providerId`、`model`、`reason`；目标必须等于默认目标或出现在候选中 |
| `Registration` | `close()` 可撤下本次注册；不手动关闭也会随插件撤销 |

- `PluginContext.config()` 返回当前有效配置只读快照。**每次调用重新读取**即可让同版本热配置在下次调用生效；宿主不自动迁移你缓存的值。
- `ctx.executor()` 返回本插件生命周期的受管执行器；停用/卸载会`shutdownNow`。建议插件不要自建无主线程。
- `ctx.logger()` 输出自动带插件 ID/版本；`ctx.usage().report(UsageReport)` 记入核心 INFO。0.0.5.0 的模型 Token 账本由宿主在 provider 解析后的调用路径强制写入，计价插件只负责估算算法，不能自行写账本或伪造用量。
- 登记不等于执行；只有对应工具被实际 invoke 才进入插件代码。工具表键名必须全局唯一，内置工具不可被插件同名覆盖。

### 3.1 模型提供方（`ModelProvider`，0.0.4.0）

- `descriptor().name()` 是全局唯一键；不同插件同名、或插件占用内置配置源 id 都拒绝启用，回滚本次候选。插件提供方只在 `GET /api/v1/models` 的 `pluginProviders` 列出，**不参与内置/自定义源按模型 id 的自动匹配**；调用 `POST /api/v1/models/chat?provider=<name>`（或 body 里 `provider`）显式指定。
- `invoke` 必须返回归一化的 `ModelResponse`；流式请求时把增量通过监听器发出，并在返回的 response 中给出最终完整结果与 usage（没有 usage 就如实给 null，不要伪造 token）。取消通过 `CancellationToken` 协作检查；`CancellationException` 或中断应尽快结束。
- `messages`/`tools` 保持标准 OpenAI JSON 形状（含 `image_url` content parts）；`options` 收集所有非标准控制字段，不做白名单或裁剪。宿主负责请求解析、持久调用记录、日志、错误码归一化和调用 `model-calls/{callId}/cancel`。
- 插件连接器自行处理其厂商协议、鉴权、重试/流解析与错误。官方内置连接器仍是 OpenAI 兼容协议；标准 OpenAI 兼容源优先用配置项，只有厂商协议不兼容或需要特殊行为时才需要写 `ModelProvider` 插件。宿主会保存请求/响应与 usage、强制写 SQLite Token 账本，并保存调用时的价格快照。多源选路由 0.0.6.0 的独立 `ModelRouter` 槽承担（见 3.3），`ModelProvider` 本身不参与按模型 id 的自动匹配。

### 3.2 计价策略（`PricingPolicy`，0.0.5.0）

- `PluginContext.register(new PricingPolicy() {...})` 注册时，插件清单必须声明 `PricingPolicy` 槽位；`descriptor().name()` 要匹配 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`。一个插件最多注册一个 `PricingPolicy`；同一时刻整个宿主只允许一个 active 计价插件，第二个占用者以 `PRICING_POLICY_OCCUPIED` 拒绝并保留原策略。
- `quote(PricingRequest)` 使用请求里的 `currency` 和 usage 事实估算费用，返回 `PricingQuote`。缺失 token 在 `PricingRequest` 中保持 `null`，不要当作真实 0；若无法可靠估算可以抛错，宿主将回退内置价目表并把 `pricing.fallback=true` 与原因写入账本。宿主对插件调用设置 1500ms 超时，异常、超时、非法/负值成本、币种与宿主不一致都只触发回退，不影响模型调用本身。
- 内置价目表（`<workRoot>/.aether/pricing/price-table.json`）是永久保底，不依赖插件；默认只给 `basalt-local` 配置 `*` 模型的 0 价，未匹配源标记 `unpriced`。`GET/PUT /api/v1/pricing` 读取/更新规则；账本已有记录后本版禁止更改币种。每次调用将价格和策略来源（如 `plugin:<id>@<version>:<name>` 或 `builtin:price-table`）写入 SQLite 快照，后续改价不改写历史。
- 参考实现见 [`examples/plugins/pricing-sample`](../../examples/plugins/pricing-sample/README.md)：固定 per-million 价格，`mode=throw` 用于验证故障回退。

### 3.3 模型路由（`ModelRouter`，0.0.6.0）

- 想从零编写并打包自己的路由插件、以及安装后如何热配置、重载同版本代码、升级/替换和回到内置策略，见独立教程 [模型路由与自定义 ModelRouter 插件指南](MODEL_ROUTING_GUIDE.md)；本节是契约摘要。
- **先分模式**：`POST /api/v1/models/chat` 的 body `routing` 为 `auto` 才执行路由（聊天页右下角选 **Auto**）；省略或 `routing=locked` 表示**锁定**显式 provider/model，内置和插件路由都不会运行（`routing.status=locked`、`router=explicit:model-lock`）。默认是锁定模式，因此手选某个模型可以锁住性能/成本，路由不是必需的，也不是唯一的策略来源。
- **内置 Auto 策略**（`builtin:complexity`，不用装插件即存在）：宿主按确定性启发式计算 `complexity`（有 tools、有图片、`textChars > maxSimpleChars`、`messageCount > maxSimpleMessages` 或用户文本命中 `complexKeywords` 即 `complex`，否则 `simple`）；`simple` 选候选 `costStars` 最低者，`complex` 选 `performanceStars` 最高者；并列依次偏好更高性能/更低成本、默认目标、候选顺序。成本/性能星全部默认 **5/5**，在模型页“编辑模型”弹窗或 `PUT /api/v1/models/providers/{id}/model-preferences` 登记（1–10 整数，`costStars`/`performanceStars`）；全部 5/5 或并列时保持默认目标，**不会随机改投**。阈值/关键词通过 `GET/PUT /api/v1/routing` 热更新。默认目标就是请求的 provider/model（或按模型 id 匹配到的源）；可用性只来自启用配置源中已拉取清单的模型，另加默认目标本身。
- **插件替代**：`PluginContext.register(new ModelRouter() {...})` 注册时清单必须声明 `ModelRouter` 槽位；`descriptor().name()` 要匹配 `[A-Za-z0-9][A-Za-z0-9_.-]{0,63}`。一个插件最多注册一个 `ModelRouter`；整个宿主同一时刻只允许一个 active 路由插件，第二个占用者以 `MODEL_ROUTER_OCCUPIED` 拒绝并保留原路由。停用/卸载后 Auto 调用回到内置策略。宿主在默认目标解析成功后才调用插件（默认目标解析失败保持原错误，不进入路由）。
- `route(ModelRouteRequest)` 返回 `ModelRouteDecision(providerId, model, reason)`。`request.defaultTarget()` 是默认目标；`request.candidates()` 是所有启用配置源中已拉取清单的模型（按 `providerId+model` 去重，若默认目标是插件提供方或尚未发现的显式模型也追加），`providerSource` 为 `config`/`plugin`，`contextLength`/`multimodal` 取有效偏好，`selectedForChat` 只表示聊天页是否勾选（**并非**调用许可限制），`costStars`/`performanceStars` 是当前有效星级。模型源停用或未拉取清单时不会进入候选。多源、每源多模型时插件可自行按星级、来源、业务规则选择；本版不传提示词正文/图片 data URL/工具参数/SK，也不回调成功/失败或提供健康度。
- 决策目标必须等于 `defaultTarget` 或命中候选中某个 `providerId+model`；返回 `null`、抛异常、超过 `aether.routing.plugin-timeout-ms`（默认 1000ms）或返回未知目标都会回退**内置复杂度决策**（不是随机目标），路由失败不会使模型调用失败。被选中的实际目标由宿主按显式 provider 解析并把请求的 `model` 换成该目标模型后只调用一次。
- 记录位置：`GET /api/v1/model-calls/{callId}` 的 `routing`、`/api/v1/models/chat` 响应（非流式顶层、SSE `response` 事件）与 O0 `model.call.*` payload 包含 `{status, router, requestedProviderId, requestedModel, defaultProviderId, defaultModel, selectedProviderId, selectedModel, changed, complexity, complexityReason, reason, fallbackReason}`；`status` 为 `locked|direct|unchanged|routed|fallback`。`GET /api/v1/routing` 与 `GET /api/v1/models.routing` 报告 `builtinRouter`（配置/阈值/关键词）与 `activePluginRouter`。INFO 日志记 `model.route.decided`，失败回退记 WARN `model.route.fallback`。Token 账本、计价、日志和 O0 事件都按实际 provider/model 归属；账本不重复记账。
- 官方参考样例：[`examples/plugins/complexity-router-sample`](../../examples/plugins/complexity-router-sample/README.md)（插件 ID `taiyan.official.complexity-router`，版本 `1.0.0`）。只配置 `mode`（`normal|throw`，`throw` 故意抛错验证回退）；规则读取 `request.complexity()` 与候选星级：简单选 `costStars` 最小、复杂选 `performanceStars` 最大，并列同内置次序；候选都来自宿主，不写死模型名。它是可停用/替换的样板，不是唯一机制。
- **边界**：宿主不重试被路由目标的上游失败（按既有 `MODEL_*` 错误返回并记录实际目标，避免重复计费/重复流式输出）；不维护跨请求熔断/权重/健康度状态；复杂度是结构/关键词启发式而非语义模型。更复杂策略留给后续官方/社区插件。路由到不同目标时聊天页在收到最终响应后把助手消息显示的模型/provider 更新为实际目标，调用记录保留请求/默认/实际目标。

## 4. 构建示例插件

先构建核心（见[快速开始](../getting-started.md)），再在仓库根：

```powershell
# Windows PowerShell（加载 JDK 后）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\complexity-router-sample\build.ps1
```

```sh
# Linux / macOS
sh examples/plugins/echo-tool/build.sh
sh examples/plugins/pricing-sample/build.sh
sh examples/plugins/complexity-router-sample/build.sh
```

脚本用 `javac --release 25` 针对 SDK jar 编译，产出：

```text
examples/plugins/echo-tool/build/org.example.echo-tool/1.0.0/
  taiyan-plugin.json
  lib/echo-tool-1.0.0.jar

examples/plugins/complexity-router-sample/build/taiyan.official.complexity-router/1.0.0/
  taiyan-plugin.json
  lib/complexity-router-1.0.0.jar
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

# 路由样例：复制 examples/plugins/complexity-router-sample/build/taiyan.official.complexity-router/1.0.0
# 到 <workRoot>/plugins/taiyan.official.complexity-router/1.0.0/ 后刷新并启用；
# 只在请求 routing=auto（聊天页选 Auto）时生效；mode=throw 可验证故障回退到内置复杂度决策
Invoke-RestMethod "$base/api/v1/plugins/refresh" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/taiyan.official.complexity-router/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"mode":"normal"}}'
Invoke-RestMethod "$base/api/v1/routing" -Headers $auth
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

0.0.6.0 的插件槽位为 `ToolProvider`（共存追加）、`ModelProvider`（按名称排他）、`PricingPolicy`（单 active 排他，占位冲突返回 `PRICING_POLICY_OCCUPIED`）与 `ModelRouter`（单 active 排他，占位冲突返回 `MODEL_ROUTER_OCCUPIED`）；内置模型连接器、内置价目表和内置 Auto 复杂度路由属于核心保底，不依赖插件。锁定模型（不传 `routing=auto`）不进入任何路由。0.0.5.1 的 O0 执行观测与 0.0.5.2 的 Chat Lite/模型源配置页均不改变插件 API；0.0.6.0 新增 `ModelRouter` API、模型成本/性能星偏好与 `GET/PUT /api/v1/routing`（仍为 `apiVersion=0.1`）；其余无保底槽位/有序链由后续真实槽位按统一标准接入。

## 7. 调用结果、取消与日志

- 成功：`status=succeeded, ok=true, output=...`；业务/插件错误：`failed`，超时：`timedOut`，取消：`canceled`，有副作用结果不明：`unknown`。
- 大输出只带有限预览并标`truncated/outputBytes`，完整输出保存到工作根内相应日志路径（`logRef`）。
- `POST /api/v1/tools/{name}/invoke`的`timeoutMs`超出工具上限会被夹到`timeoutMaxMs`；负值拒绝。请求可选`Idempotency-Key`，宿主记录并传入插件；`command`保持原有幂等语义，通用跨重启幂等账本本版不承诺，`sideEffect`未知不自动重试。
- 每次调用开始与终态都写持久记录；`log.info`记录`tool.invoked`、owner/版本、参数、结果/错误、耗时；`ctx.logger()`和`ctx.usage()`也进入同一宿主日志。

## 8. 本版已知限制

- Java插件是受信任代码，不是安全沙箱；只装你信任的来源。无签名验证、权限隔离、资源配额。
- 插件依赖必须自带在自身`lib/`；宿主Spring/Jackson/Logback等实现默认不向插件暴露。同一库不同版本分别放各自插件的lib可隔离；共享单例服务以后作为明确公共SPI开放。
- 仅支持JDK25+运行的Java进程内插件；不提供Python/Node/Go运行时或远程插件。
- 插件`ModelProvider`只在模型调用经`/models/chat`显式选择时生效；不会自动成为某个云厂商SK的默认实现，也不会跳过上游真实错误或伪造模型能力。
- `PricingPolicy` 是估算算法而不是账单系统；插件失败、超时、币种错误或返回非法值会回退内置价目表并记录 fallback，不能靠计价插件阻断模型调用。账本币种锁定后本版不支持运行时跨币种换算。
- `ModelRouter` 只负责从宿主给出的候选中挑一个目标，不能直接调用上游或写账本；本版不向路由插件传递提示词/图片正文，不做跨请求熔断状态、健康度学习或目标失败自动重试。成本/性能星默认全 5/5，是用户登记的路由偏好而非账单；只有 `routing=auto`（聊天页 Auto）才路由，手选具体模型即锁定不该被改投。路由到不同目标时聊天页会在收到最终响应后显示实际模型/provider；调用记录与 O0 事件保留请求、默认与实际目标。
- `stop()`/在途调用以协作取消为主；阻塞不响应中断的恶意/坏插件可能让该调用线程自然存活，但宿主会按时记录终态继续服务，不阻塞管理操作。GC立即回收classloader不作承诺。
- 当前登录仍是开源样板单管理员/Bearer开发认证，不要将管理API暴露公网。
