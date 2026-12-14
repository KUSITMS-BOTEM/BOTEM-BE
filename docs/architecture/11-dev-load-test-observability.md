# 11. dev 단계형 부하 테스트와 병목 관측

## 목적과 범위

서비스 오픈 전 `https://api.botem.me` dev 환경에서 공개 조회와 dev 전용 보태기 펀딩을 대상으로 단계형 부하를 측정한다. 이 문서는 단일 k6 수치만 남기지 않고, 같은 시간 구간의 앱·MySQL·인프라 지표를 함께 해석하기 위한 기준을 정의한다.

- 대상: dev 앱 EC2 1대, RDS MySQL 1대, Redis 컨테이너
- 제외: 운영 사용자 데이터, 카카오 로그인, S3 업로드, 외부 알림
- 안전 장치: 읽기 부하는 테스트용 공유 키, 쓰기 부하는 dev 전용 펀딩·명시적 승인·한시적 요청 제한 상향이 필요하다.
- 결과 보관: `loadtest/results/dev/<RUN_ID>-*`

## 사전 점검 결과

| 항목 | 확인 결과 | 활용 |
|---|---|---|
| 앱 인스턴스 | SSM Agent online | 서버 내부 지표 수집 및 실행 상태 확인 |
| 외부 Actuator | `/actuator/health` 외부 404 | Actuator를 외부 공개하지 않음 |
| 내부 Prometheus | 활성 Blue/Green 컨테이너의 호스트 포트 `/actuator/prometheus` | HikariCP·JVM 지표 수집 |
| HikariCP | max 10, idle 10, pending 0인 유휴 상태 확인 | 부하 중 active·pending·acquire 지표 비교 |
| RDS CloudWatch | CPU·메모리·커넥션·I/O 지연 수집 가능 | API 지연과 DB 상태 상관 분석 |
| RDS Performance Insights | 비활성화 | wait 분석은 MySQL `performance_schema` snapshot으로 보완 |

사전 점검의 HikariCP 수치는 유휴 상태 확인일 뿐 성능 결과가 아니다. 실제 부하 실행 중 수집한 값과 혼동하지 않는다.

## 시나리오와 판단 기준

| 프로필 | 기본 부하 | 목적 | 중단·판정 기준 |
|---|---|---|---|
| Baseline | 10 RPS · 5분 | 평시 기준선 | p95, p99, 오류율 기록 |
| Step Load | 10 → 50 RPS · 단계별 1분 | 병목 시작 구간 탐색 | p95 300ms 초과 시 해당 단계 표시 |
| Load | 30 RPS · 30분 | 예상 부하 지속성 | 오류율 1% 미만, pending 추이 확인 |
| Stress | 50 → 200 RPS · 단계별 1분 | 최대 안전 처리량 탐색 | p95·p99 급증, 5xx, pending 증가 기록 |
| Spike | 10 → 100 RPS 급증 | 공유 링크 유입 재현 | 순간 오류율·회복 시간 기록 |
| Soak | 10 RPS · 1시간 | 장시간 안정성 | heap·GC·커넥션·DB 메모리 추세 확인 |
| Contribution Concurrency | 20건 동시 보태기 기본값 | 펀딩 잠금·중복 이름 정합성 | 정상 201, 중복 이름 `FUNDING_032`, 429 0건 |

초기 기본값은 dev 환경을 보호하기 위한 작은 부하이며, Stress 한계는 앞 단계의 오류율·DB CPU·Hikari pending을 보고 올린다. 부하를 임의로 크게 시작하지 않는다.

## 같은 시간축에서 수집할 지표

