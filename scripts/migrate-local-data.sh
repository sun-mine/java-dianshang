#!/usr/bin/env bash
# Copy this project's existing demo data to the installed MySQL service on port 3306.
set -euo pipefail
export KB_DATA_MODE=legacy
source "$(dirname "$0")/env.sh"

admin(){
  # mysql_config_editor can store a login named java_ecom_admin.
  mysql --no-defaults --login-path=java_ecom_admin --protocol=tcp --host=127.0.0.1 \
    --port=3306 --user="${KB_MYSQL_ADMIN_USER:-root}" --connect-timeout=3 "$@"
}
if [ -f "$K/local-data-ready" ]; then
  echo "The project's working database has already been migrated."
  exit 0
fi
if ! admin -N -e 'SELECT 1' >/dev/null; then
  echo 'An authenticated local MySQL administrator login is required.' >&2
  exit 1
fi
if [ "$(admin -N -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='lilishop_workbench'")" != 0 ]; then
  echo 'The schema lilishop_workbench already exists. Inspect it before importing anything.' >&2
  exit 1
fi
db --connect-timeout=3 -N -e 'SELECT COUNT(*) FROM li_kb_staff' >/dev/null
[ "$(env -u REDISCLI_AUTH redis-cli -h 127.0.0.1 -p 6379 -n 15 DBSIZE)" = 0 ] || {
  echo 'Redis database 15 must be unused before switching the demo.' >&2
  exit 1
}

scripts/stop.sh
backup=$(mktemp "$K/local-migration.XXXXXXXX")
trap 'rm -f "$backup"' EXIT
dump_demo_db --skip-add-drop-table > "$backup"
if [ ! -s "$K/local-db-key" ]; then openssl rand -hex 24 > "$K/local-db-key"; fi
project_password="$(cat "$K/local-db-key")"
[[ "$project_password" =~ ^[a-f0-9]{48}$ ]] || exit 1
admin <<SQL
CREATE DATABASE lilishop_workbench CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE USER 'lilishop_workbench'@'127.0.0.1' IDENTIFIED BY '$project_password';
GRANT ALL PRIVILEGES ON lilishop_workbench.* TO 'lilishop_workbench'@'127.0.0.1';
SQL
local_db(){
  MYSQL_PWD="$project_password" mysql --no-defaults --no-login-paths --protocol=tcp -h127.0.0.1 \
    -P3306 -ulilishop_workbench --default-character-set=utf8mb4 lilishop_workbench "$@"
}
local_db < "$backup"
counts='SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=database();
SELECT COUNT(*) FROM li_order;
SELECT COUNT(*) FROM li_kb_doc;
SELECT COUNT(*) FROM li_kb_binding;
SELECT COUNT(*) FROM li_kb_job;'
[ "$(db -N -e "$counts")" = "$(local_db -N -e "$counts")" ]
touch "$K/local-data-ready"
echo 'Migrated to MySQL 3306. Project tables, orders, documents, bindings and jobs match.'
