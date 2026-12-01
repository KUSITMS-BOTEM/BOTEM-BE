# 02. CloudFront + OAC + Signed URL

- 이슈: #325 · 계획: [아키텍처 고도화 실행 계획](../architecture-improvement-plan.md) Phase 2
- 적용 환경: prod
- 상태: **운영 적용 완료 (2026-12-02)**. `cloudfront` 모드, 롤링페이퍼·선물 인증 S3 공개 읽기 제거

## 0. 운영 적용 기록

| 단계 | 내용 | 확인 |
|---|---|---|
| 적용 전 버킷 정책 | `profile/*`, `product/*`, `rolling-paper/*`·`gift-verification/*` 공개 읽기 3개 문장, Block Public Access는 ACL만 차단 | 롤링페이퍼 S3 주소 200 (노출 확인) |
| 1. CloudFront 생성 | `terraform apply` 추가 4 (OAC, 공개 키, 키 그룹, 배포), 배포 2분 51초 | — |
| 2. 버킷 정책에 CloudFront 읽기 추가 | 기존 3개 + `AllowCloudFrontRead` (배포 ARN 조건) | CloudFront 프로필 200, 롤링페이퍼 서명 없음·가짜 서명 403, 실제 키로 서명한 URL 200 |
| 3. 앱 전환 | Secret 4개 등록 후 배포 | 새로 올린 프로필 응답 URL이 CloudFront 도메인, 200 |
| 4. 공개 범위 축소 | `PublicReadAttachments` 문장 삭제 | S3 직접 롤링페이퍼 403, S3 프로필·상품 200, CloudFront 서명 없는 롤링페이퍼 403 |

- 변경 전 정책은 CloudShell에 백업해 두었다. 롤백은 `presigned` 모드 전환으로 하며 공개 문장은 되살리지 않는다.
- 서명 개인 키는 운영자 로컬과 GitHub Secret에만 있다.

## 1. 기존 구조의 한계

- 업로드 파일은 S3 Presigned PUT으로 올리고, DB에는 공개 S3 URL(`https://{bucket}.s3.{region}.amazonaws.com/{key}`)을 저장한다. 조회는 브라우저가 이 URL로 S3에서 직접 받는다.
- 그래서 롤링페이퍼 사진·음성과 선물 인증 사진도 **URL만 알면 누구나** 볼 수 있다. 버킷 공개 설정의 실제 값은 운영 확인 결과로 채운다 [운영 확인 필요].
- 계정에 CloudFront 배포가 없다 (2026-12-01 확인). 파일은 서울 리전 S3에서 직접 전송된다.
- 같은 버킷의 `product/` 경로에는 관리자가 올린 상품 이미지가 있다. FE가 Next.js 이미지 최적화, 캔버스 그리기, 카카오 공유 og:image에 이 S3 주소를 그대로 쓴다.

## 2. 기술 도입 목적

- 롤링페이퍼 사진·음성과 선물 인증 사진은 API가 내려준 짧은 만료의 서명 URL로만 열리게 한다.
- 비공개 경로(`rolling-paper/`, `gift-verification/`)의 S3 공개 읽기를 막는다.
- 프로필 이미지는 공개를 유지하되 API 응답에서는 CloudFront로 전송한다. 상품 이미지는 바꾸지 않는다.

## 3. 고려한 대안

| 대안 | 내용 |
|---|---|
| A. S3 Presigned GET만 사용 | CloudFront 없이 비공개 파일 보호 |
| **B. CloudFront + OAC, 비공개는 Signed URL** | 이번 선택 |
| C. CloudFront + Signed Cookie | 화면당 서명 1회, 쿠키 도메인·CORS 설정 필요 |
| D. 앱 서버가 파일 중계 | 권한 확인은 쉽지만 DB가 병목인 서버에 전송 부하 추가 |

## 4. 기술 선택의 근거

- **보안 문제만 보면 A로 충분하다.** A는 이번 구현에 `presigned` 모드로 함께 들어 있어 롤백 경로로 쓴다.
- B는 학습 목적(OAC, 키 그룹, 캐시 정책)과 공개 파일의 엣지 캐시, 읽기 경로 일원화를 위해 선택했다.
- C는 FE의 쿠키·CORS 설정이 얽혀 응답 필드 단위로 바꿀 수 있는 Signed URL로 시작했다.

## 5. 구현 및 설정 방법

### 앱

