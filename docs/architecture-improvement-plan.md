# 아키텍처 고도화 실행 계획

BOTEM 백엔드의 백업·복구, 파일 보안, DB 성능, 이벤트 전달 신뢰성, 인프라 코드화, 수평 확장과 가용성을 단계별로 구현하고 검증하는 계획이다.

- 작성일: 2026-12-01 (기준 커밋 `6729a43`, develop)
- 목적: **실제 서비스 개선 + 백엔드·인프라 기술 학습과 검증.** 현재 서비스 규모에 비해 큰 기술도 직접 구현하고 측정한다.
  다만 학습·검증 목적의 기술을 운영 필수 기술처럼 쓰지 않는다. 각 기술마다 "상시 적용 필요성"을 따로 판단해 적는다.
- 표기
  - **[저장소 확인]**: 코드·설정에서 직접 확인한 사실
  - **[운영 확인 필요]**: 저장소에 없어 AWS 읽기 전용 명령어로 확인해야 하는 사실. 추측으로 채우지 않는다
  - **[추정]**: 공개 요금표(서울 리전, 온디맨드) 기준 대략값. 리소스를 만들기 전에 AWS 요금 계산기로 다시 확인한다
  - **[측정 후 기입]**: 실제로 측정하기 전에는 수치를 쓰지 않는 자리
  - **🔒 승인 필요**: 운영 리소스 변경, `terraform apply`·`destroy`, 과금 리소스 생성. 실행 전에 요청서를 보내고 승인을 받는다

---

## 0. 요약

| # | 기술 | 적용 환경 | 상시 적용 판단(현재 기준) | 추가 비용 [추정] |
|---|---|---|---|---|
| 1 | RDS 백업·복구 체계 | 운영 | **필요** | 스냅샷 저장 소액, 리허설 시 임시 인스턴스 시간당 |
| 2 | CloudFront + OAC + Signed URL | 운영 | **필요**(비공개 파일 보호). CloudFront 자체는 선택 | 프리 티어 안이면 0원 |
| 3 | 부하 테스트 기반 DB 쿼리 최적화 | 운영 | **필요** | 0원 |
| 4 | Transactional Outbox + SQS + DLQ | 운영(SQS는 학습 목적) | Outbox는 유용, **SQS는 현재 규모에서 불필요** | 프리 티어 안이면 0원 |
| 5 | Terraform IaC | 운영(import) + 확장 테스트 | 운영 재현성 측면에서 유용, 필수는 아님 | State 버킷 소액 |
| 6 | ALB + ASG + ACM 수평 확장 | **확장 테스트 환경만** | 현재 규모에서 **불필요** | 테스트 시간만큼 과금 |
| 7 | ElastiCache Redis 분리 | **확장 테스트 환경만** | 현재 규모에서 **불필요** | 테스트 시간만큼 과금 |
| 8 | RDS Multi-AZ + Read Replica | **확장 테스트 환경만** | 현재 규모에서 **불필요** | 테스트 시간만큼 과금 |
| 9 | 기존 vs 개선 구조 부하 테스트 비교 | 확장 테스트 환경 | — | 6~8 비용에 포함 + 부하 발생기 |
| 10 | 장애 상황 가용성·복구 테스트 | 확장 테스트 환경 (+1의 복구 리허설) | — | 6~8 비용에 포함 |

---

## 1. 공통 원칙

### 1.1 환경 분리

| 환경 | 구성 | 수명 | 데이터 |
|---|---|---|---|
| **prod** (운영) | 지금 구조 유지: EC2 1대 + Nginx Blue/Green + Redis 컨테이너 + RDS 단일 인스턴스. 여기에 1~4의 운영 개선만 더한다 | 상시 | 실제 데이터 |
| **lab** (확장 테스트) | 별도 VPC, 2개 AZ. ALB + ASG + ElastiCache + RDS Multi-AZ + Read Replica | **테스트할 때만 만들고 끝나면 제거** | `loadtest/seed.sql` 합성 데이터만. **운영 스냅샷을 복원해 쓰지 않는다** (개인정보) |

- 두 환경은 Terraform State, VPC, IAM Role, S3 버킷, SQS 큐, 시크릿을 모두 따로 쓴다. lab이 운영 리소스에 쓸 수 있는 권한은 없다.
- lab이 운영과 공유하는 것은 **ECR 이미지 읽기(pull)** 하나다. 같은 이미지를 띄워야 비교가 공정하다.
- 모든 리소스에 `Project=botem`, `Environment=prod|lab`, `ManagedBy=terraform` 태그를 붙인다. 비용을 환경별로 나눠 보기 위해서다.
- lab 비용 안전장치: AWS Budgets 월 예산 알림(예산 2개까지 무료)을 lab 태그 기준으로 둔다 🔒. 테스트가 끝나면
  - 태그로 Budgets를 거르려면 `Environment` 태그를 **비용 할당 태그로 먼저 활성화**해야 한다 🔒. 활성화는 태그가 붙은 리소스가 한 번 생긴 뒤에 할 수 있고, 반영까지 최대 24시간 걸린다. 그래서 State 버킷(Phase 5a)에 태그를 붙여 만든 직후 활성화하고, `aws ce list-cost-allocation-tags --tag-keys Environment`에서 `Active`인지 확인한 뒤 lab을 만든다.
  - 테스트가 끝나면 `terraform destroy` 후 `aws resourcegroupstaggingapi get-resources --tag-filters Key=Environment,Values=lab`로 남은 리소스가 없는지 확인한다.

### 1.2 승인 절차

다음은 실행 전에 아래 형식으로 요청하고, 승인 후에만 진행한다.

- 운영 리소스 변경(버킷 정책, RDS 설정, IAM, DNS 등)
- 모든 `terraform apply`·`destroy` (lab 포함)
- 과금이 생기는 리소스 생성

```text
[승인 요청] <Phase> <작업명>
- 대상 환경: prod | lab
- 실행 내용: <명령어 또는 plan 요약 — 추가 n / 변경 n / 삭제 n>
- 생성·변경 리소스: <목록>
- 예상 비용: <시간당·총액, 추정 근거>
- 예상 소요 시간: <생성 ~ 제거까지>
- 되돌리는 방법: <롤백 절차>
```

- AWS 명령은 사용자가 직접 실행하고 결과를 전달한다. 저는 읽기 전용 명령어와 실행 절차, Terraform 코드만 작성한다.
- 운영 DB에는 복구 테스트를 하지 않고 기존 데이터를 지우지 않는다. 복구 리허설은 **스냅샷을 새 임시 인스턴스로 복원**해서만 한다.
- 시크릿(DB 비밀번호, CloudFront 개인 키, JWT 키 등)은 Git에 넣지 않는다. 운영은 GitHub Secrets → `.env`, lab은 SSM Parameter Store(SecureString)로 넣는다.

### 1.3 기술별 기록 양식

기술마다 `docs/architecture/NN-<이름>.md` 한 개를 두고 아래 11개 항목을 모두 채운다. 이 계획 문서에는 항목별 초안을 적고, 구현과 측정이 끝나면 각 문서로 옮겨 실측값을 넣는다.

1. 기존 구조의 한계
2. 기술 도입 목적
3. 고려한 대안
4. 기술 선택의 근거
5. 구현 및 설정 방법
6. 발생 가능한 장애 시나리오
7. 장애 대응 및 복구 방법
8. 도입 전후 성능 비교 — **측정값만 쓴다.** 측정하지 않았으면 "측정하지 않음"과 이유를 쓴다
9. 운영 비용 비교 — 추정과 실제 청구액(Cost Explorer)을 구분해 쓴다
10. 기술적 트레이드오프
11. 실제 서비스에 상시 적용할 필요가 있는지에 대한 판단

---

## 2. 현재 구조 분석

### 2.1 확인한 구성 [저장소 확인]

| 영역 | 현재 구성 | 근거 |
|---|---|---|
| 런타임 | Kotlin 2.3, Spring Boot 4.1, JDK 21, 단일 Docker 이미지 | `build.gradle.kts`, `Dockerfile` |
| 서버 | EC2 1대(`deploy/README.md`에 t3.micro 언급), Nginx(Certbot) + Blue(8081)/Green(8082) | `deploy/deploy.sh`, `deploy/nginx.conf` |
| DB | RDS MySQL 8.4, Flyway V1~V40, `ddl-auto: validate`, HikariCP 기본 풀 | `application-prod.yaml`, `db/migration` |
| Redis | 같은 EC2의 컨테이너(96MB, 디스크 저장 없음). 용도는 **사용자 상태 캐시(`UserStatusCache`)와 요청 제한(`RateLimitCounter`)** 두 가지. 200ms 타임아웃 후 우회 | `deploy.sh`, `global/ratelimit` |
| 파일 | S3 Presigned PUT 업로드, DB에 **공개 S3 전체 URL** 저장 | `S3Properties.publicBaseUrl` |
| 배포 | develop 병합 → GitHub Actions(OIDC) → ECR → 배포 중에만 SSH 허용 → Blue/Green 전환 | `.github/workflows/deploy.yml` |
| 관측 | Grafana Alloy → Grafana Cloud, Sentry, Discord 알림 | `deploy/monitoring` |
| 테스트 | 기본 H2, `redis`·`migration`·`erd` 태그는 Testcontainers, Kover 90% | `build.gradle.kts`, `ci.yml` |
| AWS SDK | `software.amazon.awssdk:s3`만 사용 | `build.gradle.kts` |

