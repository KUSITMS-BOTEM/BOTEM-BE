#!/usr/bin/env bash
set -euo pipefail

# k6 지속 읽기 부하와 1초 간격 curl probe를 함께 실행한다.
# probe CSV에는 장애 주입 전·중·후 HTTP 상태와 응답 시간을 남겨 복구 시간을 계산한다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
K6_DIR="$ROOT_DIR/loadtest/k6"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results}"
RUN_ID="${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-availability}"
PROBE_FUNDING_ID="${PROBE_FUNDING_ID:-1}"
AVAILABILITY_VUS="${AVAILABILITY_VUS:-10}"
AVAILABILITY_DURATION="${AVAILABILITY_DURATION:-5m}"
PROBE_INTERVAL_SECONDS="${PROBE_INTERVAL_SECONDS:-1}"

: "${BASE_URL:?BASE_URL에 lab ALB URL을 입력하세요.}"

if ! command -v k6 >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1; then
  echo "k6와 curl이 필요합니다." >&2
  exit 1
fi

if [[ ! "$PROBE_FUNDING_ID" =~ ^[1-9][0-9]*$ ]] || [[ ! "$AVAILABILITY_VUS" =~ ^[1-9][0-9]*$ ]]; then
  echo "PROBE_FUNDING_ID와 AVAILABILITY_VUS는 1 이상의 정수여야 합니다." >&2
  exit 1
fi

mkdir -p "$RESULT_DIR"
RESULT_DIR="$(cd "$RESULT_DIR" && pwd)"

k6_summary="$RESULT_DIR/$RUN_ID-k6-summary.json"
probe_csv="$RESULT_DIR/$RUN_ID-probe.csv"
probe_url="$BASE_URL/api/fundings/share/$(printf '%032x' "$PROBE_FUNDING_ID")"

printf 'timestamp_utc,http_status,response_seconds,curl_exit\n' > "$probe_csv"

(
  cd "$K6_DIR"
  AVAILABILITY_VUS="$AVAILABILITY_VUS" \
  AVAILABILITY_DURATION="$AVAILABILITY_DURATION" \
  PROBE_FUNDING_ID="$PROBE_FUNDING_ID" \
  k6 run --summary-export "$k6_summary" availability-read.js
) &
k6_pid=$!

cleanup() {
  if kill -0 "$k6_pid" 2>/dev/null; then
    kill "$k6_pid" 2>/dev/null || true
  fi
}
trap cleanup EXIT INT TERM

while kill -0 "$k6_pid" 2>/dev/null; do
  timestamp="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  set +e
  response="$(curl --silent --show-error --output /dev/null --write-out '%{http_code},%{time_total}' --connect-timeout 2 --max-time 5 "$probe_url")"
  curl_exit=$?
  set -e
  printf '%s,%s,%s\n' "$timestamp" "$response" "$curl_exit" >> "$probe_csv"
  sleep "$PROBE_INTERVAL_SECONDS"
done

set +e
wait "$k6_pid"
k6_exit=$?
set -e
trap - EXIT INT TERM

echo "k6 원본 요약: $k6_summary"
echo "복구 시간 계산용 probe: $probe_csv"
exit "$k6_exit"
