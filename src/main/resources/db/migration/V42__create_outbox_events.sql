-- 트랜잭션과 함께 저장해 커밋 후 처리할 후속 작업(탈퇴 이미지 정리 등)을 잃지 않는다 (#327).
-- next_attempt_at·published_at·completed_at은 업무 시각(한국), created_at·updated_at은 감사 시각(UTC)이다
CREATE TABLE outbox_events
(
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    event_id        VARCHAR(36)   NOT NULL,
    event_type      VARCHAR(50)   NOT NULL,
    aggregate_id    BIGINT        NOT NULL,
    status          VARCHAR(20)   NOT NULL,
    attempt_count   INT           NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6)   NOT NULL,
    last_error      VARCHAR(500)  NULL,
    published_at    DATETIME(6)   NULL,
    completed_at    DATETIME(6)   NULL,
    created_at      DATETIME(6)   NOT NULL,
    updated_at      DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_outbox_events_event_id UNIQUE (event_id),
    -- 발행 대상(PENDING, 기한 도래)과 재발행 대상(PUBLISHED, 오래됨)을 상태별로 찾는다
    INDEX idx_outbox_events_status_next_attempt (status, next_attempt_at),
    INDEX idx_outbox_events_status_published (status, published_at),
    INDEX idx_outbox_events_status_completed (status, completed_at)
);
