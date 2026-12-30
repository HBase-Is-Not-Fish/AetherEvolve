# 模型路由与自定义 ModelRouter 插件指南（0.0.6.0）

> 适用核心：`0.0.6.0` ｜ 插件 API：`0.1` ｜ 插件 SDK：`target/aether-0.0.8.0-plugin-api-0.1.jar` ｜ 许可：Apache License 2.0
> 本指南把三件事放在一起讲：**官方内置的默认路由机制**、**如何写自己的 `ModelRouter` 插件**、**如何安装与重新挂载/替换插件**。接口总表与生命周期细节见 [JAVA_PLUGIN_GUIDE.md](JAVA_PLUGIN_GUIDE.md)，公开契约见 [PLUGIN_STANDARD.md](PLUGIN_STANDARD.md)。
> 官方参考实现：[`examples/plugins/complexity-router-sample`](../../examples/plugins/complexity-router-sample/README.md)（插件 ID `taiyan.official.complexity-router`，版本 `1.0.0`）。

## 0. 一张图看懂

```text
POST /api/v1/models/chat
  │  body.routing 不是 "auto"  ──► 锁定显式模型（默认；绕过所有路由）
  │  body.routing == "auto"   ──► Auto
  ▼
宿主解析默认目标（请求的 provider/model 或按 model id 找到的源）
  │  解析失败：按原模型错误失败，不进入路由
  ▼
宿主计算形状元数据与复杂度提示 → ModelRouteRequest
  │
  ├─ 当前有 active ModelRouter 插件？
  │     是 ─► plugin.route(request)
  │              ├─ 返回合法目标 ─────────────► 使用该目标
  │              └─ 抛错/超时/返回 null/非法目标 ─► 回退内置决策
  │     否 ─► 内置复杂度路由 builtin:complexity
  ▼
宿主解析最终目标，只发起一次模型调用
  ▼
调用记录 / O0 / Token 账本 / 聊天显示 / 日志 —— 均按“实际目标”归属
```

- 路由机制**只选择目标**，不调用模型、不写 Token 账本、不重试上游失败；模型调用、计价、记录全部由宿主完成。
- 内置策略不依赖插件，永远作为保底；插件可替换它，插件故障时回退它。两者是“替换/回退”关系，不是链式叠加。
- 路由是可选的：手选具体模型锁定、选 Auto 用内置、选 Auto 用自定义插件，都是合法用法。

## 1. 锁定与 Auto：什么时候才会路由

`POST /api/v1/models/chat` 的 body 里：

| `routing` 取值 | 行为 | 记录的 `routing.status` / `router` |
|---|---|---|
| 省略、留空、`"locked"` 或 `"manual"` | **锁定**请求指定的 provider/model；不计算复杂度、不调用内置路由、不调用插件 | `locked` / `explicit:model-lock` |
| `"auto"` | 进入 Auto 路由（有 active 插件则由插件决策，否则用内置） | `routed` / `unchanged` / `fallback` 等，见下 |
| 其他值 | 400 `MODEL_REQUEST_INVALID` | — |

- **手选具体模型 = 锁定**：聊天页下拉框选择具体模型时，请求不带 `routing`（或带 `locked`）；即使发的是“分析/证明/超长文本”也不会改投。换模型即换锁定的模型。
- **聊天页选 Auto 才带 `routing: "auto"`**：Auto 模式下，前端会把当前**第一个已加入聊天的模型**作为请求的默认目标（界面在下拉框下方显示“默认目标 …”）。默认目标只是并列偏好与回退参照，**不是**“必须用它”。
- API 调用方可以自己指定默认目标（请求显式 provider + model；或只给 model 由宿主按已发现源解析）。默认目标无法解析时不进入路由，保留原错误。
- 路由的 `routing` 结果（响应顶层或 SSE `response` 事件、`GET /api/v1/model-calls/{callId}`、O0 `model.call.*`、调用记录摘要）包含：
  `status`、`router`、`requestedProviderId`、`requestedModel`、`defaultProviderId`、`defaultModel`、`selectedProviderId`、`selectedModel`、`changed`、`complexity`、`complexityReason`、`reason`、`fallbackReason`。
  - `status=locked`：锁定，未路由；
  - `status=routed`：策略选择了与默认目标不同的目标；
  - `status=unchanged`：策略评估后保持默认目标；
  - `status=fallback`：插件失败，回退到内置决策（`router` 仍记插件来源、`reason` 是内置决策、`fallbackReason` 是插件失败原因）；
  - `status=direct`：内置策略被禁用时，Auto 直接保持默认目标。
