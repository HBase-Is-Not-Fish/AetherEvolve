# 从源码构建、运行与验证（0.0.2.0）

本文说明太衍 AetherEvolve `0.0.2.0` 的当前可运行范围。它是早期开发版本，不是生产发行版或稳定安装包。

## 1. 环境要求

| 工具 | 要求 |
|---|---|
| Java | JDK 25 或更新（源码按 `--release 25` 编译；Windows 开发用 JDK 27，Ubuntu 验证用 OpenJDK 25） |
| Maven | 仓库自带 Maven Wrapper（固定 Maven 3.10.3）；也可用 PATH 上的 Maven 3.9.11/3.10.x |
| Node.js | 22.x（Vben v5.7.0 的上游约束为 `^22.18.0 || ^24.0.0`） |
| pnpm | 10.x |
| 浏览器 | 做 UI 冒烟时用 Playwright 可启动的 Chromium，或本机 Chrome |

```powershell
java -version
mvn -version
node --version
pnpm --version
```

在 Windows PowerShell 或 Linux shell 中，以下命令都从本仓库根目录执行。

## 2. 构建

先安装 Vben 工作区依赖并构建管理台：

```powershell
pnpm --dir web install --frozen-lockfile
pnpm --dir web run build:antd
```

然后运行后端自动测试并打包可执行 jar：

```powershell
.\mvnw.cmd -B test
.\mvnw.cmd -B -DskipTests package
```

Linux/macOS 将 `.\mvnw.cmd` 换成 `./mvnw`。也可以用公开构建脚本（需要 `pnpm`、`node` 已在 PATH；脚本自动优先使用 Maven Wrapper）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts\build.ps1
```

Linux 等价脚本为 `scripts/build.sh`：

```bash
bash scripts/build.sh
```

`mvn package` 会把 `web/apps/web-antd/dist` 的前端静态文件以及 `THIRD_PARTY_NOTICES.md`、`licenses/MIT-Vben.txt` 一起打进 `target/aether-0.0.2.0.jar`。`web/node_modules`、`web/apps/web-antd/dist` 和 `target/` 都是构建产物，不提交到源码仓库。

同一个 package 还会产出 `target/aether-0.0.2.0-plugin-api-0.1.jar`（只含纯 JDK 的插件 API），供 Java 插件开发者编译使用。

## 3. 运行

```powershell
java -jar target/aether-0.0.2.0.jar --server.address=127.0.0.1 --server.port=8080
```

浏览器打开 `http://127.0.0.1:8080/`。

默认管理员是公开的开源样板账号：

- 用户名：`AetherEvolve`
- 密码：`123456`

可在启动参数中设置工作根目录（上传文件、`.aether/logs/operations/` 日志都在这里）：

```powershell
java -jar target/aether-0.0.2.0.jar --server.address=127.0.0.1 --server.port=8080 --aether.work-root=D:\aether-work
```

不传 `aether.work-root` 时默认使用进程当前工作目录。

## 4. 当前 API（前缀 `/api/v1`）

以下接口中，`/health`、`/version`、`/auth/login` 不需要登录；其余需要请求头 `Authorization: Bearer <accessToken>`。

