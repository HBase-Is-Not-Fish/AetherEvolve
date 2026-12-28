#!/usr/bin/env bash
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd "$here/../../.." && pwd)"
api_jar="${API_JAR:-$repo_root/target/aether-0.0.4.0-plugin-api-0.1.jar}"
if [ ! -f "$api_jar" ]; then
  echo "API jar not found: $api_jar. Build the core first." >&2
  exit 1
fi
build="$here/build"
rm -rf "$build"
classes="$build/classes"
package="$build/org.example.echo-tool/1.0.0"
mkdir -p "$classes" "$package/lib"
find "$here/src" -name '*.java' -print0 | xargs -0 javac --release 25 -encoding UTF-8 -classpath "$api_jar" -d "$classes"
jar --create --file "$package/lib/echo-tool-1.0.0.jar" -C "$classes" .
cp "$here/taiyan-plugin.json" "$package/taiyan-plugin.json"
echo "Example plugin package: $package"
