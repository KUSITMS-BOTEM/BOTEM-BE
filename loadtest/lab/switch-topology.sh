#!/usr/bin/env bash
set -euo pipefail

# S0~S3을 같은 이미지·합성 데이터·k6 프로필로 전환한다.
# 기본은 plan만 수행한다. 실제 인프라 변경은 APPLY=true를 명시해야 한다.

TOPOLOGY="${1:-}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TERRAFORM_DIR="$ROOT_DIR/infrastructure/envs/lab"

: "${APP_IMAGE_TAG:?APP_IMAGE_TAG에 ECR 이미지 태그를 입력하세요.}"

case "$TOPOLOGY" in
  s0|s1|s2|s3) ;;
  *)
    echo "사용법: APP_IMAGE_TAG=<tag> $0 {s0|s1|s2|s3}" >&2
    exit 1
    ;;
esac

terraform_arguments=(
  "-var=app_image_tag=$APP_IMAGE_TAG"
  "-var=enable_app_asg=true"
  "-var=enable_load_generator=true"
  "-var=loadtest_topology=$TOPOLOGY"
)

terraform -chdir="$TERRAFORM_DIR" plan "${terraform_arguments[@]}"

if [[ "${APPLY:-false}" != "true" ]]; then
  echo "plan만 실행했습니다. 적용하려면 APPLY=true를 명시하세요." >&2
  exit 0
fi

terraform -chdir="$TERRAFORM_DIR" apply --auto-approve "${terraform_arguments[@]}"

echo "부하 발생기: $(terraform -chdir="$TERRAFORM_DIR" output -raw lab_load_generator_instance_id)"
echo "다음 단계: 새 구성의 Target Group healthy 확인 → 빈 DB 시드 → run-profile.sh 실행"
