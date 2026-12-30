# 聊天与模型源（0.0.8.0：Chat Lite + Auto 复杂度路由样板）

本页说明 `0.0.8.0` 的聊天与模型配置能力。`0.0.6.0` 在 Chat Lite 体验预览之上新增**模型成本/性能星**与 **Auto 复杂度路由样板**：模型编辑弹窗可登记 1–10 星的成本与性能（默认全 5/5）；聊天页右下角可以选择 **Auto**（按复杂度选最便宜/最强）或**手选具体模型锁定**（绕过路由）。`0.0.7.0` 新增最小 ReAct 闭环（锁定模型、工具循环、预算、暂停/恢复/取消、只读终态复核，见[最小 ReAct 闭环](react.md)），`0.0.8.0` 新增“执行观测”页查看/控制运行（见[执行观测](observability.md)）；**Chat Lite 页面仍未接入工具/ReAct**。页面仍不包含 DAG 编排、长期记忆、服务端摘要式上下文压缩、MCP 或跨厂商专用协议。完整聊天工作台仍按项目路线后续交付。

## 1. 打开页面

登录后左侧菜单出现：

- **聊天**（`/#/chat`）：多轮文字与图片对话、服务器历史、Markdown 回复，右下角可选 Auto 或锁定具体模型；
- **模型**（`/#/models`）：配置 OpenAI 兼容模型源、拉取清单并挑选要加入聊天的模型，并在“编辑模型”弹窗登记输入上下文、图片输入与 1–10 星成本/性能。

两条入口与原有“概览 / 分析页 / 工作台 / 系统 / 项目”并存，既有 Token 账本和分析页不回归。

## 2. 配置模型源

1. 打开“模型”页，点击右上角 **添加模型源**；
2. 填写：
   - **模型源 ID**：字母数字开头，可含 `. _ -`，最长 64；
   - **显示名称**；
   - **Base URL**：OpenAI 兼容接口根地址，通常以 `/v1` 结尾，例如 `https://api.example.com/v1`；
   - **SK（API Key）**：按早期版本策略以**明文**保存/显示/返回；
   - 可选的回退 Base URL（每行一个）、超时毫秒数、启用开关；
3. 点击 **保存并拉取模型**。系统会调用该源的 `GET {baseUrl}/models` 读取模型清单；
4. 在模型卡片上点击 **编辑** 可修改显示名称、Base URL（IP/端口）、SK、回退地址、超时与启用状态；点击 **删除** 可删除自定义源；
5. 模型列表中的每个模型只占一行：**加入聊天** 勾选框、模型 ID/摘要和 **编辑模型** 按钮。**拉取模型清单后不会自动把所有模型加入聊天**，只有被勾选的模型才会出现在聊天页的模型下拉框中；
6. 点击某个模型的 **编辑模型** 会打开弹窗，只有在这里才显示输入上下文滑块、具体长度输入框、“支持图片输入”选项与成本/性能星级滑块，避免每行都摆一套重复控件造成误操作。

### 内置 Basalt 本地源

- `basalt-local` 作为样板源始终存在，页面上显示“样板 · 可编辑不可删除”；
- 它**不可删除**（删除请求返回 `409 BUILTIN_MODEL_PROVIDER`），但可以通过 **编辑** 修改 SK、Base URL/端口/IP、回退地址、显示名称、超时与启用状态，不需要改代码或配置文件；
- 页面修改会作为覆盖保存到 `<workRoot>/.aether/models/providers.json`（带 `builtIn: true`）；没改过的字段继续使用启动参数/环境属性默认值；
- 其他标准 OpenAI 兼容源可新增、编辑、删除。本页只配置 `openai-compatible` 连接器；插件 `ModelProvider` 仍由插件机制注册，不在此页配置。

### 上下文输入上限与多模态

