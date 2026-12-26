# Third-Party Notices

This file records third-party software, assets and other material included in or distributed with AetherEvolve, together with their original licenses and attribution notices.

## Vue Vben Admin

- **Name / source**: Vue Vben Admin (Vue 3 admin template), <https://github.com/vbenjs/vue-vben-admin>
- **Version**: pinned upstream release **`v5.7.0`**, commit `63a38dce49ba109f61607994e21ba921d8e970e9` (official release 2026-05-21). Node `22.22.0` and pnpm `10.33.4` are pinned for the frontend build; see [the frontend toolchain pin record](docs/frontend/TOOLCHAIN.md).
- **License**: MIT (`MIT`). Copyright (c) 2024-present, Vben.
- **Full license copy**: [`licenses/MIT-Vben.txt`](licenses/MIT-Vben.txt)
- **Use**: foundation of the official `web/` Vue 3 + Vben console from `0.0.0.0`; AetherEvolve modifies branding, menus, login (the open-source sample admin is `AetherEvolve` / `123456`), and business pages. It is distributed as a separate frontend SPA, not linked into the Java core. Upstream copyright and license notices are retained; the upstream Vben demo marketing copy on the login page is replaced with AetherEvolve's own product wording.
- **License boundary**: AetherEvolve's original code is Apache-2.0; Vben Admin and other third-party packages remain under their own licenses (MIT for Vben). They are not relicensed as Apache-2.0. The MIT copyright and permission notice must be retained in source and shipped distributions. Do not remove upstream notices when editing.

## SQLite JDBC (`org.xerial:sqlite-jdbc`)

- **Name / source**: SQLite JDBC Driver, <https://github.com/xerial/sqlite-jdbc>
- **Version**: `3.46.1.3` (pinned in `pom.xml`), Copyright (c) 2006-2024 Taro L. Saito and contributors / Xerial Project.
- **License**: Apache License 2.0 (`Apache-2.0`); SQLite JDBC includes files derived from Zentus under the BSD-style license in `licenses/zentus-LICENSE.txt`. SQLite itself is in the public domain (<https://www.sqlite.org/copyright.html>).
- **Full license copies**: [`licenses/sqlite-jdbc-LICENSE.txt`](licenses/sqlite-jdbc-LICENSE.txt), [`licenses/zentus-LICENSE.txt`](licenses/zentus-LICENSE.txt).
- **Use**: embedded local checkpoint/state database for the `0.0.2.0` task DAG kernel (`<workRoot>/.aether/state.sqlite`). The dependency is packaged unmodified into the executable jar; its own META-INF license files are retained inside the jar. AetherEvolve stores only its own small state/checkpoint data in the database and does not modify sqlite-jdbc.

When more third-party code/assets are added, record at least:

- name, version and source location;
- SPDX license identifier or the applicable license/terms;
- copyright and attribution notices, including any upstream `NOTICE` text that must be reproduced;
- where the material is used, and whether it was modified.

Third-party material remains under its original terms. Being included in this repository does not relicense it under Apache-2.0. Do not add dependencies or copied code whose license is unknown or incompatible with the project's distribution goals.