| 方法与路径 | 用途 |
|---|---|
| `GET /health` | 节点健康状态、workRoot、os、应用启动时刻`startedAt`与`uptimeMs`、主机启动时刻`serverBootAt`与`serverUptimeMs`（主机开机时间取不到时为null） |
| `GET /version` | 名称、`coreVersion: 0.0.2.0`、JDK、OS |
| `POST /auth/login` | JSON `{ "username": "AetherEvolve", "password": "123456" }`，返回 `accessToken`、`tokenType`、`expiresIn` |
| `POST /auth/logout` | 注销当前内存 token |
| `GET /auth/me`、`GET /auth/codes`、`GET /user/info` | Vben 管理台使用的当前管理员信息 |
| `PUT /files?path=...` | 流式上传原始请求体；必须带 `X-Aether-SHA256`、`X-Aether-Size`；成功后才原子替换目标文件 |
| `GET /files?path=...` | 下载文件，响应带 `Content-Length`、`X-Aether-SHA256`、`ETag` |
| `POST /exec` | JSON `{ "script": "...", "workdir": ".", "timeoutMs": 300000 }`；必须带 `Idempotency-Key`；返回 `operationId`、`status`、`exitCode`、stdout/stderr 预览、字节数、日志路径、`timedOut`、`killed` |
| `GET /operations/{operationId}` | 查询已执行操作的结果 |
| `GET /plugins` | 已发现/校验/启用的 Java 插件、安装版本、状态与工具 |
| `POST /plugins/refresh` | 扫描 `<workRoot>/plugins/` 新目录并校验；**不会自动启用** |
| `POST /plugins/{id}/versions/{version}/enable` | 启用/热升级/降级到指定版本；可带JSON `{"config":{...}}` 校验/热更配置 |
| `POST /plugins/{id}/disable` | 停用 active 版本，撤销工具并取消在途调用 |
| `DELETE /plugins/{id}/versions/{version}` | 卸载该版本：在用时先停用，再删目录并留 tombstone |
| `GET /tools` | 内置+插件工具目录（owner、kind、inputSchema、超时、是否内置） |
| `POST /tools/{name}/invoke` | JSON `{"arguments":{...},"timeoutMs":n?}`，可选 `Idempotency-Key` 头；统一 ToolCall 结果 |
| `GET /tool-calls/{toolCallId}` | 查询持久化的工具调用状态/结果/错误（含终态） |
| `POST /tasks` | 创建 DAG 任务：JSON `{goal,nodes,autoStart?,maxParallelism?}`；默认自动启动 |
| `GET /tasks`、`GET /tasks/{taskId}` | 任务摘要/详情：状态、当前计划版本、节点依赖/状态/结果、Attempt 列表 |
| `POST /tasks/{taskId}/start` | 启动一个 `autoStart:false` 创建的 created 任务 |
| `POST /tasks/{taskId}/plan/revise` | 运行中/创建后改图：JSON `{reason,add:[NodeSpec...],remove:[nodeId...],replace:[NodeSpec...]}`，只允许 pending/ready 节点 |
| `GET /tasks/{taskId}/events` | 任务事件：task.created、node.started/succeeded/failed、plan.revised、task.succeeded/failed 等 |

文件路径可以是相对工作根目录的路径，也可以是绝对路径。上传长度或 SHA-256 不符分别返回 `422` 和 `SIZE_MISMATCH` / `CHECKSUM_MISMATCH`；上传临时文件失败不会破坏旧文件。

Vben工作台右下角显示两段实时运行时长：**太衍已运行**（本次Spring Boot进程启动至今）和**服务器已运行/本机已运行**（当前操作系统开机至今，Linux读`/proc/stat`的`btime`，Windows取`Win32_OperatingSystem.LastBootUpTime`；取不到显示未知/隐藏）。打开页面时自动读取**一次**health，点“检查健康”才再请求一次；之后每秒只在本机用已取得的`uptimeMs`/`serverUptimeMs`加本地时钟差重新格式化显示（`setInterval(() => now = Date.now())`），**不发送HTTP请求、不轮询服务器**。

`/exec` 在 Windows 使用 `powershell.exe -NoProfile -NonInteractive -Command`，在 Linux 使用 `/bin/sh -lc`。stdout/stderr 完整写入工作根目录下 `.aether/logs/operations/<operationId>.stdout.log` / `.stderr.log`，响应只带64KiB预览（超出时头尾各半并标注截断）。超时会强制结束进程及可枚举子孙进程。相同 `Idempotency-Key` 相同请求重放返回原结果，不重复执行；同键不同请求返回 `409 IDEMPOTENCY_CONFLICT`。

