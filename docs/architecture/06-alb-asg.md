# 06. lab ALB·ASG 확장 환경

## 목적과 범위

운영 EC2 한 대의 단일 장애점을 그대로 운영에 적용하지 않고, **lab에서만** ALB·Auto Scaling Group 기반 수평 확장과 자동 복구를 검증한다.

- 대상: `infrastructure/envs/lab`
- 데이터: `loadtest/seed.sql` 등 합성 데이터만 사용한다. 운영 DB 스냅샷·개인정보를 가져오지 않는다.
- 운영 영향: 운영 Terraform, 운영 EC2, 운영 DB, 기존 Blue/Green 배포는 변경하지 않는다.
- 비용: 검증 시간에만 생성하고, 종료 직후 `destroy`한다.

## 구성

| 구성 요소 | 설정 | 목적 |
| --- | --- | --- |
| ALB | 2 AZ, HTTP 80 → HTTPS 443, ACM `lab.botem.me` | TLS 종료·헬스 체크·트래픽 분산 |
| Target Group | `/actuator/health`, 15초 간격, deregistration 35초 | 앱 graceful shutdown 30초보다 긴 연결 드레이닝 |
| ASG | 최소 2 / 기본 2 / 최대 4, `t3.small`, CPU 60% | AZ 분산·자동 복구·스케일 아웃 |
| RDS | Multi-AZ MySQL `db.t4g.micro` + 다른 AZ Read Replica, 프라이빗 서브넷 | DB 장애 조치·읽기 분산 검증 |
| Valkey | primary 1 + replica 1, 2 AZ, 자동 장애 조치, 저장·전송 암호화 | 인스턴스 간 요청 제한·캐시 공유 및 장애 조치 검증 |
| 인스턴스 접근 | SSH 미개방, SSM Session Manager만 허용 | 운영자 접근 경로 축소 |

Valkey와 RDS 고가용성 검증 절차는 각각 [07-elasticache.md](07-elasticache.md), [08-rds-multi-az-replica.md](08-rds-multi-az-replica.md)에 기록한다.

## 네트워크와 신뢰 경계

```text
Internet
  → ALB (80, 443)
  → App ASG (8080, ALB 보안 그룹만 허용)
  → RDS MySQL (3306, App 보안 그룹만 허용)
  → Valkey (6379, App 보안 그룹만 허용)
```

앱 인스턴스는 퍼블릭 서브넷에서 공인 IP를 받지만, 보안 그룹은 ALB에서 오는 8080만 허용한다. SSH는 열지 않는다. 이는 NAT Gateway 비용을 피하면서, ALB 뒤 다중 AZ 앱 서버를 검증하기 위한 lab 한정 선택이다.

### 요청 제한 클라이언트 IP

운영 Nginx 경로는 Nginx가 덮어쓴 `X-Real-IP`를 사용한다. lab은 `server.forward-headers-strategy=native`의 Tomcat `RemoteIpValve`가 ALB 요청을 처리한 뒤의 `remoteAddr`를 사용한다. 앱 포트는 ALB 보안 그룹에만 열려 있고, 신뢰 프록시는 lab VPC CIDR로 한정한다. 따라서 원본 `X-Forwarded-For`와 `X-Real-IP`를 애플리케이션 필터가 직접 신뢰하지 않는다.

## 적용 전 준비

1. AWS CLI profile과 대상 계정을 확인한다.
   ```bash
   aws sts get-caller-identity --profile botem-terraform
   export AWS_PROFILE=botem-terraform
   export AWS_REGION=ap-northeast-2
   ```
2. State 버킷을 채운 `backend.hcl`을 준비한다. 값은 커밋하지 않는다.
3. ECR에 적용할 이미지 태그를 정한다. `develop` 배포가 push한 Git SHA를 사용한다.
4. `botem.me` DNS 담당자를 확인한다. 현재 Route 53 호스팅 영역은 없으므로 DNS 레코드는 외부 DNS 제공자 콘솔에 등록한다.

## 단계별 적용

`terraform apply`와 `destroy`는 비용을 만들거나 삭제하는 작업이므로 승인 후에만 실행한다. 모든 명령은 `app_image_tag`에 실제 ECR 태그를 넣어 실행한다.

### 1. ACM 인증서 요청

```bash
terraform -chdir=infrastructure/envs/lab apply \
  -target=aws_acm_certificate.lab \
  -var='app_image_tag=<ECR_IMAGE_TAG>'
terraform -chdir=infrastructure/envs/lab output lab_acm_validation_records
```

출력된 CNAME 레코드를 DNS 담당자에게 전달한다. DNS 반영 뒤 ACM 콘솔 또는 CLI에서 인증서 상태가 `ISSUED`인지 확인한다. 인증서가 발급되기 전에는 HTTPS 리스너를 만들지 않는다.

### 2. 기반 리소스 생성

