#!/usr/bin/env bash
set -euo pipefail

# F4: Multi-AZ lab RDS primary에 강제 장애 조치를 요청한다.
# 실행 전에는 run-availability-probe.sh를 별도 터미널 또는 부하 발생기에서 시작한다.

DB_INSTANCE_IDENTIFIER="${DB_INSTANCE_IDENTIFIER:-botem-lab}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"

if [[ "${CONFIRM_LAB_FAILURE:-false}" != "true" ]]; then
  echo "lab 장애 주입은 CONFIRM_LAB_FAILURE=true를 명시해야 합니다." >&2
  exit 1
fi

if [[ ! "$DB_INSTANCE_IDENTIFIER" =~ ^botem-lab($|-) ]]; then
  echo "lab RDS만 허용합니다: $DB_INSTANCE_IDENTIFIER" >&2
  exit 1
fi

read -r status multi_az < <(aws rds describe-db-instances \
  --region "$AWS_REGION" \
  --db-instance-identifier "$DB_INSTANCE_IDENTIFIER" \
  --query 'DBInstances[0].[DBInstanceStatus,MultiAZ]' \
  --output text)

if [[ "$status" != "available" || "$multi_az" != "True" ]]; then
  echo "available 상태의 Multi-AZ lab RDS에서만 강제 장애 조치를 실행합니다. status=$status, multiAz=$multi_az" >&2
  exit 1
fi

echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) F4 시작: $DB_INSTANCE_IDENTIFIER 강제 장애 조치"
aws rds reboot-db-instance \
  --region "$AWS_REGION" \
  --db-instance-identifier "$DB_INSTANCE_IDENTIFIER" \
  --force-failover >/dev/null
echo "RDS endpoint 재연결과 Target Group healthy 복구를 관찰하세요."
