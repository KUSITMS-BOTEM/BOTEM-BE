# 07. lab ElastiCache Valkey 장애 조치

## 목적과 범위

lab 환경에서 앱 인스턴스와 분리된 Valkey의 primary 장애 시 replica가 승격되는 과정을 검증한다.

- 대상: `infrastructure/envs/lab`의 `botem-lab` replication group
- 구성: Valkey `cache.t4g.micro` primary 1 + replica 1, 서로 다른 private AZ, Multi-AZ·자동 장애 조치·저장/전송 암호화 활성화
- 데이터: 요청 제한 카운터와 회원 상태 캐시뿐이다. 장애 조치 중 캐시·카운터 유실은 허용한다.
- 운영 영향: 운영 Redis 컨테이너와 운영 Terraform은 변경하지 않는다.

앱은 primary endpoint DNS를 `REDIS_HOST`로 사용하고 TLS로 연결한다. Redis 연결·명령은 각각 200ms에서 실패한다. Redis 장애 중 요청 제한은 정상 사용자를 막지 않고 통과하며, 회원 상태 캐시는 DB 조회로 우회한다.

## 적용 전 준비

1. #329의 ALB·ASG lab 환경과 `/botem/lab/application-env`를 먼저 준비한다.
2. 환경 파일에 아래 값을 설정한다.

   ```env
   REDIS_HOST=<terraform output lab_cache_primary_endpoint>
   REDIS_PORT=6379
   SPRING_DATA_REDIS_SSL_ENABLED=true
   ```

3. ASG 두 대가 Target Group에서 `healthy`인지, Valkey primary·replica가 모두 `available`인지 확인한다.
4. 합성 데이터와 테스트 계정만 사용한다. `apply`, `test-failover`, `destroy`는 비용·장애를 발생시키므로 팀 승인 뒤에 실행한다.

## 장애 조치 절차

```bash
export AWS_PROFILE=botem-terraform
export AWS_REGION=ap-northeast-2

aws elasticache describe-replication-groups \
  --replication-group-id botem-lab \
  --query 'ReplicationGroups[0].{Status:Status,Primary:NodeGroups[0].PrimaryEndpoint,Members:NodeGroups[0].NodeGroupMembers}' \
  --output json

aws elasticache test-failover \
  --replication-group-id botem-lab \
  --node-group-id 0001
```

장애 조치 중에는 ALB URL을 대상으로 읽기 위주의 합성 요청을 유지한다. 실제 회원 탈퇴·결제성 흐름처럼 쓰기 부작용이 있는 API는 호출하지 않는다.

## 확인 기준

| 항목 | 확인 기준 |
| --- | --- |
| 장애 조치 | replication group 상태가 `available`로 돌아오고 replica가 primary로 승격된다. |
| 앱 가용성 | ALB Target 5xx와 합성 요청 오류율을 기록한다. Redis 실패가 API 전체 실패로 전파되지 않아야 한다. |
| 우회 지연 | Redis 연결·명령 실패는 200ms 안에 반환되고, 회원 상태 확인은 DB 조회로 이어진다. |
| 요청 제한 | Redis 장애 동안 제한 카운터는 fail-open이다. 복구 뒤에는 두 앱 인스턴스가 같은 카운터를 다시 공유한다. |
| TLS | 평문 연결은 거절되고 `SPRING_DATA_REDIS_SSL_ENABLED=true` 연결만 성공한다. |

측정 결과에는 시작·복구 시각, 요청 수, 오류 수, p50/p95 지연, ALB Target 5xx를 함께 남긴다. 상태 캐시의 DB 우회로 인한 DB 부하 증가는 별도로 기록한다.

## 정리와 비용 통제

검증 종료 즉시 lab 전체를 제거한다.

```bash
terraform -chdir=infrastructure/envs/lab destroy \
  -var='app_image_tag=<ECR_IMAGE_TAG>'
```

Valkey 노드 두 대는 lab 실행 시간 동안 과금된다. 장애 조치 검증 목적 외에는 상시 유지하지 않는다.
