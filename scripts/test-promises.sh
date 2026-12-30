#!/usr/bin/env bash
# 一次性本地实例。不会使用现有数据库、Redis 或它们的配置文件。
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="/usr/local/mysql/bin:$PATH"
if [[ -n "${KB_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$KB_JAVA_HOME"
elif [[ -x /Applications/PyCharm.app/Contents/jbr/Contents/Home/bin/javac ]]; then
    export JAVA_HOME=/Applications/PyCharm.app/Contents/jbr/Contents/Home
fi
for exe in mvn redis-server redis-cli mysqld mysql openssl; do
    command -v "$exe" >/dev/null || { echo "缺少 $exe"; exit 1; }
done
work=$(mktemp -d /tmp/lili-kb.XXXXXXXX)
cleanup() {
    for pid in "${redis_pid:-}" "${mysql_pid:-}"; do
        if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    done
    rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 1' INT TERM
export KB_MYSQL_PORT=$((22000+RANDOM%5000))
export KB_REDIS_PORT=$((28000+RANDOM%5000))
export KB_DB_PASS=$(openssl rand -hex 16)
sock="$work/mysql.sock"
mysqld --no-defaults --initialize-insecure --datadir="$work/db" >"$work/init.log" 2>&1 || { cat "$work/init.log"; exit 1; }
# 只在本机监听，启动时锁定空口令账号，测试用户仅能访问新建的临时库。
cat > "$work/start.sql" <<SQL
ALTER USER 'root'@'localhost' ACCOUNT LOCK;
CREATE DATABASE kb_test CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
CREATE USER 'kb'@'127.0.0.1' IDENTIFIED BY '$KB_DB_PASS';
GRANT ALL ON kb_test.* TO 'kb'@'127.0.0.1';
SQL
mysqld --no-defaults --datadir="$work/db" --port="$KB_MYSQL_PORT" --bind-address=127.0.0.1 \
  --socket="$sock" --mysqlx=OFF --skip-name-resolve --init-file="$work/start.sql" \
  --pid-file="$work/mysql.pid" >"$work/mysql.log" 2>&1 &
mysql_pid=$!
redis-server --bind 127.0.0.1 --port "$KB_REDIS_PORT" --dir "$work" --save "" --appendonly no >"$work/redis.log" 2>&1 &
redis_pid=$!
db() { MYSQL_PWD="$KB_DB_PASS" mysql --no-defaults --protocol=TCP -h127.0.0.1 -P"$KB_MYSQL_PORT" -ukb kb_test "$@"; }
for i in {1..100}; do
    if ! kill -0 "$mysql_pid" "$redis_pid" 2>/dev/null; then cat "$work/mysql.log" "$work/redis.log"; exit 1; fi
    if db -e 'SELECT 1' >/dev/null 2>&1 && redis-cli -p "$KB_REDIS_PORT" ping 2>/dev/null | grep -q PONG; then break; fi
    sleep .1
done
kill -0 "$mysql_pid" "$redis_pid"
for migration in DB/*.sql; do db < "$migration"; done
db <<'SQL'
CREATE TABLE li_order (sn VARCHAR(64) PRIMARY KEY, store_id VARCHAR(64), delete_flag INT DEFAULT 0);
CREATE TABLE li_order_item (sn VARCHAR(64) PRIMARY KEY, order_sn VARCHAR(64), sku_id VARCHAR(64), promotion_type VARCHAR(20), delete_flag INT DEFAULT 0);
CREATE TABLE li_goods_sku (id bigint PRIMARY KEY, goods_id varchar(64), store_id varchar(64), goods_name varchar(50),selling_point varchar(50),simple_specs varchar(50),delete_flag int DEFAULT 0);
SQL
mvn -B -ntp -pl manager-api -am -Dtest=PromiseServiceTest,PromiseIntegrationTest,PromiseStoreControllerTest,SearchEngineTest,KnowledgeLibraryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
