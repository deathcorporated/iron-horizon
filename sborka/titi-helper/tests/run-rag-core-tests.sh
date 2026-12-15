#!/usr/bin/env bash
# Isolated parser/DAG/session fixture. Use a local Gson 2.10.1 jar and Java 21.
set -euo pipefail

if [[ $# != 1 || ! -f $1 ]]; then
    printf 'Usage: %s /path/to/gson-2.10.1.jar\n' "$0" >&2
    exit 2
fi
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
sources="$root/src/main/java/net/ironhorizon/titi"
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
java_tool="${JAVA_HOME:+$JAVA_HOME/bin/}java"
"$java_tool" -m jdk.compiler/com.sun.tools.javac.Main -source 21 -target 21 -cp "$1" -d "$classes" \
    "$sources/TitiStageIndex.java" "$sources/TitiGuideSession.java" "$sources/TitiPolicy.java" \
    "$root/tests/TitiStageIndexTest.java"
"$java_tool" -cp "$classes:$1:$root/src/main/resources" net.ironhorizon.titi.TitiStageIndexTest
