# 聊天与模型源（0.0.5.2 体验预览）

本页说明 `0.0.5.2` 的 **Chat Lite 体验预览**：先让普通用户能在页面里配置模型源，并进行真实的多轮纯文本聊天。它不是完整聊天工作台，不包含工具调用、ReAct、DAG 编排、长期记忆或上下文压缩；这些能力仍按项目路线后续交付。

## 1. 打开页面

登录后左侧菜单出现：

- **聊天**（`/#/chat`）：多轮纯文本对话；
- **模型**（`/#/models`）：配置 OpenAI 兼容模型源。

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
4. 每个模型行可查看/修改：
   - **上下文长度**：优先使用源返回的 `context_length`、`context_window`、`max_context_length`、`max_model_len`、`meta.n_ctx`、`top_provider.context_length` 等字段；
   - **多模态**：优先从 `architecture.input_modalities`、`input_modalities`、`architecture.modality` 或 `capabilities.vision`/`vision` 判断；
   - 当源没有提供或值不准确时，可手动输入上下文长度、勾选“支持图片输入”，点击 **保存**；点击 **恢复自动** 回到源返回值。

内置 `Basalt Local` 源来自服务端配置，页面只读显示并允许拉取模型清单/调整模型能力覆盖，不能修改其 Base URL、删除或改名。自定义源可编辑、删除；删除会同时清理其模型清单缓存与偏好。

模型源配置保存到 `<workRoot>/.aether/models/providers.json`；拉取结果缓存到 `catalog.json`；手动上下文/多模态偏好保存到 `model-preferences.json`。重启服务后仍会加载这些缓存与偏好。

### SK 说明

企业版之前，模型源 SK 一律**明文配置、明文保存、明文返回**，不做隐藏、掩码、加密或 KMS；页面在模型源卡片和编辑表单中直接显示 SK。请只使用测试、一次性或包周期 key，并限制 `<workRoot>` 的文件访问权限。企业版才实现 SK 隐藏与加密。

## 3. 开始聊天

打开“聊天”页：

- 在输入区**右下角的“模型”下拉框**选择 provider/model；模型行会显示上下文长度与是否支持图片输入（仅供参考）；
- 输入消息后按 **Enter** 发送，**Shift+Enter** 换行；中文输入法组合期间的 Enter 不会误发送；
- 回复通过 SSE 实时显示；生成中可点击 **停止生成** 终止当前请求（同时通知服务端取消）；
- 左侧可 **＋ 新对话**、切换或删除会话；历史保存在当前浏览器 `localStorage`（键 `aether.chat.v1`），刷新页面仍保留；
- 用户消息气泡在右侧（“我”头像在最右），AI 响应气泡在左侧（“AI”头像在最左）；
- AI 消息下方显示模型名、耗时和 Token 用量（有返回时）；错误/停止状态会明确显示；
- 每条对话生成一个 `sessionId`，聊天请求带 `X-Aether-Session-Id`、`X-Aether-Feature: chat`、`X-Aether-Caller: vben-chat`，继续进入现有 Token 账本与 O0 `model.call.*` 事件。

多轮请求会把此前已完成的用户/AI 消息对按顺序放进 `messages` 再发送。上下文很长时，本版**不会**自动压缩、裁剪或估算；如果超过模型窗口，页面会显示上游错误，需要新建对话或等待后续的上下文压缩版本。

## 4. 已知边界

- 仅纯文本聊天；没有工具调用、ReAct、DAG、长期记忆、Prompt Manifest、图片上传或 MCP。
- 模型源页的“多模态”是能力标记，用于提示与后续能力选择；本版聊天还不能发送图片。
- 浏览器本地历史不跨设备/浏览器同步；多用户共用同一浏览器时不隔离本地会话。
- 上下文长度与多模态偏好目前不影响 Token 计数或请求内容，只作为展示与后续能力选择元数据；Token 仍以模型返回的 usage 和现有账本为准。
- 模型调用失败、模型源不可达或 token 过期时，页面显示错误信息，不伪造回复；不会在失败时伪造 Token 或模型事件。
- 临时停止/断线可能导致未完成消息；刷新后未完成的流会标记为已停止或失败，不会显示成完整成功。

## 5. 相关 API

| 方法 | 路径 | 说明 |
|---|---|---|
| `GET` | `/api/v1/models` | 模型源与已缓存模型清单（含上下文/多模态/来源字段），SK 明文 |
| `POST` | `/api/v1/models/providers` | 新增/覆盖自定义模型源 |
| `PUT` | `/api/v1/models/providers/{id}` | 更新自定义模型源 |
| `DELETE` | `/api/v1/models/providers/{id}` | 删除自定义模型源及其缓存/偏好 |
| `POST` | `/api/v1/models/providers/{id}/discover?refresh=true` | 拉取模型清单并写缓存 |
| `PUT` | `/api/v1/models/providers/{id}/model-preferences` | 保存/重置单个模型的上下文长度与多模态偏好，请求体 `{modelId, contextLength, multimodal}`，null 表示恢复自动 |
| `POST` | `/api/v1/models/chat?provider={providerId}` | 非流式/SSE 聊天；`stream: true` 时返回 `start`/`text_delta`/`reasoning_delta`/`response`/`done`/`error` 事件 |
| `POST` | `/api/v1/model-calls/{callId}/cancel` | 取消正在生成的模型调用 |

`PUT .../model-preferences` 的示例：

```json
{
  "modelId": "vendor/model",
  "contextLength": 131072,
  "multimodal": true
}
```

将 `contextLength` 或 `multimodal` 设为 `null` 即清除对应手动覆盖、回到自动识别的值。

## 6. 验证入口

公开测试与操作步骤见 [tests/v0.0.5.2/README.md](../tests/v0.0.5.2/README.md)；其中 `models-ui-smoke.cjs` 与 `chat-ui-smoke.cjs` 使用自包含的临时 OpenAI 兼容 stub 验证页面、模型拉取、偏好持久化、多轮上下文、流式/停止、模型切换与本地历史。真实 Basalt 与 Token/用量证据由内部验收单独记录，不能用 stub 替代。
