# S1 · 공개 펀딩 상세 조회

- 측정 시각(UTC): 2026-12-03 12:37~12:38
- 애플리케이션 이미지 태그: `51592a2102d45364f41d1d92ae96fd5a3c06f5b1`
- k6: `v0.57.0`
- 데이터셋: `loadtest/seed.sql`을 빈 lab RDS에 적재
- 구성: 앱 2대 / Valkey / RDS Single-AZ / Read Replica off
- 시나리오: `funding-detail.js`, 최대 50 VU, 60초, 공개 펀딩 상세 GET

| 지표 | 측정값 |
|---|---:|
| 요청 수 | 24,384 |
| 처리량 | 406.35 req/s |
| 평균 | 102.70 ms |
| p50 | 76.32 ms |
| p95 | 259.06 ms |
| p99 | 측정 요약 미수집 |
| 최대 | 844.11 ms |
| 실패율 | 0.00% |
| HTTP 200 확인 | 24,384 / 24,384 |

## 판정

- 실패율 기준(`1% 미만`)과 p95 기준(`300ms 미만`)을 모두 통과했다.
- S0 대비 처리량은 약 2.27배 증가했고, p95는 40.7% 감소했다.

## 원본 요약

원본 `--summary-export` JSON은 k6 부하 발생기 인스턴스의 다음 경로에 보관했다.

```text
/opt/botem-loadtest/results/20261203-s1-funding-detail.json
```
