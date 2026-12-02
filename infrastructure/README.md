# Infrastructure

BOTEM AWS 인프라를 Terraform으로 관리한다. 전체 계획은 [아키텍처 고도화 실행 계획](../docs/architecture-improvement-plan.md)을 따른다.

```text
infrastructure/
├── bootstrap/      # State용 S3 버킷. 최초 1회 apply, 로컬 State
├── envs/
│   ├── prod/       # 운영. 기존 리소스 23개 import 완료(Phase 5b) + CloudFront(Phase 2)·SQS(Phase 4)
│   └── lab/        # 확장 테스트. 테스트할 때만 만들고 destroy
└── modules/        # prod·lab이 함께 쓰는 리소스가 생길 때 추가 (file-cdn, messaging)
```

## 원칙

- `terraform apply`·`destroy`는 lab을 포함해 **승인 후에만** 실행한다. 승인 요청에는 plan 요약(추가·변경·삭제 수), 예상 비용, 되돌리는 방법을 적는다.
- prod는 기존 리소스를 새로 만들지 않고 import한다. plan에 교체(replace)나 삭제가 있으면 apply하지 않는다.
- 시크릿과 계정 ID는 커밋하지 않는다. `*.tfvars`, `backend.hcl`, State 파일은 `.gitignore`에 있다. 예시는 `*.example`로 둔다.
- 모든 리소스는 `Project`, `Environment`(`prod`·`lab`·`shared`), `ManagedBy` 태그를 `default_tags`로 받는다.
- 운영 리소스는 콘솔에서 직접 고치지 않는다. 고쳤다면 같은 내용을 코드에 반영하고 plan이 변경 0건인지 확인한다.

## 준비

- Terraform 1.10 이상 (S3 네이티브 잠금 `use_lockfile`)
- AWS 자격 증명: `aws login` 또는 CloudShell. `aws sts get-caller-identity`로 대상 계정을 먼저 확인한다.

## 1. bootstrap (최초 1회)

```bash
cd infrastructure/bootstrap
terraform init
terraform plan -out=bootstrap.tfplan   # 추가 7, 변경 0, 삭제 0 인지 확인 후 승인 요청
terraform apply bootstrap.tfplan
terraform output -raw state_bucket
```

- bootstrap State는 로컬 `terraform.tfstate`에만 있다(커밋하지 않음). State 버킷은 자기 자신의 State를 담을 수 없기 때문이다.
- `prevent_destroy`는 **Terraform이 버킷을 지우는 plan을 거부할 뿐**이다. 콘솔이나 CLI에서 직접 지우는 것은 막지 않는다. AWS 쪽에서는 버킷이 비어 있지 않으면 삭제가 거부되고(버전 관리로 이전 버전도 남는다), 그 이상의 보호는 없으므로 콘솔에서 이 버킷을 비우거나 지우지 않는다.
- 로컬 State를 잃어도 버킷은 AWS에 그대로 남는다. 다시 Terraform으로 관리하려면 import한다.
  ```bash
  terraform import aws_s3_bucket.state <버킷 이름>
  # versioning, server_side_encryption_configuration, public_access_block, ownership_controls, policy, lifecycle_configuration도 같은 버킷 이름으로 import
  ```

### 비용 할당 태그 활성화

lab 비용을 `Environment` 태그로 나눠 보고 Budgets로 알림을 받으려면, 태그를 비용 할당 태그로 활성화해야 한다. 태그가 붙은 리소스가 생긴 뒤 청구 데이터에 나타나기까지 최대 24시간 걸린다.

```bash
aws ce list-cost-allocation-tags --tag-keys Environment --no-cli-pager        # 목록에 나타났는지 확인
aws ce update-cost-allocation-tags-status \
  --cost-allocation-tags-status TagKey=Environment,Status=Active --no-cli-pager
aws ce list-cost-allocation-tags --tag-keys Environment --no-cli-pager        # Status가 Active인지 확인
```

## 2. 환경 초기화 (prod·lab 공통)

```bash
cp infrastructure/envs/backend.hcl.example infrastructure/envs/prod/backend.hcl   # bucket 값 채우기
cd infrastructure/envs/prod
terraform init -backend-config=backend.hcl
terraform plan
```

## 3. lab 생성·제거 체크리스트

1. 승인 요청: 만들 리소스, 시간당 비용, 예상 사용 시간
2. plan 결과를 승인받은 뒤 같은 plan 파일을 적용한다
   ```bash
   terraform -chdir=infrastructure/envs/lab plan -out=lab.tfplan
   terraform -chdir=infrastructure/envs/lab apply lab.tfplan
   ```
3. 테스트
4. 제거 전 `terraform -chdir=infrastructure/envs/lab state list`로 대상이 lab 리소스뿐인지 확인
5. `terraform -chdir=infrastructure/envs/lab destroy` (승인 후)
6. 남은 리소스 확인
   ```bash
   aws resourcegroupstaggingapi get-resources --tag-filters Key=Environment,Values=lab \
     --query 'ResourceTagMappingList[].ResourceARN' --no-cli-pager
   ```

## CI

PR마다 `terraform fmt -check -recursive`와 디렉터리별 `validate`(backend 없이)를 실행한다. AWS에 접속하지 않는다.
