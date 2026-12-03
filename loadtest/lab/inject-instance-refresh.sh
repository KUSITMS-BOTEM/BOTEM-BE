#!/usr/bin/env bash
set -euo pipefail

# F3: 앱 ASG의 Rolling Instance Refresh를 시작한다.
# 최소 healthy 비율 100%로 새 인스턴스가 healthy가 된 뒤 기존 인스턴스를 교체한다.

ASG_NAME="${ASG_NAME:-botem-lab-app}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"

if [[ "${CONFIRM_LAB_FAILURE:-false}" != "true" ]]; then
  echo "lab 배포 실험은 CONFIRM_LAB_FAILURE=true를 명시해야 합니다." >&2
  exit 1
fi

if [[ ! "$ASG_NAME" =~ ^botem-lab- ]]; then
  echo "lab ASG만 허용합니다: $ASG_NAME" >&2
  exit 1
fi

read -r desired_capacity max_size < <(aws autoscaling describe-auto-scaling-groups \
  --region "$AWS_REGION" \
  --auto-scaling-group-names "$ASG_NAME" \
  --query 'AutoScalingGroups[0].[DesiredCapacity,MaxSize]' \
  --output text)

if [[ -z "$desired_capacity" || "$max_size" -lt "$desired_capacity" ]]; then
  echo "ASG 용량 정보를 확인할 수 없습니다. desired=$desired_capacity, max=$max_size" >&2
  exit 1
fi

refresh_status="$(aws autoscaling describe-instance-refreshes \
  --region "$AWS_REGION" \
  --auto-scaling-group-name "$ASG_NAME" \
  --max-records 1 \
  --query 'InstanceRefreshes[0].Status' \
  --output text)"

if [[ "$refresh_status" == "Pending" || "$refresh_status" == "InProgress" ]]; then
  echo "이미 진행 중인 Instance Refresh가 있습니다: $refresh_status" >&2
  exit 1
fi

echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) F3 시작: $ASG_NAME Rolling Instance Refresh"
aws autoscaling start-instance-refresh \
  --region "$AWS_REGION" \
  --auto-scaling-group-name "$ASG_NAME" \
  --strategy Rolling \
  --preferences '{"MinHealthyPercentage":100,"InstanceWarmup":180,"SkipMatching":false}' \
  --query 'InstanceRefreshId' \
  --output text
