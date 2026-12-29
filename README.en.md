# AetherEvolve

[简体中文](README.md) ｜ English

> An open-source agent that tries to make “getting better at getting better” an everyday engineering practice.
> The project is early. This page separates what already runs, where it is going, and the boundaries we keep in the open.

## What exists today

As of 2026-12-29, **`0.0.0.0`** is the original GitHub Pre-release; `0.0.1.0` added the microkernel plugin host, `0.0.2.0` added the task DAG kernel, `0.0.3.0` added versioned safe self-updates and host observability, `0.0.4.0` added the model access foundation, `0.0.5.0` added minimal token recording and pricing policy, `0.0.5.1` added the unified execution observability foundation (O0), `0.0.5.2` added the Chat Lite multi-turn chat and model source configuration preview, and the source has moved to **`0.0.6.0`: model cost/performance stars and the Auto complexity routing sample**. The project is still early and not a stable release.

Available now:

- **Spring Boot 4.2.1 backend** (Java 25 bytecode): login, health and version queries, file upload/download, and command or script execution.
- Uploads verify length and SHA-256 before atomically replacing the target; downloads return the length and SHA-256.
- Command and script execution returns the exit code, stdout, stderr and full log locations, with timeout termination and `Idempotency-Key` replay protection.
- A **Vben Admin 5.7.0 console** (MIT), served from the same origin, with an AetherEvolve workspace where an administrator can upload and download files, run scripts and inspect results in a browser.
- The same backend artifact has been verified over HTTP and in a real browser on both Windows and Ubuntu nodes; file, command and path operations use the local capabilities of the current operating system.
- **Java plugin host (introduced in `0.0.1.0`)**: a JDK-only `aether-plugin-api`, additive `ToolProvider` contributions, plugin-owned dependencies and classloader isolation. Plugins can be installed/enabled, hot-upgraded/downgraded, disabled and uninstalled without restarting the JVM. See the [plugin documentation](docs/plugins/README.md) (Chinese) and the example [Java plugin guide](docs/plugins/JAVA_PLUGIN_GUIDE.md).
- Tool calls return normalized status/error/log references and are persisted; the core ships four fallback tools: `system-info`, `file-read`, `file-write` and `command`.
- **Task DAG kernel (introduced in `0.0.2.0`)**: nodes/dependencies/states, local parallel branches and joins, SQLite checkpoints and restart continuation, live add/remove/replace of not-yet-executed nodes; confirmed nodes are not executed again with side effects.
- **Versioned self-update (`0.0.3.0`)**: the Vben System → Updates page accepts an http(s) ZIP URL or local upload; archive/SDK/jar digests are verified, a separate JVM preflights health+version, the atomic active pointer switches and restarts, and the supervisor automatically rolls back on a failed boot. It also checks GitHub Releases, offers a dropdown of releases that actually contain a compiled ZIP, opens release pages, and never mistakes a source-only lightweight release for an installable package. Legacy `0.0.0.0` ZIP layout is accepted; plugin-library package schemas are reserved but installation is not enabled yet. See the [release package and self-update standard](docs/releases/RELEASE_STANDARD.md).
- **Host observability (`0.0.3.0`)**: Overview → Analytics shows real CPU/memory/disk usage, disk I/O and network I/O; light mode polls every 5s and Pro mode every 1s. The Vben About entry now lives under Project → Vben; Project → AetherEvolve is ready for future plugin/agent/skill/suite/link entries, and the Ant Design Vue demo is hidden.
- **Model access foundation (`0.0.4.0`)**: a pluggable `ModelProvider` slot plus a built-in complete OpenAI-compatible connector — non-streaming and SSE streaming chat, tool schemas and accumulated tool-call deltas, usage, image content parts, option pass-through, timeout/cancellation and normalized errors. It includes a Basalt Local sample source (LAN address for Ubuntu review with a loopback fallback; placeholder key `basalt-local`) and was verified against `Qwen3.8-Flash-Next` and `Qwen4-35B-A3B` for text, streaming, tool calls and vision. Calls use `/api/v1/models/chat`; input/output is traced at INFO and each call is recorded, with image data URLs replaced by digests. By founder decision, API keys are intentionally stored and returned in plaintext for early debugging, with no encryption; third-party cloud SK sources are left to plugins.
- **Minimal token recording and pricing policy (`0.0.5.0`)**: a core SQLite token ledger (`<workRoot>/.aether/state.sqlite`, WAL). Once a model call resolves to a provider, success, failure and cancellation are all recorded; missing usage remains unknown rather than being turned into zero. Rows carry provider, model, task, session, feature and caller attribution, and duplicate callIds are idempotent. `PricingPolicy` is a single-active pluggable slot with a configurable built-in price table as the fallback; plugin errors, timeouts, invalid results or currency mismatches fall back to the built-in table without failing the model call, and each call stores its own price snapshot. `GET /api/v1/observability/tokens` supports minute/hour/day/week/month/year/total granularities, with model lists, legends and series generated dynamically from the ledger. The Vben Overview → Analytics page uses ECharts for trends, model shares, input/output composition and detail tables, and history is restored from SQLite after an application restart. The repository includes a buildable [`pricing-sample`](examples/plugins/pricing-sample/README.md) reference plugin.
- **Unified execution observability foundation (O0, `0.0.5.1`)**: a versioned `schemaVersion=1` event envelope and an append-only `execution_events` table in SQLite (schema version 3). DAG Attempts, tool calls and model calls write start/terminal metadata events linked by task/session/planRevision/node/attempt/callId/toolCallId plus causation/correlation. Read-only `GET /api/v1/execution/events` filters by task/session etc. and uses cursor pagination; `/timeline` rebuilds operations from events, showing started-without-terminal as `unknown/terminal_missing` and missing IDs as `unlinked`; `/health` exposes the contract, gaps and event-write failure counts. Events do not copy prompt bodies, tool arguments/output or SK secrets, and the token ledger, pricing, DAG state and existing analytics page are unchanged. Historical records before 0.0.5.0 are not backfilled yet; the full operations console and context/worker projections remain O1–O5.
- **Chat Lite preview (`0.0.5.2`)**: two new Vben pages. Chat supports multi-turn text/image conversations, SSE streaming, stop, new/select/delete conversations, **server-side SQLite history** scoped by `user_id` (the open-source edition currently has one user), token usage/duration metadata and a model selector at the bottom-right; user avatars sit on the right and assistant avatars on the left. The composer supports **Ctrl+V pasting or drag-dropping multiple images** (up to six per message) with preview/remove, sent as OpenAI multimodal `content` parts with `image_url` data URLs; replies render safe Markdown through Vue VNodes without `v-html`. Models lets a user add/edit/delete OpenAI-compatible sources, keeps SK values in plaintext per current policy, pulls model lists, and requires explicit **Join chat** selection for each model; newly discovered models start unselected. The built-in `basalt-local` sample is **editable but not deletable**. Model rows stay compact with a summary and an **Edit model** button; detailed settings live in a modal. Its text input accepts `256K`/`1M` shorthand or an exact token count (blank = Auto), the slider spans a manual `128K`–`2M` range with 1K fine steps and stays synchronized with the input, and `128K`/`256K`/`512K`/`1M`/`Auto` presets are available. **Output length is not configured**, and the input limit trims older history before sending. Chat still uses `/api/v1/models/chat`, the token ledger and O0 model events, with `X-Aether-Session-Id` attribution. Model catalogs and selection/capability preferences persist under `<workRoot>/.aether/models/`; chat history and images persist in `<workRoot>/.aether/chat/chat.sqlite`. This preview does not include tools/ReAct/DAG orchestration, long-term memory, summarization-based context compression, MCP or commercial multi-user RBAC; see [Chat and model sources](docs/chat-and-models.md) (Chinese).
- **Auto complexity routing sample and model cost/performance stars (`0.0.6.0`)**: the Edit model modal adds two 1–10 star sliders, **cost** and **performance** (every model defaults to 5/5; operators register the cheapest/strongest models themselves, and the values persist in model preferences and are exposed through the API). The chat model selector adds **Auto · complexity routing**; choosing a concrete model **locks that model** for the call and bypasses routing (`routing=locked`, the default). Auto uses a deterministic built-in sample: tools/images, text over the threshold, too many messages or a complex-intent keyword classify a request as complex, otherwise simple. Simple picks the candidate with the **lowest costStars**; complex picks the **highest performanceStars**; ties prefer performance/cost, then the default target, then candidate order — with all 5/5 or tied stars the default target is kept and nothing is randomly rerouted. This also works inside the single `basalt-local` source with its multiple models. Thresholds/keywords hot-update through `GET/PUT /api/v1/routing`. A single-active `ModelRouter` plugin slot is added (official reference sample `taiyan.official.complexity-router`, disableable/replaceable; plugin errors/timeouts/invalid targets fall back to the built-in complexity decision). The token ledger, pricing, O0 events and the model shown on the chat message all follow the actual target; routing is optional — lock a model, use built-in Auto, or replace it with a custom plugin. See [Chat and model sources](docs/chat-and-models.md), the [model routing and custom ModelRouter plugin guide](docs/plugins/MODEL_ROUTING_GUIDE.md) and the [plugin documentation](docs/plugins/README.md) (Chinese).

