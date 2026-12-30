#!/usr/bin/env bash
set -eu
source "$(dirname "$0")/env.sh"
port=${1:-18887}
name=${2:-manager-api}
echo $$ > "$K/$port.pid"
exec java -Xms96m -Xmx380m -XX:ActiveProcessorCount=3 -Xlog:gc:file="$K/gc-$port.log" -jar "$name"/target/"$name"-5.1.1.jar --spring.config.location=classpath:/ --spring.profiles.active=dev --server.address=127.0.0.1 --server.port="$port" --lili.mqtt.enabled=false --lili.timetask.enabled=false --lili.knowledge.enabled=true --lili.knowledge.demo=true --lili.knowledge.ocr="$K/ocr" --spring.data.redis.timeout=2s --spring.datasource.druid.max-active=20 --logging.level.root=WARN >"$K/$port.log" 2>&1
