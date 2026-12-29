# docs · 使用说明

这里汇集太衍 AetherEvolve 面向使用者的文档：如何安装、运行、配置、升级、回退和排查。内容会尽量与当前发行版本同步，写清你将看到什么、能做什么，以及目前有哪些已知限制。

想先了解项目背景、愿景和方向，可以从仓库根目录的 [README](../README.md) 开始；想上手使用、配置或排查问题，就继续留在这里。更深入的研发过程记录与验收材料由项目团队单独维护。

当前源码版本：`0.0.7.0`（最小 ReAct 闭环 API：锁定 provider/model、工具循环、轮次/工具/活动时间硬预算、安全点暂停/恢复/取消与中断恢复、只读工具终态复核；默认只读工具、副作用工具需显式允许；累计保留 0.0.6.0 模型成本/性能星与 Auto 复杂度路由、0.0.5.2 Chat Lite、0.0.5.1 O0、0.0.5.0 Token 账本等）。见[从源码构建、运行与验证](getting-started.md)、[最小 ReAct 闭环](react.md)、[聊天与模型源](chat-and-models.md)、[执行观测地基](execution-observability.md)、[模型路由与自定义 ModelRouter 插件指南](plugins/MODEL_ROUTING_GUIDE.md)、[发布包与自更新规范](releases/RELEASE_STANDARD.md)和[插件文档](plugins/README.md)。

本目录内随仓库公开的使用说明采用 Apache License 2.0，见 [`../LICENSE`](../LICENSE)。任何来自第三方的素材或文本保留其原许可证，并须在 [`../THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) 登记。
