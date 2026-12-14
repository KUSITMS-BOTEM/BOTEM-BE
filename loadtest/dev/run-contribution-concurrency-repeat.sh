#!/usr/bin/env bash
set -euo pipefail

# 잠금 경합이 있는 비회원 보태기 시나리오를 반복 실행하고, 각 실행 전후 MySQL snapshot을 남긴다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results/dev}"
CONTRIBUTION_RUNNER="$ROOT_DIR/loadtest/dev/run-contribution-concurrency.sh"
MYSQL_SNAPSHOT_RUNNER="$ROOT_DIR/loadtest/dev/capture-mysql-snapshot.sh"
RUN_GROUP_ID="${RUN_GROUP_ID:-$(date -u +%Y%m%dT%H%M%SZ)-contribution-concurrency}"
REPEAT_COUNT="${REPEAT_COUNT:-3}"

: "${BASE_URL:?BASE_URL에 dev API 주소를 입력하세요.}"
: "${FUNDING_SHARE_KEY:?FUNDING_SHARE_KEY에 dev 전용 테스트 펀딩 공유 키를 입력하세요.}"
: "${MYSQL_HOST:?MYSQL_HOST가 필요합니다.}"
: "${MYSQL_DATABASE:?MYSQL_DATABASE가 필요합니다.}"
: "${MYSQL_USERNAME:?MYSQL_USERNAME이 필요합니다.}"
: "${MYSQL_PASSWORD:?MYSQL_PASSWORD가 필요합니다.}"

if ! [[ "$REPEAT_COUNT" =~ ^[1-9][0-9]*$ ]]; then
  echo "REPEAT_COUNT는 1 이상의 정수여야 합니다." >&2
  exit 1
fi

mkdir -p "$RESULT_DIR"
RESULT_DIR="$(cd "$RESULT_DIR" && pwd)"
overall_exit_code=0

for iteration in $(seq 1 "$REPEAT_COUNT"); do
  run_id="$RUN_GROUP_ID-run-$iteration"
  echo "[$iteration/$REPEAT_COUNT] MySQL before snapshot: $run_id"
  RUN_ID="$run_id" RESULT_DIR="$RESULT_DIR" \
    MYSQL_HOST="$MYSQL_HOST" MYSQL_PORT="${MYSQL_PORT:-3306}" MYSQL_DATABASE="$MYSQL_DATABASE" \
    MYSQL_USERNAME="$MYSQL_USERNAME" MYSQL_PASSWORD="$MYSQL_PASSWORD" \
    "$MYSQL_SNAPSHOT_RUNNER" before

  set +e
  RUN_ID="$run_id" RESULT_DIR="$RESULT_DIR" BASE_URL="$BASE_URL" FUNDING_SHARE_KEY="$FUNDING_SHARE_KEY" \
    LOADTEST_TARGET="${LOADTEST_TARGET:-}" CONFIRM_DEV_WRITE_LOADTEST="${CONFIRM_DEV_WRITE_LOADTEST:-}" \
    DEV_RATE_LIMIT_OVERRIDE_APPLIED="${DEV_RATE_LIMIT_OVERRIDE_APPLIED:-}" \
    CONTRIBUTION_COUNT="${CONTRIBUTION_COUNT:-}" CONCURRENCY="${CONCURRENCY:-}" \
    DUPLICATE_ATTEMPTS="${DUPLICATE_ATTEMPTS:-}" CONTRIBUTION_AMOUNT="${CONTRIBUTION_AMOUNT:-}" \
    "$CONTRIBUTION_RUNNER"
  run_exit_code=$?
  set -e

  echo "[$iteration/$REPEAT_COUNT] MySQL after snapshot: $run_id"
  RUN_ID="$run_id" RESULT_DIR="$RESULT_DIR" \
    MYSQL_HOST="$MYSQL_HOST" MYSQL_PORT="${MYSQL_PORT:-3306}" MYSQL_DATABASE="$MYSQL_DATABASE" \
    MYSQL_USERNAME="$MYSQL_USERNAME" MYSQL_PASSWORD="$MYSQL_PASSWORD" \
    "$MYSQL_SNAPSHOT_RUNNER" after

  metadata="$RESULT_DIR/$run_id-metadata.env"
  {
    echo "repeat_group_id=$RUN_GROUP_ID"
    echo "repeat_index=$iteration"
    echo "repeat_count=$REPEAT_COUNT"
    echo "mysql_snapshot_before=observability/$run_id-mysql-before.txt"
    echo "mysql_snapshot_after=observability/$run_id-mysql-after.txt"
    echo "k6_exit_code=$run_exit_code"
  } >> "$metadata"

  if (( run_exit_code != 0 )); then
    overall_exit_code=$run_exit_code
  fi
done

exit "$overall_exit_code"
