# src

这里放太衍可公开的后端源代码。`0.0.2.0` 使用 Spring Boot 4.2.1、源码按 `--release 25` 编译：在 `0.0.0.0` 的登录/版本健康/文件上传下载与SHA-256/命令执行/幂等超时、`0.0.1.0` 的纯JDK `plugin.api`/插件宿主/类加载隔离基础上，新增任务DAG内核、本地并行汇合、SQLite检查点、重启续跑与运行中改图；Vben管理台源码在`../web/`。构建、运行、API与限制见[`../docs/getting-started.md`](../docs/getting-started.md)，插件开发见[`../docs/plugins/JAVA_PLUGIN_GUIDE.md`](../docs/plugins/JAVA_PLUGIN_GUIDE.md)，自动测试在`src/test/`。

实现启动后，按架构决定在这里组织模块或包；不要把构建产物、模型权重、录屏或其他大二进制文件提交进源码历史。
