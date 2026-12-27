USE gridticket;
CREATE TABLE IF NOT EXISTS seat_waitlist (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  screening_id BIGINT NOT NULL,
  party_size TINYINT NOT NULL,
  zone VARCHAR(8) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  order_no VARCHAR(64) NOT NULL,
  state VARCHAR(12) NOT NULL DEFAULT 'WAITING',
  planned_offset INT NULL,
  next_check DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  active_slot TINYINT GENERATED ALWAYS AS
    (CASE WHEN state IN ('WAITING','ASSIGNING') THEN 1 ELSE NULL END) STORED,
  UNIQUE KEY uk_wait_active (user_id, screening_id, active_slot),
  UNIQUE KEY uk_wait_request (user_id, request_id),
  UNIQUE KEY uk_wait_order (order_no),
  KEY idx_wait_check (active_slot, next_check, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
