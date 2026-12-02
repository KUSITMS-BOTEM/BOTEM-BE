# 08. lab RDS Multi-AZ·Read Replica와 읽기 라우팅

## 목적과 범위

lab 환경에서 RDS primary의 Multi-AZ 장애 조치와 Read Replica 읽기 분산을 검증한다.

- primary: MySQL 8.4.11, `db.t4g.micro`, Multi-AZ
- replica: primary와 다른 AZ의 `db.t4g.micro` Read Replica 1대
- 라우팅: `datasource.replica.enabled=false`가 기본값이다. 활성화하면 `@Transactional(readOnly = true)`만 replica를 사용하고, 나머지는 primary를 사용한다.
- 운영 영향: 운영 RDS는 단일 AZ·replica 라우팅 비활성 상태를 유지한다.
- 비용: Multi-AZ와 replica가 동시에 과금되므로 lab 검증 시간에만 생성한다.

Multi-AZ의 standby는 읽기 endpoint가 아니다. 읽기 분산은 별도 Read Replica만 담당한다.

## 적용 전 준비

1. #329의 lab 환경과 `/botem/lab/application-env`를 준비한다.
2. 최초 DB 생성 전, lab 전용 DB 비밀번호를 생성한다. 이 값은 Terraform state에 남기지 않고, 이후 SSM SecureString의 `DB_PASSWORD`에도 같은 값으로 등록한다.

   ```bash
   export TF_VAR_lab_db_master_password="$(openssl rand -hex 24)"
   ```

3. Terraform output에서 primary·replica endpoint를 확인한다.

   ```bash
   terraform -chdir=infrastructure/envs/lab output lab_database_endpoint
   terraform -chdir=infrastructure/envs/lab output lab_database_replica_endpoint
   ```

4. SSM 환경 파일에 DB·replica 설정을 추가한다. 복제본도 primary와 같은 DB 계정을 사용한다.

   ```env
   DATASOURCE_REPLICA_ENABLED=true
   DATASOURCE_REPLICA_URL=jdbc:mysql://<lab_database_replica_endpoint>:3306/botem
   DATASOURCE_REPLICA_USERNAME=${DB_USERNAME}
   DATASOURCE_REPLICA_PASSWORD=${DB_PASSWORD}
   ```

ASG user-data는 `networkaddress.cache.ttl=60`을 담은 JVM 보안 속성 파일을 컨테이너에 read-only로 마운트하고, `-Djava.security.properties=<파일 경로>`로 추가 로드한다. primary·replica Hikari 풀의 연결 대기 시간은 2초, `maxLifetime`은 5분이다.

## 읽기 일관성 경계

| 상황 | 라우팅 | 이유 |
| --- | --- | --- |
| 쓰기 트랜잭션 | primary | 기본 `@Transactional`은 read-only가 아니다. |
| 쓰기 트랜잭션 안의 재조회 | primary | 같은 트랜잭션이므로 read-only 라우팅 대상이 아니다. |
| 일반 조회 서비스 | replica | `@Transactional(readOnly = true)`일 때만 선택한다. |
| 쓰기 직후 별도 HTTP 조회 | 보장하지 않음 | 비동기 복제 지연으로 replica가 이전 상태일 수 있다. |

쓰기 직후 최신 값이 반드시 필요한 서비스는 `@Transactional(readOnly = false)`를 사용해 primary를 고정한다. cross-request 최신 읽기가 필요해지면 요청 단위 primary 고정 정책을 별도 API 계약으로 설계한다. 현재는 기존 API에 숨은 재시도·자동 fallback을 추가하지 않는다.

## 장애 조치 절차

실행 전 읽기 중심의 합성 부하를 ALB URL에 시작하고, 시작 시각·요청 수·오류 수·p50/p95를 기록한다. 실제 회원 탈퇴·보태기처럼 쓰기 부작용이 있는 요청은 사용하지 않는다.

```bash
export AWS_PROFILE=botem-terraform
export AWS_REGION=ap-northeast-2

aws rds describe-db-instances \
  --db-instance-identifier botem-lab \
  --query 'DBInstances[0].{Status:DBInstanceStatus,MultiAZ:MultiAZ,AZ:AvailabilityZone,Endpoint:Endpoint.Address}'

aws rds reboot-db-instance \
  --db-instance-identifier botem-lab \
  --force-failover
```

primary 상태가 다시 `available`이 될 때까지, ALB Target 5xx·합성 요청 오류율·DB 재연결 시각을 기록한다. replica의 `ReplicaLag`, `CPUUtilization`, `DatabaseConnections`도 함께 확인한다.

## 확인 기준

| 항목 | 확인 기준 |
| --- | --- |
| Multi-AZ failover | primary endpoint DNS는 유지되고, 앱이 새 primary로 재연결한다. |
| replica 배치 안정성 | 최초 생성 시 primary와 다른 AZ에 둔 replica는 failover 뒤에도 Terraform plan에서 교체 대상이 되지 않는다. |
| 읽기 라우팅 | flag off에서는 모든 트랜잭션이 primary, flag on에서는 read-only만 replica를 사용한다. |
| 최신 읽기 | 보태기 같은 쓰기 직후 같은 트랜잭션의 재조회는 primary에서 확인한다. 별도 GET의 복제 지연은 측정값으로 기록한다. |
| 장애 중 동작 | 진행 중 요청의 일시 실패와 재연결 시간을 측정한다. 애플리케이션이 쓰기를 replica로 보내면 안 된다. |

## 정리와 비용 통제

검증이 끝나면 lab 전체를 제거한다.

```bash
terraform -chdir=infrastructure/envs/lab destroy \
  -var='app_image_tag=<ECR_IMAGE_TAG>'
```

RDS 자동 백업은 replica 생성에 필요해 1일 보관한다. lab을 남겨 두지 않아 백업·Multi-AZ·replica 비용이 이어지지 않도록 한다.
