# 09. lab 기존·확장 구조 부하 테스트 비교

## 목적

동일한 애플리케이션 이미지, 합성 데이터, k6 프로필에서 인프라 구성만 S0~S3으로 바꿔 처리량과 지연을 비교한다. 운영 URL·운영 DB·운영 S3 데이터에는 요청하지 않는다.

| 구성 | 앱 | Redis | RDS | Read Replica |
|---|---:|---|---|---|
| S0 | 1대 고정 | 앱 인스턴스 내부 | Single-AZ | off |
| S1 | 2~4대 | Valkey | Single-AZ | off |
| S2 | 2~4대 | Valkey | Multi-AZ | off |
| S3 | 2~4대 | Valkey | Multi-AZ | on |

`loadtest_topology`의 기본값은 `s3`이다. 전환은 Cache·Read Replica 생성/제거와 RDS Multi-AZ 변경을 포함하므로, 측정 전 Terraform plan에서 삭제·교체 대상을 반드시 확인한다.

## 실행 순서

```bash
export AWS_PROFILE=botem-terraform
export AWS_REGION=ap-northeast-2
export APP_IMAGE_TAG=<ECR 이미지 태그>

# 기본은 plan만 출력한다.
loadtest/lab/switch-topology.sh s0

# plan 검토 후에만 실제 전환한다.
APPLY=true loadtest/lab/switch-topology.sh s0
```

새 구성의 Target Group 모든 인스턴스가 `healthy`가 된 뒤, **각 쓰기 프로필 실행 전** lab DB를 초기화하고 시드를 다시 적재한다. Baseline·Load·Stress는 위시·보탬 상태를 변경하므로 같은 시드를 공유하면 안 된다. `reset-and-seed.sh`는 Flyway 이력만 보존하고 lab RDS 이외의 대상에서는 중단한다. Spike·Soak은 공개 펀딩 상세 GET만 호출한다.

## k6 실행

부하 발생기 EC2는 Session Manager로만 접속한다. 실행 전에 해당 인스턴스에서 측정할 Git SHA를 checkout하고 `loadtest/k6/fixtures.json`을 준비한다.

```bash
export BASE_URL=https://lab.botem.me
export LOADTEST_BASE_URL="$BASE_URL"
export JWT_SECRET=<lab JWT secret>

# runner에서는 /opt/botem-loadtest/loadtest.env를 source해 DB·JWT 값을 준비한다.
# SSM 포트 포워딩으로 로컬에서 실행할 때만 실제 검증 대상 endpoint를 별도로 지정한다.
# export LOADTEST_DB_HOST=127.0.0.1
# export LOADTEST_DB_PORT=13306
# export LOADTEST_DB_TARGET_HOST=botem-lab.<id>.ap-northeast-2.rds.amazonaws.com

# S0에서 예시. 쓰기 프로필마다 초기화·시드·계좌 암호문 복호화 검증을 반복한다.
loadtest/lab/reset-and-seed.sh
loadtest/lab/run-profile.sh baseline

loadtest/lab/reset-and-seed.sh
loadtest/lab/run-profile.sh load

loadtest/lab/reset-and-seed.sh
loadtest/lab/run-profile.sh stress

# 읽기 전용 프로필은 DB 상태를 바꾸지 않는다.
loadtest/lab/run-profile.sh spike
loadtest/lab/run-profile.sh soak
```

프로필별 기본값은 다음과 같다.

| 프로필 | 요청 | 기본 부하 |
|---|---|---|
| Baseline | 전체 API 기준선(쓰기 포함) | API별 20 VU, 15초 |
| Load | 혼합 사용자 흐름(쓰기 포함) | 50→600 VU |
| Stress | 혼합 사용자 흐름(쓰기 포함) | 100→1,000 VU |
| Spike | 공개 펀딩 상세 GET | 500 VU 급증 |
| Soak | 공개 펀딩 상세 GET | 100 VU, 1시간 |

## 기록과 종료

결과는 [loadtest/results/README.md](../../loadtest/results/README.md)의 템플릿을 사용한다. k6 Markdown 요약뿐 아니라 `--summary-export` 원본 JSON을 함께 보관한다.

측정 종료 뒤에는 비용 발생을 막기 위해 lab 전체를 제거한다.

```bash
terraform -chdir=infrastructure/envs/lab destroy \
  -var="app_image_tag=$APP_IMAGE_TAG"
```
