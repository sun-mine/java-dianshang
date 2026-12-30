#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
if [ "$KB_DATA_MODE" = local ]; then
  if [ ! -f "$K/local-data-ready" ] || [ ! -s "$K/local-db-key" ]; then
    echo 'Run scripts/migrate-local-data.sh with a local MySQL administrator login first.' >&2
    exit 1
  fi
  db --connect-timeout=3 -N -e 'select count(*) from li_kb_staff' >/dev/null
  [ "$(cache ping)" = PONG ] || { echo 'Local Redis did not respond on port 6379.' >&2; exit 1; }
  exit 0
fi
if [ ! -d "$K/base" ]; then
  git clone https://gitee.com/beijing_hongye_huicheng/docker.git "$K/base"
  git -C "$K/base" checkout c5bfd3c907fc9540c956a535f6733498e0212043
fi
test "$(git -C "$K/base" rev-parse HEAD)" = c5bfd3c907fc9540c956a535f6733498e0212043
if [ ! -d "$K/db" ]; then
  mysqld --no-defaults --initialize-insecure --datadir="$K/db" >"$K/init.log" 2>&1
  cat > "$K/start.sql" <<SQL
ALTER USER 'root'@'localhost' ACCOUNT LOCK;
CREATE DATABASE lilishop CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'workbench'@'127.0.0.1' IDENTIFIED BY '$LILI_DB_PASSWORD';
GRANT ALL ON lilishop.* TO 'workbench'@'127.0.0.1';
SQL
fi
if ! db -e 'select 1' >/dev/null 2>&1; then
  args=()
  if [ -f "$K/start.sql" ]; then args+=("--init-file=$K/start.sql"); fi
  mysqld --no-defaults --daemonize --datadir="$K/db" --port=23378 --bind-address=127.0.0.1 --socket="$K/m.sock" --mysqlx=OFF --skip-name-resolve --pid-file="$K/db.pid" --log-error="$K/mysql.log" --innodb-buffer-pool-size=96M "${args[@]:+"${args[@]}"}"
  db -e 'SELECT 1'
  rm -f "$K/start.sql"
fi
if ! cache ping 2>/dev/null | grep -q PONG; then
  printf 'bind 127.0.0.1\nport 26383\nrequirepass %s\ndir "%s"\ndaemonize yes\npidfile "%s/redis.pid"\nlogfile "%s/redis.log"\n' "$LILI_DB_PASSWORD" "$K" "$K" "$K" > "$K/redis.conf"
  redis-server "$K/redis.conf"
fi
if [ ! -f "$K/loaded" ]; then
  if [ "$(db -N -e 'SHOW TABLES' | wc -l)" -ne 0 ]; then echo 'Existing tables: refusing to reimport.'; exit 1; fi
  db < "$K/base/init/mysql/01_lilishop.sql"
  touch "$K/loaded"
fi
for f in "$K"/base/init/mysql/patches/*.sql DB/*.sql; do
  if [ ! -f "$K/$(basename "$f").done" ]; then
    echo "Importing $f"
    db < "$f"
    touch "$K/$(basename "$f").done"
  fi
done
# This isolated demo database includes scheduled jobs from a different upstream release.
db -e "UPDATE li_timed_task SET status=0 WHERE id IN ('GoodsScheduledMarketExecute','GoodsTagRefreshExecute') AND status=1"
