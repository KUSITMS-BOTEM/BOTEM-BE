# 04. Transactional Outbox + SQS + DLQ

- 이슈: #327 · 계획: [아키텍처 고도화 실행 계획](../architecture-improvement-plan.md) Phase 4
- 적용 환경: prod (기본 `direct` 모드. SQS는 큐 생성 후 전환)
- 상태: **운영 적용 완료 (2026-12-02)**. `sqs` 모드

## 0. 운영 적용 기록

| 단계 | 내용 | 확인 |
|---|---|---|
| 1. 코드 배포 (`direct` 모드) | V42 마이그레이션 포함 배포 | 배포 전 스냅샷 `botem-predeploy-20261201170121-6909c8f` 자동 생성(약 3분) 후 배포 성공. Phase 1 자동화의 첫 실제 동작 |
| 2. SQS 생성 | `terraform apply` 추가 5 (메인 큐, DLQ, DLQ 수신 제한, 앱 IAM 정책, `botem-ec2-role` 연결). 기존 CloudFront 변경 없음 | — |
| 3. `sqs` 모드 전환 | Secret `OUTBOX_MODE=sqs`, `OUTBOX_SQS_QUEUE_URL` 등록 후 배포 | 존재하지 않는 이벤트 ID로 테스트 메시지 1건 전송 → 30초 뒤 큐 `Visible 0 / NotVisible 0`. 소비자 기동, 수신·삭제 권한, 없는 이벤트 건너뛰기 확인. 완료된 이벤트의 중복 수신(멱등)은 운영에서 확인하지 않았고 테스트(`OutboxRelayTest`)로만 검증했다 |

- 발행(`SendMessage`) 권한은 실제 탈퇴가 발생할 때 확인된다.
- DLQ 이동은 Phase 10 장애 실험(F8)에서 확인한다.

## 1. 기존 구조의 한계

- 탈퇴가 커밋되면 `@TransactionalEventListener` + `@Async`로 프로필 이미지 S3 정리를 전용 실행기에 넘겼다.
- 다음 경우 작업이 사라지고 재시도가 없었다. 실패는 에러 로그로만 남았다.
  - 커밋 직후 서버가 종료됨(배포 전환, 장애)
  - 실행기 포화(큐 100개 초과 시 버림)
  - S3 실패
- 이 실행기는 이 작업 하나에만 쓰였다.

## 2. 기술 도입 목적

