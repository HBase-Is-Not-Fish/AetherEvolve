# Frontend toolchain pin

The official web console lives in `web/` as a separate Vue 3 + Vben Admin application; its built static files are served from the Spring Boot jar on the same origin.

| Item | Pinned value |
|---|---|
| UI foundation | [Vue Vben Admin](https://github.com/vbenjs/vue-vben-admin) `v5.7.0` — commit `63a38dce49ba109f61607994e21ba921d8e970e9` (MIT) |
| Node.js | `22.22.0` (Vben v5.7.0 `.node-version`; upstream supports `^22.18.0 \|\| ^24.0.0`) |
| pnpm | `10.33.4` (Vben v5.7.0 `packageManager`) |
| npm | only the copy bundled with Node 22.22.0; not used for dependency management |

The console is based on `apps/web-antd` from that pinned upstream tag. Dependencies are installed from the workspace root with `pnpm --dir web install --frozen-lockfile`; do not use a partial `--filter` install because the pinned Vben workspace postinstall builds root/shared packages too. Run `pnpm --dir web run build:antd` before packaging. Do not track upstream `main` or silently upgrade Node, pnpm or Vben; changes are explicit and recorded here.

Developers need Node and pnpm only to build the console. Servers do not need Node, pnpm, or `node_modules`: a release archive contains the prebuilt `web/` static files. Third-party license attribution is in [`THIRD_PARTY_NOTICES.md`](../../THIRD_PARTY_NOTICES.md) and [`licenses/MIT-Vben.txt`](../../licenses/MIT-Vben.txt).
