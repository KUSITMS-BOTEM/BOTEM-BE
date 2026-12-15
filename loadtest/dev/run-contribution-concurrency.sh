#!/usr/bin/env bash
set -euo pipefail

# dev 전용 테스트 펀딩에만 보태기 레코드를 생성한다.
# 공개 API의 실제 요청 제한을 무력화하지 않으며, dev 환경에서만 운영자가 한시적으로 상향한 뒤 실행한다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
K6_DIR="$ROOT_DIR/loadtest/k6"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results/dev}"
RUN_ID="${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-contribution-concurrency}"

: "${BASE_URL:?BASE_URL에 dev API 주소를 입력하세요.}"
: "${FUNDING_SHARE_KEY:?FUNDING_SHARE_KEY에 dev 전용 테스트 펀딩 공유 키를 입력하세요.}"

if [[ "${LOADTEST_TARGET:-}" != "dev" || "${CONFIRM_DEV_WRITE_LOADTEST:-}" != "true" ]]; then
  echo "쓰기 부하 테스트에는 LOADTEST_TARGET=dev와 CONFIRM_DEV_WRITE_LOADTEST=true가 필요합니다." >&2
  exit 1
fi

if [[ "${DEV_RATE_LIMIT_OVERRIDE_APPLIED:-}" != "true" ]]; then
  echo "dev 요청 제한 상향을 확인한 뒤 DEV_RATE_LIMIT_OVERRIDE_APPLIED=true를 지정하세요." >&2
  exit 1
fi

if ! command -v k6 >/dev/null 2>&1; then
  echo "k6가 필요합니다." >&2
  exit 1
fi

# BASE_URL은 요청 경로를 덧붙이는 origin 값이다. 경로·쿼리·fragment는 허용하지 않고,
# 사용자 정보가 있더라도 실제 호스트만 승인 판단과 메타데이터에 사용한다.
base_url_pattern='^(https?)://([^/@?#]*@)?(localhost|127\.0\.0\.1|api\.botem\.me)(:[0-9]+)?$'
if ! [[ "$BASE_URL" =~ $base_url_pattern ]]; then
  echo "허용되지 않은 부하 테스트 대상 URL입니다." >&2
  exit 1
fi
host="${BASH_REMATCH[3]}"
metadata_base_url="${BASH_REMATCH[1]}://${host}${BASH_REMATCH[4]}"
if [[ "$host" != "api.botem.me" ]]; then
  echo "dev 쓰기 부하 테스트는 api.botem.me만 허용합니다: $host" >&2
  exit 1
fi

mkdir -p "$RESULT_DIR"
RESULT_DIR="$(cd "$RESULT_DIR" && pwd)"
summary="$RESULT_DIR/$RUN_ID-summary.md"
raw_summary="$RESULT_DIR/$RUN_ID-summary.json"
metadata="$RESULT_DIR/$RUN_ID-metadata.env"

{
  echo "run_id=$RUN_ID"
  echo "scenario=contribution-concurrency"
  echo "base_url=$metadata_base_url"
  echo "started_at_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "git_sha=$(git -C "$ROOT_DIR" rev-parse HEAD)"
  echo "contribution_count=${CONTRIBUTION_COUNT:-20}"
  echo "concurrency=${CONCURRENCY:-20}"
  echo "duplicate_attempts=${DUPLICATE_ATTEMPTS:-10}"
  echo "contribution_amount=${CONTRIBUTION_AMOUNT:-1000}"
} > "$metadata"

cd "$K6_DIR"
RUN_ID="$RUN_ID" SUMMARY_FILE="$summary" k6 run --summary-export "$raw_summary" dev-contribution-concurrency.js

echo "결과: $summary"
echo "원본 요약: $raw_summary"
echo "실행 메타데이터: $metadata"