### 2.2 S3 파일 사용 현황 [저장소 확인]

| 용도 | 키 경로 | 이번 계획의 접근 정책 |
|---|---|---|
| 프로필 이미지 | `profile/{userId}/{uuid}.{ext}` | **공개** |
| 롤링페이퍼 사진·음성 | `rolling-paper/{fundingId}/{type}/{uuid}.{ext}` | **비공개** |
| 선물 인증 사진 | `gift-verification/{userId}/{verificationId}/{uuid}.{ext}` | **비공개** |

- 상품 이미지는 업로드 코드가 없지만, 일부는 같은 버킷의 `product/` 경로에 있다(FE 확인, 2026-12-01). 공개 유지 대상이라 S3 공개 읽기를 그대로 둔다.
- 브라우저가 공개 S3 URL로 직접 받으므로 버킷(또는 경로)이 공개 읽기일 가능성이 높다 [운영 확인 필요]. 그렇다면 비공개 대상 파일도 URL만 알면 누구나 볼 수 있다.

### 2.3 비동기 처리 현황 [저장소 확인]

- `@Scheduled` 없음. 시간 기반 상태는 조회 시점의 `now`로 계산한다.
- 이벤트는 `UserWithdrawnEvent` 1종. 친구 삭제는 같은 트랜잭션(동기), 프로필 이미지 S3 삭제는 커밋 후 `@Async`.
- 실행기(`postProcessingTaskExecutor`)가 포화되면 작업을 버리고 로그만 남긴다. 커밋 직후 서버 종료·S3 실패 시 재시도가 없다. **현재 유실 가능 지점은 이 하나다.**
- 펀딩·보탬·감사 카드에는 후속 비동기 작업이 없고, 알림(#160)은 미구현이다.

### 2.4 부하 테스트 결과 [저장소 확인: `loadtest/README.md`]

- 환경: 로컬(Apple M3 Pro, Docker MySQL). **운영 수치가 아니다.**
- 혼합 부하에서 약 1,300~1,450 req/s에서 처리량이 멈춘다. 병목은 MySQL CPU와 HikariCP 커넥션 대기.
- 실행 문장의 53%가 트랜잭션 제어 문장(`SET autocommit`, `SET SESSION TRANSACTION`, `COMMIT`).
- 보태기 지연의 원인은 비회원 비밀번호 BCrypt(CPU). 보관함 조회 전체 스캔(#276)이 남아 있다.

### 2.5 운영 환경 확인 명령어 [운영 확인 필요]

아래는 모두 **읽기 전용**이다. 실행 결과를 전달해 주시면 계획의 빈칸을 채운다. 계정 ID, ARN 같은 값은 문서에 넣지 않고 변수로 둔다.

```bash
# EC2: 인스턴스 타입, AZ, IAM Role, VPC·서브넷
aws ec2 describe-instances --filters "Name=instance-state-name,Values=running" \
  --query 'Reservations[].Instances[].[InstanceId,InstanceType,Placement.AvailabilityZone,IamInstanceProfile.Arn,VpcId,SubnetId,SecurityGroups[].GroupId]' --output table

# EC2 Role 권한
aws iam list-attached-role-policies --role-name <EC2_ROLE>
aws iam list-role-policies --role-name <EC2_ROLE>

# RDS: 클래스, Multi-AZ, 백업, 암호화, 삭제 방지, 파라미터 그룹
aws rds describe-db-instances --db-instance-identifier <DB_ID> \
  --query 'DBInstances[].[DBInstanceClass,EngineVersion,MultiAZ,AllocatedStorage,StorageType,BackupRetentionPeriod,PreferredBackupWindow,StorageEncrypted,DeletionProtection,LatestRestorableTime,AvailabilityZone,DBParameterGroups[].DBParameterGroupName,DBSubnetGroup.Subnets[].SubnetAvailabilityZone.Name]' --output json
aws rds describe-db-snapshots --db-instance-identifier <DB_ID> --query 'DBSnapshots[].[DBSnapshotIdentifier,SnapshotType,SnapshotCreateTime,AllocatedStorage]' --output table

# S3: 공개 설정, 정책, CORS, 버전 관리, 수명 주기
aws s3api get-public-access-block --bucket <BUCKET>
aws s3api get-bucket-policy --bucket <BUCKET>
aws s3api get-bucket-cors --bucket <BUCKET>
aws s3api get-bucket-versioning --bucket <BUCKET>
aws s3api get-bucket-lifecycle-configuration --bucket <BUCKET>

# 네트워크
aws ec2 describe-vpcs --query 'Vpcs[].[VpcId,CidrBlock,IsDefault]' --output table
aws ec2 describe-subnets --query 'Subnets[].[SubnetId,VpcId,AvailabilityZone,CidrBlock,MapPublicIpOnLaunch]' --output table
aws ec2 describe-security-groups --group-ids <SG_ID>

# ECR, GitHub OIDC
aws ecr describe-repositories --query 'repositories[].[repositoryName,imageTagMutability]' --output table
aws ecr get-lifecycle-policy --repository-name <REPO>
aws iam list-open-id-connect-providers

# DNS: Route 53 사용 여부
aws route53 list-hosted-zones --query 'HostedZones[].[Name,Id]' --output table

# 최근 한 달 비용(서비스별) — 비용 비교의 기준값
aws ce get-cost-and-usage --time-period Start=2026-11-01,End=2026-12-01 \
  --granularity MONTHLY --metrics UnblendedCost --group-by Type=DIMENSION,Key=SERVICE
```

- DNS가 Route 53이 아니면 ACM 검증 레코드와 `files.botem.me`, `lab.botem.me` 레코드를 어디서 추가할지 따로 정해야 한다.
- 운영 트래픽 규모(요청 수·최대 동시 접속)는 Grafana Cloud에서 확인해 주시면 9번 테스트의 부하 수준을 정할 때 쓴다.

---

## 3. 단계별 구현 계획

### Phase 1. RDS 백업·복구 체계 (prod)

**1) 기존 구조의 한계**
- 백업 보존 기간, 삭제 방지, 암호화 여부가 저장소에 없다 [운영 확인 필요].
- 배포 전 스냅샷이 없다. 잘못된 마이그레이션은 PITR 말고 되돌릴 수단이 없고, `deploy/README.md`에도 "Flyway로 바뀐 스키마는 되돌아가지 않는다"고만 적혀 있다.
- 복구를 연습한 적이 없어 실제 복구 시간을 모른다.

**2) 도입 목적**
- 금액 데이터(보탬·입금 확인) 손실을 목표 RPO 안으로 묶고, 복구 절차를 누구나 따라 할 수 있게 만든다.
- 목표: **RPO 5분, RTO 1시간.** RDS 자동 백업의 트랜잭션 로그가 약 5분 간격으로 올라가 PITR 최신 시점이 보통 현재보다 5분 안쪽이라는 점에 근거한다. RTO는 리허설로 실측한 뒤 조정한다.

**3) 고려한 대안**

| 대안 | 내용 |
|---|---|
| A. RDS 자동 백업 + PITR + 배포 전 수동 스냅샷 | RDS 기본 기능만 사용 |
| B. AWS Backup | 백업 계획·보존·교차 리전 복사를 정책으로 관리 |
| C. `mysqldump` → S3 | 논리 백업. 엔진 버전과 무관하게 이식 가능 |
| D. 교차 리전 스냅샷 복사 | 리전 장애 대비 |

**4) 선택 근거**
- A를 기본으로 한다. 추가 서비스 없이 RPO 5분을 만족하고, 배포 전 스냅샷으로 마이그레이션 사고를 되돌릴 수 있다.
- B는 리소스가 RDS 하나라 정책 관리 이점이 작다. C는 복원 시간이 길고 일관성 확보(`--single-transaction`) 외 이점이 없다. D는 리전 장애까지 대비할 규모가 아니므로 문서에 선택지로만 남긴다.

**5) 구현 및 설정**
1. 설정 점검: 보존 기간(제안 7일), 백업 창, 삭제 방지 on, 스토리지 암호화, 삭제 시 최종 스냅샷. 바꿔야 할 항목은 목록으로 정리해 🔒 승인 후 적용한다.
   - 암호화되지 않은 인스턴스는 설정 변경으로 암호화할 수 없다(스냅샷 복사 → 암호화 복원 → 전환 필요). 해당되면 별도 이슈로 분리한다.
2. 배포 전 스냅샷: `deploy.yml`에서 `src/main/resources/db/migration`이 바뀐 배포일 때만 `aws rds create-db-snapshot` → `wait db-snapshot-available` → 배포.
   - 배포 Role에 대상 DB와 `botem-predeploy-*` 스냅샷에만 `rds:CreateDBSnapshot`, `rds:DescribeDBSnapshots`, `rds:AddTagsToResource`, `rds:DeleteDBSnapshot` 허용 🔒
   - 수동 스냅샷은 자동 만료되지 않아 최근 5개만 남기고 지운다.