- 自动识别继续保留：支持 `context_length`、`context_window`、`max_context_length`、`max_model_len`、`meta.n_ctx`、`top_provider.context_length` 等字段；
- 输入模态自动识别支持 `architecture.input_modalities`、`input_modalities`、`architecture.modality`、`capabilities.vision`/`vision` 等字段；
- 输入上下文在 **编辑模型** 弹窗中设置：
  - **输入框**支持 `128K`、`256K`、`512K`、`1M` 这类简写，也支持精确 token 数（例如 `262144`，这里 `K=1024`）；留空表示 `Auto`；
  - **左右滑块**的手动范围是 `128K`–`2M`，拖动按 1K 微调；方向键 ±1K，`PageUp`/`PageDown` ±64K，`Home`/`End` 到最小/最大；输入框和滑块双向同步；
  - 快捷预设是 `128K`、`256K`、`512K`、`1M`、`Auto`。`Auto` 使用源自动识别的值；Auto 时滑块不可拖动，输入框留空并显示自动值，选择数值预设或在输入框填写数值即切换为手动；
  - 低于 128K 或高于 2M 的手动输入会被拒绝并给出范围提示，不能保存；自动识别值不受这个手动范围限制，仍按源返回值使用；
- **输出长度不设置**：本版页面不提供输出长度/输出截断配置，也不会在聊天请求中写入 `max_tokens`，避免异常截断；模型自行决定输出；
- 弹窗内仍可勾选 **支持图片输入**，用于覆盖自动识别的多模态能力；
- 弹窗里的“保存设置”只保存输入上下文与图片输入覆盖；“恢复自动识别”只重置这两项手动覆盖，**不会改变列表里的“加入聊天”选择**；取消则丢弃本次弹窗草稿；
- “加入聊天”是独立的部分更新，保存或刷新模型清单不会清空已选模型或上下文关联偏好。修改源时即使改变 Base URL，已有选择/上下文/多模态偏好也保留，新的模型清单需重新拉取，新出现的模型默认不加入聊天；
- 该输入上限会实际用于聊天页的发前历史裁剪（见 §3），不只是展示元数据。

### 模型成本星与性能星（1–10，默认全 5/5）

- 每个模型有 **成本**（星越高 = 成本越高/越贵）和 **性能**（星越高 = 性能越强）两个 1–10 星偏好；所有模型（包括内置 Basalt 的两个模型）**默认都是 5/5**，不预设哪个贵、哪个强；
- 入口：模型页每行的 **编辑模型** 弹窗内两个 1–10 滑块，保存后立即用于后续 Auto 路由；也可用 API `PUT /api/v1/models/providers/{id}/model-preferences` 提交 `costStars` / `performanceStars`（1..10 整数；`null` 清除手动登记、回到默认 5/5）；
- 页面/接口返回的每个模型带 `costStars`、`performanceStars` 与 `costStarsSource` / `performanceStarsSource`（`manual` = 你登记的，`default` = 默认 5）；
- 星级是**路由偏好**：请把最便宜和最强的模型登记出差异，其他平庸模型保持 5 即可；**全 5 或并列时 Auto 路由偏好默认目标，不会随机挑模型**；
- 星级不影响 Token 计价/费用估算；费用仍由 `PricingPolicy`/内置价目表计算。保存上下文或图片输入不会改星级；保存星级也不会改“加入聊天”与上下文人选。

模型源配置保存到 `<workRoot>/.aether/models/providers.json`；拉取结果缓存到 `catalog.json`；手动选择、上下文、多模态与成本/性能星偏好保存到 `model-preferences.json`（含 `selected`、`contextLength`、`multimodal`、`costStars`、`performanceStars`，文件版本 3）。重启服务后仍会加载这些缓存与偏好；旧版文件没有星级字段时按 5/5 默认处理。

从 0.0.5.2 第一版工作根升级时，旧版已发现的模型会在首次启动迁移为“已加入聊天”，避免既有模型突然从聊天下拉框消失；此后新拉取的模型默认未选中，需要用户本人勾选。