### Java 插件与内置工具（0.0.1.0引入，0.0.2.0保留）

- 本版只支持受信任的 **Java 进程内 `ToolProvider`**（additive/共存追加）。插件包放 `<workRoot>/plugins/<id>/<version>/`，内含 `taiyan-plugin.json` 和 `lib/*.jar`；放进去后调用 `/plugins/refresh`，再显式 `/enable`。不重启 JVM 可热升级/降级/停用/卸载。
- 无插件时核心照常；内置工具固定提供 `system-info`、`file-read`、`file-write`、`command`，`owner=core`、不可被插件卸载或同名覆盖。
- 启用版本+配置持久化在 `<workRoot>/.aether/plugins/state.json`，工具调用记录在 `<workRoot>/.aether/tool-calls/`。插件崩溃/启动失败/清单不合法不会拖垮核心；插件同库不同版本由各自 classloader 隔离。
- 插件是受信任代码，不是沙箱；本版不提供进程外/跨语言插件、UI插件、MCP、模型/路由等其他槽位。完整清单、API、示例与操作步骤见[插件文档](plugins/README.md)和[Java 插件指南](plugins/JAVA_PLUGIN_GUIDE.md)。

### 任务 DAG 内核（0.0.2.0）

- 节点 `kind` 目前支持 `tool`（调用工具表里的真实工具：`toolName`、`arguments`、可选 `timeoutMs`）与 `delay`（只读的可控等待：`durationMs`），每个节点有稳定 `id`、可选 `title`、`dependsOn[]`。提交时校验DAG无环、依赖存在、id合法。
- 任务状态：`created → running → succeeded | failed | blocked`；节点状态：`pending`（依赖满足时对外显示`ready`）→`running`→`succeeded|failed|canceled|unknown`。每次实际执行产生不可变 Attempt 记录。
- 引擎按 `maxParallelism` 并发启动依赖已成功的节点；所有依赖汇合后 Join 才启动。节点成功必须来自真实工具结果/等待完成，不靠自报。
- **持久化**：`<workRoot>/.aether/state.sqlite`（SQLite WAL）保存 tasks/plans/nodes/attempts/events/checkpoints。节点每次开始/终态、计划修订、任务终态都在同一事务更新投影、事件和检查点。
- **重启续跑**：核心启动后接手未终态任务。上次停在 `running` 的 Attempt 先归为 `unknown`（不冒充成功）；若节点是只读/幂等安全类型（`delay`，或工具descriptor为`read`/`ensure`）则重置为pending重试，已完成节点不重做；有副作用且无法确认的节点保持unknown，任务置`blocked`等待后续重观察/重规划。正常完成的节点在重启后保留succeeded，绝不再次执行。
- **运行中改图**：`POST /tasks/{taskId}/plan/revise` 每次生成新的PlanRevision；旧计划标记superseded但保留定义与Attempt历史。允许 remove/replace 当前状态仍`pending`的未执行节点，add新节点；运行中/已成功/失败/unknown节点不可remove/replace（返回409 `NODE_ALREADY_EXECUTED`；任务终态不可改409 `TASK_NOT_REVISABLE`）。新增id不能复用本任务历史id（409 `DAG_NODE_ID_REUSED`）。
- 节点调用工具时宿主传递稳定幂等键 `dag:<taskId>:<nodeId>`；`command`保持既有进程内幂等，`read`/`ensure`工具可在恢复时安全重试。0.0.2不做模型自动生成DAG/ReAct/跨机调度，那是后续版本。

示例（Windows PowerShell，默认地址）：