3. 복구 런북 `docs/runbook/db-recovery.md`: PITR 복원 → 검증 쿼리 → `DB_URL` 교체(Secrets 수정 → 재배포) → 이전 인스턴스 보존 후 정리. Flyway 실패 시 판단 기준(실패 행 처리, 부분 DDL 정리, 스냅샷 복원).
4. 검증 쿼리 `docs/runbook/db-verify.sql`: 테이블별 행 수, 펀딩별 확정 금액 합계, 최근 보탬·입금 확인 시각.

**6) 장애 시나리오**
- 잘못된 마이그레이션으로 데이터가 바뀜 / 운영자 실수로 행 삭제 / 인스턴스·스토리지 장애 / 배포 전 스냅샷 단계 실패로 배포 중단.

**7) 대응 및 복구**
- 데이터 손상: 손상 직전 시각으로 PITR → 새 인스턴스에서 검증 → 필요한 행만 옮기거나 전체 전환.
- 마이그레이션 사고: **스냅샷 이후에도 기존 서버가 보탬·입금 확인을 계속 기록한다.** 스냅샷 복원본으로 그냥 전환하면 그 기록이 사라지므로 아래 순서를 따른다.
  1. 우선 순위는 **수정 마이그레이션(fix-forward)** 이다. 기존 DB를 그대로 두고 새 마이그레이션으로 고친다. 데이터가 실제로 손상된 경우에만 복원으로 넘어간다.
  2. 복원이 필요하면 먼저 쓰기를 멈춘다(Nginx 점검 응답 또는 앱 중지). 멈춘 시각을 T_stop으로 기록한다.
  3. 스냅샷(시각 T_snap)을 새 인스턴스로 복원한다. 손상 시각을 알면 그 직전으로 PITR한다.
  4. 기존 DB에서 T_snap ~ T_stop 사이에 생기거나 바뀐 행을 뽑는다. 대상은 금액·상태 테이블(보탬, 입금 확인, 펀딩 상태, 선물 인증 등)이다. 테이블별 `created_at`·`updated_at` 유무는 런북 작성 때 확인하고, 없는 테이블은 기본 키 범위로 비교한다.
  5. 뽑은 행이 손상과 무관한지 확인하고 복원본에 반영한다. 반영 전후로 검증 쿼리(펀딩별 확정 금액 합계 등)를 대조한다.
  6. `DB_URL`을 복원본으로 바꾸고 이전 이미지로 재배포한 뒤 쓰기를 다시 연다. 기존 DB는 정리하지 않고 보존한다.
- 스냅샷 단계 실패: 배포를 멈춘다(스냅샷 없이 마이그레이션하지 않는다). 수동 스냅샷 후 재실행.

**8) 성능 비교**: 해당 없음. 대신 **복구 리허설 소요 시간과 실제 RPO**를 측정한다 🔒. 방법: 운영 스냅샷 → 임시 인스턴스 복원(운영과 다른 이름·보안 그룹, 외부 접근 없음) → 로컬 앱 연결 → 검증 쿼리 → 소요 시간 기록 → 즉시 삭제. [측정 후 기입]

**9) 비용** [추정]: 자동 백업은 DB 크기까지 무료. 수동 스냅샷은 GB·월 단위 소액. 리허설 임시 인스턴스는 운영과 같은 클래스 기준 1~2시간분.

**10) 트레이드오프**: 마이그레이션 배포가 스냅샷 대기만큼 느려진다(크기에 따라 수 분). 스냅샷 보관 수만큼 저장 비용이 는다.

**11) 상시 적용 판단**: **필요.** 비용이 거의 없고 금액 데이터를 다룬다.

---

### Phase 2. CloudFront + OAC + Signed URL (prod)

**1) 기존 구조의 한계**
- 롤링페이퍼 사진·음성과 선물 인증 사진에 접근 통제가 없다(2.2).
- DB에 S3 호스트가 박힌 전체 URL을 저장해 전송 경로를 바꾸기 어렵다.
- 파일을 S3에서 직접 받아 엣지 캐시를 쓰지 못한다.

**2) 도입 목적**: 비공개 파일은 권한이 확인된 사용자에게만 짧게 열고, 공개 파일은 엣지 캐시로 전송한다.

**3) 고려한 대안**

| 대안 | 내용 |
|---|---|
| A. S3 Presigned GET URL만 사용 | CloudFront 없이 비공개 파일 보호 가능 |
| B. CloudFront + OAC, 비공개는 Signed URL | 이번 선택 |
| C. CloudFront + Signed Cookie | 화면당 서명 1회 |
| D. 앱 서버가 파일을 중계(프록시) | 권한 확인은 쉽지만 서버 부하·전송 비용 증가 |

**4) 선택 근거**
- **보안 문제만 보면 A로 충분하다.** 이 점을 기록에 남긴다.
- B를 고른 이유는 학습 목적(OAC, 키 그룹, 캐시 정책)과, 공개 파일의 엣지 캐시·전송 경로 일원화다. 버킷 공개 읽기를 완전히 막고 읽기 경로를 CloudFront 하나로 모을 수 있다.
- C는 쿠키 도메인(`botem.me` 하위 도메인)과 CORS 자격 증명 설정이 FE와 얽힌다. 응답 필드 단위로 바꿀 수 있는 Signed URL로 시작한다.
- D는 DB가 병목인 서버에 파일 전송까지 얹는다.

**5) 구현 및 설정**
- 인프라(Terraform으로 생성, 🔒): CloudFront 배포, OAC, 키 그룹·공개 키, 캐시 정책, `files.botem.me` 대체 도메인 + ACM 인증서(us-east-1), S3 버킷 정책(CloudFront만 읽기).
- 경로별 동작: `profile/*`는 공개·긴 TTL, `rolling-paper/*`·`gift-verification/*`는 `TrustedKeyGroups` 필수.
- 앱
  - `FileUrlResolver`: 저장된 URL이 `publicBaseUrl`로 시작하면 키를 뽑아, 공개 경로는 CloudFront URL로, 비공개 경로는 Signed URL(만료 1시간, FE와 확인)로 바꾼다. **DB는 바꾸지 않는다.**
  - 서명은 권한 검사를 통과한 응답에서만 만든다(기존 메시지·인증 조회 권한 로직 재사용).
  - 설정 `file-delivery.mode`로 전송 방식을 고른다.
    - `s3`: 지금 방식(공개 S3 URL). **버킷 공개 차단 전에만** 쓴다.
    - `presigned`: 모든 파일을 S3 Presigned GET으로 내려준다. 비공개 경로는 권한 확인 후에만 발급한다. 공개 차단 후 롤백 경로다.
    - `cloudfront`: 공개 경로는 CloudFront URL, 비공개 경로는 Signed URL.
  - 서명은 AWS SDK `cloudfront` 모듈의 `CloudFrontUtilities`를 쓴다(의존성 1개 추가). 개인 키는 Secrets → `.env`.
- 업로드는 지금처럼 Presigned PUT. OAC는 읽기 경로만 바꾼다.
- 적용 순서: CloudFront 생성 → 앱 배포(`cloudfront` 모드) → 실제 화면 확인 → **마지막에** 버킷 공개 읽기 차단 🔒.

**6) 장애 시나리오**
- 버킷 공개 차단을 앱 전환보다 먼저 해서 기존 이미지가 모두 깨짐.
- 서명 키 불일치·교체 실수로 비공개 파일 전부 403.
- Signed URL 만료가 짧아 오래 열어 둔 화면에서 음성 재생 실패.
- CORS 정책 누락으로 FE의 음성·캔버스 사용 실패.

**7) 대응 및 복구**
- 공개 차단 **전**에 문제가 생기면: 모드를 `s3`로 바꿔 재배포한다. 버킷 정책은 아직 바꾸지 않았으므로 되돌릴 것이 없다.
- 공개 차단 **후**에 문제가 생기면: 모드를 `presigned`로 바꿔 재배포한다. **변경 전 공개 정책은 복원하지 않는다.** 복원하면 롤링페이퍼·선물 인증 파일이 다시 공개되기 때문이다. 변경 전 정책 백업은 기록용으로만 둔다.
- `presigned` 모드도 동작하지 않는 상황(S3 서명 자체 장애 등)이면, 공개 정책을 되살리지 않고 비공개 파일 응답 필드를 일시적으로 비워 내려준다(파일 열람만 일시 중단). 프로필은 기본 이미지로 표시된다.
- 키 교체: 키 그룹에 새 키 추가 → 앱 키 ID 교체 → 이전 키 제거 순서로 겹치게 바꾼다.

**8) 성능 비교** [측정 후 기입]
- 같은 공개 파일을 S3 직접 / CloudFront(캐시 미적중·적중)로 각 100회 요청해 TTFB·전체 시간 p50/p95 비교(`curl -w`). 측정 위치(한국 가정망 등)를 함께 적는다.
- 보안: 서명 없는 URL, 만료 URL, 다른 경로용 서명, S3 직접 URL이 모두 403인지.

