# DB 복구 런북

운영 RDS(MySQL 8.4)의 데이터 손상, 잘못된 마이그레이션, 인스턴스 장애에서 복구하는 절차다.

- 원칙
  - **운영 DB를 직접 덮어쓰거나 지우지 않는다.** 복구는 항상 새 인스턴스로 하고, 확인 후 앱 연결만 바꾼다.
  - 기존 인스턴스는 복구가 끝나도 바로 지우지 않는다. 삭제 방지가 켜져 있다.
  - 모든 시각은 **UTC**로 적는다. RDS 복구 시각과 DB의 `created_at`·`updated_at`이 모두 UTC다. 업무 시각 컬럼(`deadline`, `reveal_at` 등)은 한국 시간이다.
- 아래 `<DB_ID>`, `<SUBNET_GROUP>`, `<SG_ID>`, `<RESTORED_ID>`는 실행 시 채운다. 계정 ID나 엔드포인트를 이 문서에 적지 않는다.

## 0. 현재 백업 설정

| 항목 | 값 | 확인일 |
|---|---|---|
| 자동 백업 보존 기간 | 7일 (2026-12-01에 1일 → 7일) | 2026-12-01 |
| 백업 창 | 16:15–16:45 UTC (한국 01:15–01:45) | 2026-12-01 |
| 삭제 방지 | 켜짐 (2026-12-01) | 2026-12-01 |
| 스토리지 암호화 | 켜짐 | 2026-12-01 |
| Multi-AZ | 꺼짐 (단일 AZ) | 2026-12-01 |
| 배포 전 스냅샷 | 마이그레이션이 바뀐 배포마다 `botem-predeploy-*`, 최근 5개 보관 | — |

확인 명령어:

```bash
aws rds describe-db-instances --db-instance-identifier <DB_ID> --no-cli-pager \
  --query 'DBInstances[].[BackupRetentionPeriod,PreferredBackupWindow,DeletionProtection,StorageEncrypted,MultiAZ,LatestRestorableTime,DBSubnetGroup.DBSubnetGroupName,VpcSecurityGroups[].VpcSecurityGroupId]'
aws rds describe-db-snapshots --db-instance-identifier <DB_ID> --no-cli-pager \
  --query 'DBSnapshots[].[DBSnapshotIdentifier,SnapshotType,SnapshotCreateTime,Status]' --output table
```

## 1. 어떤 절차를 쓸지 고르기

