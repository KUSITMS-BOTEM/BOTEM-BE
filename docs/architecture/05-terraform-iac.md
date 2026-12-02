# 05. Terraform IaC

- 이슈: #324(5a 기반), #328(5b 운영 import·lab) · 계획: [아키텍처 고도화 실행 계획](../architecture-improvement-plan.md) Phase 5
- 적용 환경: prod(import 완료), lab(네트워크 코드만, 생성 전)
- 상태: **운영 리소스 23개 import 완료, `terraform plan` 변경 0건 (2026-12-02)**

## 1. 기존 구조의 한계

- 운영 인프라를 콘솔에서 만들어 설정이 코드로 남아 있지 않았다. 같은 환경을 다시 만들 수 없고, 누가 언제 무엇을 바꿨는지 알 수 없었다.
- import 과정에서 콘솔 설정에 숨어 있던 문제가 드러났다(6번 표). 코드로 보기 전에는 확인할 방법이 없던 것들이다.
- lab 환경을 테스트 때마다 만들고 지우려면 코드가 필요하다.

## 2. 기술 도입 목적

- 운영 인프라를 **변경 없이** 코드로 기록하고, 이후 변경은 코드 → plan 검토 → 승인 → apply로만 한다.
- lab 환경을 명령 한 번으로 만들고 지운다.

## 3. 고려한 대안

| 대안 | 내용 |
|---|---|
| **Terraform** | 기존 리소스 `import` 블록, plan으로 사전 확인, 자료가 가장 많음 |
| CloudFormation | AWS 전용, 기존 리소스 가져오기가 Terraform보다 번거로움 |
| AWS CDK / Pulumi | 범용 언어의 유연함. 리소스 규모에 비해 계층이 하나 더 생김 |
| 콘솔 + 문서화 | 도구 없음. 재현성과 변경 이력이 없음 |

## 4. 기술 선택의 근거

Terraform 1.5+의 `import` 블록과 `plan -generate-config-out`으로 운영 리소스를 새로 만들지 않고 가져올 수 있고, plan으로 "변경 0건"을 확인한 뒤에만 반영할 수 있다.

## 5. 구현 및 설정 방법

### 구조

```text
infrastructure/
├── bootstrap/          # State 버킷 (로컬 State)
├── modules/
│   ├── file-cdn/       # CloudFront + OAC + 키 그룹 (Phase 2)
│   └── messaging/      # SQS + DLQ (Phase 4)
└── envs/
    ├── prod/           # network, compute, database, storage, github-oidc, cdn, messaging
    └── lab/            # network (Phase 6~8에서 확장)
```

### 운영 import 절차 (#328)

1. 읽기 전용 CLI로 리소스 ID 조회
2. `import` 블록 23개 작성
3. `terraform plan -generate-config-out=generated.tf`로 현재 설정 추출
   - 이번 공급자 버전(AWS 6.74)은 자동 계산 속성(arn, create_date 등)까지 생성해 그대로 쓸 수 없었다. 생성 결과를 참고해 실제 설정값만 손으로 옮겼다.
4. plan 확인: **가져오기 23, 추가 0, 변경 16, 삭제 0**
   - 변경 16건은 모두 공통 태그(`Project`, `Environment=prod`, `ManagedBy`) 추가와 AWS에 보내지 않는 Terraform 내부 값(`apply_immediately` 등)이었다. 교체·삭제는 없었다.
5. 승인 후 apply → 다시 plan: **`No changes`**
6. 적용이 끝난 `import` 블록은 지웠다(State에 기록됨).

### 가져온 리소스와 보호 장치

