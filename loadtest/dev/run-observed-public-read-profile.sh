#!/usr/bin/env bash
set -euo pipefail

# dev 공개 조회의 워밍업·서버 내부 Prometheus 수집·k6 본 측정을 하나의 RUN_ID로 묶는다.
# 실제 결과는 run-public-read-profile.sh가 저장하고, 이 스크립트는 관측 명령 ID와 워밍업 시각을 메타데이터에 덧붙인다.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
K6_DIR="$ROOT_DIR/loadtest/k6"
CAPTURE_SCRIPT="$ROOT_DIR/loadtest/dev/capture-prometheus-metrics.sh"
PUBLIC_READ_RUNNER="$ROOT_DIR/loadtest/dev/run-public-read-profile.sh"
RESULT_DIR="${RESULT_DIR:-$ROOT_DIR/loadtest/results/dev}"
PROFILE="${1:-}"
RUN_ID="${RUN_ID:-$(date -u +%Y%m%dT%H%M%SZ)-${PROFILE}}"
WARMUP_DURATION_SECONDS="${WARMUP_DURATION_SECONDS:-60}"
WARMUP_RPS="${WARMUP_RPS:-5}"
PROMETHEUS_DURATION_SECONDS="${PROMETHEUS_DURATION_SECONDS:-900}"
PROMETHEUS_INTERVAL_SECONDS="${PROMETHEUS_INTERVAL_SECONDS:-5}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"
AWS_PROFILE="${AWS_PROFILE:-default}"
PROMETHEUS_RESULT_DIR="${PROMETHEUS_RESULT_DIR:-/tmp/botem-loadtest-metrics}"

: "${BASE_URL:?BASE_URL에 dev API 주소를 입력하세요.}"
: "${SHARE_KEYS:?SHARE_KEYS에 테스트용 공개 펀딩 공유 키를 입력하세요.}"
: "${EC2_INSTANCE_ID:?EC2_INSTANCE_ID에 dev 앱 EC2 인스턴스 ID를 입력하세요.}"

# 워밍업도 실제 HTTP 요청이므로, Prometheus 수집과 워밍업 전에 본 측정과 같은 대상·승인 조건을 확인한다.
# 경로·쿼리·fragment는 허용하지 않고, 사용자 정보가 있더라도 실제 호스트로만 판단한다.
base_url_pattern='^(https?)://([^/@?#]*@)?(localhost|127\.0\.0\.1|api\.botem\.me)(:[0-9]+)?$'
if ! [[ "$BASE_URL" =~ $base_url_pattern ]]; then
  echo "허용되지 않은 부하 테스트 대상 URL입니다." >&2
  exit 1
fi
host="${BASH_REMATCH[3]}"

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

if ! [[ "$RUN_ID" =~ ^[A-Za-z0-9._-]+$ ]]; then
  echo "RUN_ID는 영문, 숫자, 점, 밑줄, 하이픈만 사용할 수 있습니다." >&2
  exit 1
fi

for value_name in WARMUP_DURATION_SECONDS WARMUP_RPS PROMETHEUS_DURATION_SECONDS PROMETHEUS_INTERVAL_SECONDS; do
  value="${!value_name}"
  if ! [[ "$value" =~ ^[1-9][0-9]*$ ]]; then
    echo "$value_name는 1 이상의 정수여야 합니다." >&2
    exit 1
  fi
done

for command in aws jq k6 base64 tr; do
  if ! command -v "$command" >/dev/null 2>&1; then
    echo "$command 명령이 필요합니다." >&2
    exit 1
  fi
done

# SSM은 명령을 sh로 실행하므로, Bash 수집 스크립트를 파일로 복원해 shebang으로 실행한다.
capture_script_base64="$(base64 < "$CAPTURE_SCRIPT" | tr -d '\n')"
remote_command="printf '%s' '$capture_script_base64' | base64 -d > /tmp/capture-prometheus-metrics.sh && chmod 700 /tmp/capture-prometheus-metrics.sh && RUN_ID='$RUN_ID' RESULT_DIR='$PROMETHEUS_RESULT_DIR' DURATION_SECONDS='$PROMETHEUS_DURATION_SECONDS' INTERVAL_SECONDS='$PROMETHEUS_INTERVAL_SECONDS' /tmp/capture-prometheus-metrics.sh"
ssm_parameters="$(jq -cn --arg command "$remote_command" '{commands: [$command]}')"