- 实际调用的 provider/model 用于上游请求、日志、调用记录、Token 账本、计价、O0 和聊天消息上显示的模型。

## 2. 官方内置默认路由机制（不装插件也一直可用）

内置策略名为 `builtin:complexity`。它由两部分组成：**确定性复杂度启发式**，以及**按用户登记的成本/性能星选择候选**。

### 2.1 复杂度判断：simple 还是 complex

对整次请求按以下顺序检查；**任一命中就是 `complex`**，全部不命中才是 `simple`：

| 顺序 | 信号 | 规则 | 是否可关 |
|---:|---|---|---|
| 1 | 工具 | 请求带非空 `tools` | 配置 `complexIfTools=false` 可关 |
| 2 | 图片 | 请求消息的 content parts 里出现类型名含 `image` 的部分（`image_url` 等），**任何消息**里的都算 | 配置 `complexIfImages=false` 可关 |
| 3 | 文本长度 | **整次请求**所有消息的文本总字符数 `> maxSimpleChars`（默认 `2000`） | 阈值可调 |
| 4 | 消息条数 | `messages` 数组长度 `> maxSimpleMessages`（默认 `6`） | 阈值可调 |
| 5 | 意图关键词 | **只检查 `role=user` 的消息文本**，包含任一 `complexKeywords` 词条即命中（转小写后的子串匹配） | 关键词列表可调 |
| — | 以上都不命中 | `simple` | — |

默认 `complexKeywords`（共 30 项）：

`分析`、`设计`、`证明`、`推理`、`规划`、`比较`、`对比`、`架构`、`重构`、`优化`、`排查`、`调试`、`实现`、`详细说明`、`一步一步`、`step by step`、`analyze`、`analyse`、`design`、`prove`、`reason`、`plan`、`architecture`、`refactor`、`optimize`、`debug`、`implement`、`compare`、`strategy`、`trade-off`

需要知道的行为细节：

- 这是**确定性、可解释的形状/关键词启发式**，不是语义分类器，也不调用其他模型；同一个请求永远得到同一个结果（除非配置/历史变化）。
- `textChars` 是**字符数**不是 token 数；中文一个字算 1。统计包含历史中的所有文本（用户、助手等角色），只有关键词检查限定在用户消息。
- 因为历史包含在本次请求里，**多轮对话会自然更容易变复杂**：历史里出现过的关键词会持续命中；图片、长历史也同理。阈值和关键词因此都可以配置。
- 每次判断的结论与原因写入 `routing.complexity` / `routing.complexityReason`，例如 `tools present`、`image input present`、`textChars 2031 > maxSimpleChars 2000`、`messages 7 > maxSimpleMessages 6`、`keyword: 分析`；简单时类似 `no tools/images/keywords, textChars 2 <= maxSimpleChars 2000, messages 1 <= maxSimpleMessages 6`。

### 2.2 内置配置：`GET/PUT /api/v1/routing`

配置持久化在 `<workRoot>/.aether/routing/router.json`，启动时自动加载；修改后下一次 Auto 调用立即生效，无需重启。`GET /api/v1/routing` 返回 `builtinRouter`、`activePluginRouter`（没有则为 `null`）、`pluginTimeoutMs` 等。

`PUT /api/v1/routing` 是**部分更新**（只改给出的字段，其余保留）；body 不能为空，未知字段/类型错误/越界返回 400 `ROUTING_CONFIG_INVALID`，**旧配置保持不变**。

| 字段 | 类型 | 默认 | 取值/说明 |
|---|---|---|---|
| `enabled` | boolean | `true` | `false` 时内置策略不再改投：Auto 保持默认目标，`status=direct`、`router=builtin:single-source`（若启用了插件，插件仍可生效） |
| `maxSimpleChars` | integer | `2000` | `1..1000000` |
| `maxSimpleMessages` | integer | `6` | `1..1000` |
| `complexIfTools` | boolean | `true` | 有 `tools` 是否算复杂 |
| `complexIfImages` | boolean | `true` | 有图片是否算复杂 |
| `complexKeywords` | string[] | 见 2.1 | 最多 100 项，每项非空、最多 64 字符，去除首尾空白并去重 |

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

# 查看当前内置阈值/关键词、插件超时与 active 路由插件
Invoke-RestMethod "$base/api/v1/routing" -Headers $auth

# 例：调高阈值并追加一个关键词
Invoke-RestMethod "$base/api/v1/routing" -Method Put -Headers $auth -ContentType 'application/json' -Body (@{
  maxSimpleChars = 4000
  maxSimpleMessages = 10
  complexKeywords = @('分析', '设计', '证明', '推理', '重构', '调试', 'debug', 'compare', '自定义关键词')
} | ConvertTo-Json)