| 계층 | 지표 | 출처 | 해석 |
|---|---|---|---|
| k6 | 요청 수, RPS, 평균, p95, p99, 최대, 오류율 | `summary.json` | 사용자 관점 지연·실패 |
| 앱 | Hikari active, idle, pending, acquire, timeout | Prometheus | 커넥션 풀이 병목인지 판단 |
| JVM | heap, GC pause, process CPU, live thread | Prometheus | GC·CPU·스레드 포화 확인 |
| EC2 | CPU, NetworkIn, NetworkOut | CloudWatch | 앱 인스턴스 자원 포화 확인 |
| RDS | CPU, FreeableMemory, DBConnections | CloudWatch | DB 자원·연결 포화 확인 |
| RDS | Read/Write IOPS, Read/Write Latency | CloudWatch | 디스크 I/O 병목 확인 |
| MySQL | row lock wait, deadlock, Threads_running | `performance_schema`, global status | 잠금·실행 스레드 병목 확인 |
| MySQL | 상위 statement digest | `performance_schema` | DB CPU를 소비한 SQL 식별 |

CloudWatch 기본 해상도는 1분이다. 따라서 1분 미만의 Spike 결과는 k6·Prometheus를 우선 해석하고, CloudWatch를 순간 병목의 단독 근거로 사용하지 않는다.

## 실행 순서

1. 팀에 실행 시간과 대상이 dev 환경임을 공유한다.
2. 테스트용 공개 펀딩 공유 키와 쓰기 전용 펀딩을 준비한다.
3. 동시 보태기처럼 쓰기 부하를 실행할 때는 k6 실행 전 MySQL snapshot을 저장한다. `run-contribution-concurrency-repeat.sh`는 각 회차의 before/after snapshot과 k6 실행을 묶어 처리한다.
4. 공개 조회는 `run-observed-public-read-profile.sh`를 한 번 실행한다. 이 실행기가 Prometheus 수집 시작, 5 RPS·60초 워밍업, 같은 `RUN_ID`의 k6 본 측정까지 수행하므로 별도 k6 실행 단계를 추가하지 않는다.
5. 같은 시각 범위의 CloudWatch 원본을 저장한다.
6. Baseline과 동시 보태기 시나리오는 최소 3회 실행해 중앙값·편차를 기록한다.
7. 다음 프로필 전에 쓰기 테스트 데이터와 요청 제한 설정을 정리한다.

## 결과 기록 규칙

성능 결과에는 항상 다음을 함께 기록한다.

- 배포 Git SHA, 인스턴스·DB 구성, 실행 시각, 데이터셋
- 부하 설정(RPS, VU, duration, 단계)
- k6 원본 JSON과 Markdown 요약
- HikariCP·JVM·RDS·MySQL 원본 지표 경로
- 병목 후보와 근거가 되는 지표
- 단일 실행인지, 반복 실행의 중앙값인지

한 번의 빠른 수치를 구조 개선 효과로 일반화하지 않는다. 예를 들어 p95가 증가했을 때 Hikari pending, RDS CPU, lock wait가 함께 증가했는지를 확인한 뒤에만 DB·커넥션 풀·애플리케이션 중 원인을 판단한다.

### 공개 조회 통합 실행 예시

```bash
RUN_ID=<UTC_RUN_ID> \
BASE_URL=https://api.botem.me \
SHARE_KEYS=<TEST_SHARE_KEY> \
EC2_INSTANCE_ID=<DEV_APP_EC2_INSTANCE_ID> \
AWS_PROFILE=<AWS_PROFILE> \
LOADTEST_TARGET=dev \
CONFIRM_DEV_LOADTEST=true \
WARMUP_DURATION_SECONDS=60 \
PROMETHEUS_DURATION_SECONDS=900 \
bash loadtest/dev/run-observed-public-read-profile.sh baseline
```

`load`, `soak`처럼 본 측정이 15분보다 길면 `PROMETHEUS_DURATION_SECONDS`를 워밍업과 본 측정 시간의 합보다 길게 지정한다. `warmup_exit_code`가 0이 아니면 본 측정 수치와 분리해 원인을 확인한다.

### 동시 보태기 반복 실행

동시 보태기는 펀딩 행 잠금과 중복 이름 제약을 함께 검증하므로, 각 반복 전후에 MySQL snapshot을 남긴다. `MYSQL_PASSWORD`는 셸 환경변수로만 주입하고 결과 파일·메타데이터·로그에는 기록하지 않는다. 실행 계정에는 대상 스키마와 `performance_schema` 조회 권한이 필요하다.