| 영역 | 리소스 | 보호 |
|---|---|---|
| 네트워크 | 보안 그룹 5개 (기본 VPC·서브넷은 data로 조회만) | EC2 그룹은 배포가 SSH 규칙을 넣었다 빼므로 들어오는 규칙 전체가 아니라 80·443 규칙만 개별 리소스로 관리(#349) |
| 서버 | EC2, EIP, EC2 Role·인스턴스 프로파일·인라인 정책·ECR 읽기 연결 | EC2·EIP `prevent_destroy`, AMI·공인 IP 방식 변경 무시 |
| DB | RDS, 서브넷 그룹 | `prevent_destroy`, AWS 삭제 방지, 비밀번호 변경 무시 |
| 저장소 | S3 버킷·정책·공개 차단·소유권·CORS, ECR | `prevent_destroy` |
| 배포 | GitHub OIDC 공급자, 배포 Role·정책·연결 | — |

- 값 대신 참조: 버킷 정책의 CloudFront 문장, 배포 정책의 보안 그룹·RDS·ECR ARN은 리소스 참조로 연결했다. 한쪽이 바뀌면 함께 따라간다.
- 리소스 ID·계정 ID는 비밀 값이 아니어서 코드에 둔다. 비밀번호·개인 키·토큰은 넣지 않는다.

### lab 네트워크 (생성 전)

- 별도 VPC `10.20.0.0/16`, 2개 AZ에 퍼블릭·프라이빗 서브넷
- 앱은 퍼블릭 서브넷 + 퍼블릭 IPv4. Grafana Cloud로 지표를 보내야 하는데, NAT Gateway는 시간당 과금이고 1개만 두면 AZ 장애 실험이 왜곡된다. 들어오는 연결은 ALB에서만 허용한다(Phase 6)
- RDS·ElastiCache는 프라이빗 서브넷(인터넷 경로 없음)
- S3 Gateway 엔드포인트(무료)

## 6. 발생 가능한 장애 시나리오

| # | 시나리오 | 영향 |
|---|---|---|
| S1 | 콘솔에서 운영 설정을 바꿈(drift) | 다음 apply가 콘솔 변경을 되돌림 |
| S2 | plan에 교체(replace)가 섞임 | 운영 리소스 재생성 |
| S3 | State 손상·동시 수정 | 관리 불능, 잘못된 변경 |
| S4 | lab destroy가 prod State를 가리킴 | 운영 삭제 |
| S5 | 배포 중 plan·apply | EC2 보안 그룹 SSH 규칙 충돌 |

### import로 드러난 콘솔 설정 문제 → #349에서 해결 (2026-12-02)

| 위치 | 발견 당시 | 위험 | 조치 (#349) |
|---|---|---|---|
| `launch-wizard-1` | SSH(22) 0.0.0.0/0 상시 개방 | 배포 워크플로의 "배포 중에만 SSH" 설계가 무력화됨 | EC2에서 분리 후 그룹 삭제 |
| `botem-ec2-secruity-group` | SSH를 특정 IP(/32)에 상시 허용 | 유동 IP라 실제로는 아무도 쓰지 못함 | 규칙 삭제, 운영자 접속은 Session Manager로 대체 |
| `botem-rds-sg` | 3306 0.0.0.0/0 | RDS 공개 접근이 꺼져 있어 인터넷에서 바로 닿지는 않지만 규칙이 너무 넓음 | 앱 서버 보안 그룹에서 오는 연결만 허용 |
| `rds-ec2-1` / `ec2-rds-1` | 콘솔 연결 기능이 만든 쌍, EC2에 붙어 있지 않음 | 쓰이지 않는 규칙 | RDS에서 분리, 규칙 비운 뒤 삭제 |
| EC2 루트 볼륨 | 암호화 꺼짐 | 바꾸려면 볼륨 교체 필요 | **남은 과제** (서버 교체 때) |

조치 순서와 확인:

1. 추가만: EC2 Role에 `AmazonSSMManagedInstanceCore`, RDS에 "앱 서버 그룹 → 3306" 규칙, EC2 그룹 규칙을 개별 리소스로 전환(배포의 임시 SSH 규칙과 충돌하지 않도록)
2. Session Manager 접속 확인. 권한보다 먼저 떠 있던 SSM 에이전트는 재시작해야 등록됐다
3. 제거: SSH 상시 규칙 2개, RDS 0.0.0.0/0, 미사용 그룹 연결
   - Terraform이 EC2에서 그룹을 떼기 전에 그룹 삭제를 먼저 시도해 멈췄다. `-target=aws_instance.app`으로 분리를 먼저 적용한 뒤 나머지를 적용했다
4. 서로 참조하던 미사용 그룹 2개 삭제(규칙을 비운 다음 단계에서)
5. 확인: 외부에서 22번 포트 timeout, 443 정상, 운영 API의 DB 조회 정상, Session Manager 접속 정상, `terraform plan` 변경 0건

## 7. 장애 대응 및 복구 방법

- S1: 운영 리소스는 콘솔에서 고치지 않는다. 급하게 고쳤다면 같은 내용을 코드에 반영하고 plan 0건을 확인한다. 정기적으로 `terraform plan`을 돌려 drift를 찾는다.
- S2: plan에 교체·삭제가 있으면 apply하지 않는다. 주요 리소스는 `prevent_destroy`로 Terraform이 계획 단계에서 거부한다.
- S3: State 버킷 버전 관리로 이전 State를 되돌린다. `use_lockfile`로 동시 수정을 막는다.
- S4: prod·lab은 디렉터리·State 키·태그가 모두 다르다. destroy 전 `terraform state list`로 대상이 lab뿐인지 확인한다.
- S5: 배포 중에는 apply하지 않는다. EC2 그룹은 Terraform이 만든 규칙(80·443)만 관리하므로 배포의 임시 SSH 규칙과 충돌하지 않는다(#349).
- 실수로 잘못 가져온 리소스는 `terraform state rm`으로 State에서만 빼면 AWS 리소스는 남는다.

## 8. 도입 전후 성능 비교

성능과 무관하다. 대신 다음을 기록한다.

| 지표 | 결과 |
|---|---|
| import 리소스 수 | 23개 (+ Terraform으로 새로 만든 CloudFront 4, SQS 5) |
| import 후 plan | 변경 0건 |
| 운영 영향 | 태그 추가만, 재시작·연결 끊김 없음 |
| lab 생성·제거 시간 | **측정하지 않음** — Phase 6~8 lab 생성 때 기입 |

## 9. 운영 비용 비교

Terraform 자체 비용은 없다. State 버킷은 수 KB라 사실상 0원이다. 태그로 환경별 비용을 나눠 볼 수 있게 됐다(비용 할당 태그 활성화 필요).

## 10. 기술적 트레이드오프

- 콘솔에서 빠르게 고치는 방식을 쓸 수 없고, 모든 변경이 코드·PR·plan을 거친다.
- State 관리 책임이 생긴다. State에는 리소스 속성이 그대로 담기므로 버킷 접근을 제한해야 한다.
- 생성 기능이 공급자 버전에 따라 그대로 쓸 수 없는 코드를 만들어, 손으로 정리하는 시간이 들었다.
- 배포 워크플로가 보안 그룹 규칙을 직접 바꾸는 구조라 일부 속성은 Terraform이 무시해야 한다.

## 11. 실제 서비스에 상시 적용할 필요가 있는지

**유지할 가치가 있다.** 리소스가 적은 지금은 필수가 아니지만, import 과정에서 SSH 상시 개방 같은 숨은 설정을 찾아낸 것처럼 변경 기록과 검토 효과가 크다. lab 환경 반복 생성에는 사실상 필수다.
