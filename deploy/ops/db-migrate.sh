#!/usr/bin/env bash
set -euo pipefail

# 版本化数据库迁移执行器。
# 已有库：首次执行只需声明当前已完成的基线版本，后续只跑版本号更大的脚本。
# 新库：先执行 init.sql，再用同一个基线初始化迁移记录。

MIGRATIONS_DIR="${MD_MIGRATIONS_DIR:-/apps/md-admin-platform/source/md-admin-platform/agent-platform/md-agent-bootstrap/src/main/resources/db/migrations}"
BASELINE_VERSION="${MD_DB_BASELINE:-2026122501}"
MYSQL_HOST="${MYSQL_HOST:?MYSQL_HOST is required}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_USERNAME="${MYSQL_USERNAME:?MYSQL_USERNAME is required}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:?MYSQL_PASSWORD is required}"
MYSQL_DATABASE="${MYSQL_DATABASE:-md-agent-platform}"

if [[ ! "$BASELINE_VERSION" =~ ^[0-9]+$ ]]; then
  echo "[FAIL] MD_DB_BASELINE must be numeric: $BASELINE_VERSION" >&2
  exit 1
fi

export MYSQL_PWD="$MYSQL_PASSWORD"
MYSQL=(mysql --connect-timeout=10 -h "$MYSQL_HOST" -P "$MYSQL_PORT" -u "$MYSQL_USERNAME" "$MYSQL_DATABASE")

"${MYSQL[@]}" -e "CREATE TABLE IF NOT EXISTS md_schema_migration (
  version VARCHAR(64) NOT NULL PRIMARY KEY,
  checksum CHAR(64) NOT NULL,
  applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"

applied() {
  "${MYSQL[@]}" -Nse "SELECT 1 FROM md_schema_migration WHERE version='$1' LIMIT 1"
}

record() {
  local version="$1"
  local checksum="$2"
  "${MYSQL[@]}" -e "INSERT INTO md_schema_migration(version, checksum)
    VALUES ('${version}', '${checksum}')
    ON DUPLICATE KEY UPDATE checksum=VALUES(checksum)"
}

if ! "${MYSQL[@]}" -Nse "SELECT 1 FROM md_schema_migration WHERE version='0000_init' LIMIT 1" | grep -q 1; then
  record "0000_init" "baseline"
fi

if ! "${MYSQL[@]}" -Nse "SELECT 1 FROM md_schema_migration WHERE version='${BASELINE_VERSION}' LIMIT 1" | grep -q 1; then
  record "$BASELINE_VERSION" "baseline"
fi

while IFS= read -r file; do
  filename="$(basename "$file")"
  if [[ ! "$filename" =~ ^([0-9]+)__[A-Za-z0-9._-]+\.sql$ ]]; then
    echo "[FAIL] migration filename must match <numeric-version>__<description>.sql: $filename" >&2
    exit 1
  fi
  version="${BASH_REMATCH[1]}"
  checksum="$(sha256sum "$file" | awk '{print $1}')"
  if applied "$version"; then
    recorded="$("${MYSQL[@]}" -Nse "SELECT checksum FROM md_schema_migration WHERE version='${version}'")"
    if [[ "$recorded" != "baseline" && "$recorded" != "$checksum" ]]; then
      echo "[FAIL] migration checksum changed: $version" >&2
      exit 1
    fi
    continue
  fi
  echo "[MIGRATE] $version $(basename "$file")"
  "${MYSQL[@]}" < "$file"
  record "$version" "$checksum"
done < <(find "$MIGRATIONS_DIR" -maxdepth 1 -type f -name '*.sql' | sort)

echo "[DONE] database migrations up to date"
