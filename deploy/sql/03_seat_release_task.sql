USE gridticket;

CREATE TABLE IF NOT EXISTS seat_release_task (
  order_no VARCHAR(64) PRIMARY KEY,
  screening_id BIGINT NOT NULL,
  seat_offsets VARCHAR(255) NOT NULL,
  reason VARCHAR(16) NOT NULL,
  attempts INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  done_at DATETIME(6),
  last_error VARCHAR(255),
  KEY idx_release_due (done_at, next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