| 상황 | 절차 |
|---|---|
| 마이그레이션이 실패했지만 데이터는 멀쩡함 | [2. 마이그레이션 실패](#2-마이그레이션-실패) — 수정 마이그레이션 |
| 마이그레이션이나 운영 실수로 데이터가 손상됨 | [3. 데이터 손상 복구](#3-데이터-손상-복구) |
| 인스턴스·스토리지 장애로 DB에 접속할 수 없음 | [4. 인스턴스 장애](#4-인스턴스-장애) |
| 복구 절차 연습 | [5. 복구 리허설](#5-복구-리허설) |

## 2. 마이그레이션 실패

`deploy.sh`는 새 컨테이너가 헬스 체크를 통과하지 못하면 기존 컨테이너를 유지한다. 그래서 마이그레이션이 실패해도 서비스는 이전 버전으로 계속 돈다.

1. 실패 내용 확인: 새 컨테이너 로그와 `flyway_schema_history`의 `success = 0` 행
2. MySQL은 DDL이 트랜잭션으로 묶이지 않는다. 실패한 마이그레이션 중 **이미 적용된 DDL이 있는지** 실제 스키마(`SHOW CREATE TABLE`)로 확인한다.
3. **수정 마이그레이션(fix-forward)을 우선한다.**
   - 이미 적용된 마이그레이션 파일은 고치지 않는다.
   - 부분 적용된 DDL은 수동으로 정리하고, 실패 행을 지운 뒤(`DELETE FROM flyway_schema_history WHERE success = 0`) 고친 마이그레이션으로 다시 배포한다.
   - 수동 정리 SQL은 실행 전 PR이나 이슈에 남긴다.
4. 데이터가 바뀌어 수정 마이그레이션으로 되돌릴 수 없을 때만 3번으로 넘어간다.

## 3. 데이터 손상 복구

스냅샷 이후에도 기존 서버는 보탬·입금 확인을 계속 기록한다. 복구본으로 그냥 전환하면 그 기록이 사라진다. 아래 순서를 지킨다.

### 3.1 쓰기 멈추기

1. 손상 범위를 넓히지 않도록 쓰기를 멈춘다. 앱 컨테이너를 멈추는 것이 가장 확실하다.
   ```bash
   docker ps --format '{{.Names}}'   # botem-blue 또는 botem-green
   docker stop <실행 중인 컨테이너>
   ```
2. 멈춘 시각을 **T_stop**(UTC)으로 기록한다.

### 3.2 복구 시점 정하기

| 기준 | 복구 시점 T_restore |
|---|---|
| 마이그레이션 사고 | 해당 배포의 `botem-predeploy-*` 스냅샷 생성 시각 |
| 운영 실수(잘못된 UPDATE·DELETE 등) | 실수 직전 시각. PITR은 `LatestRestorableTime`까지 1초 단위로 가능하다 |

### 3.3 새 인스턴스로 복원

```bash
# 운영 인스턴스의 서브넷 그룹·보안 그룹을 그대로 써서 EC2에서만 접속되게 한다
# 스냅샷에서 복원
aws rds restore-db-instance-from-db-snapshot \
  --db-instance-identifier <RESTORED_ID> \
  --db-snapshot-identifier <SNAPSHOT_ID> \
  --db-instance-class db.t4g.micro \
  --db-subnet-group-name <SUBNET_GROUP> \
  --vpc-security-group-ids <SG_ID> \
  --no-publicly-accessible --no-multi-az

# 또는 특정 시각으로 복원 (PITR)
aws rds restore-db-instance-to-point-in-time \
  --source-db-instance-identifier <DB_ID> \
  --target-db-instance-identifier <RESTORED_ID> \
  --restore-time <T_restore, 예: 2026-12-01T03:00:00Z> \
  --db-instance-class db.t4g.micro \
  --db-subnet-group-name <SUBNET_GROUP> \
  --vpc-security-group-ids <SG_ID> \
  --no-publicly-accessible --no-multi-az

aws rds wait db-instance-available --db-instance-identifier <RESTORED_ID>
```

- 복원본은 기본 파라미터 그룹으로 만들어진다. 운영이 별도 파라미터 그룹을 쓰면 `--db-parameter-group-name`을 붙인다.
- 비밀번호는 원본과 같다.

### 3.4 T_restore ~ T_stop 사이 변경분 옮기기

1. EC2에서 원본과 복원본에 접속한다.
   ```bash
   docker run --rm -it mysql:8.4 mysql -h <엔드포인트> -u <DB_USERNAME> -p botem
   ```
2. 원본에서 T_restore 이후 생기거나 바뀐 행을 뽑는다. 우선 대상은 금액·상태 테이블이다.
   ```sql
   SELECT * FROM contributions WHERE updated_at >= '<T_restore>';
   SELECT * FROM fundings WHERE updated_at >= '<T_restore>';
   SELECT * FROM gift_verifications WHERE updated_at >= '<T_restore>';
   SELECT * FROM users WHERE updated_at >= '<T_restore>';
   -- 나머지 테이블도 같은 조건으로 확인한다
   ```
   `updated_at`이 없는 테이블은 `db-verify.sql`의 6번 쿼리로 찾고, 원본과 복원본의 기본 키 범위를 비교한다.
3. 뽑은 행 중 **손상과 무관한 변경만** 복원본에 반영한다. 손상을 만든 변경(잘못된 마이그레이션이 바꾼 값, 실수 쿼리가 바꾼 행)은 제외한다.
4. 반영 SQL과 대상 행 목록은 이슈에 남긴다.

### 3.5 검증 후 전환

1. 원본과 복원본에서 [`db-verify.sql`](db-verify.sql)을 실행해 비교한다. 차이가 3.4에서 의도한 것뿐인지 확인한다.
2. GitHub Secret `DB_URL`의 호스트를 복원본 엔드포인트로 바꾼다.
3. 손상 원인이 코드라면 이전 커밋에서 Deploy 워크플로를 다시 실행한다. 아니라면 현재 커밋으로 다시 실행한다.
4. 헬스 체크, 주요 화면(홈, 펀딩 상세, 보태기, 입금 확인)을 확인한다. 이 시각까지가 실제 복구 시간이다.
5. 원본 인스턴스는 최소 7일 보존한다. 지울 때는 삭제 방지를 끄고 최종 스냅샷을 남긴다.
6. 복원본에 운영 설정을 다시 맞춘다: 백업 보존 7일, 백업 창, 삭제 방지. 그리고 `RDS_INSTANCE_ID` Secret을 새 식별자로 바꾼다.

## 4. 인스턴스 장애

단일 AZ라 인스턴스나 AZ 장애 시 자동 장애 조치가 없다.

1. RDS 이벤트(`aws rds describe-events --source-identifier <DB_ID> --source-type db-instance --duration 120`)와 콘솔 상태로 장애를 확인한다.
2. AWS가 자동 복구 중이면 기다린다.
3. 복구가 늦어지면 `LatestRestorableTime`으로 PITR 복원한다(3.3). 다른 AZ의 서브넷이 서브넷 그룹에 있으면 그 AZ에 만들어진다.
4. 3.5의 전환 절차를 따른다. 이 경우 원본에 접속할 수 없어 3.4는 할 수 없다. **`LatestRestorableTime` 이후 데이터는 잃는다(RPO).**

## 5. 복구 리허설

운영 DB에는 아무것도 하지 않는다. 스냅샷을 새 인스턴스로 복원해 검증하고 바로 지운다.

1. 시작 시각 기록
2. 최신 자동 스냅샷 또는 `LatestRestorableTime`으로 `botem-restore-drill-<날짜>` 인스턴스 복원 (3.3)
3. 복원 완료 시각 기록
4. EC2에서 접속해 `db-verify.sql` 실행, 원본 결과와 비교
5. 검증 완료 시각 기록
6. 복원본 삭제
   ```bash
   aws rds delete-db-instance --db-instance-identifier botem-restore-drill-<날짜> \
     --skip-final-snapshot --delete-automated-backups
   ```
7. 결과 기록: 복원 소요, 검증 소요, 전체 소요, 문제점. [기록 문서](../architecture/01-rds-backup-recovery.md)의 8)에 남긴다.

- 리허설에서는 앱 연결 전환(3.5의 2~3)을 하지 않는다. 대신 전환에 걸릴 시간을 Deploy 워크플로 평균 실행 시간으로 더해 RTO를 추정하고, 추정이라고 적는다.
- 복원본은 실행 시간만큼 과금된다. 끝나면 `aws rds describe-db-instances --query 'DBInstances[].DBInstanceIdentifier'`로 남은 인스턴스가 없는지 확인한다.
