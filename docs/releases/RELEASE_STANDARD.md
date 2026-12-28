# 太衍发布包与自更新规范 v1（0.0.3.0 起）

本文是**机器可读规范**的人类说明。它约束核心自更新包、GitHub Release 资产命名、已有旧版兼容与后续插件库更新。目标是让同一个包可从 GitHub、自建 CDN 下载后交给页面，也可通过“本地上传”离线更新。

## 1. 两种发行形态，各自用途

| 形态 | 文件名 | 用途 |
|---|---|---|
| 自更新包（推荐给节点页面） | `aether-evolve-X.Y.Z.A.zip` | 页面 URL 下载 / 本地 zip 上传；包含 `aether-release.json` 与可执行核心 jar；0.0.3.0 只从 `.zip` 自更新。 |
| 人工便携包 | `aether-evolve-X.Y.Z.A.tar.gz` | Linux 手工解压/启动用；也保留 zip 的便携包版本。`.tar.gz` 不用于页面自更新。 |

每个 zip 有且只有一个顶层目录 `aether-evolve-X.Y.Z.A/`，目录名版本必须等于清单 `version`。新包必须含：

```text
aether-evolve-X.Y.Z.A/
  aether-release.json            # 必填，schemaVersion=1
  lib/aether-X.Y.Z.A.jar         # entry.jar 指向的可执行 fat jar
  ...                            # SDK、示例、文档、许可证等可选
```

包内其它文件不会自动解压到安装目录；核心只读取并校验清单引用的 jar，放进版本仓库 `<updateRoot>/versions/X.Y.Z.A/aether-X.Y.Z.A.jar`。因此更新包不可携带任意安装脚本执行。执行 jar 本身是受信任代码，仍须从可信来源获取。

## 2. `aether-release.json`（schemaVersion 1）

核心最小示例（真实字段以 `BUILD-MANIFEST.json` 为补充，不是替代）：

```json
{
  "schemaVersion": 1,
  "kind": "core",
  "id": "aether-evolve",
  "version": "0.0.4.0",
  "title": "太衍 AetherEvolve 0.0.4.0",
  "minUpdaterVersion": "0.0.3.0",
  "source": { "tag": "v0.0.4.0", "commit": "<40位git commit>" },
  "entry": {
    "jar": "lib/aether-0.0.4.0.jar",
    "sha256": "<jar的64位小写sha256>",
    "size": 12345678
  },
  "artifacts": [
    { "path": "lib/aether-0.0.4.0.jar", "role": "executable-jar", "sha256": "<同上>", "size": 12345678 },
    { "path": "sdk/aether-0.0.4.0-plugin-api-0.1.jar", "role": "sdk", "sha256": "<sha>", "size": 14867 }
  ],
  "plugins": []
}
```

字段规则：

- `schemaVersion` 必须为 `1`；未知版本拒绝安装。
- `kind`：本版可安装 `core`。`plugin`、`plugin-library` 是预埋类型，格式可被识别，但 0.0.3.0 安装返回 `501 PLUGIN_UPDATE_PREWIRED_ONLY`。
- `id`：core 固定 `aether-evolve`；插件见 §6。
- `version`：四段数字 `X.Y.Z.A`，与顶层目录、jar 名一致。与当前活动版本比较：更大=`upgrade`，更小=`downgrade`，相同=`reinstall`（相同且 SHA 相同则拒绝为 `ALREADY_ACTIVE`）。
- `entry.jar`：zip 内相对路径（不得以 `/` 开头、不得有 `..`）；`entry.sha256`/`size`必须与实际条目一致。只读取这个 jar 作为候选。
- `artifacts[]`（可选但推荐）：若存在，其中每个条目也必须路径安全且 sha256/size 与 zip 实际一致；校验失败整包拒绝。可包含核心 jar、SDK、官方插件包等，当前只把 core jar 安装到版本仓库，其它作为清单证据不落盘。
- `minUpdaterVersion`（可选）：当前更新器/核心版本必须 ≥ 该值，否则 `409 UPDATER_TOO_OLD`。0.0.3.0 发布的包应设为 `0.0.3.0` 或更低；兼容新规范。
- `source.tag`/`commit`：可公开的源码来源，用于审计；旧包没有清单则留空。
- `plugins[]`：预留给后续官方套件/插件库的摘要/URL/版本/hash列表，当前只统计数量，不会自动安装；plugins列表不会绕过插件库后续版本的门控。

### 可选独立 SHA-256

页面/API 可同时提供 zip 整体的期望 SHA-256（从 Release 的 `SHA256SUMS` 复制）。整体 SHA 不符返回 `422 UPDATE_SHA256_MISMATCH`；未提供时仍校验 zip 内清单/jar 摘要与安全预验，但“来源真实性”弱一些——请只使用可信 GitHub/CDN。

