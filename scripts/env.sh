#!/usr/bin/env bash
set -eu
cd "$(dirname "${BASH_SOURCE[0]}")/.."
umask 077
mkdir -p .kb
if [ -x /Applications/PyCharm.app/Contents/jbr/Contents/Home/bin/javac ]; then
  export JAVA_HOME=${KB_JAVA_HOME:-/Applications/PyCharm.app/Contents/jbr/Contents/Home}
else
  export JAVA_HOME=${KB_JAVA_HOME:-${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}}
fi
export PYTHONPATH="$PWD/.kb/python:${PYTHONPATH:-}"
export PATH="$JAVA_HOME/bin:/usr/local/mysql/bin:$PATH"
K="$PWD/.kb"
export KB_DATA_MODE="${KB_DATA_MODE:-local}"
export LILI_REDIS_HOST=127.0.0.1
case "$KB_DATA_MODE" in
  local)
    export KB_MYSQL_PORT=3306 KB_MYSQL_DB=lilishop_workbench LILI_DB_USERNAME=lilishop_workbench
    export LILI_REDIS_PORT=6379 LILI_REDIS_DATABASE=15 LILI_REDIS_PASSWORD="${KB_LOCAL_REDIS_PASSWORD:-}"
    export LILI_DB_PASSWORD=""
    if [ -s "$K/local-db-key" ]; then LILI_DB_PASSWORD="$(cat "$K/local-db-key")"; fi
    ;;
  legacy)
    if [ ! -s "$K/key" ]; then openssl rand -hex 20 > "$K/key"; fi
    export KB_MYSQL_PORT=23378 KB_MYSQL_DB=lilishop LILI_DB_USERNAME=workbench
    export LILI_REDIS_PORT=26383 LILI_REDIS_DATABASE=0
    export LILI_DB_PASSWORD="$(cat "$K/key")"
    export LILI_REDIS_PASSWORD="$LILI_DB_PASSWORD"
    ;;
  *)
    echo "Unknown KB_DATA_MODE: $KB_DATA_MODE" >&2
    return 1
    ;;
esac
export LILI_DB_URL="jdbc:mysql://127.0.0.1:$KB_MYSQL_PORT/$KB_MYSQL_DB?useUnicode=true&characterEncoding=utf-8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
unset REDISCLI_AUTH
if [ -n "$LILI_REDIS_PASSWORD" ]; then export REDISCLI_AUTH="$LILI_REDIS_PASSWORD"; fi
db(){
  MYSQL_PWD="$LILI_DB_PASSWORD" mysql --no-defaults --no-login-paths --default-character-set=utf8mb4     --protocol=tcp -h127.0.0.1 -P"$KB_MYSQL_PORT" -u"$LILI_DB_USERNAME" "$KB_MYSQL_DB" "$@"
}
cache(){ redis-cli -h "$LILI_REDIS_HOST" -p "$LILI_REDIS_PORT" -n "$LILI_REDIS_DATABASE" "$@"; }
dump_demo_db(){
  MYSQL_PWD="$LILI_DB_PASSWORD" mysqldump --no-defaults --no-login-paths \
    --skip-masking-policies --no-tablespaces --set-gtid-purged=OFF --single-transaction \
    -h127.0.0.1 -P"$KB_MYSQL_PORT" -u"$LILI_DB_USERNAME" "$@" "$KB_MYSQL_DB"
}
