# Complexity Router Sample（官方 `ModelRouter` 参考插件）

> 想写自己的路由插件、或需要重新挂载/替换/调试插件，请看独立教程 [模型路由与自定义 ModelRouter 插件指南](../../../docs/plugins/MODEL_ROUTING_GUIDE.md)。本 README 侧重这个官方样例本身。

这是 0.0.6.0 新增 `ModelRouter` 槽位的官方参考样例，插件 ID `taiyan.official.complexity-router`、版本 `1.0.0`。它不写死模型名，而是从候选的**成本星 / 性能星（1–10 星，用户在模型编辑中登记）**里选择目标：

- **简单任务 → 成本星最低的候选**（并列时性能星更高者优先，再并列偏好调用方默认目标/候选顺序）；
- **复杂任务 → 性能星最高的候选**（并列时成本星更低者优先，再并列偏好默认目标/候选顺序）。

因此**只有一个 LLM 源、但有多个模型时也会按复杂度路由**；以后有多个源、每个源多个模型时同样适用。**所有模型的成本/性能星默认都是 5/5**，内核不预设谁贵谁强；请按实际去“模型 → 编辑模型”或 API 给最便宜/最强的模型登记差异星级（例如把 `Qwen4-35B-A3B` 设为成本 3 / 性能 6，把 `Qwen3.8-Flash-Next` 设为成本 8 / 性能 9），之后简单任务就会落到最便宜候选、复杂任务落到最强候选——它们都在同一个 `basalt-local` 源里。若全部 5/5 或并列，则保持默认目标，不会随机改投。星级是用户登记的路由偏好，不是账单或厂商实测。

插件不直接调用模型，也不直接写 Token 账本或调用记录；只做单 active 排他的路由决策，可被停用/升级/替换。不启用插件时，内核自带的内置复杂度路由用同一套星级规则（见下方）。

## 规则

1. 宿主先按 0.0.4.0 规则解析默认目标（聊天页/API 请求的源+模型）；默认目标无法解析时按原错误失败，不进入路由。
2. 宿主按确定性启发式计算复杂度提示：有 `tools` → 复杂；有图片 → 复杂；消息文本总字符数超过 `maxSimpleChars`（默认 2000）→ 复杂；消息数超过 `maxSimpleMessages`（默认 6）→ 复杂；用户文本命中可配置的复杂意图关键词（如“分析”“设计”“证明”“step by step”“debug”等）→ 复杂；否则简单。它是可解释的启发式，不是语义分类器。
3. 本插件按复杂度读取候选星级选目标：简单取 `costStars` 最小，复杂取 `performanceStars` 最大；并列按上述次序裁决。目标一定来自宿主候选（已启用配置源中已拉取模型清单的模型，加上默认目标本身），不会凭空选择。
4. 若选中的目标与默认目标相同 → `unchanged`；不同 → 交给宿主解析并实际调用。`mode=throw` → 故意抛错，宿主回退到**内置复杂度路由**的决策（`fallback`），不会随机改投。

## 配置

| 配置项 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `mode` | `normal` / `throw` | `normal` | `throw` 故意让路由失败，用于验证回退内置复杂度路由 |

模型选择不再通过插件配置写死模型名，而是来自模型偏好里的星级。配置在每次调用时读取当前快照，同版本热更新下一次调用生效，不需要重启 JVM。提示词正文、图片 data URL、工具参数与 SK 不会传给插件；插件只收到形状元数据、复杂度提示、候选目标及其星级。

## 与内置默认的关系

- **不启用任何路由插件**：内核内置复杂度路由 `builtin:complexity` 生效。默认启用、每次模型调用都判断复杂度并按星级在全部候选中选最便宜/最强（并列偏好默认目标）。复杂度阈值与关键词保存在 `<workRoot>/.aether/routing/router.json`，可通过 `GET/PUT /api/v1/routing` 热更新；成本/性能星通过 `PUT /api/v1/models/providers/{id}/model-preferences`（模型编辑弹窗）保存。
- **启用本插件**：插件替代内置决策；规则默认等价（同样按星级）。插件故障/超时/非法目标 → 回退**内置复杂度决策**并记录 `fallbackReason`，实际执行的档位与原因写入调用记录、O0 事件与日志。
- **默认目标**始终是调用方请求的源+模型（例如聊天页右下角所选）；它作为并列偏好与 `unchanged` 的参照。路由改投后，聊天页在收到最终响应后会把助手消息显示的模型/provider 更新为实际目标，Token 账本/计价/O0 也按实际目标归属。即使只启用一个 `basalt-local` 源，简单与复杂任务也会确定性地落到不同档位，不会随机挑。

## 模型成本/性能星（1–10）

- 在模型页“编辑模型”弹窗中设置两个星级滑块：**成本**（星越高代表成本越高）与 **性能**（星越高代表性能越强）。`GET /api/v1/models` 的每个模型视图带 `costStars` / `performanceStars` 与来源（`manual`/`default`）。
- 默认：**全部模型成本 5 / 性能 5**；未登记时用默认 5/5，手动保存后以你的登记为准。请把最便宜和最强的模型登记出差异，其他平庸模型保持 5 即可。星级是路由偏好，不是 Token 计价/账单依据（费用估算仍由 `PricingPolicy`/内置价目表负责）。
- 路由候选来自全部启用配置源中已拉取清单的模型；“加入聊天”只决定聊天页手动下拉框是否显示该模型，并不限制路由使用它（文档与记录均明示）。

