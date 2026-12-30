#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

for tool in node pnpm; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Required build tool '$tool' is not on PATH. See docs/getting-started.md." >&2
    exit 1
  fi
done

if [ -x ./mvnw ]; then
  maven="./mvnw"
elif [ -f ./mvnw ]; then
  maven="sh ./mvnw"
else
  maven="mvn"
fi

pnpm --dir web install --frozen-lockfile
rm -rf web/apps/web-antd/dist
pnpm --dir web run build:antd
rm -rf target
$maven -B test
$maven -B -DskipTests package

sha256sum target/aether-0.0.8.0.jar target/aether-0.0.8.0-plugin-api-0.1.jar target/aether-0.0.8.0-supervisor.jar