**9) 비용** [추정]: CloudFront 상시 프리 티어(월 1TB, 1천만 요청) 안이면 0원. S3 → CloudFront 전송은 무료. ACM 공개 인증서 무료.

**10) 트레이드오프**: 응답마다 서명 연산이 생긴다. URL이 매번 달라져 브라우저 캐시 효율이 떨어진다. 설정과 키 관리가 늘어난다.

**11) 상시 적용 판단**: **비공개 파일 보호는 필요.** CloudFront는 학습 목적이 크고, 보안만 원하면 A(Presigned GET)로 대체할 수 있다고 기록한다.

---

### Phase 3. 부하 테스트 기반 DB 쿼리 최적화 (prod)

**1) 기존 구조의 한계**: 2.4 참고. 실행 문장의 절반이 트랜잭션 제어 문장이고, DB CPU와 커넥션 대기가 한계를 정한다.

**2) 도입 목적**: 같은 하드웨어에서 DB 문장 수와 CPU를 줄여 처리 한계를 올린다. 이후 확장 비교(Phase 9)의 기준선을 개선된 코드로 맞춘다.

**3) 고려한 대안**: DB 인스턴스 클래스 상향(비용 증가), 조회 결과 캐시(정합성 관리 비용), 읽기 전용 복제본(Phase 8), **문장 수 줄이기·인덱스 보완**(이번 선택).

**4) 선택 근거**: 비용 없이 측정된 병목을 바로 겨냥한다. 다른 대안은 원인을 그대로 두고 자원을 더 쓴다.

**5) 구현 및 설정** (각 항목을 하나씩 적용하고 그때마다 측정)
1. `spring.datasource.hikari.auto-commit=false` + `spring.jpa.properties.hibernate.connection.provider_disables_autocommit=true`
2. JDBC URL에 `useLocalSessionState=true` (읽기 전용 트랜잭션의 `SET SESSION TRANSACTION` 반복 제거)
3. 보관함 조회 전체 스캔(#276) 인덱스 보완 — `loadtest/explain.sql`로 전후 실행계획 확인
4. HikariCP 풀 크기는 측정 결과를 보고 판단(임의로 늘리지 않는다)
- BCrypt 비용 계수는 보안 정책이라 이번 범위에서 바꾸지 않는다.
- auto-commit을 끄면 트랜잭션 밖 쿼리가 커밋되지 않는 문제가 생길 수 있어, 트랜잭션 없이 쓰는 경로가 있는지 전수 확인한다.

**6) 장애 시나리오**: 트랜잭션 없이 실행되던 쓰기가 커밋되지 않음 / 세션 상태 캐시가 실제 상태와 어긋남 / 새 인덱스로 쓰기 지연 증가·마이그레이션 시간 증가.

**7) 대응 및 복구**: 1·2는 설정 값이라 환경 변수로 되돌리고 재배포. 3은 새 마이그레이션으로 인덱스 제거. 운영 적용 전에 전체 테스트와 `api-baseline.js` 쓰기 시나리오로 회귀 확인.

**8) 성능 비교** [측정 후 기입]: 기존과 같은 로컬 환경·시드·시나리오(`user-flow.js`, `api-baseline.js`)로 항목별 전후 비교. 지표는 처리 한계 req/s, p95, 실패율, `performance_schema` 문장 수·종류, MySQL CPU. 이후 lab 기준선(Phase 9)에서 한 번 더 측정.

**9) 비용**: 0원.

**10) 트레이드오프**: 트랜잭션 경계가 더 엄격해진다(트랜잭션 밖 쓰기 불가). 드라이버 세션 상태 캐시에 의존한다.

**11) 상시 적용 판단**: **필요.** 측정으로 효과가 확인되면 그대로 운영에 둔다.

---

### Phase 4. Transactional Outbox + SQS + DLQ (prod, SQS는 학습 목적)

**1) 기존 구조의 한계**: 탈퇴 후 프로필 이미지 S3 삭제가 `@Async`로 실행돼 서버 종료·실행기 포화·S3 실패 시 유실되고 재시도가 없다(2.3).

**2) 도입 목적**
- 비즈니스 변경과 이벤트 기록을 한 트랜잭션에 묶어 유실을 없앤다(Outbox).
- 메시지 큐의 At-least-once 전달, 멱등 처리, 재시도, DLQ를 직접 구현하고 장애 상황에서 검증한다(SQS).
- **이벤트 대상은 탈퇴 S3 정리 하나다.** 기획에 없는 이벤트(알림 등)를 만들지 않는다. 알림(#160)이 확정되면 같은 구조에 이벤트 타입만 추가한다.

**3) 고려한 대안**

| 대안 | 장점 | 단점 |
|---|---|---|
| A. 현재 `@Async` 유지 | 변경 없음 | 유실·재시도 없음 |
| B. Outbox + DB 폴링 워커 | 새 인프라 없음 | 큐 기능(DLQ, 가시성 타임아웃)을 직접 구현 |
| **C. Outbox + SQS Standard + DLQ** | 전달 보장·재시도·DLQ를 큐가 제공, 적체 지표 | 운영 요소 증가, 현재 규모에서 과함 |
| D. CDC(Debezium) | 폴링 없음 | Kafka Connect 등 무거운 운영 |
| E. SNS + SQS 팬아웃 / EventBridge | 다중 소비자 확장 | 소비자가 하나라 이점 없음 |
| F. Kafka(MSK) | 순서·재처리 강함 | 비용·운영 부담 매우 큼 |

**4) 선택 근거**: 학습 목적(큐, DLQ, 멱등성)을 만족하는 가장 작은 관리형 구성이 C다. 순서가 필요 없는 정리 작업이라 FIFO 대신 Standard를 쓰고, 중복은 멱등 처리로 해결한다. 현재 규모에서는 B로 충분하다는 판단을 11)에 남긴다.

**5) 구현 및 설정**
- **`outbox_events`** (Flyway V41): `id`, `event_id`(UUID, 유니크), `event_type`, `aggregate_id`, `payload`(JSON, 식별자만), `status`(PENDING·PUBLISHED·COMPLETED·FAILED), `attempt_count`, `next_attempt_at`, `last_error`(잘라서), `created_at`, `published_at`. 인덱스 `(status, next_attempt_at)`.
- **저장**: 탈퇴 트랜잭션 안에서 Outbox 행을 함께 저장한다. 기존 `@Async` 리스너는 제거한다.
- **발행기(Relay)**: `@Scheduled` 5초, `SELECT … FOR UPDATE SKIP LOCKED`로 50건씩 가져와 **10건씩 나눠** SQS `SendMessageBatch`로 보낸다(요청당 최대 10건). 응답의 `Successful` 항목에 해당하는 행만 PUBLISHED로 바꾸고, `Failed` 항목은 PENDING으로 두고 재시도한다. 실패 시 지수 백오프, 최대 시도 초과 시 FAILED + Discord 알림. Blue/Green 겹침·다중 인스턴스에서도 SKIP LOCKED로 중복 발행을 줄인다.
- **소비자**: 같은 앱 안의 long polling(20초) 루프. AWS SDK v2 `sqs` 모듈을 직접 사용한다(Spring Cloud AWS의 Boot 4 지원이 확인되지 않아 의존성을 늘리지 않는다).
  - 처리 성공 시에만 `DeleteMessage`. 실패하면 삭제하지 않아 가시성 타임아웃 후 다시 받는다.
  - **처리 완료 기록과 멱등성**: 처리에 성공하면 같은 DB의 Outbox 행을 COMPLETED로 바꾼 뒤 메시지를 삭제한다. 받은 메시지의 `event_id` 행이 이미 COMPLETED면 처리하지 않고 삭제만 한다. 소비자와 발행자가 같은 앱·같은 DB라 별도 처리 기록 테이블을 두지 않는다. S3 prefix 삭제 자체도 여러 번 실행해도 결과가 같다.
  - **미완료 재발행**: PUBLISHED가 된 지 1시간이 지나도 COMPLETED가 아닌 행은 발행기가 다시 보낸다. 큐에서 만료됐거나 잃어버린 메시지도 이 경로로 복구된다. 중복은 위 멱등 처리로 거른다.
- **SQS 설정**: Standard Queue, **메인 큐 보존 기간 14일(최대값, 기본 4일을 쓰지 않는다)**, 가시성 타임아웃 = 처리 최대 시간 × 6, `maxReceiveCount` 5 → DLQ, DLQ 보존 14일, SSE 암호화. DLQ 재처리는 수동 redrive.
- **IAM**: 앱 Role에 해당 큐 ARN의 `SendMessage`, `ReceiveMessage`, `DeleteMessage`, `GetQueueAttributes`, `ChangeMessageVisibility`만 🔒
- **설정 플래그** `outbox.publisher = sqs | none`. 큐 장애 시 Outbox에 쌓이기만 하고 유실되지 않는다.
- **보존**: **COMPLETED 행만** 14일 뒤 삭제한다(SQS 보존 기간 이상). PENDING·PUBLISHED·FAILED 행은 자동 삭제하지 않는다. 소비가 확인되기 전에는 재발행 근거가 남아 있어야 하기 때문이다.