Not yet done:

- No stable release. `0.0.6.0` is still in development validation. Model access, a persistent token ledger, estimated cost and analytics charts, the unified execution observability foundation (O0), Chat Lite with server-side history/multi-image/safe Markdown, and a built-in Auto routing sample driven by cost/performance stars and request complexity plus a `ModelRouter` plugin slot exist; Auto is still only a deterministic heuristic sample (no learned routing, health or cross-request circuit breaker), and there is still no full context/worker operations console, full operator chat workbench/ReAct, summarization-based context compression, multi-user RBAC or long-term memory.
- There is no complete loop for recursive self-improvement, autonomous code changes, shadow takeover or automatic teammate propagation.
- The plugin host currently supports trusted in-process Java `ToolProvider`, `ModelProvider`, `PricingPolicy` and `ModelRouter` plugins. The reference `ModelRouter` sample only chooses deterministically from the host's complexity hint and model stars; it receives no prompt bodies and keeps no circuit-breaker state. Other slots (UI plugins, etc.), out-of-process plugins in other languages, MCP, cluster discovery and cross-machine task graphs are later work and are not available today.

## Build and run from source

You need JDK 25 or newer, Maven 3.9.11+/3.10.x, Node 22 and pnpm 10. Build the Vben console first, then run the backend tests and package:

