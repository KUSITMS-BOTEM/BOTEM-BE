#!/usr/bin/env bash
set -euo pipefail

# lab RDS에만 대용량 합성 데이터를 넣는다. 운영·개발 DB에서의 실행은 거부한다.
# 실행 위치는 k6 부하 발생기 EC2 또는 해당 EC2를 경유한 SSM 포트 포워딩이다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SEED_FILE="$ROOT_DIR/loadtest/seed.sql"
FIXTURES_FILE="$ROOT_DIR/loadtest/fixtures.sql"
FIXTURES_OUTPUT="$ROOT_DIR/loadtest/k6/fixtures.json"

source "$ROOT_DIR/loadtest/lab/database-connection.sh"

# seed.sql은 명시적 ID를 사용하므로, 재실행하면 기존 데이터를 섞지 않고 중단한다.
existing_user_count="$(MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" --execute 'SELECT COUNT(*) FROM users')"
if [[ "$existing_user_count" != "0" ]]; then
  echo "비어 있는 lab DB에서만 시드를 실행할 수 있습니다. 현재 users: $existing_user_count" >&2
  exit 1
fi

MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" < "$SEED_FILE"
MYSQL_PWD="$LOADTEST_DB_PASSWORD" "${mysql_command[@]}" < "$FIXTURES_FILE" > "$FIXTURES_OUTPUT"

: "${LOADTEST_BASE_URL:?LOADTEST_BASE_URL에 lab ALB URL을 입력하세요.}"
: "${JWT_SECRET:?JWT_SECRET에 lab JWT 시크릿을 입력하세요.}"

# seed.sql의 계좌 암호문이 현재 lab 앱 키로 실제 복호화되는지 확인한다.
# 키가 다르면 이후 전체 API baseline이 중간에 실패하므로 시드 직후 중단한다.
BASE_URL="$LOADTEST_BASE_URL" JWT_SECRET="$JWT_SECRET" k6 run "$ROOT_DIR/loadtest/k6/verify-payout-account.js"

echo "lab 합성 데이터 시드와 fixture 생성이 완료되었습니다: $FIXTURES_OUTPUT"