# 关闭内置策略（Auto 保持默认目标；插件若启用仍按插件规则）
Invoke-RestMethod "$base/api/v1/routing" -Method Put -Headers $auth -ContentType 'application/json' -Body '{"enabled":false}'
```

> `PUT /api/v1/routing` 只控制**内置**策略，不修改、不启停插件。插件启用时 `builtinRouter` 仍在响应里用于展示和故障回退。

### 2.3 成本星、性能星与候选选择

- 每个模型有 `costStars` 与 `performanceStars`，范围 **1–10 整数**，**默认都是 5/5**。星越高代表成本越高 / 性能越强——这是**用户登记的路由偏好**，不是账单或厂商实测。
- 登记入口：模型页“编辑模型”弹窗中的两个滑块；或 `PUT /api/v1/models/providers/{id}/model-preferences`，body 例：
  `{"modelId":"Qwen4-35B-A3B","costStars":2,"performanceStars":5}`。
  传 `null`（或空字符串）清除手动登记、回到默认 5/5；非 1–10 整数或非法类型返回 400 `MODEL_CONFIG_INVALID`。网关/模型视图里可看到 `costStars`/`performanceStars` 与 `costStarsSource`/`performanceStarsSource`（`manual`/`default`）。
- **候选集合** = 所有启用模型源中**已拉取过模型清单**的模型（按 `providerId + model` 去重），再加上默认目标本身（如果它不在清单里）。**“加入聊天”只控制聊天页手动下拉框是否显示，不是路由许可**；未加入聊天的已发现模型同样可能被路由选中。模型源停用或尚未拉取清单时不会进入候选。
- 每个候选带有：`providerId`、`providerSource`、`model`、可空的 `contextLength`、`multimodal`、`selectedForChat`、`costStars`、`performanceStars`。星级和上下文/多模态取当前**有效**偏好（手动值优先，否则自动值）。
- 选择规则（内置与官方样例相同）：

  - **simple**：成本星最低者；并列时性能星更高者；再并列时优先默认目标；再并列按候选顺序。
  - **complex**：性能星最高者；并列时成本星更低者；再并列时优先默认目标；再并列按候选顺序。

- 因为并列时优先默认目标，**全部模型都是 5/5（或你登记的星级完全并列）时，Auto 保持界面显示的默认目标，不会随机改投**。想要有差异，请在模型页把便宜模型的成本星调低、把强模型的性能星调高。
- 举例（仅示例）：`Qwen4-35B-A3B` 设为成本 2 / 性能 5，`Qwen3.8-Flash-Next` 设为成本 8 / 性能 9，并且它们是当前最便宜/最强时：简单请求选前者，复杂请求选后者。如果还有其它源（含未加入聊天的模型）的星级更合适，它们也会参与竞争。
- 如果选中的目标最终无法解析（例如解析时源被停用），宿主会回退内置决策；内置禁用时则保持默认目标。**被选中的上游目标实际调用失败时不会自动改投另一个模型**（避免重复计费/重复流式输出）。

## 3. 编写自己的 `ModelRouter` 插件

### 3.1 适用形态与约束

- 本版实现的是**受信任的 Java 进程内插件**（清单 `entrypoints.java.kind = "in-process"`）。不是进程外/跨语言插件，也不是安全沙箱；插件能执行 JVM 内代码，只安装你信任的实现。
- 清单必须声明 `ModelRouter` 槽位；同一插件最多注册一个 `ModelRouter`；整个宿主同一时刻只能有一个 active 路由插件（单 active 排他）。
- `descriptor().name()` 必须匹配 `^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$`。
- 清单 `slots` 可用 `"ModelRouter"`，或用 `{"slot":"ModelRouter","keys":["路由名称"]}`；若带 `keys`，实际注册的 router 名称集合必须与其精确一致。
- 插件只为一个 `routing=auto` 的请求**选择目标**；它不调用模型、不写 Token 账本、不重试上游。宿主对每次路由决策设置超时（`aether.routing.plugin-timeout-ms`，默认 `1000` ms），插件应快速返回，不要阻塞在网络/磁盘等待上。
- 插件可注册与清单一致的其他已支持槽位；但路由部分仍然遵循上述单 active 规则。

### 3.2 SDK 契约

编译插件只需要纯 JDK 的 SDK：`aether-0.0.8.0-plugin-api-0.1.jar`。所有 API 类型在 `com.zhiyong.HuJing.AetherEvolve.plugin.api`。

| 类型 | 关键成员与含义 |
|---|---|
| `TaiyanPlugin` | `start(PluginContext)` 注册/初始化；`stop()` 释放自己的资源 |
| `PluginContext` | `register(ModelRouter)`；`config()` 当前有效配置只读快照；`logger()`；`executor()` 插件生命周期执行器 |
| `ModelRouter` | `descriptor()`；`route(ModelRouteRequest)` 返回 `ModelRouteDecision`，可抛异常 |
| `ModelRouterDescriptor` | `name`（键）、`displayName`、`description` |
| `ModelRouteDecision` | `providerId`、`model`、`reason`（≤500 字符）；目标必须等于 `request.defaultTarget()` 或命中某个候选 |
| `ModelRouteCandidate` | `providerId`、`providerSource`、`model`、`contextLength`、`multimodal`、`selectedForChat`、`costStars`、`performanceStars` |

`ModelRouteRequest` 提供的全部字段（**只有形状元数据，不包含提示词正文、图片 data URL、工具参数或 API key**）：

| 字段 | 含义 |
|---|---|
| `callId` | 本次模型调用 ID |
| `requestedProviderId` / `requestedModel` | 请求显式给出的源与模型 |
| `feature` / `caller` / `taskId` / `sessionId` | 调用归因（聊天页通常是 feature=chat、caller=vben-chat、sessionId=会话 ID） |
| `stream` | 是否流式请求 |
| `hasTools` / `messageCount` / `imageCount` / `textChars` | 请求形状：是否有工具、消息条数、图片数、文本总字符数 |
| `complexity` | 宿主按内置启发式算出的 `simple` 或 `complex` 提示；插件可参考、忽略或重算 |
| `defaultTarget` | 默认目标（同候选结构）；并列偏好与回退参照 |
| `candidates` | 候选列表（已启用配置源中已拉取清单的模型 + 默认目标，必要时去重/追加） |

插件拿到的是**每个请求的快照**；若要使用自己的配置，请在 `route()` 内每次读取 `context.config()`，这样同版本热更新配置会在下一次调用生效。`reason` 会进入调用记录/O0/日志，不要写入敏感内容或大段文本。

**返回与回退**：

- 返回 `null`、抛异常、超时（默认 1000ms）、返回未知目标，或目标在调用时无法解析 → 宿主回退到**内置复杂度决策**（`routing.status=fallback`，`fallbackReason` 记插件失败原因）。
- 回退不会让模型调用本身失败（除非最终模型调用自身失败）；插件故障不会被伪装成成功路由。
- 锁定请求（不带 `routing=auto`）根本不进入插件，因此不会受插件故障影响。
- 插件不需要、也无法通过返回值触发重试；宿主对选中目标只调用一次。跨请求熔断、健康度、延迟/成功率反馈、动态权重等不在本版宿主能力里——需要时可写进自定义策略，但宿主不会把调用结果回传给插件（本版契约无回调）。

### 3.3 完整示例：按“优先来源 + 星级”路由

下面是一个可独立编译的最小自定义路由插件：只在配置的 `preferProvider` 内按星级选择；若该来源没有候选，则保持默认目标。它不写死任何模型名。

目录（放在你的插件工程里，非公开仓库路径要求）：

```text
src/main/java/org/example/router/PreferSourceRouterPlugin.java
taiyan-plugin.json
```

`PreferSourceRouterPlugin.java`：

```java
package org.example.router;

