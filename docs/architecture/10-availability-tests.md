# 10. lab 가용성·복구 테스트

## 범위와 측정 조건

- 측정일: 2026-12-03 (UTC)
- 환경: `lab.botem.me`, ALB + ASG 2대 + Valkey + RDS Multi-AZ + Read Replica
- 애플리케이션 이미지: `51592a2102d45364f41d1d92ae96fd5a3c06f5b1`
- 관찰 도구: VPC 내부 부하 발생기에서 1초 간격 HTTP probe, Target Group·ASG·RDS 상태 조회
- 안전 장치: 장애 주입 스크립트는 `CONFIRM_LAB_FAILURE=true`와 lab 리소스 검증이 모두 필요하다.

이번 실행은 앱·DB·캐시 계층의 핵심 복구 경로를 다뤘다. AZ NACL 차단, Read Replica 장애, SQS·Outbox, 운영 스냅샷 복구는 별도 실험으로 분리한다.

## F1. 앱 인스턴스 1대 종료

### 가설

ASG가 종료된 앱 인스턴스를 교체하고, ALB가 남은 healthy 인스턴스로 요청을 전달해 서비스 오류를 짧은 구간으로 제한한다.

### 주입 방법

```bash
CONFIRM_LAB_FAILURE=true \
AWS_PROFILE=botem-terraform \
loadtest/lab/inject-app-instance-failure.sh <target-instance-id>
```

### 결과

| 항목 | 실측값 |
|---|---|
| 장애 주입 시각 | 14:07:27 UTC |
| 첫 비정상 probe | 14:07:30 UTC |
| 마지막 비정상 probe | 14:07:50 UTC |
| 정상 응답 재개 확인 | 14:07:56 UTC |
| 비정상 probe | 48건 중 6건 |
| ASG 교체 인스턴스 launch | 14:08:15 UTC |
| 교체 앱 기동 완료 로그 | 14:10:23 UTC |

- probe 기준 사용자 영향 구간은 약 26초였다. 종료 직후 연결된 요청은 최대 5초의 curl timeout으로 기록됐다.
- 기존 healthy 인스턴스가 남아 있었지만, 종료 인스턴스에 연결된 일부 요청은 실패했다.
- 이후 Target Group이 다시 2대 `healthy`인 것을 확인했다. 다만 ALB가 새 인스턴스를 `healthy`로 전환한 정확한 시각은 별도 수집하지 않아 전체 용량 복구 시간은 확정값으로 기록하지 않는다.

원본 probe: `/opt/botem-loadtest/results/20261203-f1-app-termination-probe.csv`

## F4. RDS Multi-AZ 강제 장애 조치

### 가설

RDS primary 장애 조치 중 DB health가 일시적으로 실패하지만, endpoint DNS와 짧은 HikariCP 수명 설정을 통해 앱이 자동으로 재연결한다.

### 주입 방법

```bash
CONFIRM_LAB_FAILURE=true \
AWS_PROFILE=botem-terraform \
loadtest/lab/inject-rds-failover.sh
```

### 결과

| 항목 | 실측값 |
|---|---|
| 장애 주입 시각 | 14:13:04 UTC |
| 첫 503 | 14:13:10 UTC |
| 마지막 503 | 14:13:26 UTC |
| 안정적인 200 재개 확인 | 14:13:30 UTC |
| 비정상 probe | 277건 중 4건 |
| probe 기준 복구 시간 | 약 26초 |

- `rebooting` 상태의 RDS와 별개로 ALB Target Group은 두 인스턴스 모두 `healthy`를 유지했다.
- `/actuator/health`는 primary DataSource 연결을 포함하므로, Read Replica 읽기 경로가 아닌 primary 재연결 시간을 확인하는 probe로 사용했다.
- 쓰기 트랜잭션의 RPO와 데이터 정합성은 이 실험에서 측정하지 않았다. 운영 스냅샷 복구 리허설과 함께 별도로 검증한다.

원본 probe: `/opt/botem-loadtest/results/20261203-f4-rds-failover-probe.csv`

## F6. Valkey 관리형 장애 조치

### 가설

Valkey primary가 replica로 전환되는 동안에도 앱은 짧은 Redis timeout과 우회 동작으로 공개 API를 유지한다.

### 주입 방법

```bash
CONFIRM_LAB_FAILURE=true \
AWS_PROFILE=botem-terraform \
loadtest/lab/inject-cache-failover.sh
```

### 결과

| 항목 | 실측값 |
|---|---|
| Test Failover 요청 | 14:22:00 UTC |
| primary → replica 전환 완료 이벤트 | 14:22:21 UTC |
| Valkey 장애 조치 시간 | 약 21초 |
| 공개 API probe | 173건 모두 HTTP 200 |
| 비정상 probe | 0건 |

- ElastiCache 이벤트에서 `botem-lab-001` primary가 `botem-lab-002` replica로 전환 완료된 것을 확인했다.
- 공개 펀딩 상세 API는 장애 조치 중에도 오류 없이 응답했다.
- 이 측정은 외부 API 가용성을 확인한 것이며, 캐시 적중률·요청 제한처럼 Redis를 직접 사용하는 모든 경로의 우회 동작까지 증명하지는 않는다.

원본 probe: `/opt/botem-loadtest/results/20261203-f6-valkey-failover-probe.csv`

## 재실행 절차

1. Target Group 모든 인스턴스와 RDS가 정상 상태인지 확인한다.
2. 부하 발생기에서 `loadtest/lab/run-availability-probe.sh`를 먼저 실행한다.
3. 별도 터미널에서 F1 또는 F4 주입 스크립트를 실행한다.
4. probe CSV의 첫 비정상 시각, 마지막 비정상 시각, 첫 안정 성공 시각을 기록한다.
5. 다음 실험 전 Target Group과 RDS가 모두 정상으로 복구됐는지 확인한다.
