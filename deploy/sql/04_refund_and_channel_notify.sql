USE gridticket;

ALTER TABLE channel_app
  ADD COLUMN notify_url VARCHAR(255) NOT NULL DEFAULT '' AFTER quota_per_sec;

UPDATE channel_app
SET notify_url = 'http://localhost:8080/internal/mock-channel/notify'
WHERE channel_code = 'TUANGOU';

ALTER TABLE ticket_order
  ADD KEY idx_order_status_expire (status, expire_at);

ALTER TABLE cinema
  ADD KEY idx_cinema_location (latitude, longitude);

CREATE TABLE IF NOT EXISTS refund_order (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  refund_no VARCHAR(64) NOT NULL,
  order_no VARCHAR(64) NOT NULL,
  channel_code VARCHAR(32) NOT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  original_amount DECIMAL(10, 2) NOT NULL,
  fee_rate DECIMAL(5, 4) NOT NULL DEFAULT 0,
  fee DECIMAL(10, 2) NOT NULL,
  refund_amount DECIMAL(10, 2) NOT NULL,
  reason VARCHAR(128) NOT NULL DEFAULT '',
  create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  UNIQUE KEY uk_refund_no (refund_no),
  UNIQUE KEY uk_refund_order (order_no),
  UNIQUE KEY uk_refund_request (channel_code, request_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE IF NOT EXISTS channel_notify_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  event_id VARCHAR(96) NOT NULL,
  order_no VARCHAR(64) NOT NULL,
  channel_code VARCHAR(32) NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  payload TEXT NOT NULL,
  target_url VARCHAR(255) NOT NULL DEFAULT '',
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  attempts INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  last_error VARCHAR(255) DEFAULT NULL,
  create_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  update_time DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  UNIQUE KEY uk_notify_event (event_id),
  UNIQUE KEY uk_notify_order_event (order_no, event_type),
  KEY idx_notify_due (status, next_attempt_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