import java.util.Map;

import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteCandidate;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteDecision;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouteRequest;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouter;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.ModelRouterDescriptor;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.PluginContext;
import com.zhiyong.HuJing.AetherEvolve.plugin.api.TaiyanPlugin;

public class PreferSourceRouterPlugin implements TaiyanPlugin {
    @Override
    public void start(PluginContext context) {
        context.register(new ModelRouter() {
            @Override
            public ModelRouterDescriptor descriptor() {
                return new ModelRouterDescriptor("prefer-source", "Prefer Source Router",
                        "Example router: pick by stars inside one preferred source, else keep the default target");
            }

            @Override
            public ModelRouteDecision route(ModelRouteRequest request) {
                Map<String, Object> config = context.config(); // 每次调用读取当前快照，支持同版本热配置
                String preferred = String.valueOf(config.getOrDefault("preferProvider", ""));
                boolean simple = "simple".equals(request.complexity());
                ModelRouteCandidate best = null;
                for (ModelRouteCandidate candidate : request.candidates()) {
                    if (!preferred.isBlank() && !preferred.equals(candidate.providerId())) {
                        continue;
                    }
                    if (best == null || better(candidate, best, simple, request.defaultTarget())) {
                        best = candidate;
                    }
                }
                if (best == null) {
                    best = request.defaultTarget();
                }
                return new ModelRouteDecision(best.providerId(), best.model(),
                        "prefer-source: " + request.complexity() + " -> " + best.providerId() + "/" + best.model()
                                + " (costStars=" + best.costStars() + ", performanceStars=" + best.performanceStars() + ")");
            }
        });
    }