**6) 장애 시나리오**
- 탈퇴 트랜잭션 롤백 → 이벤트가 생기면 안 됨
- 커밋 후 발행 전 서버 종료 → PENDING으로 남음
- SQS 발행 성공 후 DB 갱신 실패 → 같은 메시지 재발행(중복)
- 소비자 처리 중 종료 → 가시성 타임아웃 후 재전달
- S3 계속 실패(독성 메시지) → DLQ 이동
- SQS·IAM 장애 → 발행 실패 누적

**7) 대응 및 복구**: 중복은 Outbox COMPLETED 확인으로 거른다. 소비자가 오래 멈춰 메시지가 만료돼도 PUBLISHED 행이 남아 있어 재발행된다. PENDING·PUBLISHED 장기 체류·FAILED 적체는 Grafana 알림으로 확인하고, 원인 해결 후 FAILED를 PENDING으로 되돌리는 관리 절차(SQL)를 런북에 둔다. DLQ는 원인 확인 후 `start-message-move-task`로 원래 큐에 되돌린다.

**8) 성능 비교** [측정 후 기입]: 이 기술의 목적은 속도가 아니라 신뢰성이다. 지표는 탈퇴 API 응답 시간 전후, 이벤트 생성 → 처리 완료 지연 p95, 장애 주입 시 유실 건수(목표 0), 중복 처리 건수.

**9) 비용** [추정]: SQS 월 100만 요청 프리 티어. 소비자 long polling 1개가 20초마다 요청하면 월 약 13만 건이라 프리 티어 안이다.

**10) 트레이드오프**: 이벤트 하나에 Outbox 테이블, 발행 스케줄러(재발행 포함), 큐, IAM, 모니터링이 생긴다. 처리 결과가 비동기라 즉시 확인할 수 없다. LocalStack 테스트 의존성이 추가된다.

**11) 상시 적용 판단**: **Outbox는 유용, SQS는 현재 규모에서 불필요.** 소비자가 같은 앱이고 이벤트가 하루 몇 건이라 B(DB 폴링)로 충분하다. SQS는 이벤트 종류·소비자가 늘 때 의미가 있다고 기록한다.

---

### Phase 5. Terraform IaC (prod import + lab)

**1) 기존 구조의 한계**: 인프라를 콘솔로 만들어 설정이 코드에 없다. 같은 환경을 다시 만들 수 없고 변경 이력이 없다. lab 환경을 반복해서 만들고 지우려면 코드가 필요하다.

**2) 도입 목적**: 운영 인프라를 코드로 기록하고(변경 없이), lab 환경을 명령 한 번으로 만들고 지운다.

**3) 고려한 대안**: CloudFormation, AWS CDK, Pulumi, 콘솔 + 문서화.

**4) 선택 근거**: 기존 리소스 `import` 블록 지원, `plan`으로 변경 사항을 사전 확인, 참고 자료가 가장 많다. CDK·Pulumi는 범용 언어의 유연함이 있지만 리소스 규모에 비해 계층이 하나 더 생긴다.

**5) 구현 및 설정**

```text
infrastructure/
├── bootstrap/                 # State용 S3 버킷(버전 관리·암호화·공개 차단). 최초 1회 apply
├── modules/                   # 두 환경에서 함께 쓰는 것만 모듈로 뺀다
│   ├── messaging/             # SQS + DLQ
│   └── file-cdn/              # CloudFront + OAC + 키 그룹
├── envs/
│   ├── prod/                  # 기존 리소스 import + Phase 2·4 신규 리소스
│   │   ├── imports.tf         # import 블록
│   │   ├── network.tf / compute.tf / database.tf / storage.tf / github-oidc.tf
│   │   ├── cdn.tf / messaging.tf
│   │   └── variables.tf / outputs.tf / terraform.tfvars.example
│   └── lab/                   # 확장 테스트 환경. 테스트 후 destroy
│       ├── network.tf         # VPC, 2 AZ 퍼블릭·프라이빗 서브넷
│       ├── alb.tf             # ALB, 대상 그룹, ACM, 리스너
│       ├── asg.tf             # Launch Template, ASG, 스케일링 정책
│       ├── database.tf        # RDS Multi-AZ, Read Replica
│       ├── cache.tf           # ElastiCache
│       ├── messaging.tf       # modules/messaging
│       ├── loadgen.tf         # k6 부하 발생기 EC2 (Phase 9)
│       └── variables.tf / outputs.tf / terraform.tfvars.example
└── README.md                  # import 절차, plan 검토, lab 생성·제거 체크리스트
```

- **State**: S3 백엔드, 환경별 키(`prod/terraform.tfstate`, `lab/terraform.tfstate`), 암호화. 잠금은 Terraform 1.10 이상 S3 네이티브 잠금(`use_lockfile`)으로 DynamoDB 없이 한다.
- **prod**: 리소스를 만들지 않고 `import`한다. `plan`이 **추가·변경·삭제 0건**이 될 때까지 코드를 실제 설정에 맞춘다. RDS·S3·ECR에 `prevent_destroy`. DB 비밀번호 등은 `ignore_changes`로 Terraform 밖에 둔다.
- **lab**: `prevent_destroy` 없음, RDS `skip_final_snapshot = true`, `deletion_protection = false`. 시크릿은 SSM Parameter Store에 사용자가 직접 넣고 Terraform은 이름만 참조한다.
- **CI**: PR에서 `terraform fmt -check`, `validate`. `plan`은 읽기 전용 OIDC Role이 따로 필요해 만들지 여부를 정해야 한다(10. 결정 사항).
- `.tfstate`, `*.tfvars`, `.terraform/`은 `.gitignore`에 추가한다.

**6) 장애 시나리오**: import 후 plan에 교체(replace)가 나와 운영 리소스 재생성 / State 손상·동시 수정 / lab destroy가 잘못된 State로 운영을 가리킴 / 콘솔에서 바꾼 설정과 코드가 어긋남(drift).

**7) 대응 및 복구**: prod plan은 결과를 공유하고 승인 후에만 apply 🔒. State 버킷 버전 관리로 이전 State 복구. lab과 prod는 디렉터리·State 키·AWS 태그를 모두 분리하고, lab destroy 전 `terraform state list`로 대상이 lab 리소스뿐인지 확인한다. drift는 정기적으로 `plan`을 돌려 확인한다.

**8) 성능 비교**: 해당 없음. 대신 lab 생성·제거 소요 시간과 `plan` 변경 0건 여부를 기록한다. [측정 후 기입]

**9) 비용** [추정]: State 버킷 거의 0원. Terraform 자체 비용 없음.

**10) 트레이드오프**: 콘솔 수정이 금지되고 모든 변경이 코드·PR을 거친다. import 작업량이 크다. State 관리 책임이 생긴다.

**11) 상시 적용 판단**: 리소스가 적은 지금은 **필수는 아니지만** 재현성과 변경 기록 측면에서 유지할 가치가 있다. lab 환경은 Terraform 없이는 반복 생성이 어렵다.

---

### Phase 6. ALB + Auto Scaling Group + ACM (lab)

**1) 기존 구조의 한계**: EC2 1대가 단일 장애점이다. 인스턴스나 AZ가 죽으면 서비스가 멈춘다. Nginx·Certbot·Blue/Green 스크립트를 직접 관리한다.

**2) 도입 목적**: 여러 AZ에 인스턴스를 두고, 장애 인스턴스를 자동 교체하고, 부하에 따라 인스턴스 수를 조절하는 구조를 구현하고 검증한다.

**3) 고려한 대안**: Nginx 로드 밸런서 1대(그 자체가 단일 장애점), NLB(L4라 경로·헬스 체크·HTTPS 처리 기능 부족), ECS Fargate(배포 구조 전체 변경), Elastic Beanstalk(내부가 감춰져 학습 효과 낮음).

**4) 선택 근거**: 지금 구조(EC2 + Docker 이미지)를 거의 그대로 옮길 수 있다. HTTPS 종료를 ACM이 맡아 Certbot이 필요 없다.

**5) 구현 및 설정**
- 네트워크: 2 AZ. RDS·ElastiCache는 프라이빗 서브넷.
  - 앱은 Alloy로 Grafana Cloud에 지표·로그를 보내야 해서 **인터넷 송신 경로가 필요하다.** VPC 엔드포인트는 AWS 서비스에만 연결되므로 이것만으로는 안 된다.
  - 송신 경로 대안 비교

    | 대안 | 시간당 [추정] | 문제 |
    |---|---|---|
    | AZ마다 NAT Gateway | 약 $0.059 × 2 + 처리 데이터 | 비용이 가장 큼 |
    | NAT Gateway 1개 | 약 $0.059 + 처리 데이터 | NAT가 있는 AZ를 끊으면(F2) 다른 AZ의 송신도 끊겨 결과가 왜곡됨 |
    | **앱 인스턴스를 퍼블릭 서브넷에 두고 퍼블릭 IPv4 부여** | 인스턴스당 약 $0.005 | 인스턴스가 인터넷 주소를 가짐 |

  - **선택: 앱 인스턴스는 퍼블릭 서브넷 + 퍼블릭 IPv4.** 보안 그룹 인바운드는 ALB 보안 그룹에서 오는 8080만 허용하고, SSH는 열지 않는다(접속은 SSM Session Manager). AZ 장애 실험과도 충돌하지 않는다.
  - 운영 권장 구조(프라이빗 서브넷 + NAT)와 다르다는 점을 기록 문서 10) 트레이드오프에 남긴다.
  - S3 Gateway 엔드포인트(무료)만 두고, 인터페이스 엔드포인트는 두지 않는다.
