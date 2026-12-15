#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
exec 9>> .install.lock
flock -n 9 || { echo "Сервер уже запущен или идёт установка; повторите запуск позже." >&2; exit 1; }
[[ -d server ]] || { echo "Сначала выполните python3 build.py install." >&2; exit 1; }
cd -- server
[[ -f .pack-ready ]] || { echo "Сначала выполните python3 build.py install." >&2; exit 1; }
[[ -f eula.txt ]] && grep -Eq $'^eula=true\r?$' eula.txt || {
    echo 'Прочитайте https://aka.ms/MinecraftEULA и установите eula=true в server/eula.txt.' >&2
    exit 1
}
if [[ -z "${JAVA_BIN:-}" && -x ../../.tools/java21/bin/java ]]; then
    JAVA_BIN=../../.tools/java21/bin/java
fi
JAVA_BIN="${JAVA_BIN:-java}"
MC_XMS="${MC_XMS:-4G}"
MC_XMX="${MC_XMX:-8G}"
IFS= read -r neo_version < .pack-ready || true
[[ "$neo_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9]+([.-][A-Za-z0-9]+)*)?$ ]] || {
    echo "Не удалось прочитать версию NeoForge. Повторите python3 build.py install." >&2
    exit 1
}
libraries="libraries/net/neoforged/neoforge/$neo_version"
args="$libraries/unix_args.txt"
[[ -r "$args" ]] || { echo "Не найдены аргументы запуска NeoForge. Повторите python3 build.py install." >&2; exit 1; }
[[ -s "$libraries/neoforge-$neo_version-server.jar" ]] || {
    echo "Серверный JAR NeoForge не установлен. Повторите python3 build.py install." >&2
    exit 1
}
exec "$JAVA_BIN" "-Xms$MC_XMS" "-Xmx$MC_XMX" -XX:+UseG1GC \
    "@$args" nogui "$@"