## 3. 兼容已有的 v0.0.0.0 / v0.0.1.0 / v0.0.2.0 包（legacy）

旧发行 zip 没有 `aether-release.json`。更新器识别以下布局并作为 legacy core 候选：

```text
aether-evolve-X.Y.Z.A/
  lib/aether-X.Y.Z.A.jar
  bin/...
```

条件：顶层目录名 `aether-evolve-X.Y.Z.A`，且存在 `lib/aether-X.Y.Z.A.jar`；jar 实际 SHA-256/大小由检查器计算后用于完整性校验与预验。0.0.3.0 真实验证了已公开 `aether-evolve-0.0.0.0.zip`：识别为 legacy core `0.0.0.0`，可隔离预验且不会自动替换当前版本。

限制（必须诚实说明）：

- legacy 包无 `aether-release.json`，因此没有 `minUpdaterVersion`、`plugins[]`、SDK 清单等元数据，也不能提供包内“期望 jar 摘要”作为独立证据。
- legacy 版本没有更新中心 API；若把活动指针切到它们，更新页面在本进程不可用，需要人工用新版启动包/管理入口恢复。0.0.3.0 仍允许把它暂存/预验；默认不要把它当常规降级目标。
- 不能移动/修改已发布旧 tag 或旧资产来补清单；由新更新器单向兼容旧布局。

## 4. GitHub Release 发布规范

1. **只有对最终操作者可感知的版本**才建 GitHub Release（发起人 v0.39）；内部/开发者向版本只 `tag-only-local`，本地 release+E盘归档。0.0.3.0 因可见更新中心与可观测页，按发起人决定进入 `github-release`。
2. tag 与提交先由发起人 push；从该 tag 干净克隆构建，产物固定不可覆盖。同一版本发现缺陷发新版本号，不重发同名资产。
3. 建议上传资产（最小够用，本版已带更新中心）：
   - `aether-evolve-X.Y.Z.A.zip`（**必须**含 `aether-release.json`，用于页面/URL自更新）
   - `aether-evolve-X.Y.Z.A.tar.gz`（Linux人工便携）
   - `aether-X.Y.Z.A-plugin-api-0.1.jar`（给插件开发者的 SDK；可选）
   - `SHA256SUMS`（至少覆盖 zip/tar.gz/jar/SDK/清单文件，独立可信摘要）
   - `BUILD-MANIFEST.json`（构建/测试/来源证明）
   - `aether-X.Y.Z.A-supervisor.jar`（若采用手工拆包启动器，供恢复/诊断）
   - `RELEASE_NOTES.md` 是正文，不是附件。
   独立 raw `aether-X.Y.Z.A.jar` 可选择提供给手工运行；自更新优先用 zip，因为 zip 携带清单。
4. 资产命名固定为上述前缀 + 版本号；自更新页面只接受 `.zip`；URL 可以是 GitHub Release 资产的稳定直链，也可以是发起人自建 CDN。CDN 只需原样提供同名字节/清单，不依赖 GitHub API。
5. `SHA256SUMS` 是外部期望值来源；更新器不会自动信任下载 URL 的 TLS 之外的凭证。后续可加签名，当前不做假签名。
6. Release 正文/资产/清单中的版本、tag、commit、JDK/依赖要与 `pom.xml`、About 页面、`BUILD-MANIFEST` 一致。发布前按 `CHECKLISTS` 核对用户可见静态事实。

## 5. 节点侧自更新事务

更新根默认 `<workRoot>/.aether/updates`，可用 `--aether.update.root=...` 或 `aether.update.root` 指定；Ubuntu systemd 示例显式 `/opt/aether/updates`：

```text
<updateRoot>/
  state.properties              # 活动/上一版本/上次失败，原子写指针
  versions/X.Y.Z.A/aether-X.Y.Z.A.jar
  versions/X.Y.Z.A/package-info.json
  history.jsonl                 # installed/activated/preflight 等事件
  preflight/                    # 隔离预验日志与临时workRoot
  tmp/                          # 下载/上传临时件
```

流程：

1. URL 下载（只 http/https，≤180MiB）或本地 `.zip` 上传；算整体 SHA，如提供期望值必须一致。
2. 检查 zip 顶层、清单、条目 sha/size；恶意/截断/超大/路径不安全/哈希不符拒绝，不动活动指针。
3. 候选 jar 先暂存 `versions/<version>/`，在**独立 JVM + 临时端口 + 临时 workRoot**启动；轮询 `/api/v1/health` 与 `/api/v1/version`，必须健康且 coreVersion 等于清单版本，且预验后短暂存活。预验失败删除新暂存目录（原本已存在同 sha 的候选保留），任务保持原版本。
4. 预验通过后保存 `previous=旧 active`、`active=候选` 的 `state.properties`；返回 `activated=true,restartRequested=true`。supervisor 模式约900ms后应用正常退出码75，启动器读取新 active 重启。
5. supervisor 重新启动子 JVM 并轮询真实 health+version；若新版本启动失败/超时/健康不符，原子写 `active=previous`、`previous` 清空、`lastFailed=候选`，立即重新拉起旧版；若旧版健康，服务自动恢复。也可在页面显式“回退到上一版本”。
6. 直接 `java -jar` 启动（无 supervisor）时只写指针并返回 `restartRequired=true`，不会假装已重启；需要手工重启。
7. 首次由 supervisor 启动的0.0.3.0会自动登记 bundled jar 为 active；之后可升级/降级。旧0.0.2直接 `java -jar` 启动无法获得自动重启语义。

