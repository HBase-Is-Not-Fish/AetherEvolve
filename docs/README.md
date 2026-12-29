# docs · 使用说明

这里汇集太衍 AetherEvolve 面向使用者的文档：如何安装、运行、配置、升级、回退和排查。内容会尽量与当前发行版本同步，写清你将看到什么、能做什么，以及目前有哪些已知限制。

想先了解项目背景、愿景和方向，可以从仓库根目录的 [README](../README.md) 开始；想上手使用、配置或排查问题，就继续留在这里。更深入的研发过程记录与验收材料由项目团队单独维护。

当前源码版本：`0.0.5.2`（Chat Lite 体验预览：Vben 多轮聊天页、右下角模型选择、服务器 SQLite 历史（按用户隔离，开源版单用户）、Ctrl+V/拖拽多图、安全 Markdown 回复，以及模型源配置页——OpenAI 兼容源、明文 SK、内置 Basalt 可编辑不可删、拉取后勾选加入聊天、紧凑模型行与“编辑模型”弹窗（输入框支持 K/M 简写或精确 token 数、滑块手动 128K–2M、五预设与双向同步）以及多模态自动识别/手动覆盖；不设置输出长度；累计保留 0.0.5.1 的 O0 执行观测地基与 0.0.5.0 的 Token 持久账本、多粒度 API、`PricingPolicy` 与 ECharts 分析页，以及 0.0.1 插件宿主、0.0.2 DAG 内核、0.0.3 自更新/可观测、0.0.4 模型接入基座）。见[从源码构建、运行与验证](getting-started.md)、[聊天与模型源](chat-and-models.md)、[执行观测地基](execution-observability.md)、[发布包与自更新规范](releases/RELEASE_STANDARD.md)和[插件文档](plugins/README.md)。

本目录内随仓库公开的使用说明采用 Apache License 2.0，见 [`../LICENSE`](../LICENSE)。任何来自第三方的素材或文本保留其原许可证，并须在 [`../THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md) 登记。
