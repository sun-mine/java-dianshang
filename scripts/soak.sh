#!/usr/bin/env bash
# Run a pinned copy of the Java services in a separate MySQL/Redis environment.
set -euo pipefail
source "$(dirname "$0")/env.sh"
fixture_password="$(cat "$K/key")"
dir="$K/soak"
mkdir -p "$dir"
if [ -f "$dir/running" ];then echo 'Another run owns the fixture';exit 1;fi
set -C
echo $$ > "$dir/running"
set +C
pids=()
finish(){
  for pid in "${pids[@]:-}"; do [ -z "$pid" ] || kill -TERM "$pid" 2>/dev/null || true;done
  wait || true
  rm -f "$dir/running"
}
trap finish EXIT
if [ ! -d "$dir/db" ];then
  mysqld --no-defaults --initialize-insecure --datadir="$dir/db" >"$dir/init.log" 2>&1
  cat > "$dir/start.sql" <<SQL
ALTER USER 'root'@'localhost' ACCOUNT LOCK;
CREATE DATABASE lilishop CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'workbench'@'127.0.0.1' IDENTIFIED BY '$fixture_password';
GRANT ALL ON lilishop.* TO 'workbench'@'127.0.0.1';
SQL
fi
args=()
if [ -f "$dir/start.sql" ];then args+=("--init-file=$dir/start.sql");fi
mysqld --no-defaults --datadir="$dir/db" --port=23379 --bind-address=127.0.0.1 --socket="$dir/m.sock" --mysqlx=OFF --skip-name-resolve --pid-file="$dir/db.pid" --innodb-buffer-pool-size=64M --long-query-time=0.1 --log-error="$dir/mysql.log" "${args[@]:+"${args[@]}"}" &
pids+=($!)
printf 'bind 127.0.0.1\nport 26384\nrequirepass %s\ndir "%s"\nsave ""\n' "$fixture_password" "$dir" >"$dir/redis.conf"
redis-server "$dir/redis.conf" >"$dir/redis.log" 2>&1 &
pids+=($!)
soak_db(){ MYSQL_PWD="$fixture_password" mysql --no-defaults -h127.0.0.1 -P23379 -uworkbench lilishop "$@"; }
for i in {1..60};do
  if soak_db -e 'select 1' >/dev/null 2>&1;then break;fi
  sleep 1
done
kill -0 "${pids[@]}"
if [ ! -f "$dir/copied" ];then
  dump_demo_db | soak_db
  touch "$dir/copied"
fi
rm -f "$dir/start.sql"
export LILI_REDIS_PORT=26384 LILI_REDIS_DATABASE=0 LILI_REDIS_PASSWORD="$fixture_password" REDISCLI_AUTH="$fixture_password"
export LILI_DB_USERNAME=workbench LILI_DB_PASSWORD="$fixture_password"
export LILI_DB_URL="jdbc:mysql://127.0.0.1:23379/lilishop?${LILI_DB_URL#*\?}"
export KB_SOAK=1
jar="${KB_SOAK_JAR:-manager-api/target/manager-api-5.1.1.jar}"
cp "$jar" "$dir/api.jar"
for port in 18901 18903;do
  nice -n 8 java -Xms64m -Xmx260m -XX:ActiveProcessorCount=2 -Xlog:gc:file="$dir/gc-$port.log" -jar "$dir/api.jar" --spring.config.location=classpath:/ --spring.profiles.active=dev --server.address=127.0.0.1 --server.port="$port" --lili.mqtt.enabled=false --lili.timetask.enabled=false --lili.knowledge.enabled=true --lili.knowledge.demo=true --spring.datasource.druid.max-active=20 --logging.level.root=WARN >"$dir/$port.log" 2>&1 &
  pids+=($!)
done
for port in 18901 18903;do
  for i in {1..180};do
    if curl -s --max-time 2 "http://127.0.0.1:$port/store/knowledge/overview" | grep -q '"code":401';then break;fi
    sleep 1
  done
done
kill -0 "${pids[@]}"
nice -n 8 python3 -u scripts/bench.py --full "$@"