## 构建

先构建核心（生成 SDK jar 和核心包）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1 -Offline
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\complexity-router-sample\build.ps1
```

Linux/macOS：

```sh
sh scripts/build.sh
sh examples/plugins/complexity-router-sample/build.sh
```

Windows 构建脚本默认使用 `target\aether-0.0.8.0-plugin-api-0.1.jar`，可用 `-ApiJar` 指定其他 SDK 路径。产物位于：

```text
examples/plugins/complexity-router-sample/build/taiyan.official.complexity-router/1.0.0/
  taiyan-plugin.json
  lib/complexity-router-1.0.0.jar
```

## 安装、启用、停用

把上面整个 `1.0.0` 目录复制到 `<workRoot>/plugins/taiyan.official.complexity-router/1.0.0/`，然后：

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

Invoke-RestMethod "$base/api/v1/plugins/refresh" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/taiyan.official.complexity-router/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"mode":"normal"}}'
Invoke-RestMethod "$base/api/v1/routing" -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/taiyan.official.complexity-router/disable" -Method Post -Headers $auth
```

示例：给内置 Basalt 的两个模型登记星级（也可在模型页弹窗操作）：

```powershell
Invoke-RestMethod "$base/api/v1/models/providers/basalt-local/model-preferences" -Method Put -Headers $auth -ContentType 'application/json' -Body '{"modelId":"Qwen4-35B-A3B","costStars":3,"performanceStars":6}'
Invoke-RestMethod "$base/api/v1/models/providers/basalt-local/model-preferences" -Method Put -Headers $auth -ContentType 'application/json' -Body '{"modelId":"Qwen3.8-Flash-Next","costStars":8,"performanceStars":9}'
```

`GET /api/v1/routing`（以及 `GET /api/v1/models` 的 `routing` 字段）报告内置默认配置 `builtinRouter` 与当前 `activePluginRouter`。启用本插件后 `activePluginRouter.source` 为：

```text
plugin:taiyan.official.complexity-router@1.0.0:complexity-router
```

## 记录与观察

- `/api/v1/models/chat` 响应（非流式顶层、SSE `response` 事件）、`GET /api/v1/model-calls/{callId}` 与 O0 `model.call.started/completed` 事件 payload 都带 `routing`：
  `{status, router, requestedProviderId, requestedModel, defaultProviderId, defaultModel, selectedProviderId, selectedModel, changed, complexity, complexityReason, reason, fallbackReason}`。
- `routing.router` 区分 `builtin:complexity`、`builtin:single-source`（内置禁用时）与 `plugin:<id>@<version>:<name>`；`status` 为 `direct`（内置策略未改投/被禁用）、`unchanged`（策略评估后保持默认）、`routed`（改投）或 `fallback`（插件故障，回退内置决策）。
- `complexity` 为 `simple`/`complex`，`complexityReason` 说明命中的信号（如 `keyword: 证明`、`textChars 5000 > maxSimpleChars 2000`、`tools present`）。
- INFO 日志 `model.route.decided` 与 WARN 日志 `model.route.fallback` 带 `callId`、路由来源、请求/默认/实际目标、复杂度与原因（原因含所选模型的成本/性能星）。
- Token 账本、计价来源与调用日志按**实际**模型/provider 归属；账本不重复记账。

## 故障回退演示

把同一启用配置改为 `mode=throw`（无需重启）：

```powershell
Invoke-RestMethod "$base/api/v1/plugins/taiyan.official.complexity-router/versions/1.0.0/enable" -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"mode":"throw"}}'
```

下一次请求：插件抛错后回退内置决策 → 简单任务仍落成本星最低的档位、复杂任务落性能星最高的档位（按你当前登记的星级）；`routing.status=fallback`、`fallbackReason` 含 `intentional router failure`、`reason` 为 `builtin-complexity: ...`。把 `mode` 改回 `normal` 后下一次调用恢复插件路由。

## 边界（必须知道）

- 候选只来自**启用配置源中已拉取模型清单**的模型；默认目标自身也会补进候选。未设置星级的模型使用默认 5/5；并列时偏好默认目标，因此不会随机切换。
- **上游目标失败不自动改投**：如果选中的档位实际不可达/报错，该次模型调用按既有模型错误失败并记录实际目标，宿主不会静默重试另一个档位/来源（避免重复计费与重复流式输出）。只有路由插件自身异常、超时（默认 1000ms，`aether.routing.plugin-timeout-ms` 可调）、返回 `null` 或非法目标才回退内置决策。
- 复杂度判断是结构性启发式（工具/图片/字符数/消息数/关键词），不是真正的语义难度理解；阈值/关键词由 `PUT /api/v1/routing` 配置。星级选目标是“最便宜/最强”的简单样板，不是多目标优化（成本/质量/速度/延迟/成功率/健康度）或跨请求熔断；这些留给后续官方/社区 `ModelRouter` 插件。
- 只有一个路由插件可以 active（`MODEL_ROUTER_OCCUPIED`）；同插件注册多个 `ModelRouter` 非法（`MODEL_ROUTER_INVALID`）。
- 这是受信任的 Java 进程内插件，不是沙箱；只安装你信任的插件。
