#!/usr/bin/env bash
# Local demo only. The existing Ollama service is never started or stopped here.
set -euo pipefail
source "$(dirname "$0")/env.sh"
launch(){
  python3 - "$@" <<'PYTHON'
import subprocess,sys
with open(sys.argv[1],"wb") as log:
    subprocess.Popen(sys.argv[2:],start_new_session=True,stdin=subprocess.DEVNULL,stdout=log,stderr=log)
PYTHON
}
wait_url(){
  local label="$1" url="$2" match="$3"
  for n in {1..180};do
    if curl -s --max-time 3 "$url" | grep -q "$match"; then return 0;fi
    sleep 1
  done
  echo "启动超时，请检查 $K/$label.log" >&2
  return 1
}
# Spring still loads resources lazily from the packaged jar while running.
if [ "${KB_BUILD:-0}" = 1 ];then scripts/stop.sh;fi
scripts/data.sh
if [[ "$(uname)" = Darwin && ( ! -x "$K/ocr" || scripts/ocr.swift -nt "$K/ocr" ) ]] && command -v swiftc >/dev/null;then
  swiftc scripts/ocr.swift -o "$K/ocr" || echo "OCR unavailable; use text PDFs"
fi
if [ "$(db -N -e "select count(*) from li_kb_staff where store_id in ('88001','88002')")" = 0 ];then
  python3 scripts/demo-data.py
fi
db < scripts/checkout-fixture.sql
test -s "$K/demo-password" || { echo "本地演示密码文件缺失"; exit 1; }
if ! curl -fsS --max-time 2 http://127.0.0.1:19281 >/dev/null 2>&1;then
  launch "$K/search.log" scripts/search.sh
fi
if [ ! -s manager-api/target/manager-api-5.1.1.jar ] || [ "${KB_BUILD:-0}" = 1 ];then
  mvn -B -ntp -pl manager-api,buyer-api -am -DskipTests package >"$K/build.log" 2>&1
fi
ports=(18887)
if [ "${1:-}" = --dual ];then ports+=(18889);fi
for port in "${ports[@]}";do
  url=http://127.0.0.1:$port/store/knowledge/overview
  if ! curl -s --max-time 2 "$url" | grep -q '"code":401';then
    launch "$K/launch-$port.log" scripts/api.sh "$port"
  fi
done
if ! curl -fsS --max-time 2 http://127.0.0.1:10002/knowledge.html >/dev/null 2>&1; then
  launch "$K/ui.log" scripts/ui.sh
fi
for port in "${ports[@]}";do wait_url "$port" "http://127.0.0.1:$port/store/knowledge/overview" '"code":401';done
wait_url ui http://127.0.0.1:10002/knowledge.html 'id="kb"'
wait_url search http://127.0.0.1:19281 cluster_name
if curl -fsS --max-time 3 http://127.0.0.1:11434/api/tags 2>/dev/null | grep -q 'bge-m3'; then
  if [ "$(db -N -e "select count(*) from li_kb_doc where store_id='88001' and title='清洁方式' and sku='8800100'")" = 0 ];then
    python3 scripts/retrieval.py --seed-only
  fi
else
  echo "本地 bge-m3 不可用，暂不初始化向量资料。"
fi
echo 'http://127.0.0.1:10002/knowledge.html?order=SO-A'
echo "账号 kb1owner  密码文件 $K/demo-password"