prometheus_started_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
prometheus_command_id="$(
  aws ssm send-command \
    --document-name AWS-RunShellScript \
    --targets "Key=instanceids,Values=$EC2_INSTANCE_ID" \
    --parameters "$ssm_parameters" \
    --timeout-seconds "$((PROMETHEUS_DURATION_SECONDS + 60))" \
    --comment "Collect BOTEM dev load-test Prometheus metrics" \
    --profile "$AWS_PROFILE" \
    --region "$AWS_REGION" \
    --query 'Command.CommandId' \
    --output text
)"

prometheus_command_started=false
for _ in {1..30}; do
  prometheus_status="$(
    aws ssm get-command-invocation \
      --command-id "$prometheus_command_id" \
      --instance-id "$EC2_INSTANCE_ID" \
      --profile "$AWS_PROFILE" \
      --region "$AWS_REGION" \
      --query 'Status' \
      --output text 2>/dev/null || true
  )"

  case "$prometheus_status" in
    InProgress)
      prometheus_command_started=true
      break
      ;;
    Pending|Delayed|"")
      sleep 1
      ;;
    *)
      echo "Prometheus 수집 명령이 시작되지 않았습니다: $prometheus_status" >&2
      exit 1
      ;;
  esac
done

if [[ "$prometheus_command_started" != true ]]; then
  echo "30초 안에 Prometheus 수집 명령이 시작되지 않았습니다: $prometheus_command_id" >&2
  exit 1
fi

warmup_started_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
set +e
(
  cd "$K6_DIR"
  BASE_URL="$BASE_URL" SHARE_KEYS="$SHARE_KEYS" READ_PROFILE=baseline \
    BASELINE_RPS="$WARMUP_RPS" BASELINE_DURATION="${WARMUP_DURATION_SECONDS}s" \
    k6 run --quiet dev-public-read.js >/dev/null
)
warmup_exit_code=$?
set -e
warmup_completed_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

set +e
RUN_ID="$RUN_ID" BASE_URL="$BASE_URL" SHARE_KEYS="$SHARE_KEYS" \
  LOADTEST_TARGET="${LOADTEST_TARGET:-}" CONFIRM_DEV_LOADTEST="${CONFIRM_DEV_LOADTEST:-}" \
  BASELINE_RPS="${BASELINE_RPS:-}" BASELINE_DURATION="${BASELINE_DURATION:-}" \
  STEP_RPS="${STEP_RPS:-}" STEP_DURATION="${STEP_DURATION:-}" \
  LOAD_RPS="${LOAD_RPS:-}" LOAD_DURATION="${LOAD_DURATION:-}" \
  STRESS_RPS="${STRESS_RPS:-}" SPIKE_RPS="${SPIKE_RPS:-}" SOAK_DURATION="${SOAK_DURATION:-}" \
  PRE_ALLOCATED_VUS="${PRE_ALLOCATED_VUS:-}" MAX_VUS="${MAX_VUS:-}" \
  RESULT_DIR="$RESULT_DIR" "$PUBLIC_READ_RUNNER" "$PROFILE"
loadtest_exit_code=$?
set -e

metadata="$RESULT_DIR/$RUN_ID-metadata.env"
{
  echo "prometheus_started_at_utc=$prometheus_started_at"
  echo "prometheus_command_id=$prometheus_command_id"
  echo "prometheus_result_dir=$PROMETHEUS_RESULT_DIR/$RUN_ID"
  echo "prometheus_collection_duration_seconds=$PROMETHEUS_DURATION_SECONDS"
  echo "warmup_started_at_utc=$warmup_started_at"
  echo "warmup_completed_at_utc=$warmup_completed_at"
  echo "warmup_rps=$WARMUP_RPS"
  echo "warmup_duration_seconds=$WARMUP_DURATION_SECONDS"
  echo "warmup_exit_code=$warmup_exit_code"
} >> "$metadata"

echo "Prometheus SSM 명령 ID: $prometheus_command_id"
echo "워밍업 종료 코드: $warmup_exit_code"
echo "실행 메타데이터: $metadata"
exit "$loadtest_exit_code"