    private static boolean better(ModelRouteCandidate candidate, ModelRouteCandidate current, boolean simple,
                                  ModelRouteCandidate fallback) {
        if (simple) {
            int cost = Integer.compare(candidate.costStars(), current.costStars());
            if (cost != 0) {
                return cost < 0;
            }
            int performance = Integer.compare(current.performanceStars(), candidate.performanceStars());
            if (performance != 0) {
                return performance < 0;
            }
        } else {
            int performance = Integer.compare(current.performanceStars(), candidate.performanceStars());
            if (performance != 0) {
                return performance < 0;
            }
            int cost = Integer.compare(candidate.costStars(), current.costStars());
            if (cost != 0) {
                return cost < 0;
            }
        }
        boolean candidateDefault = candidate.providerId().equals(fallback.providerId())
                && candidate.model().equals(fallback.model());
        boolean currentDefault = current.providerId().equals(fallback.providerId())
                && current.model().equals(fallback.model());
        return candidateDefault && !currentDefault;
    }

    @Override
    public void stop() {
        // 注册随插件停用自动撤销；这里只需释放你自己创建的资源。
    }
}
```

`taiyan-plugin.json`：

```json
{
  "manifestVersion": 1,
  "id": "org.example.prefer-source-router",
  "name": "Prefer Source Router",
  "version": "1.0.0",
  "apiVersion": "0.1",
  "coreRange": ">=0.0.6.0 <0.1.0",
  "entrypoints": {
    "java": {
      "kind": "in-process",
      "mainClass": "org.example.router.PreferSourceRouterPlugin"
    }
  },
  "slots": ["ModelRouter"],
  "configSchema": {
    "type": "object",
    "properties": {
      "preferProvider": {
        "type": "string",
        "default": "basalt-local",
        "description": "Only candidates from this provider are considered; an empty string allows all providers"
      }
    }
  },
  "license": "Apache-2.0",
  "description": "Example custom ModelRouter: choose by cost/performance stars inside a preferred provider."
}
```

说明：

- `preferProvider` 默认 `basalt-local`；显式传 `""` 则对所有候选生效。
- `start()` 中必须注册至少一个清单声明的槽位；如果 `start()` 不注册 `ModelRouter` 或注册了槽位但清单未声明，启用会失败（`PLUGIN_START_FAILED`）。
- 这个示例故意保持简单：它只演示“读请求 + 读配置 + 选候选 + 返回合法目标”。你可以按 `request.feature()`、`caller`、`sessionId`、候选 `providerId`/`contextLength`/`providerSource` 等实现自己的策略；但本版拿不到提示词正文、图片正文、工具参数、SK、上游健康度或历史调用结果。
- 官方样例 `complexity-router-sample` 的 `mode=throw` 是验证故障回退的现成方法；你自己的插件也可以临时抛出异常来验证 `fallback`。

### 3.4 编译与打包

SDK 来自核心构建：先按[快速开始](../getting-started.md)构建核心（`scripts/build.ps1` 或 `scripts/build.sh`），得到 `target/aether-0.0.8.0-plugin-api-0.1.jar`。插件编译要求 **JDK 25 或更新**（`--release 25`），运行时不需要 Node/Maven。

Windows PowerShell（在当前插件工程根目录执行）：

```powershell
$sdk = '<仓库路径>\target\aether-0.0.8.0-plugin-api-0.1.jar'
$pkg = 'build\org.example.prefer-source-router\1.0.0'
New-Item -ItemType Directory -Force -Path 'build\classes', "$pkg\lib" | Out-Null
javac --release 25 -encoding UTF-8 -classpath $sdk -d build\classes src\main\java\org\example\router\PreferSourceRouterPlugin.java
jar --create --file "$pkg\lib\prefer-source-router-1.0.0.jar" -C build\classes .
Copy-Item taiyan-plugin.json "$pkg\"
```

Linux / macOS：

```sh
sdk=/path/to/repo/target/aether-0.0.8.0-plugin-api-0.1.jar
pkg=build/org.example.prefer-source-router/1.0.0
mkdir -p build/classes "$pkg/lib"
javac --release 25 -encoding UTF-8 -classpath "$sdk" -d build/classes src/main/java/org/example/router/PreferSourceRouterPlugin.java
jar --create --file "$pkg/lib/prefer-source-router-1.0.0.jar" -C build/classes .
cp taiyan-plugin.json "$pkg/"
```

也可以直接复制官方样例的 `build.ps1`/`build.sh`，改掉包 ID、jar 名和 manifest 输出路径。最终安装目录必须长这样（目录名与清单 `id`/`version` 严格一致）：

```text
<workRoot>/plugins/
  org.example.prefer-source-router/
    1.0.0/
      taiyan-plugin.json
      lib/
        prefer-source-router-1.0.0.jar
