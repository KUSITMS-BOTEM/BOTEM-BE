-- 펀딩 상세·개설자 관리·결과·감사카드 목록은 펀딩별 보탬을 참여 시각·ID 순으로 조회한다.
-- 기존 (funding_id, status) 인덱스는 상태 조건에는 유리하지만 ORDER BY created_at, id에서 Filesort가 발생한다.
CREATE INDEX idx_contributions_funding_created_id
    ON contributions (funding_id, created_at, id);