### SK 说明

企业版之前，模型源 SK 一律**明文配置、明文保存、明文返回**，不做隐藏、掩码、加密或 KMS；页面在模型源卡片和编辑表单中直接显示 SK。请只使用测试、一次性或包周期 key，并限制 `<workRoot>` 的文件访问权限。企业版才实现 SK 隐藏与加密。

## 3. 开始聊天

打开“聊天”页：

- 输入区右下角的“模型”下拉框在**已启用且已勾选“加入聊天”**的模型上方提供 **Auto · 按复杂度自动路由**；手选具体模型时显示其输入上限与是否支持图片输入；首次使用/没有保存过选择时默认选中 Auto，之后记住你的选择；
- 输入消息后按 **Enter** 发送，**Shift+Enter** 换行；中文输入法组合期间的 Enter 不会误发送；
- 回复通过 SSE 实时显示；生成中可点击 **停止生成** 终止当前请求（同时通知服务端取消）；
- 左侧可 **＋ 新对话**、切换或删除会话；历史保存在**服务器 SQLite**，刷新、清浏览器数据后仍从服务器恢复；
- 用户消息气泡在右侧（“我”头像在最右），AI 响应气泡在左侧（“AI”头像在最左）；用户消息可以同时带文字与图片；
- AI 消息下方显示模型名、耗时和 Token 用量（有返回时）；错误/停止状态会明确显示；
- 每条对话生成一个服务器会话 ID，聊天请求带 `X-Aether-Session-Id`（即对话 ID）、`X-Aether-Feature: chat`、`X-Aether-Caller: vben-chat`，继续进入现有 Token 账本与 O0 `model.call.*` 事件。

### 自动路由（Auto）与锁定模型

- 下拉框里**手选某个具体模型 = 锁定**：该次会话/后续请求都使用这个模型，请求不带 `routing=auto`，内置与插件路由都不运行；适合锁定成本与性能表现。换模型后锁定的就是新模型。
- 选择 **Auto** = 每次请求在 body 带 `routing: "auto"` 才按策略选择；聊天页会把当前第一个已加入聊天的模型作为默认目标（provider/模型）随请求发送，默认目标只作并列偏好与回退参照，不是锁定。
- **不装任何插件**时 Auto 使用内置复杂度路由 `builtin:complexity`：
  - 宿主按确定性启发式算复杂度：有 `tools` → 复杂；有图片 → 复杂；消息文本总字符数超过 `maxSimpleChars`（默认可配置 2000）→ 复杂；消息数超过 `maxSimpleMessages`（默认 6）→ 复杂；用户文本命中复杂意图关键词（默认含“分析”“设计”“证明”“推理”“重构”“调试”、`step by step`、`analyze`、`design`、`prove`、`debug` 等，可配置）→ 复杂；否则简单。它是可解释的结构/关键词启发式，不是语义分类器。
  - **简单 → 成本星最低的候选**（并列时性能星更高者优先）；**复杂 → 性能星最高的候选**（并列时成本星更低者优先）；再并列依次偏好默认目标、候选顺序。**全部模型默认 5/5；若你没有登记星级差异或星级并列，结果就是保持默认目标——不会随机改投**。
  - 默认配置下同一个 `basalt-local` 源里的两个模型也会按你登记的星级被选择；只有一个源、多个模型时同样生效。候选是全部启用配置源中**已拉取模型清单**的模型（可能包含未加入聊天的模型）；“加入聊天”只控制手动下拉框显示，不限制路由候选。
  - 修改模型星级（模型页“编辑模型”或 `PUT .../model-preferences`）、修改阈值/关键词（`PUT /api/v1/routing`）后，下一次 Auto 调用生效，无需重启。
