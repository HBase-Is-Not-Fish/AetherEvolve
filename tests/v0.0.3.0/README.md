# 0.0.3.0 公开验收测试

本版在 0.0.1 插件宿主、0.0.2 DAG 内核上新增：Vben 菜单重组与 About 依赖修正、真实主机可观测、版本化制品与安全自更新（URL/本地上传、校验、预验、切换、自动回退、旧包兼容、插件库预埋）、GitHub Release 自动发现（检测最新版、已编译包下拉、Release页跳转、仅源码轻量Release区分）。说明见 [getting-started](../../docs/getting-started.md)、[发布规范](../../docs/releases/RELEASE_STANDARD.md)。

## 1. JUnit（累加回归）

```powershell
.\mvnw.cmd -B -o test
```

预期 **27 tests, 0 failures/errors/skipped**：

- HTTP 基座 5
- 任务 DAG 5
- Java 插件宿主 8
- 更新包检查器 `ReleasePackageInspectorTest` 5（新清单校验、legacy布局、坏哈希/路径穿越/非zip、插件预埋、四段版本比较）
- 更新/可观测集成 `UpdateAndObservabilityIntegrationTest` 2（状态能力声明、真实主指标、light5s/pro1s、Token占位诚实）
- GitHub发现 `GitHubReleaseServiceTest` 2（stub API：编译Release/仅源码Release区分、digest、semver最新、缓存与强制刷新、错误降级）

## 2. 打包产物 HTTP / DAG 回归

先构建/打包并生成 echo 示例：

```powershell
.\mvnw.cmd -B -o test
.\mvnw.cmd -B -o -DskipTests package
powershell.exe -NoProfile -ExecutionPolicy Bypass -File examples\plugins\echo-tool\build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.3.0\http-smoke.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tests\v0.0.3.0\dag-smoke.ps1
```

预期 HTTP smoke **16/16**、DAG smoke **3/3**。这两项用直接 `java -jar target\aether-0.0.3.0.jar` 验证业务核心回归。

## 3. 自更新端到端 smoke

需要 Python 3.9+（只用标准库）、JDK25+、以及已打包的 `target/aether-0.0.3.0.jar` 与 `target/aether-0.0.3.0-supervisor.jar`：

```powershell
python -X utf8 tests\v0.0.3.0\update-smoke.py
```

脚本在临时目录启动 **真实 supervisor**，生成仅用于测试的 synthetic successor jar（把编译后的版本常量替换为 `0.0.3.1`/`0.0.0.0`；不是发布物）和 zip 包，通过页面同款 HTTP API 验证：

1. supervisor baseline `0.0.3.0` 与 `state.properties` 活动指针；
2. **legacy `v0.0.0.0` zip 布局**（无 `aether-release.json`）可识别并独立预验，活动版本不变；
3. 截断zip、整体SHA不符、清单jar SHA不符、插件预埋包均被拒，活动版本不变；
4. 上传 synthetic `0.0.3.1` → 预验 → 原子切换 → supervisor 自动重启 → `/version=0.0.3.1`；
5. `POST /updates/rollback` 自动重启回 `0.0.3.0`；
6. 本地 HTTP URL 下载 `0.0.3.1` → 升级（验证在线路径）；
7. 本地上传 `0.0.3.0` 包 → `mode=downgrade` → 自动重启回旧版；
8. 把活动指针指向一个启动必失败但SHA有效的候选（模拟通过之前检查后才坏的环境），重启 supervisor → 自动回退并健康到 `0.0.3.0`，`lastFailed=0.0.3.99`。

成功末尾输出 `UPDATE_SMOKE_OK`；失败会打印 supervisor 日志尾部并退出非零。脚本只在临时目录运行，不调用真实 GitHub/公网。

## 4. Vben 真实 Chrome smoke

```powershell
node tests\v0.0.3.0\ui-smoke.cjs http://127.0.0.1:8080
```

用真实 Chrome 登录并验证：0.0.3.0工作台；旧演示项隐藏；About“版本化自更新与节点可观测”摘要和 **sqlite-jdbc 3.46.1.3** 依赖列；`#/analytics`真实CPU/内存/磁盘/磁盘I/O/网络I/O面板、Token占位“后续接入”；`#/system/update` 在线URL、本地上传、回退按钮。保留原有上传/执行/下载/uptime断言。

## 5. 边界

- 0.0.3.0 只安装 `core` zip；`plugin`/`plugin-library` 规范已预埋但返回501。
- 旧版包预验/可用，但旧版本自身没有更新中心；不要把它当常规长期降级目标。
- 检查点是尽力保存，更新也不承诺断电任意情况绝对安全；预验/自动回退覆盖启动阶段，健康运行后故障仍按原服务运维处理。
- 模型路由/Token账本尚未实现，可观测页只有真实主机指标；Token/成本只是明确占位。
