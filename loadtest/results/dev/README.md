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

1. 테스트 전 MySQL snapshot을 저장한다.
   ```bash
   mkdir -p loadtest/results/dev/observability
   mysql -h <RDS_ENDPOINT> -u <USER> -p <DB_NAME> \
     < loadtest/observability/mysql-snapshot.sql \
     > loadtest/results/dev/observability/<RUN_ID>-mysql-before.txt
   ```
2. 앱 EC2에서 `capture-prometheus-metrics.sh`를 백그라운드로 실행한다.
3. k6 프로필을 실행한다. 결과의 `started_at_utc`와 종료 시각을 기록한다.
4. 같은 시간 범위로 `capture-cloudwatch-metrics.sh`를 실행한다.
5. MySQL snapshot을 다시 저장하고 before/after 차이를 분석한다.

CloudWatch는 기본 1분 단위 지표이므로, 1분보다 짧은 테스트는 API 지연 추세만 참고하고 DB 지표의 단정 근거로 사용하지 않는다.

`step-load`와 `stress`의 단계 경계는 `metadata.env`의 `started_at_utc`, `step_duration`, `step_rps` 또는 `stress_rps`로 계산한다. `spike`는 시작 시각부터 30초·40초·100초 경계를 기준으로 `samples.json`의 지연과 회복 시간을 분석한다.