- DB에 저장된 URL은 바꾸지 않는다. 응답 DTO의 파일 URL 필드에 `@FileUrl`을 붙이면 JSON으로 직렬화할 때 `FileUrlResolver`가 전송용 URL로 바꾼다.
  - 대상: 롤링페이퍼 `photoUrl`·`voiceUrl`, 선물 인증 `imageUrl`, 각종 `profileImageUrl` (응답 DTO 15개, 필드 23개)
  - 우리 버킷 URL이 아니면(카카오 프로필, 외부 상품 이미지) 그대로 둔다.
  - 업로드 URL 발급 응답(`imageUrl`, `fileUrl`)은 바꾸지 않는다. FE가 저장 요청에 그대로 돌려보내는 값이고, 서버 검증이 이 형식을 기준으로 한다.
- 전송 모드 `file-delivery.mode`

  | 모드 | 공개(`profile/`) | 비공개(그 외) | 쓰는 시점 |
  |---|---|---|---|
  | `s3` (기본) | 저장된 S3 URL | 저장된 S3 URL | 버킷 공개 차단 전 |
  | `presigned` | S3 Presigned GET | S3 Presigned GET | 공개 차단 후 롤백 경로 |
  | `cloudfront` | CloudFront URL | CloudFront Signed URL (canned policy) | 목표 상태 |
- 서명 유효 시간 `file-delivery.signed-url-ttl` 기본 1시간. CloudFront Signed URL은 만료 시각을 **정시로 올려** 같은 시간대에는 같은 URL이 나가게 한다(실제 유효 시간 1~2시간). 다시 조회해도 브라우저 캐시를 쓰고 재생 중인 음성이 끊기지 않는다. Presigned 모드는 서명 시각이 URL에 들어가 맞출 수 없다.
- 비회원 보탬 수정은 파일을 바꾸지 않으면 조회 응답의 URL(서명 URL, 만료된 것 포함)을 그대로 보낸다. `FileUrlResolver.toStoredUrl`로 저장 형식으로 되돌린 뒤 기존과 같은 검증(펀딩·첨부 종류·키 형식, S3 존재 확인)을 거친다. 서명은 쓰지 않고 파일 위치만 쓴다.
- CloudFront 개인 키는 GitHub Secret → `.env`로만 넣는다. PEM 머리글 없이 Base64 한 줄로 받는다.

### 인프라 (`infrastructure/modules/file-cdn`, `envs/prod/cdn.tf`)

- OAC(sigv4), 공개 키·키 그룹, 배포 1개.
- 기본 동작은 Signed URL 필수, `profile/*`만 서명 없이 공개. **새 경로가 생기면 기본으로 비공개**가 된다.
- 캐시 정책 `Managed-CachingOptimized`: 쿼리 문자열을 캐시 키에서 빼므로 서명이 달라도 같은 캐시를 쓴다. 업로드 키가 UUID라 같은 키의 내용이 바뀌지 않아 무효화가 필요 없다.
- 도메인은 우선 CloudFront 기본 도메인(`*.cloudfront.net`)을 쓴다. `files.botem.me`는 DNS 위치가 정해지면 ACM(us-east-1)과 함께 추가한다.
- **버킷 정책은 Terraform이 관리하지 않는다.** 버킷 정책 리소스는 정책 전체를 덮어쓴다. 그래서 output `file_cdn_bucket_policy_statement`를 기존 정책에 직접 추가한다.

### 적용 순서

1. 서명 키 생성(로컬), 공개 키로 `terraform apply` 🔒
2. 버킷 정책에 CloudFront 읽기 허용 문장 추가 🔒 (기존 공개 읽기는 유지)
3. Secrets 등록 후 `cloudfront` 모드로 배포 → 화면 확인, 403 검증
4. **마지막에** 버킷 정책의 공개 읽기를 `product/*`, `profile/*`로 좁힌다 🔒. `rolling-paper/`, `gift-verification/`는 CloudFront로만 읽힌다

버킷 전체 공개 차단(Block Public Access 전부 켜기)은 하지 않는다. 상품·프로필 이미지를 S3 주소로 쓰는 곳(FE 이미지 최적화, 캔버스, og:image, 온보딩 미리보기)이 그대로 동작하게 하기 위해서다.

## 6. 발생 가능한 장애 시나리오

| # | 시나리오 | 영향 |
|---|---|---|
| S1 | 앱 전환 전에 비공개 경로 공개 읽기를 제거, 또는 공개 범위를 좁힐 때 `product/*`·`profile/*`를 빠뜨림 | 기존 이미지·상품 이미지 깨짐 |
| S2 | 서명 키 불일치(키 ID·개인 키 오설정) | 비공개 파일 전부 403. `cloudfront` 모드는 설정 누락 시 앱이 시작하지 않아 배포 헬스 체크에서 걸린다 |
| S3 | Signed URL 만료(1시간)보다 오래 연 화면 | 음성 재생·이미지 새로 고침 실패 |
| S4 | FE가 업로드 응답 URL로 미리보기 | 확인 결과 비공개 파일은 로컬 파일로 미리보기, 프로필은 S3 공개 유지라 영향 없음 |
| S5 | CORS 헤더 없음 | 확인 결과 fetch·캔버스는 상품 이미지만 쓰고 상품 이미지는 바뀌지 않아 영향 없음 |
| S7 | 비회원 보탬 수정에서 서명 URL을 다시 보냄 | 저장 형식으로 되돌려 처리 (`toStoredUrl`) |
| S6 | CloudFront 장애 | 파일 조회 실패 |