ASG는 기본값이 비활성화되어 있다. 따라서 아래 명령은 ALB·RDS·Valkey·Launch Template을 만들지만, 앱 인스턴스는 시작하지 않는다.

```bash
terraform -chdir=infrastructure/envs/lab apply \
  -var='app_image_tag=<ECR_IMAGE_TAG>'
```

ALB 생성 후 다음 값을 확인한다.

```bash
terraform -chdir=infrastructure/envs/lab output lab_alb_dns_name
terraform -chdir=infrastructure/envs/lab output lab_database_endpoint
terraform -chdir=infrastructure/envs/lab output lab_database_replica_endpoint
terraform -chdir=infrastructure/envs/lab output lab_cache_primary_endpoint
terraform -chdir=infrastructure/envs/lab output -raw lab_database_master_secret_arn
```

`lab_alb_dns_name`을 대상으로 외부 DNS에 `lab.botem.me` CNAME을 추가한다.

### 3. 앱 환경 파일 등록

AWS Systems Manager → Parameter Store에서 아래 값을 만든다.

| 항목 | 값 |
| --- | --- |
| 이름 | `/botem/lab/application-env` |
| 유형 | `SecureString` |
| KMS 키 | 기본 `aws/ssm` 또는 승인된 고객 관리 키 |

값은 Docker `--env-file` 형식이다. RDS 관리형 Secret에서 DB 비밀번호를 확인해 아래 항목을 채운다. 원문은 Git, Terraform 변수·State, 채팅에 넣지 않는다.

```env
SPRING_PROFILES_ACTIVE=prod,lab
SENTRY_ENVIRONMENT=lab
DB_URL=jdbc:mysql://<lab_database_endpoint>:3306/botem
DB_USERNAME=botem
DB_PASSWORD=<rds_managed_secret_password>
REDIS_HOST=<lab_cache_primary_endpoint>
REDIS_PORT=6379
SPRING_DATA_REDIS_SSL_ENABLED=true
JWT_SECRET=<lab_only_secret>
PAYOUT_ACCOUNT_ENCRYPTION_KEY=<lab_only_key>
ADMIN_API_KEY=<lab_only_key>
S3_BUCKET=<lab_or_test_bucket>
S3_REGION=ap-northeast-2
AUTH_COOKIE_DOMAIN=lab.botem.me
WISH_PROFILE_BASE_URL=https://lab.botem.me
FUNDING_SHARE_BASE_URL=https://lab.botem.me/share
CONTRIBUTION_THANK_CARD_BASE_URL=https://lab.botem.me/thank-cards
```

카카오·Swagger·Sentry 등 `application-prod.yaml`이 요구하는 나머지 환경 변수도 lab 전용 값으로 추가한다. 실제 외부 연동이 필요 없는 부하 테스트에서는 해당 API를 호출하지 않는다.

### 4. ASG 기동

```bash
terraform -chdir=infrastructure/envs/lab apply \
  -var='app_image_tag=<ECR_IMAGE_TAG>' \
  -var='enable_app_asg=true'
```

Target Group의 인스턴스 두 대가 `healthy`인지 확인한 뒤 `https://lab.botem.me/actuator/health`가 200인지 확인한다.

## 검증 시나리오

| 시나리오 | 확인 기준 |
| --- | --- |
| HTTPS와 HTTP 리다이렉트 | `https://lab.botem.me` 정상 응답, HTTP는 HTTPS로 301 |
| 인스턴스 종료 | 한 대를 종료하면 ALB가 제외하고 ASG가 같은 AZ 또는 다른 AZ에 교체 인스턴스를 생성 |
| CPU 스케일 아웃 | 대상 추적 임계치 초과 시 2대에서 최대 4대까지 증가 |
| Instance Refresh | 최소 정상 인스턴스 100%를 유지하며 새 이미지로 교체 |
| 프록시 IP | 같은 실제 IP의 요청은 어느 인스턴스에 닿아도 같은 Redis 요청 제한 카운터를 공유 |
| Flyway 동시 시작 | 두 인스턴스 시작 중 마이그레이션이 한 번만 적용되고 앱이 정상 기동 |

## 정리와 비용 통제

검증 종료 즉시 다음 순서로 정리한다.

```bash
terraform -chdir=infrastructure/envs/lab state list
terraform -chdir=infrastructure/envs/lab destroy \
  -var='app_image_tag=<ECR_IMAGE_TAG>'
aws resourcegroupstaggingapi get-resources \
  --tag-filters Key=Environment,Values=lab \
  --query 'ResourceTagMappingList[].ResourceARN' \
  --no-cli-pager \
  --profile botem-terraform
```

RDS는 삭제 후에도 수동 스냅샷을 만들지 않도록 설정돼 있다. 비용은 ALB, EC2 두 대, RDS, Valkey, 퍼블릭 IPv4에서 발생하므로 lab을 상시 유지하지 않는다. 실제 생성 전에는 Terraform plan의 추가·변경·삭제 수와 AWS Pricing Calculator 예상 비용을 함께 검토한다.
