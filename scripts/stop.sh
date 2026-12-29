#!/usr/bin/env bash
set -eu
source "$(dirname "$0")/env.sh"
stop_owned(){
  local name="$1" pattern="$2" pid
  [ -s "$K/$name.pid" ] || return 0
  pid=$(cat "$K/$name.pid")
  [[ "$pid" =~ ^[0-9]+$ ]] && [ "$pid" -gt 1 ] || return 1
  if ps -p "$pid" -o command= | grep -Fq -- "$pattern"; then
    kill -TERM "$pid"
    for i in {1..150};do
      kill -0 "$pid" 2>/dev/null || return 0
      sleep .2
    done
    echo "Still running: $name" >&2
    return 1
  fi
}
stop_owned ui "$K/shop-ui/seller"
for port in 18889 18888 18887;do
  stop_owned "$port" "--server.address=127.0.0.1 --server.port=$port --lili.mqtt.enabled=false --lili."
done
if [ "${1:-}" = --all ]; then
  stop_owned es "$K/es/jdk"
  if cache ping 2>/dev/null | grep -q PONG;then cache shutdown save;fi
  stop_owned db "--datadir=$K/db"
fi
