# dev 부하 테스트 결과

이 디렉터리는 `api.botem.me`가 dev 환경일 때 실행한 결과만 저장한다. 원본 결과와 인프라 지표를 같은 `RUN_ID`로 묶어, API 지연과 앱·DB 상태를 같은 시간축에서 분석한다.

## 파일 규칙

| 파일 | 내용 |
|---|---|
| `<RUN_ID>-summary.md` | k6 요청 수, RPS, 평균, p95, p99, 실패율 |
| `<RUN_ID>-summary.json` | k6 원본 summary export |
| `<RUN_ID>-samples.json` | 공개 조회의 타임스탬프별 k6 원본 지표. 단계별 지연·Spike 회복 시간 분석에 사용 |
| `<RUN_ID>-metadata.env` | 시작 시각, Git SHA, 부하 단계 설정 |
| `observability/<RUN_ID>-cloudwatch.json` | EC2·RDS CloudWatch 원본 지표 |
| `observability/<RUN_ID>/` | 앱 서버 내부 Prometheus snapshot |
| `observability/<RUN_ID>-mysql-before.txt` | 부하 전 MySQL status·lock·statement snapshot |
| `observability/<RUN_ID>-mysql-after.txt` | 부하 후 MySQL status·lock·statement snapshot |

## 실행 순서

1. 동시 보태기 반복 측정은 `run-contribution-concurrency-repeat.sh`로 실행한다. MySQL 비밀번호는 환경변수로만 전달하며 결과 파일에 저장하지 않는다.
   ```bash
   RUN_GROUP_ID=<UTC_RUN_ID> \
   BASE_URL=https://api.botem.me \
   FUNDING_SHARE_KEY=<TEST_SHARE_KEY> \
   MYSQL_HOST=<RDS_ENDPOINT> \
   MYSQL_DATABASE=botem \
   MYSQL_USERNAME=<DB_USER> \
   MYSQL_PASSWORD=<DB_PASSWORD> \
   LOADTEST_TARGET=dev \
   CONFIRM_DEV_WRITE_LOADTEST=true \
   DEV_RATE_LIMIT_OVERRIDE_APPLIED=true \
   bash loadtest/dev/run-contribution-concurrency-repeat.sh
   ```
2. 공개 조회는 `run-observed-public-read-profile.sh`로 Prometheus 수집·워밍업·k6를 같은 `RUN_ID`로 실행한다.
3. 같은 시간 범위로 `capture-cloudwatch-metrics.sh`를 실행한다.
4. 동시 보태기는 before/after MySQL snapshot의 `Threads_running`, row lock wait, deadlock, statement digest 증감을 분석한다.

CloudWatch는 기본 1분 단위 지표이므로, 1분보다 짧은 테스트는 API 지연 추세만 참고하고 DB 지표의 단정 근거로 사용하지 않는다.

`step-load`와 `stress`의 단계 경계는 `metadata.env`의 `started_at_utc`, `step_duration`, `step_rps` 또는 `stress_rps`로 계산한다. `spike`는 시작 시각부터 30초·40초·100초 경계를 기준으로 `samples.json`의 지연과 회복 시간을 분석한다.
