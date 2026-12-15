#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/server"
exec 9> ../.install.lock
flock -n 9 || { echo "Идёт установка сервера; повторите запуск позже." >&2; exit 1; }
[[ -f .pack-ready ]] || { echo "Сначала выполните python3 build.py install." >&2; exit 1; }
[[ -f eula.txt ]] && grep -q '^eula=true$' eula.txt || {
    echo 'Прочитайте https://aka.ms/MinecraftEULA и установите eula=true в server/eula.txt.' >&2
    exit 1
}
if [[ -z "${JAVA_BIN:-}" && -x ../../.tools/java21/bin/java ]]; then
    JAVA_BIN=../../.tools/java21/bin/java
fi
JAVA_BIN="${JAVA_BIN:-java}"
MC_XMS="${MC_XMS:-4G}"
MC_XMX="${MC_XMX:-8G}"
IFS= read -r neo_version < .pack-ready
exec "$JAVA_BIN" "-Xms$MC_XMS" "-Xmx$MC_XMX" -XX:+UseG1GC \
    "@libraries/net/neoforged/neoforge/$neo_version/unix_args.txt" nogui "$@"