```powershell
$body = @{
  goal = 'diamond demo'; autoStart = $true; maxParallelism = 4
  nodes = @(
    @{ id = 'left';  kind = 'delay'; durationMs = 500; dependsOn = @() },
    @{ id = 'right'; kind = 'delay'; durationMs = 500; dependsOn = @() },
    @{ id = 'join'; kind = 'tool'; toolName = 'file-write'; arguments = @{ path = 'dag/join.txt'; content = 'joined' }; dependsOn = @('left','right') }
  )
} | ConvertTo-Json -Depth 12
$task = Invoke-RestMethod "$base/api/v1/tasks" -Method Post -Headers $headers -ContentType 'application/json' -Body $body
Invoke-RestMethod "$base/api/v1/tasks/$($task.taskId)" -Headers $headers
```

## 5. 验证

### 自动测试

```powershell
mvn -B -o test
```

`src/test/` 里的 JUnit 集成测试会启动随机端口、隔离临时工作根目录，真实走 HTTP 登录、鉴权、文件上传/下载/SHA-256 拒绝、命令执行、幂等重放、超时强杀和日志保存；还测试插件清单校验、启用与热配置、热升级回退、多插件共存与冲突、依赖失败、在途取消/超时记录以及同库不同版本类加载隔离；0.0.2新增DAG并行菱形汇合/运行中改图/已执行节点保护/缺工具失败隔离。Windows 与 Linux 使用各自系统 shell，测试脚本在运行时分平台；`examples/plugins/` 有可实际编译的第三方 ToolProvider 示例。

### 打包产物 HTTP 冒烟

先打包好 `target/aether-0.0.2.0.jar`，然后：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.2.0\http-smoke.ps1
```

脚本会自己启动该 jar（随机本地端口、临时工作根目录），执行 HTTP 检查并在结束时停止进程、清理临时文件。退出码0表示全部通过。

DAG 专项冒烟（菱形并行、运行中改图、杀JVM重启续跑且已确认副作用不重复）：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.2.0\dag-smoke.ps1
```

### Vben 浏览器烟测

确保 `web/node_modules` 已安装，服务已启动（例如 `http://127.0.0.1:8080`）：

```powershell
pnpm --dir web exec playwright install chromium
node tests\v0.0.2.0\ui-smoke.cjs http://127.0.0.1:8080
```

如果使用本机 Chrome，可设置环境变量 `AETHER_BROWSER_PATH` 指向 `chrome.exe`。脚本会用真实 Chromium 登录、检查健康、上传文件、执行默认脚本、下载并比较内容，最后退出0。可选第三参数为整页截图输出路径。

### 手工 cURL / PowerShell

```powershell
$base = 'http://127.0.0.1:8080'
$login = Invoke-RestMethod "$base/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body '{"username":"AetherEvolve","password":"123456"}'
$headers = @{ Authorization = "Bearer $($login.accessToken)" }
Invoke-RestMethod "$base/api/v1/version" -Headers $headers
```

## 6. 当前边界与安全限制

- 这是 **0.0.2.0 早期开发版**：单管理员、内存 Bearer token、无完整 RBAC/SSO、无持久会话、无 TLS、无速率限制或多租户隔离。
- `/files` 可读写该进程有权限的任意路径；`/exec` 可执行任意命令/脚本，这是“接管服务器”的能力本身。**只能绑定 `127.0.0.1` 或可信内网**，绝不要把默认示例账号直接暴露到公网；默认密码仅用于开源样板演示，接入真实环境前必须替换。
- 日志按设计保存完整命令、输出与文件操作信息，可能含敏感内容，应限制工作目录和日志访问权限。
- 尚未实现模型驱动规划/ReAct、递归式自进化、自主改代码、集群或 MCP 等后续能力；插件宿主只支持 Java 进程内 `ToolProvider`，模型/路由/UI等其余槽位和跨语言插件不在本版。DAG检查点是尽力保存的恢复辅助，不代表外部世界状态绝对一致。
- Vben 管理台修改自 Vben Admin v5.7.0（MIT）。其版权与许可声明保留在源码、`licenses/MIT-Vben.txt`、`THIRD_PARTY_NOTICES.md` 和发行 jar 内。