## 6. 插件库 / 未来主体组件（预埋）

- 更新状态 API 明示 `supportedKinds:["core"]`、`reservedKinds:["plugin","plugin-library"]`。
- `kind:"plugin"` 或 `plugin-library` 的清单可被检查器识别；0.0.3.0 对它返回501，不安装、不切换、不写活动指针。它们应携带 `id`、`version`、`plugins[]`（id、version、url、sha256、可选required/coreRange）或后续schema；当前只做格式门控，不实现插件生命周期/依赖解析。
- 后续版本启用插件库时，应沿用 `aether-release.json` 的 schemaVersion 增量（新增字段向后兼容或新 schema），并通过现有 PluginManager/ToolRegistry 安装到 `<workRoot>/plugins`；不得覆盖正在运行的 core jar 或活动 core 指针。
- 当前 `plugins[]` 字段只是预留目录数据；不能把未实现的插件自动更新说成已经可用。

## 7. 兼容性版本门槛

- 自更新协议从 core/启动器 `0.0.3.0` 开始；更旧版本可通过本版页面作为 legacy 包暂存/预验，但不具备自动重启确认能力，需用本版启动器（含 supervisor）管理。
- 新包 `minUpdaterVersion` 大于当前运行更新器版本时拒绝；不允许降级到不认识新格式的旧更新器后再期待其能继续管理。
- 活动指针/回退只保存一个上一版本；**失败自动回退优先于人工回退**。无有效上一版本时启动失败返回非零，不无限循环猜测。
- 未来主体模块应基于同一 `core` 包格式发布，保持 `entry`/`minUpdaterVersion`/来源字段；如改变自更新协议需升 `schemaVersion` 并提供迁移窗口，不能悄悄改写旧包。

## 8. GitHub Release 发现与“完整发布 / 轻量源码发布”（2026-12-28 发起人更新）

- **用户可感知版本**：每次都 `github-release` **完整发布**：更新说明 + 编译好的 zip（必须带 `aether-release.json`）及最小必要附件/校验、GitHub 自动源码归档。应始终发完整 Release，不让用户只拿到源码。
- **用户无感知版本**：默认仍是 `github-source-release` **轻量 GitHub Release**：只写更新说明/变更摘要，利用 GitHub 对 tag 自动生成的 Source code zip/tar.gz，不手工上传任何编译好的附件，不发编译包、SDK jar、zip/tar.gz 等二进制。这样每个版本在 Releases 页面都有说明和源码可下载/追溯，同时不把无感二进制塞给操作者；仍按 tag-only 的本地流程保留本地release与E盘归档。
- 0.0.1.0/0.0.2.0 在旧 v0.39 下未曾建立 Release；发起人可按新政策用**已有 tag**补建只含更新说明+自动源码的轻量 Release，不移动 tag、不补传编译资产。是否补建/何时补建由发起人操作；GitHub 自动源码归档不需要上传。
- **发现能力**：更新中心通过后端只读调用 `GET https://api.github.com/repos/HBase-Is-Not-Fish/AetherEvolve/releases?per_page=30`（默认配置 `aether.update.github.repo`，GitHub token 可选且永不回传浏览器；60秒缓存），列出已发布 Release。编译版只认版本匹配的 `aether-evolve-X.Y.Z.A.zip` 资产；只填更新说明/source-only 的 Release 不进入可安装下拉，只显示为“仅源码的轻量发布”按钮跳转 Release 页面。
- UI 同时提供“检测最新版”按钮、已编译 Release 下拉、所选版本“下载并安装”、直接打开 Releases/具体Release页面。最新编译版按四段版本号比较（包含 Pre-release，当前早期版本均为预发布）；GitHub API 匿名限额、网络不可达或返回异常时明确显示失败，并保留手工打开 Release 页/手工填写资产URL/CDN的路径。
- 前端不拼私有 API；GitHub 官方 Release 资产直链稳定可拼接（`/releases/download/vX.Y.Z.A/aether-evolve-X.Y.Z.A.zip`），CDN 只需镜像同名字节与清单。GitHub 自动 Source code 归档由 tag 生成，文件名与内容由 GitHub 管理。
