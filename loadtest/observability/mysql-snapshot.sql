-- dev 부하 테스트 직전과 직후, 같은 MySQL 세션에서 실행해 결과를 각각 저장한다.
-- 값의 절대치보다 실행 전후 증감과 테스트 시간 구간의 RDS 지표를 함께 해석한다.

SELECT UTC_TIMESTAMP() AS captured_at_utc;

SHOW GLOBAL STATUS WHERE Variable_name IN (
  'Threads_connected',
  'Threads_running',
  'Max_used_connections',
  'Innodb_row_lock_current_waits',
  'Innodb_row_lock_time',
  'Innodb_row_lock_waits',
  'Innodb_deadlocks',
  'Created_tmp_disk_tables',
  'Slow_queries'
);

SELECT
  EVENT_NAME,
  COUNT_STAR,
  ROUND(SUM_TIMER_WAIT / 1000000000000, 3) AS total_wait_seconds,
  ROUND(AVG_TIMER_WAIT / 1000000000, 3) AS avg_wait_milliseconds
FROM performance_schema.events_waits_summary_global_by_event_name
WHERE EVENT_NAME LIKE 'wait/lock/%'
ORDER BY SUM_TIMER_WAIT DESC
LIMIT 20;

SELECT
  DIGEST_TEXT,
  COUNT_STAR,
  ROUND(SUM_TIMER_WAIT / 1000000000000, 3) AS total_seconds,
  ROUND(AVG_TIMER_WAIT / 1000000000, 3) AS avg_milliseconds,
  SUM_ROWS_EXAMINED,
  SUM_ROWS_SENT
FROM performance_schema.events_statements_summary_by_digest
WHERE SCHEMA_NAME = DATABASE()
ORDER BY SUM_TIMER_WAIT DESC
LIMIT 20;
