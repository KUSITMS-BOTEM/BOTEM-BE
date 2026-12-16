#!/usr/bin/env bash
set -euo pipefail

# 앱 서버 내부에서 실행한다. /actuator/prometheus는 외부 공개하지 않는다.
# 부하 테스트 동안 HikariCP·JVM 지표 원본을 일정 간격으로 남긴다.

RESULT_DIR="${RESULT_DIR:-/tmp/botem-loadtest-metrics}"
RUN_ID="${RUN_ID:?RUN_ID가 필요합니다.}"
# Blue/Green 전환 뒤에도 활성 앱 컨테이너의 호스트 포트를 찾아 내부 Actuator를 수집한다.
# Docker를 쓰지 않는 환경이나 별도 주소를 쓸 때는 PROMETHEUS_URL로 명시적으로 지정한다.
if [[ -n "${PROMETHEUS_URL:-}" ]]; then
  prometheus_url="$PROMETHEUS_URL"
else
  app_container="$(docker ps --format '{{.Names}}' | awk '$1 == "botem-blue" || $1 == "botem-green" { print; exit }')"
  app_port="$(docker port "$app_container" 8080/tcp | sed -n 's/.*:\([0-9][0-9]*\)$/\1/p' | head -n 1)"
  prometheus_url="http://127.0.0.1:${app_port}/actuator/prometheus"
fi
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

  if curl --fail --silent --show-error --max-time "$remaining_seconds" "$prometheus_url" \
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