- ALB: HTTPS 443(ACM, `lab.botem.me`) + HTTP→HTTPS 리다이렉트. 대상 그룹 헬스 체크 `/actuator/health`, Deregistration Delay 35초(앱 graceful shutdown 30초보다 길게).
- ASG: Launch Template(Amazon Linux 2023, 운영과 같은 계열 인스턴스 타입), user data로 SSM에서 환경 변수를 받아 ECR 이미지 실행. 최소 2 / 원하는 2 / 최대 4, 대상 추적 정책(CPU 60%), ELB 헬스 체크.
- 배포: ASG Instance Refresh(최소 정상 비율 100%)로 무중단 교체를 검증한다. 운영의 Blue/Green 스크립트는 바꾸지 않는다.
- 앱 변경(운영에 영향 없게 설정으로만)
  - ALB 뒤에서는 `X-Real-IP`가 없으므로 `server.forward-headers-strategy=native` + 신뢰 프록시 범위를 설정한다. **요청 제한이 IP 기준이라 중요하다.**
  - Flyway는 여러 인스턴스가 동시에 시작해도 잠금으로 직렬화되지만, lab에서는 첫 인스턴스만 마이그레이션하도록 `FLYWAY_ENABLED`로 나눌지 측정 후 판단한다.
  - 커넥션 총량: 인스턴스 수 × 풀 크기 ≤ RDS `max_connections` 여유. 최대 4대 기준으로 풀 크기를 정한다.

**6) 장애 시나리오**: 인스턴스 1대 종료 / AZ 1개 장애 / 헬스 체크 실패 반복으로 교체 루프 / 스케일 아웃 중 커넥션 폭증 / 배포 중 진행 요청 끊김 / ACM 검증 레코드 누락.

**7) 대응 및 복구**: ALB가 비정상 대상을 빼고 ASG가 새 인스턴스를 띄운다. 교체 루프는 헬스 체크 유예 기간(grace period)을 앱 시작 시간보다 길게 둔다. 커넥션 폭증은 풀 크기 상한과 최대 인스턴스 수로 막는다.

**8) 성능 비교**: Phase 9에서 측정. [측정 후 기입]

**9) 비용** [추정, 서울]

| 항목 | 시간당 대략 |
|---|---|
| ALB 고정 | 약 $0.0225 + LCU 사용량 |
| EC2 t3.small × 2 | 약 $0.052 |
| 퍼블릭 IPv4 (ALB 2개 + 앱 인스턴스) | 개당 약 $0.005 |
| S3 Gateway 엔드포인트 | 무료 |

ACM 공개 인증서는 무료.

**10) 트레이드오프**: 배포·디버깅·로그 수집이 여러 인스턴스로 흩어진다. 상시 비용이 단일 EC2의 몇 배가 된다. 측정된 병목이 DB면 처리량은 거의 늘지 않는다.

**11) 상시 적용 판단**: **현재 규모에서 불필요.** 가용성 목표(SLA)가 정해지거나 앱 CPU가 병목으로 측정될 때 다시 판단한다.

---

### Phase 7. ElastiCache Redis 분리 (lab)

**1) 기존 구조의 한계**: Redis가 앱과 같은 EC2 컨테이너라 인스턴스 장애 시 함께 죽고, 여러 앱 인스턴스가 공유할 수 없다. 메모리 96MB, 디스크 저장 없음.

**2) 도입 목적**: 다중 인스턴스에서 요청 제한·사용자 상태 캐시를 공유하고, Redis 장애를 앱과 분리한다.

**3) 고려한 대안**: 컨테이너 유지(다중 인스턴스에서 공유 불가), 별도 EC2에 Redis 직접 설치(패치·장애 대응 직접), ElastiCache 노드 기반(Valkey/Redis OSS), ElastiCache Serverless.

**4) 선택 근거**: 노드 기반 ElastiCache는 최소 비용이 예측 가능하고 복제본·자동 장애 조치를 실험할 수 있다. Valkey 엔진이 Redis OSS보다 저렴하다고 공개돼 있어 엔진은 Valkey를 우선 검토한다(앱은 Redis 프로토콜 호환이라 코드 변경 없음). Serverless는 최소 과금 구조를 확인한 뒤 비교만 한다.

**5) 구현 및 설정**: 프라이빗 서브넷, 기본 노드 1 + 복제본 1(다른 AZ), 자동 장애 조치 on, 전송 중 암호화(앱 `spring.data.redis.ssl.enabled` 확인 필요), 보안 그룹은 앱 SG에서만 6379. 앱은 `REDIS_HOST`만 바꾼다.

**6) 장애 시나리오**: 기본 노드 장애 → 복제본 승격까지 쓰기 실패 / 네트워크 지연 / 메모리 가득 참.

**7) 대응 및 복구**: 앱은 이미 200ms 타임아웃 후 우회한다(요청 제한·캐시 없이 동작). 장애 조치는 `test-failover`로 lab에서 실제 소요 시간을 잰다. 메모리는 eviction 정책과 키 TTL 확인.

**8) 성능 비교** [측정 후 기입]: 로컬 컨테이너 대비 Redis 명령 지연 p95, 장애 조치 중 API 오류율·지연, 우회 동작 확인.

**9) 비용** [추정]: 최소 노드(cache.t4g.micro급) 2개 시간당 약 $0.05 내외. 정확한 값은 엔진·노드 확정 후 계산한다.

**10) 트레이드오프**: 네트워크 홉이 하나 늘어 명령 지연이 늘 수 있다. 상시 비용이 생긴다. 지금 Redis에 담긴 데이터(요청 제한 카운터, 상태 캐시)는 잃어도 되는 데이터라 고가용성 이점이 작다.

**11) 상시 적용 판단**: **현재 규모에서 불필요.** 앱 인스턴스가 2대 이상이 되거나 Redis에 잃으면 안 되는 데이터가 생길 때 필요하다.

---

### Phase 8. RDS Multi-AZ + Read Replica (lab)

**1) 기존 구조의 한계**: 단일 AZ RDS가 단일 장애점이다(운영 Multi-AZ 여부는 [운영 확인 필요]). 읽기·쓰기가 한 인스턴스에 몰려 측정된 병목(DB CPU)이 그대로 한계가 된다.

**2) 도입 목적**: AZ 장애 시 자동 장애 조치를 검증하고, 읽기 부하를 복제본으로 나눠 DB CPU 병목을 완화할 수 있는지 측정한다.

**3) 고려한 대안**

| 대안 | 내용 |
|---|---|
| A. Multi-AZ 인스턴스 배포 + 별도 Read Replica | 대기 인스턴스는 읽기 불가, 복제본은 비동기 |
| B. Multi-AZ DB 클러스터 | 읽을 수 있는 대기 2개. 지원 인스턴스 클래스가 제한되고 비용이 큼 |
| C. Aurora MySQL | 공유 스토리지, 빠른 장애 조치. 엔진 이전 필요 |
| D. 인스턴스 클래스 상향 | 가장 단순하지만 가용성은 그대로 |

**4) 선택 근거**: A가 지금 엔진(MySQL 8.4)을 그대로 쓰면서 장애 조치와 읽기 분산을 따로 실험할 수 있다. B·C는 비교 대상으로만 문서에 남긴다.

**5) 구현 및 설정**
- lab RDS: Multi-AZ, 운영과 같은 클래스·엔진 버전·파라미터 [운영 확인 필요], Read Replica 1개(다른 AZ).
- 앱 변경(기본값 off, 운영에 영향 없음)
  - `datasource.replica.enabled=false`가 기본. 켜면 `@Transactional(readOnly = true)`는 복제본, 나머지는 기본 인스턴스로 보낸다(`AbstractRoutingDataSource` + `LazyConnectionDataSourceProxy`).
  - 복제본용 HikariCP 풀을 따로 둔다.
  - **읽기 후 쓰기 일관성 위험**: 보태기 직후 펀딩 상세를 다시 조회하면 복제 지연으로 이전 금액이 보일 수 있다. lab에서 `ReplicaLag`과 함께 실제로 발생하는지 확인하고, 필요한 조회는 기본 인스턴스로 고정하는 방법을 문서화한다.

**6) 장애 시나리오**: 기본 인스턴스 장애·장애 조치 중 연결 끊김(DNS 전환) / 복제 지연 증가로 오래된 데이터 응답 / 복제본 장애 / 장애 조치 후 앱 커넥션 풀이 옛 IP를 붙잡음.

**7) 대응 및 복구**: 장애 조치는 `reboot-db-instance --force-failover`로 lab에서만 실행해 다운타임을 잰다. JVM DNS 캐시 TTL(`networkaddress.cache.ttl`)과 HikariCP `maxLifetime`을 짧게 두어 재연결을 빠르게 한다. 복제본 장애 시 읽기를 기본 인스턴스로 돌리는 설정(플래그 off)으로 복구.

