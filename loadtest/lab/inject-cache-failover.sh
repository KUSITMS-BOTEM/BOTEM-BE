#!/usr/bin/env bash
set -euo pipefail

# F6: lab Valkey replication group의 관리형 장애 조치를 요청한다.
# 실행 전에는 run-availability-probe.sh를 별도 터미널 또는 부하 발생기에서 시작한다.

REPLICATION_GROUP_ID="${REPLICATION_GROUP_ID:-botem-lab}"
NODE_GROUP_ID="${NODE_GROUP_ID:-0001}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"

if [[ "${CONFIRM_LAB_FAILURE:-false}" != "true" ]]; then
  echo "lab 장애 주입은 CONFIRM_LAB_FAILURE=true를 명시해야 합니다." >&2
  exit 1
fi

if [[ ! "$REPLICATION_GROUP_ID" =~ ^botem-lab($|-) ]]; then
  echo "lab Valkey replication group만 허용합니다: $REPLICATION_GROUP_ID" >&2
  exit 1
fi

read -r status automatic_failover < <(aws elasticache describe-replication-groups \
  --region "$AWS_REGION" \
  --replication-group-id "$REPLICATION_GROUP_ID" \
  --query 'ReplicationGroups[0].[Status,AutomaticFailover]' \
  --output text)

if [[ "$status" != "available" || "$automatic_failover" != "enabled" ]]; then
  echo "available 상태와 automatic failover가 enabled인 lab Valkey에서만 실행합니다. status=$status, automaticFailover=$automatic_failover" >&2
  exit 1
fi

echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) F6 시작: $REPLICATION_GROUP_ID/$NODE_GROUP_ID 장애 조치"
aws elasticache test-failover \
  --region "$AWS_REGION" \
  --replication-group-id "$REPLICATION_GROUP_ID" \
  --node-group-id "$NODE_GROUP_ID" >/dev/null
echo "ElastiCache 이벤트와 probe CSV에서 failover 완료·API 영향을 관찰하세요."
