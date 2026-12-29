# 0.0.5.2 公开验收测试

本版在 0.0.5.1 的 Token 账本与 O0 执行观测地基上新增 **Chat Lite 体验预览**：

- Vben 多轮聊天页（`#/chat`）：文字与多图对话、SSE 流式输出、停止生成、新建/切换/删除对话、**服务器 SQLite 历史**（按 `user_id` 隔离，开源版当前单用户）、Token 用量/耗时显示、右下角模型选择；
- 输入支持 **Ctrl+V 粘贴、拖拽到聊天区或文件选择** 多张图片，发送前有缩略图预览与移除；图片以 OpenAI `image_url` content parts 随消息发送并保存在服务器；
- AI 正文使用安全的 Markdown → Vue VNode 渲染，无 `v-html`；支持标题、列表、表格、代码、链接等，原始 HTML/脚本按文本显示；
- 模型配置页（`#/models`）：添加/编辑/删除自定义 OpenAI 兼容源，明文 SK；内置 `basalt-local` 作为样板**可编辑但不可删除**；拉取模型清单后新模型**默认不加入聊天**，由用户逐项勾选；模型行只保留紧凑摘要和“编辑模型”按钮，详细配置在弹窗中完成：输入框支持 `256K`/`1M` 简写或精确 token 数（留空=Auto），滑块手动范围 `128K`–`2M` 且与输入框双向同步，另有 `128K`/`256K`/`512K`/`1M`/`Auto` 预设，**不设置输出长度**；
- 模型目录、选择和能力偏好持久化到 `<workRoot>/.aether/models/`；旧版预览已发现模型首次启动迁移为已选，此后新模型默认未选；编辑源保留选择与上下文/多模态偏好；
- 聊天通过现有 `/api/v1/models/chat` SSE 与 `X-Aether-Session-Id`（服务器会话 ID）归因，继续进入 Token 账本与既有 O0 事件链；历史通过 `/api/v1/chat/conversations`、`.../turns`、`.../messages/{id}` 管理等 API 写入 `<workRoot>/.aether/chat/chat.sqlite`。

