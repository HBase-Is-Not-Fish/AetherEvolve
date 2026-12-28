# 0.0.5.2 公开验收测试

本版在 0.0.5.1 的 Token 账本与 O0 执行观测地基上新增 **Chat Lite 体验预览**：

- Vben 多轮聊天页（`#/chat`）：流式输出、停止生成、新建/切换/删除对话、浏览器本地历史、Token 用量显示、右下角模型选择；
- 模型配置页（`#/models`）：添加/编辑/删除 OpenAI 兼容模型源，明文 SK，拉取模型清单，自动识别上下文长度与输入模态，并支持手动覆盖/恢复自动；
- 模型目录与偏好持久化到 `<workRoot>/.aether/models/catalog.json` 与 `model-preferences.json`，重启后仍可选模型；
- 聊天通过现有 `/api/v1/models/chat` SSE 与 `X-Aether-Session-Id` 归因，继续进入 Token 账本与既有 O0 事件链。

本版仍是纯文本聊天预览：不包含工具调用、ReAct、DAG 编排、长期记忆、服务端会话同步、上下文压缩或图片上传；不做多模态输入，只保存/展示模型是否支持图片输入这一能力标记。完整说明见 [聊天与模型源](../../docs/chat-and-models.md) 与 [getting-started](../../docs/getting-started.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **49 tests, 0 failures/errors/skipped**。在 0.0.5.1 的 48 项基础上，`ModelApiIntegrationTest` 新增模型偏好持久化/恢复自动测试（共 6 项）。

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

脚本自己启动本机临时 OpenAI 兼容 stub：通过 UI 添加模型源并拉取模型，验证明文 SK、自动识别 `context_length`/`max_model_len` 与 `architecture.input_modalities`/`capabilities.vision`，修改上下文长度与多模态、刷新后持久化、恢复自动、删除源；结束清理临时源与 stub。成功输出 `UI_MODELS_SMOKE_OK`。

### 4.3 聊天页（自包含 stub）

```powershell
node tests\v0.0.5.2\chat-ui-smoke.cjs http://127.0.0.1:8080
```

脚本自己启动本机临时 OpenAI 兼容 stub 并通过 UI 配置源，然后验证：多轮上下文真实随请求发送、流式文本实时显示、停止生成、切换模型、用户头像在消息右侧/AI 头像在左侧、模型选择器位于输入区右下角、刷新后浏览器本地历史保留；结束清理临时源与 stub。成功输出 `UI_CHAT_SMOKE_OK`。

以上 UI 脚本都设置 `AETHER_BROWSER_PATH` 可指定真实 Chrome，未设置时使用 Playwright 默认 Chromium。脚本要求页面/API 已启动，使用默认样板管理员 `AetherEvolve/123456`。

## 5. 边界与真实模型

- Chat Lite 的 streaming、取消、多轮历史、模型切换和本地持久化由上述自动化覆盖；真实 Basalt 的模型输出与 Token 账本/用量仍需在内部验收中单独记录，不能用 stub 测试替代真实模型证明。
- 上下文长度与多模态是**展示/配置元数据**，本版不会据此自动压缩上下文或上传图片；长对话触达模型窗口限制时显示上游错误。
- 模型源 SK 按发起人当前策略明文保存/返回/显示（企业版前不做隐藏/加密/KMS）；只应使用测试或包周期 key。
- 模型选择和聊天历史保存在浏览器 localStorage，不跨浏览器/设备同步；多用户共享浏览器不隔离本地会话。
