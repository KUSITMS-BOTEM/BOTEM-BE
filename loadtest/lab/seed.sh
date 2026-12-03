#!/usr/bin/env bash
set -euo pipefail

# lab RDS에만 대용량 합성 데이터를 넣는다. 운영·개발 DB에서의 실행은 거부한다.
# 실행 위치는 k6 부하 발생기 EC2 또는 해당 EC2를 경유한 SSM 포트 포워딩이다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SEED_FILE="$ROOT_DIR/loadtest/seed.sql"
FIXTURES_FILE="$ROOT_DIR/loadtest/fixtures.sql"
FIXTURES_OUTPUT="$ROOT_DIR/loadtest/k6/fixtures.json"

: "${LOADTEST_DB_HOST:?LOADTEST_DB_HOST에 lab RDS endpoint를 입력하세요.}"
: "${LOADTEST_DB_PASSWORD:?LOADTEST_DB_PASSWORD에 lab DB 비밀번호를 입력하세요.}"

LOADTEST_DB_PORT="${LOADTEST_DB_PORT:-3306}"
LOADTEST_DB_NAME="${LOADTEST_DB_NAME:-botem}"
LOADTEST_DB_USERNAME="${LOADTEST_DB_USERNAME:-botem}"

if [[ ! "$LOADTEST_DB_HOST" =~ ^botem-lab\..*\.ap-northeast-2\.rds\.amazonaws\.com$ ]]; then
  echo "lab RDS endpoint만 허용합니다: $LOADTEST_DB_HOST" >&2
  exit 1
fi

if [[ "$LOADTEST_DB_NAME" != "botem" ]]; then
  echo "lab 전용 DB 이름 botem만 허용합니다: $LOADTEST_DB_NAME" >&2
  exit 1
fi

if ! command -v mysql >/dev/null 2>&1; then
  echo "mysql client가 필요합니다." >&2
  exit 1
fi

mysql_command=(
  mysql
  --protocol=TCP
  --host="$LOADTEST_DB_HOST"
  --port="$LOADTEST_DB_PORT"
  --user="$LOADTEST_DB_USERNAME"
  --database="$LOADTEST_DB_NAME"
  --batch
  --skip-column-names
)

# seed.sql은 명시적 ID를 사용하므로, 재실행하면 기존 데이터를 섞지 않고 중단한다.
existing_user_count="$(MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" --execute 'SELECT COUNT(*) FROM users')"
if [[ "$existing_user_count" != "0" ]]; then
  echo "비어 있는 lab DB에서만 시드를 실행할 수 있습니다. 현재 users: $existing_user_count" >&2
  exit 1
fi

MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" < "$SEED_FILE"
MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" < "$FIXTURES_FILE" > "$FIXTURES_OUTPUT"

echo "lab 합성 데이터 시드와 fixture 생성이 완료되었습니다: $FIXTURES_OUTPUT"
