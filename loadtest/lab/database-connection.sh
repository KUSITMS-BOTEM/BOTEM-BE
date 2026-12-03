#!/usr/bin/env bash

# 이 파일은 seed.sh와 reset-and-seed.sh에서 source한다.
# 실제 접속 주소와 검증 대상 주소를 분리해 SSM 포트 포워딩도 안전하게 지원한다.

: "${LOADTEST_DB_HOST:?LOADTEST_DB_HOST에 lab RDS endpoint 또는 SSM 터널 주소를 입력하세요.}"
: "${LOADTEST_DB_PASSWORD:?LOADTEST_DB_PASSWORD에 lab DB 비밀번호를 입력하세요.}"

LOADTEST_DB_PORT="${LOADTEST_DB_PORT:-3306}"
LOADTEST_DB_NAME="${LOADTEST_DB_NAME:-botem}"
LOADTEST_DB_USERNAME="${LOADTEST_DB_USERNAME:-botem}"
LOADTEST_DB_TARGET_HOST="${LOADTEST_DB_TARGET_HOST:-$LOADTEST_DB_HOST}"

if [[ ! "$LOADTEST_DB_TARGET_HOST" =~ ^botem-lab\..*\.ap-northeast-2\.rds\.amazonaws\.com$ ]]; then
  echo "lab RDS endpoint만 검증 대상으로 허용합니다: $LOADTEST_DB_TARGET_HOST" >&2
  return 1
fi

if [[ "$LOADTEST_DB_HOST" != "$LOADTEST_DB_TARGET_HOST" && "$LOADTEST_DB_HOST" != "127.0.0.1" && "$LOADTEST_DB_HOST" != "localhost" ]]; then
  echo "직접 lab endpoint 또는 localhost/127.0.0.1 SSM 터널만 접속 주소로 허용합니다: $LOADTEST_DB_HOST" >&2
  return 1
fi

if [[ "$LOADTEST_DB_NAME" != "botem" ]]; then
  echo "lab 전용 DB 이름 botem만 허용합니다: $LOADTEST_DB_NAME" >&2
  return 1
fi

if ! command -v mysql >/dev/null 2>&1; then
  echo "mysql client가 필요합니다." >&2
  return 1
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