```

- `lib/` 下可放多个 jar，你的独有依赖都放这里；不要依赖核心的 Spring/Jackson 类。
- 目录名必须等于 `<id>/<version>`；清单里的 `id`/`version` 必须匹配；`apiVersion` 本版只接受 `"0.1"`；`coreRange` 必须包含当前核心版本（示例 `>=0.0.6.0 <0.1.0`）。
- 只把目录放进去**不会执行或启用**；校验通过只是 `validated`，要显式 `refresh` + `enable` 才会加载。

## 4. 安装、重新挂载、替换、停用

本版没有插件管理页面；安装/启停都通过需要登录 Bearer token 的 HTTP API。插件文件在 `<workRoot>/plugins/<id>/<version>/`，启用版本与配置持久化在 `<workRoot>/.aether/plugins/state.json`。

### 4.1 管理 API

| 方法 | 路径 | 作用 |
|---|---|---|
| `GET` | `/api/v1/plugins` | 列出已发现插件、版本、状态（`validated`/`active`/`failed`/`invalid` 等）与错误 |
| `POST` | `/api/v1/plugins/refresh` | 重新扫描插件目录并校验；让新复制/替换的版本被发现 |
| `POST` | `/api/v1/plugins/{id}/versions/{version}/enable` | 加载并启用指定版本；可选 body `{"config":{...}}`；同 active 版本再次 enable 只热更新配置、不重载类 |
| `POST` | `/api/v1/plugins/{id}/disable` | 停用该插件当前 active 版本，撤销其注册（路由回到内置） |
| `DELETE` | `/api/v1/plugins/{id}/versions/{version}` | 卸载指定版本目录（不可恢复；活动版本会先被撤销） |
| `GET` | `/api/v1/routing` | 查看内置配置与当前 `activePluginRouter` |

### 4.2 第一次安装并启用

1. 把整个 `1.0.0` 目录复制到 `<workRoot>/plugins/org.example.prefer-source-router/1.0.0/`（让 `taiyan-plugin.json` 直接位于该版本目录下）。
2. 刷新并启用：

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

Invoke-RestMethod "$base/api/v1/plugins/refresh" -Method Post -Headers $auth
Invoke-RestMethod "$base/api/v1/plugins/org.example.prefer-source-router/versions/1.0.0/enable" `
  -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"preferProvider":"basalt-local"}}'
