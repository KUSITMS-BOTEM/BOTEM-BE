#!/usr/bin/env bash
set -euo pipefail

# api.botem.me dev에서 부작용 없는 공개 조회만 측정한다.
# 원격 요청은 명시적 승인과 테스트용 공유 키 없이는 실행할 수 없다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
K6_DIR="$ROOT_DIR/loadtest/k6"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results/dev}"
PROFILE="${1:-}"
RUN_ID="${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-${PROFILE}}"

: "${BASE_URL:?BASE_URL에 dev API 주소를 입력하세요.}"
: "${SHARE_KEYS:?SHARE_KEYS에 테스트용 공개 펀딩 공유 키를 입력하세요.}"

if ! command -v k6 >/dev/null 2>&1; then
  echo "k6가 필요합니다." >&2
  exit 1
fi

host="${BASE_URL#*://}"
host="${host%%/*}"
host="${host##*@}"
host="${host%%:*}"

case "$host" in
  localhost|127.0.0.1)
    ;;
  api.botem.me)
    if [[ "${LOADTEST_TARGET:-}" != "dev" || "${CONFIRM_DEV_LOADTEST:-}" != "true" ]]; then
      echo "api.botem.me 실행에는 LOADTEST_TARGET=dev와 CONFIRM_DEV_LOADTEST=true가 필요합니다." >&2
      exit 1
    fi
    ;;
  *)
    echo "허용되지 않은 부하 테스트 대상입니다: $host" >&2
    exit 1
    ;;
esac

case "$PROFILE" in
  baseline|step-load|load|stress|spike|soak)
    ;;
  *)
    echo "사용법: $0 {baseline|step-load|load|stress|spike|soak}" >&2
    exit 1
    ;;
esac

mkdir -p "$RESULT_DIR"
RESULT_DIR="$(cd "$RESULT_DIR" && pwd)"
summary="$RESULT_DIR/$RUN_ID-summary.md"
raw_summary="$RESULT_DIR/$RUN_ID-summary.json"
raw_samples="$RESULT_DIR/$RUN_ID-samples.json"
metadata="$RESULT_DIR/$RUN_ID-metadata.env"

{
  echo "run_id=$RUN_ID"
  echo "profile=$PROFILE"
  echo "base_url=$BASE_URL"
  echo "started_at_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "git_sha=$(git -C "$ROOT_DIR" rev-parse HEAD)"
  echo "step_rps=${STEP_RPS:-10,20,30,40,50}"
  echo "load_rps=${LOAD_RPS:-30}"
  echo "stress_rps=${STRESS_RPS:-50,75,100,150,200}"
  echo "baseline_rps=${BASELINE_RPS:-10}"
  echo "baseline_duration=${BASELINE_DURATION:-5m}"
  echo "spike_rps=${SPIKE_RPS:-100}"
  echo "step_duration=${STEP_DURATION:-1m}"
  echo "load_duration=${LOAD_DURATION:-30m}"
  echo "soak_duration=${SOAK_DURATION:-1h}"
  echo "pre_allocated_vus=${PRE_ALLOCATED_VUS:-20}"
  echo "max_vus=${MAX_VUS:-200}"
} > "$metadata"

cd "$K6_DIR"
RUN_ID="$RUN_ID" READ_PROFILE="$PROFILE" SUMMARY_FILE="$summary" \
  k6 run --summary-export "$raw_summary" --out "json=$raw_samples" dev-public-read.js

echo "결과: $summary"
echo "원본 요약: $raw_summary"
echo "시계열 원본: $raw_samples"
echo "실행 메타데이터: $metadata"
