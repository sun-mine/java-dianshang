#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "$0")/env.sh"
if curl -fsS http://127.0.0.1:19281 >/dev/null 2>&1; then exit 0; fi
if [ ! -f "$K/es/bin/elasticsearch" ]; then
  f=elasticsearch-8.17.3-darwin-aarch64.tar.gz
  url="https://artifacts.elastic.co/downloads/elasticsearch/$f"
  (cd "$K"; curl -fsSL "$url" -o "$f"; curl -fsSL "$url.sha512" | shasum -a 512 -c -; tar xzf "$f"; mv elasticsearch-8.17.3 es)
fi
export ES_JAVA_OPTS="-Xms320m -Xmx320m -XX:ActiveProcessorCount=3"
"$K/es/bin/elasticsearch" -p "$K/es.pid" -Ehttp.port=19281 -Etransport.port=19381 -Enetwork.host=127.0.0.1 -Ediscovery.type=single-node -Expack.security.enabled=false -Expack.ml.enabled=false -Eingest.geoip.downloader.enabled=false