## 7. 장애 대응 및 복구 방법

- 공개 차단 **전**: `FILE_DELIVERY_MODE=s3`로 재배포.
- 공개 범위를 좁힌 **후**: `FILE_DELIVERY_MODE=presigned`로 재배포. **비공개 경로의 공개 읽기는 복원하지 않는다**(비공개 파일 재노출).
- 키 교체: 새 공개 키로 apply(새 키 생성 후 이전 키 삭제) → `CLOUDFRONT_KEY_PAIR_ID`·`CLOUDFRONT_PRIVATE_KEY` 교체 후 재배포. 교체 사이 짧은 403이 생길 수 있다.
- S3: 화면을 다시 열면 새 서명 URL을 받는다. 필요하면 TTL을 늘린다.

## 8. 도입 전후 성능 비교

### 전송 지연 (2026-12-02)

같은 공개 파일(프로필 JPEG 1.3MB)을 각 경로로 100회 `curl -w`로 요청했다. 측정 위치는 한국 가정망 1곳이며, CloudFront 엣지는 인천(`ICN57`)이었다.

| 경로 | TTFB p50 · p95 | 전체 전송 p50 · p95 |
|---|---|---|
| S3 직접 (ap-northeast-2) | 76ms · 85ms | 222ms · 237ms |
| CloudFront (캐시 적중) | 46ms · 56ms | 191ms · 211ms |

- TTFB 약 30ms(40%), 전체 전송 약 14% 감소. 원본(서울)과 엣지(인천)가 가까워 차이가 작다. 다른 지역·다른 망에서는 측정하지 않았다.
- 캐시 미적중 첫 요청은 반복 측정하지 않았다.

### 접근 통제

| 요청 | 적용 전 | 적용 후 |
|---|---|---|
| 롤링페이퍼 S3 직접 주소 | 200 | **403** |
| 롤링페이퍼 CloudFront 서명 없음 | — | 403 |
| 롤링페이퍼 CloudFront 가짜 서명 | — | 403 |
| 롤링페이퍼 CloudFront 올바른 서명 | — | 200 |
| 프로필·상품 S3 직접 주소 | 200 | 200 (의도대로 유지) |

만료된 서명 URL의 403은 운영에서 따로 확인하지 않았다(만료 시각 계산은 단위 테스트로 검증).

## 9. 운영 비용 비교

| 항목 | 도입 전 | 도입 후 [추정] |
|---|---|---|
| CloudFront | 없음 | 상시 프리 티어(월 1TB, 1천만 요청) 안이면 0원 |
| S3 → CloudFront 전송 | — | 무료 |
| S3 → 인터넷 전송 | S3 요금 | CloudFront 경유분만큼 감소 |

실제 청구액은 다음 달 Cost Explorer로 기입한다.

## 10. 기술적 트레이드오프

- 응답마다 서명 연산이 생긴다(RSA 서명, 필드 수만큼).
- 시간대가 바뀌면 URL이 달라져 브라우저 캐시가 한 번 새로 받는다(CloudFront 캐시는 쿼리를 빼고 맞춘다).
- 만료 시각을 정시로 맞춰 실제 유효 시간이 최대 2시간까지 늘어난다. 캐시 효율과 맞바꾼 노출 시간 증가다.
- 버킷 공개 읽기를 경로 단위로 남겨, 공개 경로와 비공개 경로의 구분이 버킷 정책에 의존한다. 새 비공개 경로를 만들 때 정책을 함께 확인해야 한다.
- 개인 키 관리와 교체 절차가 생긴다.
- 직렬화 시점에 URL을 바꾸므로, 응답에 내려가는 순간이 곧 열람 허가다. **파일을 열 수 있는지는 그 응답을 내려주는 API의 권한 검사로 정해진다.**

## 11. 실제 서비스에 상시 적용할 필요가 있는지

**비공개 파일 보호는 필요하다.** 다만 보안 목적만이라면 `presigned` 모드(CloudFront 없이 S3 Presigned GET)로도 충분하다. CloudFront는 학습 목적과 공개 파일 전송 개선 효과가 크며, 트래픽이 작은 지금은 필수라고 보기 어렵다.
