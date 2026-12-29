#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
ui="$K/shop-ui"
if [ ! -d "$ui" ];then
  git clone https://github.com/lilishop/lilishop-ui.git "$ui"
  git -C "$ui" checkout da795febe7a39954941a446dd7391aac50bcbffb
fi
if [ ! -x "$ui/seller/node_modules/.bin/vite" ];then
  (cd "$ui";pnpm install --frozen-lockfile --ignore-scripts)
fi
cp seller-workbench/cup.svg "$ui/seller/public/"
cp seller-workbench/catalog.html seller-workbench/knowledge.html "$ui/seller/"
cp seller-workbench/Workbench.vue "$ui/seller/src/"
cd "$ui/seller"
python3 - <<'PY'
from pathlib import Path
p=Path('vite.config.mjs')
s=p.read_text()
if 'knowledge.html' not in s:
    p.write_text(s.replace('server: {','server: {\n      proxy: {"/store": "http://127.0.0.1:18887"},').replace('host: true','host: "127.0.0.1"').replace('rollupOptions: {','rollupOptions: {\n        input: {main:path.resolve(__dirname,"index.html"),knowledge:path.resolve(__dirname,"knowledge.html")},'))
s=p.read_text()
if 'catalog.html' not in s:
    p.write_text(s.replace('knowledge:path.resolve(__dirname,"knowledge.html")','knowledge:path.resolve(__dirname,"knowledge.html"),catalog:path.resolve(__dirname,"catalog.html")'))
p=Path('src/views/order/order/orderDetail.vue')
s=p.read_text()
if 'knowledge.html' not in s:p.write_text(s.replace('<div class="order-toolbar">','''<div class="order-toolbar">
          <a v-if="orderInfo?.order" :href="'/knowledge.html?order='+encodeURIComponent(orderInfo.order.sn)" target="_blank" rel="noopener">服务承诺</a>'''))
Path('public/config.local.js').write_text("if(window.BASE?.API_DEV) BASE.API_DEV.seller = location.origin;")
PY
if [ "${1:-}" = build ];then exec node_modules/.bin/vite build;fi
echo $$ > "$K/ui.pid"
exec node_modules/.bin/vite --host 127.0.0.1 --port 10002 --strictPort
