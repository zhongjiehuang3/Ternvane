#!/bin/sh
set -eu
cd "$(dirname "$0")"
if command -v mvn >/dev/null 2>&1; then
  exec mvn "$@"
fi
version=3.9.11
archive=".runtime/tools/apache-maven-${version}-bin.tar.gz"
distribution="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/${version}/apache-maven-${version}-bin.tar.gz"
maven=".runtime/tools/apache-maven-${version}/bin/mvn"
if [ ! -x "$maven" ]; then
  mkdir -p .runtime/tools
  curl -fsSL --retry 2 -o "${archive}.part" "$distribution"
  expected=$(curl -fsSL --retry 2 "${distribution}.sha512")
  actual=$(shasum -a 512 "${archive}.part" | cut -d ' ' -f 1)
  [ "$expected" = "$actual" ]
  mv "${archive}.part" "$archive"
  tar -xzf "$archive" -C .runtime/tools
fi
exec "$maven" "$@"
