#!/usr/bin/env bash
set -euo pipefail

# F1: ASG가 관리하는 lab 앱 인스턴스 한 대를 종료한다.
# 실행 전에는 run-availability-probe.sh를 별도 터미널 또는 부하 발생기에서 시작한다.

INSTANCE_ID="${1:-}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"
ASG_NAME="${ASG_NAME:-botem-lab-app}"

if [[ -z "$INSTANCE_ID" ]]; then
  echo "사용법: CONFIRM_LAB_FAILURE=true $0 <instance-id>" >&2
  exit 1
fi

if [[ "${CONFIRM_LAB_FAILURE:-false}" != "true" ]]; then
  echo "lab 장애 주입은 CONFIRM_LAB_FAILURE=true를 명시해야 합니다." >&2
  exit 1
fi

if [[ ! "$ASG_NAME" =~ ^botem-lab- ]]; then
  echo "lab ASG만 허용합니다: $ASG_NAME" >&2
  exit 1
fi

instance_group="$(aws ec2 describe-instances \
  --region "$AWS_REGION" \
  --instance-ids "$INSTANCE_ID" \
  --query "Reservations[0].Instances[0].Tags[?Key=='aws:autoscaling:groupName'].Value | [0]" \
  --output text)"

if [[ "$instance_group" != "$ASG_NAME" ]]; then
  echo "대상 인스턴스는 $ASG_NAME 소속이어야 합니다. 현재: $instance_group" >&2
  exit 1
fi

echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) F1 시작: $INSTANCE_ID 종료"
aws ec2 terminate-instances --region "$AWS_REGION" --instance-ids "$INSTANCE_ID" >/dev/null
echo "ASG 교체와 Target Group healthy 복구를 관찰하세요."