- 可选官方路由样例 `taiyan.official.complexity-router`（单 active 排他）启用后**替代**内置 Auto 策略，规则同样是按复杂度取最便宜/最强候选；停用/卸载后恢复内置。插件异常、超时（默认 1000ms，可配）或返回未知目标时自动回退**内置复杂度决策**并记录 `routing.fallbackReason`；插件不是必需的，路由机制只是样板，用户可以锁定模型、不用路由或用自定义插件替换。自定义插件的开发、安装与重新挂载见[模型路由与自定义 ModelRouter 插件指南](plugins/MODEL_ROUTING_GUIDE.md)。
- 记录：`/api/v1/models/chat` 响应（非流式顶层、SSE `response` 事件）、`/api/v1/model-calls/{callId}` 与 O0 `model.call.*` 事件 payload 都带 `routing`：
  `{status, router, requestedProviderId, requestedModel, defaultProviderId, defaultModel, selectedProviderId, selectedModel, changed, complexity, complexityReason, reason, fallbackReason}`。
  - `status=locked` / `router=explicit:model-lock`：手选锁定，未调用路由；
  - `status=direct` / `router=builtin:single-source`：Auto 但内置阈值策略被 `PUT /api/v1/routing {"enabled":false}` 关闭，保持默认目标；
  - `status=routed` / `unchanged`，`router` 为 `builtin:complexity` 或 `plugin:<id>@<version>:<name>`：内置或插件评估后改投/保持默认；
  - `status=fallback`：插件失败，回退内置复杂度决策（`router` 仍是插件来源，`reason` 是内置决策，`fallbackReason` 是插件失败原因）。
- 聊天页助手消息在收到最终响应后会把显示的模型/provider 更新为实际目标，后续历史也保留实际目标；Token 账本、计价与 O0 事件同样按实际 provider/model 归属。`GET /api/v1/routing` 与 `GET /api/v1/models.routing` 可查看内置阈值/关键词/启用状态、插件超时与当前 active 路由插件。
- 边界：若被选中的上游目标实际不可达/报错，本次调用按既有模型错误失败并记录实际目标，**不会静默重试另一个模型/源**（避免重复计费和重复流式输出）；本版不维护跨请求熔断/健康度/权重状态。

### 服务器历史与按用户存储

- 历史数据库是 `<workRoot>/.aether/chat/chat.sqlite`（独立于 `<workRoot>/.aether/state.sqlite` 的 Token 账本/DAG 库），包含 `chat_conversations` 与 `chat_messages` 两张表，所有查询都带 `user_id`；
- 开源版只有 1 个用户，当前身份是 `AuthService.DEFAULT_USERNAME = "AetherEvolve"`，但会话和消息表从第一天起保留 `user_id` 列，为商业版多用户 RBAC 留出接缝；商业版尚未实现多用户认证；
- 浏览器只在 `localStorage` 保存当前选中的模型键和上次打开的对话 ID 等界面偏好，**不再保存聊天内容或图片**；旧版 `aether.chat.v1` 历史不会被新版读取或自动迁移；
- 发送时，服务端先把用户消息与一个 `streaming` 状态的助手占位消息原子写入 SQLite，并把会话标题更新为第一条消息的摘要；随后浏览器通过现有 `/api/v1/models/chat` 流式调用模型，并在生成过程中节流同步助手内容，结束/停止/出错时写入最终内容、状态、耗时、Token 用量与错误；
- 停止、网络错误或页面关闭不会留下“完整成功”的假象：未完成消息标记为 `stopped` 或 `error`；服务重启时把仍为 `streaming` 的消息恢复为 `stopped`（有部分内容）或 `error`（无内容），并写入 `CHAT_STREAM_INTERRUPTED` 错误码；
- 完整对话历史始终留在服务器；请求裁剪只影响发给模型的上下文。

### 图片：粘贴、拖拽、多张与发送

