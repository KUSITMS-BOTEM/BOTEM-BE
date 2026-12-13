#!/usr/bin/env bash
set -euo pipefail

# 앱 서버 내부에서 실행한다. /actuator/prometheus는 외부 공개하지 않는다.
# 부하 테스트 동안 HikariCP·JVM 지표 원본을 일정 간격으로 남긴다.

RESULT_DIR="${RESULT_DIR:-/tmp/botem-loadtest-metrics}"
RUN_ID="${RUN_ID:?RUN_ID가 필요합니다.}"
# dev EC2의 blue 컨테이너는 Docker가 127.0.0.1:8081로 바인딩한다.
# 배포 슬롯이나 포트가 달라진 경우에만 환경 변수로 명시적으로 덮어쓴다.
PROMETHEUS_URL="${PROMETHEUS_URL:-http://127.0.0.1:8081/actuator/prometheus}"
INTERVAL_SECONDS="${INTERVAL_SECONDS:-10}"
DURATION_SECONDS="${DURATION_SECONDS:?DURATION_SECONDS가 필요합니다.}"

if ! [[ "$INTERVAL_SECONDS" =~ ^[1-9][0-9]*$ ]] || ! [[ "$DURATION_SECONDS" =~ ^[1-9][0-9]*$ ]]; then
  echo "INTERVAL_SECONDS와 DURATION_SECONDS는 1 이상의 정수여야 합니다." >&2
  exit 1
fi

mkdir -p "$RESULT_DIR/$RUN_ID"
deadline=$((SECONDS + DURATION_SECONDS))

while (( SECONDS < deadline )); do
  timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
  output="$RESULT_DIR/$RUN_ID/$timestamp-prometheus.txt"
  error_output="$RESULT_DIR/$RUN_ID/$timestamp-prometheus-error.txt"
  remaining_seconds=$((deadline - SECONDS))

  if curl --fail --silent --show-error --max-time "$remaining_seconds" "$PROMETHEUS_URL" \
    2> "$error_output" \
    | awk '/^(hikaricp_connections_|jvm_memory_used_bytes|jvm_gc_pause_seconds|process_cpu_usage|system_cpu_usage|jvm_threads_live_threads)/' \
    > "$output"; then
    rm -f "$error_output"
  else
    rm -f "$output"
    echo "Prometheus 수집 실패: $timestamp" >&2
  fi

  remaining_seconds=$((deadline - SECONDS))
  (( remaining_seconds > 0 )) || break
  sleep "$(( remaining_seconds < INTERVAL_SECONDS ? remaining_seconds : INTERVAL_SECONDS ))"
done

echo "Prometheus snapshot directory: $RESULT_DIR/$RUN_ID"
