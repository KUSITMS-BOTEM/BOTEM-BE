# S3 · 공개 펀딩 상세 조회

- 측정 시각(UTC): 2026-12-03 13:32~13:33
- 애플리케이션 이미지 태그: `51592a2102d45364f41d1d92ae96fd5a3c06f5b1`
- k6: `v0.57.0`
- 데이터셋: `loadtest/seed.sql`을 빈 lab RDS에 적재
- 구성: 앱 2대 / Valkey primary·replica / RDS Multi-AZ / Read Replica on
- 시나리오: `funding-detail.js`, 최대 50 VU, 60초, 공개 펀딩 상세 GET

| 지표 | 측정값 |
|---|---:|
| 요청 수 | 20,445 |
| 처리량 | 340.71 req/s |
| 평균 | 122.57 ms |
| p50 | 63.44 ms |
| p95 | 333.08 ms |
| p99 | 측정 요약 미수집 |
| 최대 | 883.91 ms |
| 실패율 | 0.00% |
| HTTP 200 확인 | 20,445 / 20,445 |

## 판정

- 실패율 기준(`1% 미만`)은 통과했다.
- p95 기준(`300ms 미만`)은 33.08ms 초과해 미통과했다.
- S3 앱 컨테이너에서 `DATASOURCE_REPLICA_ENABLED=true`를 확인했다.
- k6는 p95 threshold 초과로 종료 코드 `99`를 반환했지만, 60초 측정은 끝까지 수행됐으며 HTTP 요청 실패는 없었다.

## 원본 요약

원본 `--summary-export` JSON은 k6 부하 발생기 인스턴스의 다음 경로에 보관했다.

```text
/opt/botem-loadtest/results/20261203-s3-funding-detail-rerun.json
```
