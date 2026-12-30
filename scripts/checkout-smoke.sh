#!/usr/bin/env bash
# Run after start.sh. Keep the new product, orders and both cancelled order snapshots as evidence.
set -euo pipefail
source "$(dirname "$0")/env.sh"
if lsof -nP -iTCP:18888 -sTCP:LISTEN >/dev/null; then
    echo 'Buyer port 18888 is already occupied. Use checkout.py with the existing demo buyer.'
    exit 1
fi
if [[ $# == 0 ]];then
    python3 scripts/catalog-browser.py
elif [[ $# != 1 || ! "$1" =~ ^T[0-9]+$ ]];then
    echo 'Optional argument is the first unpaid demo trade to resume'
    exit 1
fi
sku=$(python3 -c 'import json;print(json.load(open("verification/catalog.json"))["skus"][0])')
scripts/api.sh 18888 buyer-api &
pid=$!
cleanup(){
  if kill -0 "$pid" 2>/dev/null;then
    kill -TERM "$pid"
    wait "$pid" || true
  fi
}
trap cleanup EXIT
for i in {1..210};do
    kill -0 "$pid"
    if curl -s --max-time 3 'http://127.0.0.1:18888/buyer/trade/carts/checked?way=CART' |grep -q '"code":401';then
        python3 scripts/checkout.py "$sku" "$@"
        exit 0
    fi
    sleep 1
done
echo 'Buyer startup timed out, see .kb/18888.log'
exit 1