```powershell
pnpm --dir web install --frozen-lockfile
pnpm --dir web run build:antd
mvn -B test
mvn -B -DskipTests package
java -jar target/aether-0.0.6.0.jar --server.address=127.0.0.1 --server.port=8080
```

See the [getting started guide](docs/getting-started.md) (Chinese) for full build/run/API/test commands, the default sample account and current security limitations. Public helper scripts are available at `scripts\build.ps1` (Windows) and `scripts/build.sh` (Linux).

## Where it is going

AetherEvolve is not aimed at being another chat window. It aims to turn **recursive self-improvement** into something real that happens on servers: notice a weakness, propose a change, write it, run regression evidence, validate it safely, and decide whether to adopt it. A failed pre-release check rolls back.

It should also grow new agent helpers as needed, so teammates with different specialties and versions do their part and return when the job is done. A node should be able to work proactively and also be called over HTTP by a general-purpose agent such as DSH or another captain. These are directions, not a claim of current completeness.

Windows and Linux are **equal peer nodes from day one**, with no superior client edition or inferior server edition. The core evolves along the long-lived **`1.0.Z.A`** line towards a single-node self-evolution and captain–teammate system. Cluster capabilities are not a separate core version line: they belong to the optional, installable official **Tongchen** suite selected from the **Ruochong** plugin library, covering discovery, remote calls, cross-machine DAGs and shared storage. The user decides whether to install it; the core must not depend on any plugin to work.

The official core is Java only. Python, C#/.NET and other runtimes may be discovered and used temporarily by a captain according to the target machine's real environment: use an existing wheel where possible, build what is missing, and never hard-code one uniform toolchain or preinstall everything. Open protocols and community ecosystems are welcome for other languages, platforms and implementations.

## Where it comes from

This story does not begin in a paper.

It began on the intranet of a bank data center in a municipality directly under China’s central government, in hard-won production practice: many servers, many applications, many environments, and a great deal of knowledge about which database and which switch belonged together. That knowledge used to travel only by word of mouth. A small, clumsy Spring Boot tool learned to read configuration comments and take packaging and deployment out of repeated guesswork. We called it **AutoPackage**. It learned to upload, execute and restart; to hand its tools to other agents; to wait, break a job down and get back up after a fall.

No intranet code or document is brought out. Every line here is written fresh in public from the memory of that road. AutoPackage is the unnumbered prologue; the real AetherEvolve starts at `0.0.0.0`: first do the honest work of hands that can reach a server, then grow memory, collaboration and self-improvement step by step.

## How we build it

- **Small steps, each one checked.** Keep each step narrow, make it real, and let reproducible validation speak. Never write down an unbuilt feature as if it were done.
- **Whatever can vary should be configurable and replaceable.** Limits, budgets, heartbeats, routing and operating profiles belong in configuration, not hard-coded.
- **Plugins first, but never at the mercy of a plugin.** The core still works without external plugins. A failing plugin should fall back to the built-in path and leave a trace instead of dragging the node down.
- **Every reach leaves a trace.** Which files were handled, which scripts ran, which models were called: keep traceable logs and results.
- **Openness is how we work.** The backend exposes APIs only. The bundled Vue 3 + Vben console is one possible face, not the only entrance; stable interfaces and event streams should let others replace the interface, use another client, or embed the core in their own system.

## All who come are guests

You do not have to accept the whole vision first. Take a piece of code, an API design, or one sentence that helps you keep walking. Use it commercially, fork it, embed it in your system, or simply read it and leave.

Whatever language you speak, wherever you are, whatever machine you use, whether you are writing your first program or have spent half a lifetime in code, there is a chair for you. AetherEvolve is not competing for a crown. The sea is vast because it turns no river away.

If this gives you a little curiosity, or you would like to see it take another step, leave a star, suggest an idea, fix a mistake, or stop by to see what it has grown today.

## License and thanks

Source code, tests and usage documentation use the [Apache License](LICENSE): use, modify, commercialize and redistribute them freely. The project name and marks are outside that grant. Attribution is in [NOTICE](NOTICE); third-party components and their original licenses are recorded in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Public usage documentation starts at [docs](docs/README.md).

Thanks to **Vben Admin** for the console foundation (MIT); its copyright and permission notices remain in the repository and shipped artifacts. AetherEvolve's own code and documentation are not Vben, and do not borrow its author identity or imply endorsement. AetherEvolve's author is **虎鲸不是鱼**.

---

**AetherEvolve**
Recast yourself; dare to make a new day.