- 在输入框聚焦时按 **Ctrl+V**，或把图片文件拖进聊天区，或用“图片”按钮选择，即可添加图片；
- 单条消息最多 **6 张**；接受 PNG、JPEG、WebP、GIF。输入区提供缩略图预览与逐张移除按钮，发送前可编辑文字或删图；
- 大图或大文件会在浏览器内缩放到最长边不超过 1600 px 并转为 JPEG，以减小请求；服务端再校验 MIME、base64 与大小（单张解码后不超过 5 MB，单条总大小不超过 18 MB），拒绝 `data:text/html` 等非图片 data URL；
- 图片以 OpenAI 多模态 `content` parts 发送：

```json
{
  "role": "user",
  "content": [
    { "type": "text", "text": "这张图片主要是什么颜色？" },
    { "type": "image_url", "image_url": { "url": "data:image/png;base64,..." } }
  ]
}
```

- 图片 data URL 随用户消息保存在 SQLite 的 `attachments_json` 中，因此刷新后仍能看到用户发过的图片；模型调用日志/逐次调用 JSON 继续对图片 data URL 脱敏，不记录 base64 本体；
- 当前聊天的模型必须被标记为支持图片输入（自动识别或页面手动勾选）。若选中模型不支持图片，带图发送会给出明确提示，不会悄悄丢弃图片；请切换支持视觉的模型，或在模型页为它勾选“支持图片输入”；
- 图片会作为后续多轮历史的输入一部分（直到按输入上限裁剪掉），Token 用量仍以模型返回的 usage 为准，本版不估算费用。

### Markdown 回复

AI 正文（以及用户消息正文）使用安全的 **Markdown → Vue VNode** 渲染，不调用 `v-html`，因此不需要额外前端依赖，也不会执行回复里的 HTML/脚本。支持：

- 标题（`#`–`######`）、段落、硬换行、引用、无序/有序列表、分隔线；
- 加粗、斜体、删除线、行内代码、围栏代码块（带语言标签）；
- Markdown 链接（只允许 `http`/`https`/`mailto`/`#`，以新标签页打开并带 `noopener noreferrer nofollow`）、HTTP(S) 图片、GFM 表格；
- 其他原始 HTML 一律按文本显示；`<script>` 等标签不会变成 DOM 节点，也不会执行。外部链接仍由用户点击访问，本版不做网页抓取或链接预览。

### 输入上下文上限如何生效

- 发送前，前端按所选模型当前有效的 `contextLength`（手动滑块值或自动识别值）估算输入 token；估算规则为 CJK 字符约 1 token/字、其他字符约 4 字符/token、每张图片暂按约 1024 tokens 记并加消息开销。它只是保守估算，不是模型真实 tokenizer 的精确计数；
- 当历史超过该输入上限时，从**最早的一对已完成用户/助手消息**开始省略，直到本轮请求在预算内；当前这条用户消息不会被裁剪；
- 被省略的只是本次请求的历史；服务器数据库仍保留完整对话，页面会显示“为控制成本，已按约 X 的输入上限省略 N 条较早消息”的提示；
- 如果当前消息本身（含图片估算）就超过输入上限，发送会被拒绝并提示缩短消息或调高模型页的输入上限，不会发出必然超限的请求；
- 本版**不做摘要式上下文压缩，也不保存压缩后的替代历史**；它只做发前裁剪。上下文上限未知时不做裁剪；模型真实窗口仍可能因 tokenizer 差异或服务端限制产生上游错误，页面会原样显示错误，不伪造成功；
- 因为输出长度不设、也不写 `max_tokens`，裁剪预算针对的是“输入上限”，输出由模型自行决定；这避免替用户设置一个过小的输出截断值。

## 4. 已知边界

