#!/usr/bin/env bash
set -eu
source "$(dirname "$0")/env.sh"
port=${1:-18887}
if [ -f "$K/$port.pid" ]; then
  pid=$(cat "$K/$port.pid")
  if ps -p "$pid" -o command= | grep -q -- "--server.port=$port"; then
    kill -TERM "$pid"
    for i in {1..100}; do kill -0 "$pid" 2>/dev/null || break; sleep .2; done
    if kill -0 "$pid" 2>/dev/null; then echo "Waiting for previous process to exit"; exit 1; fi
  fi
fi
exec scripts/api.sh "$@"
