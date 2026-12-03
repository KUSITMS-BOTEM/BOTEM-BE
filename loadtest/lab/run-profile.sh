#!/usr/bin/env bash
set -euo pipefail

# 동일한 코드·데이터에서 프로필만 바꿔 실행한다.
# baseline/load/stress는 쓰기 요청을 포함하므로, 구성(S0~S3)마다 시드를 새로 적재한 뒤 한 번만 실행한다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
K6_DIR="$ROOT_DIR/loadtest/k6"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results}"
PROFILE="${1:-}"
RUN_ID="$(date -u +%Y%m%dT%H%M%SZ)-${PROFILE}"

: "${BASE_URL:?BASE_URL에 lab ALB URL을 입력하세요.}"

if ! command -v k6 >/dev/null 2>&1; then
  echo "k6가 필요합니다." >&2
  exit 1
fi

mkdir -p "$RESULT_DIR"
RESULT_DIR="$(cd "$RESULT_DIR" && pwd)"
cd "$K6_DIR"

run_k6() {
  local script="$1"
  local summary="$RESULT_DIR/$RUN_ID-summary.md"
  local raw_summary="$RESULT_DIR/$RUN_ID-summary.json"

  SUMMARY_FILE="$summary" k6 run --summary-export "$raw_summary" "$script"
  echo "결과: $summary"
  echo "원본 요약: $raw_summary"
}

require_write_fixtures() {
  : "${JWT_SECRET:?$PROFILE 프로필에는 JWT_SECRET이 필요합니다.}"
  if [[ ! -f fixtures.json ]]; then
    echo "fixtures.json이 없습니다. lab 시드를 실행한 뒤 생성된 파일을 k6 실행 경로에 준비하세요." >&2
    exit 1
  fi
}

case "$PROFILE" in
  baseline)
    require_write_fixtures
    VUS="${VUS:-20}" DURATION="${DURATION:-15s}" run_k6 api-baseline.js
    ;;
  load)
    require_write_fixtures
    LEVELS="${LEVELS:-50,100,200,400,600}" STAGE_SECONDS="${STAGE_SECONDS:-60}" run_k6 user-flow.js
    ;;
  stress)
    require_write_fixtures
    LEVELS="${LEVELS:-100,200,400,600,800,1000}" STAGE_SECONDS="${STAGE_SECONDS:-90}" run_k6 user-flow.js
    ;;
  spike)
    READ_PROFILE=spike SPIKE_PEAK_VUS="${SPIKE_PEAK_VUS:-500}" run_k6 read-profile.js
    ;;
  soak)
    READ_PROFILE=soak SOAK_VUS="${SOAK_VUS:-100}" SOAK_DURATION="${SOAK_DURATION:-1h}" run_k6 read-profile.js
    ;;
  *)
    echo "사용법: $0 {baseline|load|stress|spike|soak}" >&2
    exit 1
    ;;
esac
