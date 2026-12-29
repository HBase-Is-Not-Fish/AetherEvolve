#!/usr/bin/env sh
set -eu

here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$here/../../.." && pwd)
api_jar=${1:-"$repo_root/target/aether-0.0.7.0-plugin-api-0.1.jar"}
if [ ! -f "$api_jar" ]; then
  echo "API jar not found: $api_jar. Build the core first (scripts/build.sh)." >&2
  exit 2
fi
build="$here/build"
rm -rf "$build"
classes="$build/classes"
package="$build/taiyan.official.complexity-router/1.0.0"
mkdir -p "$classes" "$package/lib"
find "$here/src" -type f -name '*.java' > "$build/sources.txt"
javac --release 25 -encoding UTF-8 -classpath "$api_jar" -d "$classes" @"$build/sources.txt"
jar --create --file "$package/lib/complexity-router-1.0.0.jar" -C "$classes" .
cp "$here/taiyan-plugin.json" "$package/"
echo "Example plugin package: $package"
