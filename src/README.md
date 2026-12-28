# src

这里放太衍可公开的后端源代码。`0.0.5.0` 使用 Spring Boot 4.2.1、源码按 `--release 25` 编译：在 `0.0.0.0` HTTP基座、`0.0.1.0`纯JDK `plugin.api`/插件宿主、`0.0.2.0`任务DAG内核/SQLite检查点/续跑、`0.0.3.0`版本化制品目录/安全自更新/节点可观测、`0.0.4.0`模型接入基座（完整OpenAI兼容连接器、明文模型源配置与发现、逐次调用JSON记录、模型HTTP API、`ModelProvider`槽位）基础上，新增极简Token记录与计价策略：`ledger/`实现`<workRoot>/.aether/state.sqlite`的强制Token账本、幂等入账、多粒度连续桶聚合与真实overview摘要；`pricing/`实现内置持久价目表、`PricingPolicy`单active槽、1500ms插件超时与故障/币种不符回退、调用时价格快照；`model/`在provider解析后的成功/失败/取消路径强制过账并保存归属头；`plugin/api/PricingPolicy`接入插件宿主。Vben分析页从账本API读取动态模型序列并用ECharts展示，不再显示Token占位。`boot/AetherSupervisor`为零依赖启动监督器，打包为独立`-supervisor.jar`。Vben管理台源码在`../web/`。构建、运行、API与限制见[`../docs/getting-started.md`](../docs/getting-started.md)，自更新规范见[`../docs/releases/RELEASE_STANDARD.md`](../docs/releases/RELEASE_STANDARD.md)，插件开发见[`../docs/plugins/JAVA_PLUGIN_GUIDE.md`](../docs/plugins/JAVA_PLUGIN_GUIDE.md)，自动测试在`src/test/`。

实现启动后，按架构决定在这里组织模块或包；不要把构建产物、模型权重、录屏或其他大二进制文件提交进源码历史。