Invoke-RestMethod "$base/api/v1/routing" -Headers $auth
```

3. 验证：`GET /api/v1/routing` 的 `activePluginRouter` 应出现：

```json
{
  "name": "prefer-source",
  "displayName": "Prefer Source Router",
  "description": "...",
  "owner": "org.example.prefer-source-router",
  "pluginVersion": "1.0.0",
  "source": "plugin:org.example.prefer-source-router@1.0.0:prefer-source"
}
```

同时 `builtinRouter` 依然存在（用于展示与回退）。`GET /api/v1/plugins` 中该版本状态应为 `active`。

4. 发一次 Auto 请求，查看 `routing`：

```powershell
$body = @{
  model = 'Qwen3.8-Flash-Next'   # 换成你已拉取清单中的模型；省略 provider 时宿主按 model 解析
  messages = @(@{ role = 'user'; content = '你好' })
  stream = $false
  routing = 'auto'
} | ConvertTo-Json -Depth 8
$r = Invoke-RestMethod "$base/api/v1/models/chat" -Method Post -Headers $auth -ContentType 'application/json' -Body $body
$r.routing | ConvertTo-Json -Depth 8
```

期望 `routing.router` 为 `plugin:org.example.prefer-source-router@1.0.0:prefer-source`，`routing.selectedProviderId`/`selectedModel` 为你插件选中的目标；`GET /api/v1/model-calls/{callId}` 中也能看到同一段 `routing`。

### 4.3 “重新挂载”到底怎么做

没有一个名为 reload/remount 的额外接口；“挂载”= **让目录被 refresh 发现 + enable 加载**。按你的变更类型选操作：

| 场景 | 操作与说明 |
|---|---|
| **改了配置**（例如 `preferProvider`/`mode`） | 对**当前 active 版本**再 `POST .../versions/{version}/enable`，body 传新的 `{"config":{...}}`。**不重载类加载器**，下一次路由调用读到新配置。 |
| **停用后想恢复路由** | 重新 `POST .../versions/{version}/enable`（建议再次传完整 `config`，因为 `disable` 会清除持久化的期望配置，不传会用 schema 默认值）。停用期间 Auto 使用内置策略；重新启用会加载插件并重新占用路由槽。 |
| **改了插件代码，但仍是同一个版本号** | `disable` → 替换 `<workRoot>/plugins/<id>/<version>/` 下的文件（或先 `DELETE` 再复制）→ `refresh` → `enable`。**必须 disable**：对 active 同版本再次 enable 只更新配置，**不会重载已加载的类**；只 `refresh` 也不会重载正在运行的类。为减少歧义，推荐每次改代码都**升插件版本号**。 |
| **发布新版本 / 升级 / 降级** | 先把新的 `<id>/<newVersion>/` 目录放在旧版本旁边 → `refresh` → `enable` 新版本。宿主在新 classloader 中加载并成功 `start` 后才切换，再摘除旧版本；失败则保留旧 active。旧版本目录保留可随时再 `enable` 降级。升级时若旧配置对新 schema 不合法，需要显式传合法新 `config`。 |
| **从另一个插件换成我的插件** | 先对当前占用路由槽的插件 `disable`，再 `enable` 我的插件。若原有插件还处于 active，直接 enable 会返回 **409 `MODEL_ROUTER_OCCUPIED`**，旧路由保持不变。 |
| **彻底回到内置路由** | `POST /api/v1/plugins/{id}/disable`。下一次 Auto 调用回到 `builtin:complexity`（除非你随后启用了别的路由插件）。不再需要时可再 `DELETE` 版本目录；删除不可恢复。 |
| **核心进程重启** | 已启用版本与配置保存在 `<workRoot>/.aether/plugins/state.json`，核心启动时会读取并恢复。坏插件不会阻止核心启动；用 `GET /api/v1/plugins` 查看 state/error，修复后再 enable。 |
| **从文件系统移除/清空版本目录** | `refresh` 时发现目录不存在或清单不再合法，会把该活动插件摘除（路由回到内置或其它活动插件）并清理期望配置；在途模型调用最好等结束后再替换文件。 |

一次典型的“修改同版本代码并重新挂载”完整命令序列：

```powershell
# 1) 停用当前活动版本（立即退出路由，Auto 回到内置）
Invoke-RestMethod "$base/api/v1/plugins/org.example.prefer-source-router/disable" -Method Post -Headers $auth
# 2) 替换/删除该版本目录，再放入重新编译的版本目录；文件位置：<workRoot>/plugins/org.example.prefer-source-router/1.0.0/
# 3) 资源管理器/命令行替换完再刷新（refresh 只做发现和校验）
Invoke-RestMethod "$base/api/v1/plugins/refresh" -Method Post -Headers $auth
# 4) 重新启用，重新传入配置（不传则用 schema 默认值）
Invoke-RestMethod "$base/api/v1/plugins/org.example.prefer-source-router/versions/1.0.0/enable" `
  -Method Post -Headers $auth -ContentType 'application/json' -Body '{"config":{"preferProvider":"basalt-local"}}'
# 5) 确认 activePluginRouter 已指向新加载的插件
Invoke-RestMethod "$base/api/v1/routing" -Headers $auth
```

Linux/macOS 可用任意 HTTP 客户端做等价操作（以下假定已取得 `$TOKEN`，把 `$BASE` 换为实际地址）：

```sh
curl -sS -X POST "$BASE/api/v1/plugins/org.example.prefer-source-router/disable" -H "Authorization: Bearer $TOKEN"
curl -sS -X POST "$BASE/api/v1/plugins/refresh" -H "Authorization: Bearer $TOKEN"
curl -sS -X POST "$BASE/api/v1/plugins/org.example.prefer-source-router/versions/1.0.0/enable" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"config":{"preferProvider":"basalt-local"}}'
curl -sS "$BASE/api/v1/routing" -H "Authorization: Bearer $TOKEN"
```

> 故障回退演示（官方样例）：把配置改成 `{"config":{"mode":"throw"}}` 对 **同一 active 版本**再 `enable` 即可，无需重启。下一次 Auto 调用的 `routing.status` 应为 `fallback`，`fallbackReason` 含 `intentional router failure`，`reason` 是内置复杂度决策；把 `mode` 改回 `normal` 后下一次调用恢复插件路由。停用官方样例后，内置策略立即接管。

