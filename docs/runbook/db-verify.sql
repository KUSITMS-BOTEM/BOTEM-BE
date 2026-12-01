-- 복구한 DB가 쓸 수 있는 상태인지 확인하는 검증 쿼리 (읽기 전용)
-- 원본 DB와 복구본에서 같은 쿼리를 실행해 결과를 나란히 비교한다
-- 감사 시각(created_at·updated_at)은 UTC로 저장되어 RDS 복구 시각(UTC)과 바로 비교할 수 있다

-- 1. 마지막으로 적용된 마이그레이션 (실패 행이 있으면 success = 0)
SELECT installed_rank, version, description, success, installed_on
FROM flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 5;

-- 2. 주요 테이블 행 수
SELECT 'users' AS table_name, COUNT(*) AS row_count FROM users
UNION ALL SELECT 'fundings', COUNT(*) FROM fundings
UNION ALL SELECT 'contributions', COUNT(*) FROM contributions
UNION ALL SELECT 'rolling_paper_messages', COUNT(*) FROM rolling_paper_messages
UNION ALL SELECT 'gift_verifications', COUNT(*) FROM gift_verifications
UNION ALL SELECT 'contribution_thank_cards', COUNT(*) FROM contribution_thank_cards
UNION ALL SELECT 'surprise_thank_cards', COUNT(*) FROM surprise_thank_cards
UNION ALL SELECT 'payout_accounts', COUNT(*) FROM payout_accounts
UNION ALL SELECT 'wishes', COUNT(*) FROM wishes
UNION ALL SELECT 'friendships', COUNT(*) FROM friendships;

-- 3. 금액 정합성: 보탬 상태별 건수와 금액 합계
SELECT status, COUNT(*) AS contribution_count, SUM(amount) AS total_amount
FROM contributions
GROUP BY status
ORDER BY status;

-- 4. 펀딩 상태별 건수와 펀딩별 확정 금액 합계의 총합
SELECT f.status, COUNT(DISTINCT f.id) AS funding_count, COALESCE(SUM(c.amount), 0) AS confirmed_amount
FROM fundings f
LEFT JOIN contributions c ON c.funding_id = f.id AND c.status = 'CONFIRMED'
GROUP BY f.status
ORDER BY f.status;

-- 5. 가장 최근 기록 시각 (복구 시점이 의도한 시각과 맞는지)
SELECT 'contributions' AS table_name, MAX(created_at) AS last_created_at, MAX(updated_at) AS last_updated_at FROM contributions
UNION ALL SELECT 'fundings', MAX(created_at), MAX(updated_at) FROM fundings
UNION ALL SELECT 'users', MAX(created_at), MAX(updated_at) FROM users
UNION ALL SELECT 'gift_verifications', MAX(created_at), MAX(updated_at) FROM gift_verifications;

-- 6. updated_at 컬럼이 없는 테이블 (스냅샷 이후 변경분을 뽑을 때 기본 키 범위로 비교해야 하는 테이블)
SELECT t.table_name
FROM information_schema.tables t
WHERE t.table_schema = DATABASE()
  AND t.table_type = 'BASE TABLE'
  AND t.table_name <> 'flyway_schema_history'
  AND NOT EXISTS (
      SELECT 1
      FROM information_schema.columns c
      WHERE c.table_schema = t.table_schema
        AND c.table_name = t.table_name
        AND c.column_name = 'updated_at'
  )
ORDER BY t.table_name;
