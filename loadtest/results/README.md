# lab 부하 테스트 결과

이 디렉터리에는 lab에서 실제로 측정한 결과만 저장한다. 추정값이나 다른 구성에서 가져온 수치는 기록하지 않는다.

파일명은 `<UTC 날짜>-<구성>-<프로필>.md`와 `<UTC 날짜>-<구성>-<프로필>.json` 형식을 사용한다.

## 측정 기록 템플릿

```md
# S<0~3> · <baseline|load|stress|spike|soak>

- 측정 시각(UTC):
- 애플리케이션 이미지 태그:
- k6 버전:
- 데이터셋: loadtest/seed.sql (빈 lab DB에서 적재)
- 구성: 앱 <N>대 / Redis <local|Valkey> / RDS <Single-AZ|Multi-AZ> / Replica <on|off>
- 프로필 파라미터:

| 지표 | 측정값 |
|---|---:|
| 처리량(req/s) | |
| p50(ms) | |
| p95(ms) | |
| p99(ms) | |
| 실패율(%) | |
| 앱 평균 CPU(%) | |
| DB 평균 CPU(%) | |
| HikariCP 대기 | |
| Redis 지연(ms) | |
| ReplicaLag(s, S3만) | |
| ASG 인스턴스 수 | |

## 원본 k6 요약

`k6 --summary-export` JSON 파일을 같은 이름으로 함께 저장한다.
```