本版仍不是完整聊天工作台：不包含工具调用、ReAct、DAG 编排、长期记忆、摘要式上下文压缩、MCP 或商业版多用户 RBAC。完整说明见 [聊天与模型源](../../docs/chat-and-models.md) 与 [getting-started](../../docs/getting-started.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **55 tests, 0 failures/errors/skipped**。在 0.0.5.2 第一版的 49 项基础上：

- `ModelApiIntegrationTest` 从 6 项增至 8 项：内置源编辑但删除被拒、拉取模型默认未选、选择/上下文/多模态的部分更新与持久化、旧版 catalog/preferences 迁移为已选；
- 新增 `ChatApiIntegrationTest`（4 项）：服务器历史与图片持久化、按用户隔离、未选模型/非法图片被拒且不写历史、助手消息部分更新、删除会话、中断 streaming 在重启后恢复为 error。

## 2. 打包产物 HTTP / DAG / 执行观测重启冒烟

先构建/打包并生成示例插件：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\pricing-sample\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.2\http-smoke.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.5.2\dag-smoke.ps1
python -X utf8 tests\v0.0.5.2\execution-restart-smoke.py
```

预期 HTTP smoke **22/22**、DAG smoke **3/3**；`execution-restart-smoke.py` 输出 `EXECUTION_RESTART_SMOKE_OK`。均使用 `target/aether-0.0.5.2.jar` 与临时 workRoot；不访问真实 Basalt 或外网。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `aether-0.0.5.2.jar` 与 supervisor：

```powershell
python -X utf8 tests\v0.0.5.2\update-smoke.py
```

在临时目录生成 synthetic `0.0.5.3` 后继和坏包 `0.0.5.4` 等，验证 baseline `0.0.5.2`、升级/回滚/URL 升级/降级/启动失败自动退回；输出 `UPDATE_SMOKE_OK`，不访问 GitHub/公网。

## 4. Vben 真实 Chrome smoke

### 4.1 基线回归（0.0.5.1 页面能力）

```powershell
node tests\v0.0.5.2\ui-smoke.cjs http://127.0.0.1:8080
```

验证登录、工作台、上传/执行/下载、更新中心、About 的 0.0.5.2 版本与 Chat Lite 摘要、`#/analytics` 的 3 个 ECharts canvas/7 个粒度/动态模型、无旧占位文案。O0 执行观测仍只通过 API/事件链验证，不新增运营台页面。

### 4.2 模型配置页（自包含 stub，不依赖真实模型）

```powershell
node tests\v0.0.5.2\models-ui-smoke.cjs http://127.0.0.1:8080
```

脚本自己启动本机临时 OpenAI 兼容 stub：验证内置 `basalt-local` 带“可编辑不可删除”保护、内置源弹窗中 Base URL/SK/回退地址可编辑；通过 UI 添加模型源并拉取模型后两个模型均为未选；模型卡片不含行内滑块，只有“编辑模型”按钮；勾选“加入聊天”；在弹窗中验证滑块最小值为 128K（131072）、128K/256K/512K/1M/Auto 预设、滑块与输入框/方向键/End 同步、`300K` 简写输入、`64K` 被拒绝且不能保存、留空即 Auto，并检查没有输出长度控件；保存 128K 后刷新持久化，再在弹窗输入并保存 `300K` 验证精确长度持久化；取消选择后重新拉取不会自动加入且上下文偏好保留；编辑自定义源（修改 SK）后重新拉取仍保留选择与偏好；删除自定义源但内置源保留。结束清理临时源与 stub。成功输出 `UI_MODELS_SMOKE_OK`。

### 4.3 聊天页（自包含 stub）

```powershell
node tests\v0.0.5.2\chat-ui-smoke.cjs http://127.0.0.1:8080
```

脚本自己启动本机临时 OpenAI 兼容 stub 并通过 UI 配置源。验证：未勾选模型不出现在聊天下拉框；多轮上下文真实随请求发送；流式输出、停止生成、切换模型、头像左右布局、右下角模型选择器；Markdown 标题/粗体/斜体/行内代码/列表/表格/链接正确渲染，回复中的 `<script>` 只按文本显示且不执行；粘贴两张图、移除一张、再拖入两张图后实际发送 3 张并显示在用户消息；浏览器 localStorage 中不存聊天内容或图片，清空本地聊天 UI 状态并刷新后完整历史仍从服务器恢复；聊天脚本通过 API 把测试模型的输入上限设为 16K（页面手动滑块下限是 128K；API 仍接受更小的测试值），发送 17K 级真实 stub 回复后，下一轮省略较早的两条消息并出现提示，而服务器端会话仍保留全部 4 条消息。成功输出 `UI_CHAT_SMOKE_OK`。

以上 UI 脚本都设置 `AETHER_BROWSER_PATH` 可指定真实 Chrome，未设置时使用 Playwright 默认 Chromium。脚本要求页面/API 已启动并已有默认样板管理员 `AetherEvolve/123456`；聊天脚本建议在干净的测试 workRoot 上运行，避免旧会话影响首次发送后的上下文消息数。

> `chat-ui-smoke.cjs` 会在同一 workRoot 中创建工作根数据，但不自动清理会话；用干净工作根或专用测试实例运行。

## 5. 边界与真实模型

- Chat Lite 的 streaming、取消、多轮历史、模型切换、服务器持久化、多图上传、安全 Markdown 与输入上限裁剪由上述自动化覆盖；真实 Basalt 的模型输出、图片识别、Token 账本/用量与 O0 归因仍需在内部验收中单独记录，不能用 stub 测试替代真实模型证明。
- 输入上下文上限是**近似 token 预算**，用于发送前省略最早的用户/助手消息对；不是精确 tokenizer 计数，也不是摘要式压缩。服务器保留完整历史。
- 浏览器 localStorage 只保存选中的模型键和上一次打开的对话 ID 等界面状态，不保存聊天内容/图片；开源版当前只有一个用户，但服务器表和查询都用 `user_id` 隔离，为后续多用户 RBAC 预留。
- 模型源 SK 按发起人当前策略明文保存/返回/显示（企业版前不做隐藏/加密/KMS）；只应使用测试或包周期 key。聊天历史及图片 data URL 也明文存于服务器 SQLite，请保护 workRoot。
- 单条最多 6 张图片、仅 PNG/JPEG/WebP/GIF，服务端限制单张解码 5MB、总计 18MB；没有独立附件存储、音视频或其他文件支持。
