#!/usr/bin/env bash
set -euo pipefail

# 쓰기 프로필 실행 전 lab 합성 데이터만 초기 상태로 되돌린다.
# Flyway 이력은 남기고, 운영·개발 DB 또는 임의 호스트에서는 실행하지 않는다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
source "$ROOT_DIR/loadtest/lab/database-connection.sh"

reset_sql="$(mktemp)"
trap 'rm -f "$reset_sql"' EXIT

{
  echo 'SET FOREIGN_KEY_CHECKS=0;'
  while IFS= read -r table; do
    [[ "$table" == "flyway_schema_history" ]] && continue
    if [[ ! "$table" =~ ^[A-Za-z0-9_]+$ ]]; then
      echo "허용하지 않는 테이블 이름입니다: $table" >&2
      exit 1
    fi
    printf 'TRUNCATE TABLE `%s`;\n' "$table"
  done < <(MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" --execute 'SHOW TABLES')
  echo 'SET FOREIGN_KEY_CHECKS=1;'
} > "$reset_sql"

MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" < "$reset_sql"
exec "$ROOT_DIR/loadtest/lab/seed.sh"