### 4.4 常见状态与排障

| 现象/错误码 | 常见原因与处理 |
|---|---|
| `PLUGIN_NOT_FOUND`（404） | 版本目录不存在、目录名与 manifest 的 `id`/`version` 不一致、或复制后还没 `refresh` |
| `PLUGIN_NOT_VALID`（400） | 清单不合法：`apiVersion` 不是 `0.1`、`coreRange` 不包含当前核心、目录/清单 id 不一致、JSON Schema 不合法等；`GET /api/v1/plugins` 的 `error` 有原因 |
| `PLUGIN_START_FAILED`（400） | `start()` 抛错、未注册声明槽位、注册了未声明槽位、`slots.keys` 不匹配、`ModelRouter` 名称不合法等；看响应/日志。旧 active 版本会保留 |
| `MODEL_ROUTER_OCCUPIED`（409） | 已有另一个插件的路由处于 active。先 disable 它，再 enable 新的 |
| `MODEL_ROUTER_INVALID`（400） | 一个插件注册了多个 `ModelRouter`，或 `descriptor().name()` 不符合命名规则 |
| `INVALID_CONFIG`（400） | `config` 不是对象，或不符合清单 `configSchema` 的类型/枚举/必填约束 |
| `GET /api/v1/routing` 的 `activePluginRouter` 仍是 `null`，但插件状态是 active | 该插件可能只注册了其它槽位、没有注册 `ModelRouter`；检查清单与 `start()` |
| 改了同版本代码但行为没变 | 类加载器没有重载：`disable` → 替换文件 → `enable`，或改用新版本号 |
| Auto 调用仍是默认模型 | 全部模型星级都是 5/5 或并列（内置/官方样例会保持默认目标）；或你的插件按逻辑返回了默认目标；或该次请求其实是锁定模式（不带 `routing=auto`） |
| 调用记录 `routing.status=fallback` | 插件入口抛错、超时（默认 1000ms）、返回 null 或未知目标、或目标解析失败。看 `fallbackReason` 与日志 `model.route.fallback`；修好后无需重启，下一次调用重新使用插件 |
| 记录里没有 `routing` 或 `complexity=null` | 该次请求是锁定模式（没有 `routing=auto`），路由根本没有运行 |
| 插件加载后核心仍能启动但插件不可用 | 核心对坏插件是隔离的；`GET /api/v1/plugins` 查看版本 state/error，修复后重新 enable |

排查时看这些位置：`GET /api/v1/plugins`（插件发现/活动/错误）、`GET /api/v1/routing`（活动路由与内置配置）、`GET /api/v1/model-calls/{callId}`（每次调用的 `routing` 元数据）、INFO `model.route.decided` 与 WARN `model.route.fallback` 日志。

## 5. 官方参考样例 `taiyan.official.complexity-router`

- 位置：[`examples/plugins/complexity-router-sample`](../../examples/plugins/complexity-router-sample/README.md)，ID `taiyan.official.complexity-router`，版本 `1.0.0`，路由名 `complexity-router`。
- 规则与内置相同：simple 取成本星最低、complex 取性能星最高，并列优先性能/成本、默认目标、候选顺序；完全不写死模型名。它从 `request.complexity()` 读取宿主提示，从候选读取星级。
- 配置只有 `mode`：`normal`（默认）或 `throw`（故意抛错，验证回退内置决策）。
- 构建后包位于 `examples/plugins/complexity-router-sample/build/taiyan.official.complexity-router/1.0.0/`，把整个 `1.0.0` 目录复制到 `<workRoot>/plugins/taiyan.official.complexity-router/1.0.0/`，再按 §4 的流程 `refresh` + `enable`。
- 官方样例只是参考与回退演示，不是唯一实现，也不是必需组件；不启用插件时内置策略一直可用。用户可以用本指南的接口替换为自己的成本/延迟/任务类型/会话级策略——只要遵守“单 active、只选宿主候选、返回合法目标、失败即回退”的契约。

## 6. 相关文档

- [Java 进程内插件开发与使用（0.0.6.0）](JAVA_PLUGIN_GUIDE.md)
- [插件标准](PLUGIN_STANDARD.md) 与[独立插件清单](PLUGIN_INVENTORY.md)
- [聊天与模型源（0.0.6.0）](../chat-and-models.md)
- [从源码构建、运行与验证](../getting-started.md)
- [发布包与自更新规范](../releases/RELEASE_STANDARD.md)