- 没有工具调用、ReAct、DAG 编排、长期记忆、Prompt Manifest、MCP 或云厂商专用协议；
- 多模态只支持随消息发送图片 data URL；不支持音频/视频/任意文件，不支持图片编辑、OCR 专用流程或图床上传；
- 开源版仍只有 1 个管理账号；聊天表有 `user_id` 并在所有查询中按用户隔离，但没有多用户注册、RBAC、SSO 或跨用户共享；
- 历史图片以 base64 存在 SQLite，数据库会随图片增长；缺少独立的附件文件存储、清理/归档或压缩策略，本版限制单条图片数量与大小；
- 上下文上限是近似预算，不是精确 tokenizer 计数；没有摘要式长期记忆或多轮压缩；
- 输入输出仍由浏览器经 `/api/v1/models/chat` 直连调用；聊天历史写入与模型调用是两个 API 步骤，极端网络中断时可能出现消息占位未最终更新，页面会在下次加载标记为中断；服务重启恢复只处理服务端仍为 `streaming` 的记录；
- 模型页的模型源只支持 OpenAI 兼容协议；插件 `ModelProvider` 不在聊天下拉框中；
- Auto 路由的复杂度判断是可配置的结构/关键词启发式，不是语义分类；成本/性能星是用户登记的 1–10 偏好（默认全 5/5），不是精确价格或基准测试；插件故障只回退内置决策，上游目标失败不自动改投；没有跨请求熔断状态；
- 只有一个路由插件可以 active（`MODEL_ROUTER_OCCUPIED`）；「加入聊天」仅控制手动下拉框，Auto 路由候选是全部启用源已发现模型；路由机制是可停用、可替换的样板，手选模型默认锁定；
- 模型调用失败、模型源不可达或 token 过期时，页面显示错误信息，不伪造回复、Token 或模型事件。

