# 0.0.0.0 公开验收测试

这些测试只验证公开产品本身，不依赖开发机内部脚本或内部资料。

## 自动测试

在仓库根目录先构建 Vben 并运行 JUnit（真实 HTTP，随机端口、临时工作根目录）：

```powershell
pnpm --dir web install --frozen-lockfile
pnpm --dir web run build:antd
mvn -B test
```

JUnit 位于 `src/test/java/com/zhiyong/HuJing/AetherEvolve/AetherEvolveIntegrationTest.java`，不调用内部模拟对象。

## 打包产物 HTTP 冒烟

先 `mvn -B -DskipTests package`，再运行：

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.0.0\http-smoke.ps1
```

- 默认使用 `target/aether-0.0.0.0.jar`，可用 `-JarPath`、`-Java` 指定。
- 脚本绑定随机回环端口和临时工作根目录；测试结束停止自己启动的进程并清理临时文件。
- 需要 PowerShell 5.1+；Windows 用 PowerShell，Linux 可用 Java 测试覆盖同一 API 语义。

## 真实浏览器 UI 冒烟

需要已安装 Vben 依赖、Playwright Chromium（或本机 Chrome），以及一个正在运行的服务地址：

```powershell
pnpm --dir web exec playwright install chromium
# terminal A: java -jar target/aether-0.0.0.0.jar --server.address=127.0.0.1 --server.port=8080
# terminal B:
node tests\v0.0.0.0\ui-smoke.cjs http://127.0.0.1:8080
```

若使用本机 Chrome，设置 `AETHER_BROWSER_PATH`。可选第三参数用于保存整页截图。脚本会真实登录、检查健康、选择文件上传、执行默认脚本、下载并逐字节比较。

## 测试清单（0.0.0.0）

| ID | 目的 | 前置/输入 | 预期 |
|---|---|---|---|
| TY-V000000-01 | 公共健康与版本 | 未登录 GET `/health`、`/version` | 200，UP，`coreVersion=0.0.0.0`，支持 Windows/Linux |
| TY-V000000-02 | 鉴权边界 | 无 token 访问 `/files`；错误密码登录；有效登录 | 401；401；200 且返回 Bearer token |
| TY-V000000-03 | 文件往返和完整性 | PUT 含中文正文，带正确长度/SHA-256；GET 下载 | 上传200；下载200字节一致且响应 SHA-256 一致 |
| TY-V000000-04 | 错误校验不破坏旧文件 | 对已存在目标 PUT 错误 SHA-256；错误长度 | 422 `CHECKSUM_MISMATCH` / `SIZE_MISMATCH`；原文件不变 |
| TY-V000000-05 | 真实命令执行 | 跨平台脚本写 stdout/stderr 后退出码7 | 200，status completed，exitCode=7，stdout/stderr正确，日志落盘 |
| TY-V000000-06 | 幂等与冲突 | 相同 Idempotency-Key/相同请求重放；同键不同 script | 重放响应相同；409 `IDEMPOTENCY_CONFLICT` |
| TY-V000000-07 | 超时强杀 | 睡3秒、timeoutMs=500 | status=timed_out，timedOut=true，killed=true，exitCode=null，无伪完成输出 |
| TY-V000000-08 | Vben 管理台端到端 | 浏览器打开根地址，默认管理员登录 | 到 `/workspace`；健康200 UP；页面上传成功；默认脚本真实输出；下载内容一致 |
| TY-V000000-09 | 静态管理台与jar同体 | 只拿打包jar启动，不带外部web目录 | `/`返回 Vben HTML；同源 API 可用；关闭服务无残留 |
| TY-V000000-10 | 跨平台 | 同一jar在 Windows 与 Ubuntu 运行 | Windows 用 PowerShell、Linux 用 `/bin/sh`；HTTP/浏览器流程均通过（验收环境：Windows Node/WSL? 见内部验收证据） |

UI 自动化脚本覆盖 TY-V000000-08；JUnit/HTTP冒烟覆盖 TY-V000000-01～07、09。跨平台由构建与验收记录说明：同一后端jar分别在 Windows 11 与 Ubuntu 26.04.1 LTS Desktop 实测。

## 开发测试虚拟机地址

太衍开发与回归测试使用下列专用虚拟机地址；它们属于开发测试环境，不是产品安装后的默认地址。自 2026-12-26 起，新测试案例统一使用 `192.168.88.201`–`192.168.88.205`，不再使用旧 VMnet9 地址。

| 地址 | 系统 | 开发测试用途 |
|---|---|---|
| `192.168.88.201` | Ubuntu | Linux 开发与回归主节点（已部署 Ubuntu 26.04.1 LTS Desktop） |
| `192.168.88.202` | Ubuntu | Linux 多节点测试节点（按阶段启用） |
| `192.168.88.203` | Ubuntu | Linux 多节点测试节点（按阶段启用） |
| `192.168.88.204` | Ubuntu | 临时 Linux 多副本短测节点（按阶段启用） |
| `192.168.88.205` | Windows | 干净 Windows 回归节点（按阶段启用） |

公开测试材料只标注 IP 和系统类别；账号、密码、虚拟网络内部配置及其他环境凭据不写入本仓库。`tests/README.md` 保留同一环境约定，本版本目录包含可执行测试。