- 비즈니스 변경과 후속 작업 기록을 한 트랜잭션에 묶어, 커밋됐다면 후속 작업이 반드시 남게 한다.
- 메시지 큐의 At-least-once 전달, 멱등 처리, 재시도, DLQ를 직접 구현하고 검증한다(학습 목적).
- 대상은 **탈퇴 프로필 이미지 정리 하나**다. 기획에 없는 이벤트는 만들지 않았다. 알림(#160)이 확정되면 같은 구조에 이벤트 유형만 더한다.

## 3. 고려한 대안

| 대안 | 장점 | 단점 |
|---|---|---|
| A. 기존 `@Async` 유지 | 변경 없음 | 유실·재시도 없음 |
| B. Outbox + DB 폴링 처리 | 새 인프라 없음 | 큐 기능(가시성 타임아웃, DLQ)을 직접 구현 |
| **C. Outbox + SQS Standard + DLQ** | 전달 보장·재시도·DLQ·적체 지표를 큐가 제공 | 운영 요소 증가, 현재 규모에서 과함 |
| D. CDC(Debezium) | 폴링 없음 | Kafka Connect 등 운영 부담 |
| E. SNS+SQS, EventBridge | 다중 소비자 확장 | 소비자가 하나라 이점 없음 |
| F. Kafka(MSK) | 순서·재처리 강함 | 비용·운영 부담 매우 큼 |

## 4. 기술 선택의 근거

- B와 C를 **둘 다 구현하고 설정으로 고른다**(`outbox.mode = direct | sqs`).
  - `direct`(B): 로컬·테스트, SQS를 만들기 전, SQS 장애 시의 대체 경로
  - `sqs`(C): 학습 목표(큐, DLQ, 멱등성)를 위한 목표 구성
- SQS는 순서가 필요 없는 정리 작업이라 FIFO 대신 Standard를 쓰고, 중복 전달은 멱등 처리로 해결한다.
- Spring Cloud AWS 대신 AWS SDK v2 `sqs`를 직접 썼다. Spring Boot 4 지원을 확인하지 못했고, 필요한 기능(보내기·받기·지우기)이 적기 때문이다.

## 5. 구현 및 설정 방법

### 흐름

```text
탈퇴 트랜잭션 ─┬─ 회원 익명화·토큰·계좌 삭제
               └─ outbox_events INSERT (PENDING)          ← 함께 커밋/롤백
                          │
OutboxRelay (5초마다, SELECT … FOR UPDATE SKIP LOCKED, 50건)
   ├─ direct: PUBLISHED 표시 → 커밋 후 바로 처리
   └─ sqs:    10건씩 SendMessageBatch → 성공분만 PUBLISHED
                          │
SqsOutboxConsumer (long polling 20초)
   └─ 처리 성공 → COMPLETED 표시 → 메시지 삭제
      처리 실패 → 삭제 안 함 → 가시성 타임아웃 후 재수신 → 5회 초과 시 DLQ
```

### 구성 요소 (`global/outbox`)

| 구성 | 역할 |
|---|---|
| `outbox_events` (V42) | 이벤트 ID(UUID, 유니크), 유형, 대상 ID, 상태, 시도 횟수, 다음 시도 시각, 마지막 오류, 발행·완료 시각 |
| `OutboxEventRecorder` | 호출한 쪽 트랜잭션 안에서만 기록(`Propagation.MANDATORY`) |
| `OutboxRelay` | 발행·재시도·재발행·정리. 잠긴 행은 건너뛰어 서버 여러 대(Blue/Green 겹침 포함)에서도 중복 발행하지 않는다 |
| `OutboxEventProcessor` | 이미 완료된 이벤트는 건너뛰고(멱등), 처리기를 DB 트랜잭션 밖에서 실행한 뒤 완료 표시 |
| `SqsOutboxPublisher` / `SqsOutboxConsumer` | `sqs` 모드에서만 생성. 메시지 본문은 이벤트 ID뿐이라 큐에 개인정보가 남지 않는다 |
| `UserWithdrawnOutboxHandler` | 회원 경로(`profile/{userId}/`) 전체 삭제. 여러 번 실행해도 결과가 같다 |

### 재시도·보존 규칙

| 항목 | 값 | 이유 |
|---|---|---|
| 발행·처리 실패 재시도 | 30초 × 2ⁿ, 최대 1시간, 5회 | 일시 장애는 곧 회복, 영구 장애는 멈춤 |
| 5회 실패 | FAILED + 에러 로그(Sentry·Discord) | 사람이 확인 |
| 재발행 | PUBLISHED 후 1시간 동안 완료되지 않으면 | 큐에서 만료·유실된 메시지 복구 |
| 완료 행 보관 | 14일 후 삭제 (매일 04:30) | SQS 보존 기간 이상이어야 늦게 온 중복을 거른다 |
| PENDING·PUBLISHED·FAILED | 자동 삭제 안 함 | 재발행·조사 근거 |
| SQS 메인 큐·DLQ 보존 | 14일 (최대) | 기본 4일이면 소비자가 오래 멈췄을 때 DLQ로도 가지 않고 사라진다 |
| 가시성 타임아웃 | 180초 | 처리 시간(수 초)의 여유 있는 배수 |
| maxReceiveCount | 5 | 이후 DLQ |

### 설정

| 환경 변수 | 기본값 | 설명 |
|---|---|---|
| `OUTBOX_MODE` | `direct` | `sqs`로 바꾸면 큐 사용 |
| `OUTBOX_SQS_QUEUE_URL` | 없음 | `sqs` 모드 필수. 없으면 앱이 시작하지 않는다 |

### 인프라 (`infrastructure/modules/messaging`, `envs/prod/messaging.tf`)

- SQS Standard + DLQ, SSE 암호화, DLQ는 이 큐의 메시지만 받도록 제한
- 앱용 IAM 정책: 해당 큐의 보내기·받기·삭제·가시성 변경·속성 조회만
- 운영 EC2 Role은 아직 Terraform이 관리하지 않아(Phase 5b) 이름으로 정책만 붙인다

### 정리한 것

- 기존 `@Async` 후처리 실행기(`PostProcessingAsyncConfig`, 설정 `post-processing.async.*`)는 이 작업 하나에만 쓰여 삭제했다.
- `ProfileImageService.deleteAllImages`는 실패를 삼키지 않고 예외를 던져 Outbox가 재시도하게 바꿨다.

## 6. 발생 가능한 장애 시나리오

| # | 시나리오 | 결과 (테스트로 확인한 것) |
|---|---|---|
| S1 | 탈퇴 트랜잭션 롤백 | 이벤트도 남지 않음 ✅ |
| S2 | 커밋 후 발행 전 서버 종료 | PENDING으로 남아 다음 주기에 발행 (구조상 보장) |
| S3 | S3 실패 | 백오프 후 재시도, 기한 전에는 다시 처리하지 않음 ✅ |
| S4 | 재시도 모두 실패 | FAILED로 멈추고 에러 로그 ✅ |
| S5 | SQS 배치 일부 실패 | 실패한 이벤트만 PENDING, 나머지 PUBLISHED ✅ |
| S6 | 발행 후 메시지 유실·만료 | 1시간 뒤 재발행 ✅ |
| S7 | 같은 메시지 중복 전달 | 완료된 이벤트는 처리하지 않음 ✅ |
| S8 | 소비자 처리 실패 | 메시지를 지우지 않아 재수신, 5회 후 DLQ ✅(삭제 안 함까지) |
| S9 | 서버 두 대가 동시에 발행 | 잠긴 행을 건너뛰어 나눠 가짐 ✅ (실제 MySQL) |
| S10 | SQS·IAM 장애 | 발행 실패 → PENDING 재시도. 오래가면 `direct`로 전환 |

## 7. 장애 대응 및 복구 방법

- FAILED 확인: `SELECT event_id, event_type, aggregate_id, attempt_count, last_error FROM outbox_events WHERE status = 'FAILED';`
- 원인 해결 후 재처리: `UPDATE outbox_events SET status = 'PENDING', attempt_count = 0, next_attempt_at = NOW(6) WHERE event_id = ?;`
- DLQ 메시지는 원인 해결 후 원래 큐로 되돌린다: `aws sqs start-message-move-task --source-arn <DLQ ARN>`. DLQ에 간 이벤트도 Outbox 행이 PUBLISHED로 남아 있어 1시간 뒤 재발행되므로, 재발행이 5회 시도를 넘으면 FAILED로 드러난다.
- SQS 전체 장애: `OUTBOX_MODE=direct`로 재배포. 큐에 남은 메시지는 나중에 처리돼도 멱등이라 안전하다.

## 8. 도입 전후 성능 비교

이 기술의 목적은 속도가 아니라 **유실 방지**다. 신뢰성은 6번 표처럼 테스트로 확인했다.

- 단위·DB 연동 테스트 13개(H2), 실제 MySQL 잠금 테스트 1개, 전체 798개 통과
- 운영 연결 확인: 테스트 메시지 수신·삭제 성공(0번 표).
- **측정하지 않음**: 실제 탈퇴 이벤트의 전달 지연, 탈퇴 API 응답 시간 전후 비교, 실제 DLQ 이동. 탈퇴 빈도가 낮아 운영 데이터로는 의미 있는 분포를 얻기 어렵고, Phase 10 lab 실험에서 잰다.

## 9. 운영 비용 비교

| 항목 | 도입 전 | 도입 후 [추정] |
|---|---|---|
| SQS 요청 | 없음 | 소비자 long polling 1개(20초)면 월 약 13만 건 + 발행 수. 서버가 2대 겹치는 배포 중에도 월 100만 건 프리 티어 안 |
| DB | — | 5초마다 잠금 조회 1회. 대상이 없으면 인덱스 범위 조회만 |

실제 청구액은 SQS 생성 다음 달 Cost Explorer로 기입한다.

## 10. 기술적 트레이드오프

- 이벤트 하나에 테이블, 스케줄러, 큐, IAM, 운영 절차가 생긴다.
- 처리가 비동기라 탈퇴 직후 이미지는 몇 초 뒤에 지워진다(기존 `@Async`와 같음).
- 5초 주기 DB 조회가 상시 생긴다.
- `sqs` 모드에서도 정확히 한 번 처리는 보장하지 않는다. 같은 이벤트가 동시에 두 번 처리될 수 있으므로 처리기는 반드시 멱등이어야 한다.

## 11. 실제 서비스에 상시 적용할 필요가 있는지

- **Outbox는 유용하다.** 비용이 작고 탈퇴 정리 유실을 없앤다. `direct` 모드로 상시 적용한다.
- **SQS는 현재 규모에서 필요하지 않다.** 소비자가 같은 앱이고 이벤트가 하루 몇 건이라 `direct`로 충분하다. SQS는 학습·검증 목적으로 운영해 보고, 이벤트 종류나 소비자가 늘 때(알림 등) 의미가 커진다.
