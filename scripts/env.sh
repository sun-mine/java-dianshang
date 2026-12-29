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
if [ ! -s "$K/key" ]; then openssl rand -hex 20 > "$K/key"; fi
export LILI_DB_PASSWORD="$(cat "$K/key")" LILI_DB_USERNAME=workbench LILI_REDIS_PORT=26383
export LILI_DB_URL='jdbc:mysql://127.0.0.1:23378/lilishop?useUnicode=true&characterEncoding=utf-8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai'
export LILI_REDIS_PASSWORD="$LILI_DB_PASSWORD" REDISCLI_AUTH="$LILI_DB_PASSWORD"
db(){ MYSQL_PWD="$LILI_DB_PASSWORD" mysql --no-defaults --default-character-set=utf8mb4 --protocol=tcp -P23378 -h127.0.0.1 -uworkbench lilishop "$@"; }
cache(){ redis-cli -h 127.0.0.1 -p "$LILI_REDIS_PORT" "$@"; }