**8) 성능 비교** [측정 후 기입]: 같은 lab에서 복제본 off/on 처리 한계, p95, 기본 인스턴스 CPU, 복제 지연. 장애 조치 다운타임(첫 오류 ~ 마지막 오류)과 오류 건수.

**9) 비용** [추정]: Multi-AZ는 인스턴스·스토리지 비용이 단일 AZ의 약 2배, 복제본은 인스턴스 1개분 추가. 운영 클래스 확인 후 시간당 금액을 계산한다.

**10) 트레이드오프**: 복제 지연으로 일관성이 약해진다. 읽기 라우팅 규칙을 코드 전체가 지켜야 한다. Multi-AZ는 쓰기 지연이 약간 늘 수 있다. 비용이 2~3배가 된다.

**11) 상시 적용 판단**: **현재 규모에서 불필요.** Phase 3 개선 후에도 운영 DB CPU가 지속적으로 높게 측정되거나, 가용성 목표가 정해질 때 Multi-AZ부터 검토한다.

---

### Phase 9. 기존 vs 개선 구조 부하 테스트 비교 (lab)

**목적**: 같은 코드·데이터·시나리오로 구조만 바꿔 처리 한계와 지연을 비교한다. **운영 환경에는 부하를 주지 않는다.**

**비교 구성** (모두 lab 안에서, 운영과 같은 인스턴스 클래스 기준)

| 구성 | 내용 |
|---|---|
| S0. 기준선 | EC2 1대 + 같은 EC2 Redis + RDS 단일 AZ (운영 재현) |
| S1. 수평 확장 | ALB + EC2 2~4대 + ElastiCache + RDS 단일 AZ |
| S2. 고가용성 | S1 + RDS Multi-AZ |
| S3. 읽기 분산 | S2 + Read Replica 라우팅 on |

- Phase 3 전후 비교는 로컬에서 먼저 하고(비용 0), lab에서는 Phase 3이 적용된 코드로 S0~S3을 비교한다.
- 하나의 lab을 만들어 두고 Terraform 변수(인스턴스 수, Multi-AZ, 복제본, 라우팅 플래그)만 바꿔 S0 → S3을 이어서 측정한다. 생성·제거를 반복하지 않아 비용과 시간이 준다.

**부하 발생기**: lab VPC 안의 별도 EC2(c 계열)에서 k6 실행. 로컬 PC에서 쏘면 가정망 지연과 대역폭이 결과에 섞인다.

**시나리오** (`loadtest/k6` 재사용 + 프로필 추가)

| 프로필 | 내용 |
|---|---|
| Baseline | `api-baseline.js` 그대로 |
| Load | `user-flow.js` 단계별 VU 증가 |
| Stress | 실패율 1% 또는 p95 300ms를 넘을 때까지 증가 → 처리 한계 |
| Spike | 짧은 시간에 VU 급증 → 오토스케일링 반응 시간 |
| Soak | 중간 부하 1시간 → 커넥션·메모리 누수 |

- 데이터: `seed.sql` + `fixtures.sql`. 쓰기 시나리오는 실행마다 DB를 다시 만든다(README 규칙 그대로).
- 지표: req/s, p50·p95·p99, 실패율, 앱·DB CPU, HikariCP 대기, Redis 지연, 복제 지연, ASG 인스턴스 수. Grafana Cloud(Alloy)와 CloudWatch에서 수집한다.
- 결과는 `loadtest/results/<날짜>-<구성>.md`에 원본 k6 요약과 함께 남긴다. **측정하지 않은 수치는 쓰지 않는다.**

**비용** [추정]: S3 구성 기준 lab 전체 시간당 약 $0.5~1 수준 예상(RDS 클래스에 따라 크게 달라짐). 측정 하루(8시간) 기준 생성 전 정확히 계산해 승인 요청에 적는다.

---

### Phase 10. 장애 상황 가용성·복구 테스트 (lab + Phase 1 리허설)

모든 실험은 lab에서만 한다. 각 실험은 **가설 → 주입 방법 → 관찰 지표 → 결과 → 복구 시간**으로 기록한다.

| # | 장애 | 주입 방법 | 기대 결과(가설) | 관찰 |
|---|---|---|---|---|
| F1 | 앱 인스턴스 1대 종료 | `aws ec2 terminate-instances` | ALB가 즉시 제외, ASG가 교체, 오류 짧게 발생 | 오류 수, 교체 시간 |
| F2 | AZ 1개 장애 | 한 AZ 서브넷 NACL 전체 거부 | 다른 AZ로 처리 계속 | 오류율, 용량 회복 시간 |
| F3 | 배포 중 부하 | 부하 중 Instance Refresh | 요청 유실 없음 | 실패 요청 수 |
| F4 | RDS 장애 조치 | `reboot-db-instance --force-failover` | 수십 초~수 분 쓰기 실패 후 자동 회복 | 다운타임, 재연결 시간 |
| F5 | 복제본 장애·지연 | 복제본 재부팅, 쓰기 폭주 | 읽기 오류 또는 오래된 데이터 → 플래그 off로 복구 | 오류, ReplicaLag |
| F6 | Redis 장애 조치 | `test-failover` | 200ms 타임아웃 우회로 API 정상 | 오류율, 지연 |
| F7 | SQS 소비자 중단 | 소비자 비활성화 후 탈퇴 발생 | 큐 적체 → 재개 시 처리, 유실 0 | 적체 수, 처리 완료 |
| F8 | 독성 메시지 | S3 삭제가 계속 실패하도록 권한 제거 | 5회 후 DLQ 이동, 알림 | DLQ 수, redrive 결과 |
| F9 | Outbox 발행 중 종료 | 발행 중 프로세스 kill | 재기동 후 재발행, 중복은 멱등 처리 | 유실·중복 건수 |
| F10 | DB 복구 리허설 | Phase 1 런북 (운영 스냅샷 → 임시 인스턴스) 🔒 | RTO 1시간 이내 | 실측 RTO·RPO |

- AWS FIS(장애 주입 서비스)는 액션 시간당 과금이고 CLI로 같은 실험을 할 수 있어 쓰지 않는다. 비교 대상으로만 기록한다.
- 결과는 `docs/architecture/10-availability-tests.md`에 남긴다.

---

## 4. 단계 간 의존성과 권장 순서

```mermaid
flowchart LR
    P1[1 RDS 백업·복구] --> P2[2 CloudFront]
    P1 --> P3[3 DB 최적화]
    P1 --> P4[4 Outbox + SQS]
    TF0[5a Terraform 기반<br/>State·모듈] --> P2
    TF0 --> P4
    P2 --> TF1[5b prod import<br/>+ lab 코드]
    P4 --> TF1
    TF1 --> P6[6 ALB·ASG]
    TF1 --> P7[7 ElastiCache]
    TF1 --> P8[8 Multi-AZ·Replica]
    P3 --> P9[9 부하 비교]
    P6 --> P9
    P7 --> P9
    P8 --> P9
    P9 --> P10[10 장애 테스트]
    P4 --> P10
```

- **1이 맨 앞**: 이후 단계에 마이그레이션(V41)과 운영 설정 변경이 있어 복구 수단을 먼저 갖춘다.
- **Terraform을 둘로 나눈다(제안).**
  - 5a: State 버킷과 공용 모듈만 먼저 만든다. 그러면 2(CloudFront)와 4(SQS)를 **처음부터 코드로** 만들 수 있다. 콘솔로 만들었다가 다시 import하는 이중 작업이 없다.
  - 5b: 기존 운영 리소스 import와 lab 환경 코드. 6~8은 lab 코드 위에서 진행한다.
  - 순서를 요청하신 그대로(5를 4 다음) 두려면 2·4의 리소스를 콘솔로 만들고 5에서 import하면 된다. 기술적 문제는 없다.
- **3은 독립적**이라 1 다음 어느 때나 가능하다. 다만 9의 기준선에 들어가야 하므로 9 전에 끝낸다.
- **6·7·8은 하나의 lab에서 함께** 구성하고, 9·10을 이어서 진행한 뒤 한 번에 제거한다. 나눠서 만들고 지우면 생성 시간과 비용이 반복된다.

### 일정 예시

| 순서 | 작업 | AWS 승인 필요 항목 |
|---|---|---|
| 1 | Phase 1 | RDS 설정 변경, 배포 Role 권한, 복구 리허설 |
| 2 | Phase 5a | State 버킷 apply |
| 3 | Phase 2 | CloudFront·OAC·ACM apply, 버킷 정책 변경 |
| 4 | Phase 3 | 없음(로컬 측정) → 운영 배포는 일반 PR |
| 5 | Phase 4 | SQS·DLQ apply, 앱 Role 권한 |
| 6 | Phase 5b | prod import plan(변경 0건 확인) |
| 7 | Phase 6~8 코드 | 없음(fmt·validate·plan까지) |
| 8 | lab 생성 → 9 → 10 → lab 제거 | lab apply·destroy, 부하 발생기 |

---

## 5. 예상 비용 요약 [추정]

