#!/usr/bin/env bash
set -euo pipefail

# dev RDS의 잠금·실행 스레드·statement digest를 부하 전후에 같은 RUN_ID로 저장한다.
# 비밀번호는 실행 환경변수로만 받고 결과·메타데이터·로그에는 남기지 않는다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results/dev}"
RUN_ID="${RUN_ID:?RUN_ID가 필요합니다.}"
PHASE="${1:?사용법: $0 {before|after}}"
MYSQL_HOST="${MYSQL_HOST:?MYSQL_HOST가 필요합니다.}"
MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_DATABASE="${MYSQL_DATABASE:?MYSQL_DATABASE가 필요합니다.}"
MYSQL_USERNAME="${MYSQL_USERNAME:?MYSQL_USERNAME이 필요합니다.}"
MYSQL_PASSWORD="${MYSQL_PASSWORD:?MYSQL_PASSWORD가 필요합니다.}"

if [[ "$PHASE" != before && "$PHASE" != after ]]; then
  echo "phase는 before 또는 after여야 합니다." >&2
  exit 1
fi

if ! command -v mysql >/dev/null 2>&1; then
  echo "mysql 클라이언트가 필요합니다." >&2
  exit 1
fi

output_dir="$RESULT_DIR/observability"
mkdir -p "$output_dir"
output="$output_dir/$RUN_ID-mysql-$PHASE.txt"
temporary_output="$output.tmp"

MYSQL_PWD="$MYSQL_PASSWORD" mysql \
  --protocol=TCP \
  --host="$MYSQL_HOST" \
  --port="$MYSQL_PORT" \
  --user="$MYSQL_USERNAME" \
  --database="$MYSQL_DATABASE" \
  --batch \
  --raw \
  < "$ROOT_DIR/loadtest/observability/mysql-snapshot.sql" \
  > "$temporary_output"

mv "$temporary_output" "$output"
echo "MySQL $PHASE snapshot: $output"