## 5. 相关 API

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/models` | 模型源与已缓存模型清单（含 `selected`、上下文、多模态、`costStars`/`performanceStars` 与来源、`routing` 摘要），SK 明文 |
| `POST` | `/api/v1/models/providers` | 新增自定义模型源，或按已有 `id`（含内置 `basalt-local`）编辑 |
| `PUT` | `/api/v1/models/providers/{id}` | 更新模型源；自定义源与内置源都可编辑，内置源保留 `builtIn=true` |
| `DELETE` | `/api/v1/models/providers/{id}` | 删除自定义源及其缓存/偏好；内置 `basalt-local` 返回 `409 BUILTIN_MODEL_PROVIDER` |
| `POST` | `/api/v1/models/providers/{id}/discover?refresh=true` | 拉取模型清单并写缓存；新模型默认 `selected=false`，已有选择与能力偏好保留 |
| `PUT` | `/api/v1/models/providers/{id}/model-preferences` | 部分更新单个模型的偏好；可只提交 `selected`、`contextLength`、`multimodal`、`costStars`、`performanceStars` 中任意字段 |
| `GET` | `/api/v1/routing` | 查看内置 Auto 复杂度路由阈值/关键词/启用状态、插件超时与当前 `activePluginRouter` |
| `PUT` | `/api/v1/routing` | 部分更新内置 Auto 配置：`enabled`、`maxSimpleChars`、`maxSimpleMessages`、`complexIfTools`、`complexIfImages`、`complexKeywords`；非法/未知字段返回 `400 ROUTING_CONFIG_INVALID` 并保留旧值 |
| `GET` | `/api/v1/chat/conversations` | 当前用户的会话摘要列表（标题、消息数、最后预览、时间），不返回图片正文 |
| `POST` | `/api/v1/chat/conversations` | 创建新会话，可选 `{title}` |
| `GET` | `/api/v1/chat/conversations/{id}` | 读取当前用户的一个完整会话与有序消息（含图片附件） |
| `DELETE` | `/api/v1/chat/conversations/{id}` | 删除当前用户的会话及其消息 |
| `POST` | `/api/v1/chat/conversations/{id}/turns` | 原子追加用户消息与助手占位：`{content, attachments, model, providerId}`；要求模型已勾选“加入聊天” |
| `PATCH` | `/api/v1/chat/conversations/{id}/messages/{messageId}` | 部分更新助手消息（内容、思考、状态、模型调用 ID、耗时、usage、错误等）；用户消息不可 PATCH |
| `POST` | `/api/v1/models/chat?provider={providerId}` | 现有非流式/SSE 模型调用；body `routing: "auto"` 才走内置/插件路由，省略或 `routing: "locked"` 锁定手选模型；响应含 `routing` 元数据；`stream: true` 返回 `start`/`text_delta`/`reasoning_delta`/`response`/`done`/`error` 事件，支持图片 content parts |
| `POST` | `/api/v1/model-calls/{callId}/cancel` | 取消正在生成的模型调用 |

`PUT .../model-preferences` 是**部分更新**：只提交你想改的字段，未提交字段保持不变。示例：

```json
{
  "modelId": "vendor/model",
  "selected": true,
  "contextLength": 131072,
  "multimodal": true,
  "costStars": 2,
  "performanceStars": 8
}
```

只加入聊天：

```json
{ "modelId": "vendor/model", "selected": true }
```

将 `contextLength` 或 `multimodal` 设为 `null` 即清除对应手动覆盖、回到自动识别值；将 `costStars` 或 `performanceStars` 设为 `null` 清除手动星级、回到默认 5/5；`selected` 必须是 `true`/`false`，不会被自动恢复。`contextLength` 接受 1..100000000 的正整数（页面手动滑块范围是 128K..2M；输入框里的 K/M 简写按 1024 进制换算后以整数 token 数提交）；`costStars` / `performanceStars` 接受 1..10 整数（非法值返回 `400 MODEL_CONFIG_INVALID` 且不覆盖旧值）。

Auto 路由与非流式调用示例：

```json
POST /api/v1/models/chat?provider=basalt-local
{
  "model": "Qwen3.8-Flash-Next",
  "messages": [{ "role": "user", "content": "你好" }],
  "routing": "auto"
}
```

上例中默认目标是 `Qwen3.8-Flash-Next`（作为并列偏好/回退）；若已登记 `Qwen4-35B-A3B costStars=3` 与 `Qwen3.8-Flash-Next costStars=8, performanceStars=9`，简单请求会被路由到 `Qwen4-35B-A3B`，响应 `routing.selectedModel`、调用记录、Token 账本与 O0 事件都按实际被调用的模型记录。去掉 `"routing": "auto"` 即锁定 `Qwen3.8-Flash-Next`，不会被改投。

聊天历史 API 都由登录 Bearer token 保护，服务端使用当前单用户身份；客户端不能通过请求参数读取其他 `user_id` 的会话。`POST .../turns` 只在 `providerId/model` 存在、来源启用、模型已发现且被勾选时写入历史；附件需为 PNG/JPEG/WebP/GIF data URL，并能通过服务端大小与 MIME 校验。

## 6. 验证入口

公开测试与操作步骤见 [tests/v0.0.8.0/README.md](../tests/v0.0.8.0/README.md)。其中 `models-ui-smoke.cjs` 验证内置源编辑/不可删、拉取后不自动加入、紧凑模型行、弹窗编辑、滑块与输入框同步、成本/性能星滑块默认 5/5、保存与持久化、选择/偏好保留（清除回默认 5/5 由 API/JUnit 覆盖）；`chat-ui-smoke.cjs` 验证服务器历史、Markdown/XSS、粘贴/拖拽多图、停止、清空本地聊天状态后从服务器恢复、输入上限裁剪，以及聊天模型下拉框中的 Auto 选项；`routing-smoke.py` 用内置复杂度路由与官方 `complexity-router` 插件验证默认全 5/5 并列不随机、手选锁定、成本/性能星选择、阈值/关键词热更新、插件替换与 `mode=throw` 回退内置决策、停用恢复内置、调用记录/O0/Token 账本按实际目标归属。真实 Basalt 与 Token/用量证据由内部验收单独记录，不能用 stub 替代。
