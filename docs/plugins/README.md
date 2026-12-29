# 太衍插件开放文档

> 状态：v0.7（2026-12-29 同步 0.0.6.0：Java 进程内 ToolProvider、ModelProvider、PricingPolicy 与 ModelRouter 已落地；0.0.6.0 新增单 active 的 ModelRouter 槽、内置 Auto 复杂度路由（按模型成本/性能星 1–10，默认全 5/5）、模型星级偏好与复杂度路由样例，手选模型默认锁定；插件 API 仍为 0.1；跨语言/其余槽位仍为规划）
> 许可：Apache License 2.0（与本仓库代码同一许可）
> 这是公开标准，不是内部备忘录。任何想给太衍写插件、做主题、做插件市场、出商业增强的人，都可以从这里开始。

太衍采用**微内核 + 核心内置保底 + 可选插件**。内核只留推动自举式自进化、队长—队员自增殖、跨平台协同和系统稳定运行所必需的骨架；其余能力尽量交给插件，让官方、社区与商业提供者各展所长，也避免几十个版本各自维护一套扩展。

## 本目录文档

| 文档 | 回答什么 |
|---|---|
| [PLUGIN_INVENTORY.md](PLUGIN_INVENTORY.md) | **单独插件清单**：哪些接口开放给插件，哪些能力必须留在内核；官方、社区、商业分别能做什么；没装插件时怎么办 |
| [PLUGIN_STANDARD.md](PLUGIN_STANDARD.md) | **统一接口标准**：插件身份、清单、版本兼容、生命周期、配置、跨语言调用、Token 报告、故障回退、空插件日志与验收 |
| [PLUGIN_MARKETPLACE.md](PLUGIN_MARKETPLACE.md) | **插件市场规范**：命名空间、索引元数据、发布与升级、多市场、许可与商业标注、兼容与下线 |
| [JAVA_PLUGIN_GUIDE.md](JAVA_PLUGIN_GUIDE.md) | **0.0.6.0 可用的 Java 进程内 ToolProvider / ModelProvider / PricingPolicy / ModelRouter 开发/使用指南**：SDK、示例、安装/热升级/停用/卸载 API 与限制 |
| [MODEL_ROUTING_GUIDE.md](MODEL_ROUTING_GUIDE.md) | **默认模型路由与自定义 ModelRouter 插件教程**：复杂度启发式、星级选择、SDK 契约、完整示例、编译打包、安装/热配置/重新挂载/替换/回退与排障 |
| 本文 | 原则、术语与阅读顺序 |

社区愿意做 Agent、Skill、模型市场，也欢迎；见[开放生态说明](../ecosystem/MARKETS.md)。它们不占官方版本，也不替代插件契约。

## 三句话原则

1. **没有外部插件，核心照样完整运行。** 自更新、DAG、内置单源模型接入、最小 ReAct、上下文、原生 worker、自进化等核心能力由内核自带；多源路由、UI增强、语言包、MCP、外部存储和外部 Agent 等是可选插件，不做也不会让内核起不来。官方 **Vue3 + Vben 管理台**自0.0.0.0随发行包提供，是独立静态前端而非内核依赖，可停用；后端只提供JSON/事件/动作API。
2. **只有配置选中并健康运行的插件才生效。** 仅把包放进插件目录不改变任何默认行为。插件加载失败、依赖缺失、抛错、超时、崩溃或连续健康检查失败，当前操作回到内置保底或空实现；回退原因和实际执行者要留下记录。
3. **空扩展点必须留下可发现的脚印。** 没有对应插件时，内核调用该槽位的空对象，并执行 `log.debug("调用了未实现的xxx插件")`（`xxx` 换成规范槽位名）。不报错、不阻断，但用户能看到这里可以自己写插件。
4. **插件必须能热插拔。** 运行中安装、启用、停用、卸载、升级到另一个版本、并行保留不同版本与依赖，都不应要求冷重启 JVM；不能为了改一个可选功能重启整个核心。内核自己必须把命令、脚本、工具动作、LLM 输入输出按 `log.info` 记录，作为最早的追溯与审计。

## 同一条标准，跨版本使用

插件有自己的版本，与太衍 `X.Y.Z.A` 分离。插件声明它支持的插件协议版本与核心版本范围；在范围内，一个插件可以服务多个核心版本。新能力先落成公开槽位，再实现官方可选插件或社区插件，不再为每个版本另造一套扩展机制。

标准的完整范围仍在演进；字段和约束以 `PLUGIN_STANDARD.md` 为准。到 `0.0.6.0` 实际落地的是受信任 Java 进程内 `ToolProvider`、`ModelProvider`、`PricingPolicy` 与 `ModelRouter`（见[Java plugin guide](JAVA_PLUGIN_GUIDE.md)、[模型路由插件指南](MODEL_ROUTING_GUIDE.md)、[计价策略参考插件](../../examples/plugins/pricing-sample/README.md)与[复杂度路由样例](../../examples/plugins/complexity-router-sample/README.md)）；未落地范围不会被宣称为已支持。