| 구분 | 항목 | 성격 | 예상 |
|---|---|---|---|
| 운영 상시 증가 | 배포 전 스냅샷 보관(5개) | 월 | DB 크기 × GB당 단가, 소액 |
| | CloudFront·SQS | 월 | 프리 티어 안이면 0원 |
| | Terraform State 버킷 | 월 | 거의 0원 |
| 일회성 | 복구 리허설 임시 RDS | 1~2시간 | 운영 클래스 시간당 단가 × 시간 |
| lab (켜 둔 시간만) | ALB, EC2 2~4대, 퍼블릭 IPv4 | 시간당 | 약 $0.1~0.15 |
| | RDS Multi-AZ + 복제본 | 시간당 | 운영 클래스 확인 후 계산 (단일 AZ의 약 3배) |
| | ElastiCache 2노드 | 시간당 | 약 $0.05 내외 |
| | k6 부하 발생기 | 시간당 | 인스턴스 타입에 따라 |

- **lab을 끄지 않고 한 달 두면** 수십~100달러 이상이 나올 수 있다. 그래서 테스트 일정을 몰아서 잡고 당일 제거를 원칙으로 한다.
- 승인 요청 때마다 AWS 요금 계산기로 다시 계산한 값을 적고, 끝나면 Cost Explorer의 실제 청구액(`Environment=lab` 태그)을 기록 문서 9) 항목에 남긴다.
- 운영 비용 비교의 기준값은 2.5의 `ce get-cost-and-usage` 결과(현재 월 비용)로 잡는다.

---

## 6. 테스트 전략

| 단계 | 대상 | 방법 | 실행 위치 |
|---|---|---|---|
| 단위 | URL 변환·서명, Outbox 상태 전이·백오프, 라우팅 데이터소스 선택 | JUnit + Mockito | 로컬·CI |
| DB 연동 | Outbox 저장 원자성, `SKIP LOCKED` 동시 워커, 인덱스 실행계획, auto-commit 변경 회귀 | Testcontainers MySQL (`migration` 태그 방식) | 로컬·CI |
| 메시징 | 발행·소비·삭제, 재전달, DLQ 이동, 멱등 처리 | Testcontainers + LocalStack (새 테스트 의존성) | 로컬·CI |
| 인프라 정적 검사 | Terraform 문법·형식 | `terraform fmt -check`, `validate` | 로컬·CI |
| 인프라 변경 검토 | prod import 정합성 | `terraform plan` 변경 0건 | 사용자 실행 후 결과 공유 |
| 기능 확인 | 업로드·조회·비공개 접근 차단, 탈퇴 정리 | 운영 배포 후 실제 화면·`curl` | 운영(승인 후) |
| 성능 | Phase 3 전후 | k6 로컬 | 로컬 |
| 성능 | S0~S3 비교 | k6, lab 부하 발생기 | lab |
| 가용성 | F1~F10 | CLI 장애 주입 + k6 지속 부하 | lab |

- 기존 Kover 90% 기준과 전체 테스트(`./gradlew test`)를 매 PR에서 유지한다.
- 실행하지 못한 검증은 PR과 기록 문서에 "수행하지 않음 — 이유"로 남긴다.

---

## 7. 모니터링 추가

| 지표 | 출처 | Phase |
|---|---|---|
| CloudFront 요청·캐시 적중률·4xx/5xx (us-east-1 지표) | CloudWatch → Grafana CloudWatch 데이터 소스 | 2 |
| RDS 백업·스냅샷 실패 | RDS 이벤트 구독 → SNS → 알림 | 1 |
| Outbox PENDING 수·최고 경과 시간, 발행 성공·실패 | Micrometer → Prometheus | 4 |
| SQS 적체·최고 메시지 나이·DLQ 수 | CloudWatch | 4 |
| ALB 요청·지연·비정상 대상, ASG 인스턴스 수 | CloudWatch | 6 (lab) |
| ElastiCache CPU·메모리·장애 조치 | CloudWatch | 7 (lab) |
| RDS CPU·커넥션·ReplicaLag | CloudWatch | 8 (lab) |

- Grafana Cloud의 CloudWatch 연동에는 읽기 전용 IAM Role(`cloudwatch:GetMetricData`, `ListMetrics` 등)이 필요하다 🔒.
- Grafana Cloud 무료 플랜의 지표 한도를 넘지 않게 필요한 지표만 고른다.

---

## 8. 이슈·브랜치 계획

각 Phase는 이슈 1개, 브랜치 1개, PR 1개 이상으로 진행한다. 이슈는 이 문서 승인 후 Phase 순서대로 하나씩 만든다.

| Phase | 이슈 제목 | 브랜치 |
|---|---|---|
| 0 | `[docs] 아키텍처 고도화 실행 계획 문서 추가` | `docs/#<번호>-architecture-improvement-plan` |
| 1 | `[chore] RDS 백업 정책 점검, 배포 전 스냅샷 자동화, 복구 런북 작성` | `chore/#<번호>-rds-backup-recovery` |
| 5a | `[chore] Terraform State 기반과 공용 모듈 구성` | `chore/#<번호>-terraform-bootstrap` |
| 2 | `[feat] CloudFront·OAC 파일 전송과 비공개 파일 Signed URL 적용` | `feat/#<번호>-cloudfront-file-delivery` |
| 3 | `[refactor] 부하 테스트 기반 트랜잭션 문장·쿼리 최적화` | `refactor/#<번호>-db-query-optimization` |
| 4 | `[feat] 탈퇴 후처리 Transactional Outbox와 SQS·DLQ 적용` | `feat/#<번호>-outbox-sqs` |
| 5b | `[chore] 운영 인프라 Terraform import와 확장 테스트 환경 구성` | `chore/#<번호>-terraform-prod-lab` |
| 6 | `[feat] 확장 환경 ALB·ASG·ACM 구성과 프록시 헤더 처리` | `feat/#<번호>-lab-alb-asg` |
| 7 | `[chore] 확장 환경 ElastiCache 구성` | `chore/#<번호>-lab-elasticache` |
| 8 | `[feat] 확장 환경 RDS Multi-AZ·Read Replica와 읽기 라우팅` | `feat/#<번호>-lab-rds-replica` |
| 9 | `[test] 기존·확장 구조 부하 테스트 비교` | `test/#<번호>-scale-load-comparison` |
| 10 | `[test] 확장 환경 장애 주입과 복구 테스트` | `test/#<번호>-availability-tests` |

Phase마다 PR 본문과 기록 문서에 구현 내용, 변경 파일, 의사결정, 테스트 결과, 미해결 문제, 수동 AWS 작업, 예상·실제 비용, 롤백 방법을 남긴다.

---

## 9. 주요 위험

| 위험 | 영향 | 대응 |
|---|---|---|
| 버킷 공개 차단을 앱 전환보다 먼저 함 | 기존 이미지 전부 깨짐 | 앱 확인 후 마지막에 차단, 이전 정책 백업 |
| prod import 후 plan에 교체가 나옴 | 운영 리소스 재생성 | plan 공유·승인, `prevent_destroy`, 변경 0건 전까지 apply 금지 |
| lab destroy가 prod State를 가리킴 | 운영 삭제 | 디렉터리·State 키·태그 분리, destroy 전 `state list` 확인 |
| lab을 켜 둔 채 방치 | 비용 누적 | Budgets 알림, 당일 제거 원칙, 태그로 잔존 리소스 확인 |
| auto-commit 변경으로 트랜잭션 밖 쓰기 누락 | 데이터 미반영 | 전수 확인, 쓰기 시나리오 회귀 테스트 |
| 복제 지연으로 보탬 직후 금액이 옛 값 | 사용자 혼란 | lab에서만 사용, 기본 off, 필요한 조회 기본 인스턴스 고정 |
| SQS 중복 전달 | 중복 처리 | Outbox COMPLETED 확인으로 멱등 처리 |
| 소비자 장기 중단으로 SQS 메시지 만료 | 탈퇴 정리 누락 | 보존 14일, PUBLISHED 미완료 행 재발행 |
| 공개 차단 후 롤백하며 공개 정책 복원 | 비공개 파일 재노출 | 롤백은 `presigned` 모드로만, 공개 정책 복원 금지 |
| ALB 뒤 클라이언트 IP 오인 | 요청 제한 무력화 또는 전원 차단 | 신뢰 프록시 설정과 테스트 |

---

## 10. 결정이 필요한 사항

1. **Terraform 순서**: 5a(기반)를 2번 앞에 둘지(제안), 요청하신 순서대로 5를 4 다음에 둘지
2. **Terraform plan CI**: PR에서 plan을 자동 실행할 읽기 전용 OIDC Role을 만들지 (만들면 🔒 IAM 변경)
3. **lab 도메인**: `lab.botem.me`로 ACM 인증서를 발급해도 되는지, DNS를 어디서 관리하는지
4. **Signed URL 만료 시간**: 1시간 제안. FE 화면 체류 시간에 맞춰 확인 필요
5. **lab 인스턴스 클래스**: 운영과 같은 클래스(비교 공정성) vs 더 작은 클래스(비용). 운영 클래스 확인 후 결정
6. **lab 예산 상한**: Budgets 알림 금액
