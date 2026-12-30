#!/usr/bin/env bash
# Only a fresh local copy receives faults. The normal demo and the benchmark remain untouched.
set -euo pipefail
source "$(dirname "$0")/env.sh"
fixture_password="$(cat "$K/key")"
for port in 23380 26385 18891; do
  if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null; then echo "Port $port in use";exit 1;fi
done
dir=$(mktemp -d /tmp/lili-failure.XXXXXXXX)
cleanup(){
  if [ -n "${pid:-}" ];then kill "$pid" 2>/dev/null || true;wait "$pid" || true;fi
  rm -rf "$dir"
}
trap cleanup EXIT
mysqld --no-defaults --initialize-insecure --datadir="$dir/db" >"$dir/init.log" 2>&1
cat >"$dir/start.sql" <<SQL
ALTER USER 'root'@'localhost' ACCOUNT LOCK;
CREATE DATABASE lilishop CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'workbench'@'127.0.0.1' IDENTIFIED BY '$fixture_password';
GRANT ALL ON lilishop.* TO 'workbench'@'127.0.0.1';
SQL
mysqld --no-defaults --datadir="$dir/db" --port=23380 --bind-address=127.0.0.1 --socket="$dir/m.sock" --mysqlx=OFF --skip-name-resolve --innodb-buffer-pool-size=64M --init-file="$dir/start.sql" --log-error="$dir/mysql.log" &
pid=$!
copy_db(){ MYSQL_PWD="$fixture_password" mysql --no-defaults -h127.0.0.1 -P23380 -uworkbench lilishop "$@"; }
for i in {1..90}; do
  kill -0 "$pid"
  if copy_db -e 'select 1' >/dev/null 2>&1; then break;fi
  sleep 1
done
kill -0 "$pid"
dump_demo_db | copy_db
copy_db -e "update li_kb_job set state='FAILED' where state in ('QUEUED','READY','RUNNING')"
printf 'bind 127.0.0.1\nport 26385\nrequirepass %s\ndir "%s"\nsave ""\n' "$fixture_password" "$dir" >"$dir/redis.conf"
export LILI_REDIS_PORT=26385 LILI_REDIS_DATABASE=0 LILI_REDIS_PASSWORD="$fixture_password" REDISCLI_AUTH="$fixture_password"
export LILI_DB_USERNAME=workbench LILI_DB_PASSWORD="$fixture_password"
export LILI_DB_URL="jdbc:mysql://127.0.0.1:23380/lilishop?${LILI_DB_URL#*\?}"
python3 -u scripts/failover.py "$dir"
