CREATE DATABASE IF NOT EXISTS gridticket DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

USE gridticket;

SET NAMES utf8mb4;

DROP TABLE IF EXISTS seat_waitlist;

DROP TABLE IF EXISTS channel_notify_task;

DROP TABLE IF EXISTS refund_order;

DROP TABLE IF EXISTS seat_release_task;

DROP TABLE IF EXISTS reconcile_diff;

DROP TABLE IF EXISTS seat_occupy_log;

DROP TABLE IF EXISTS ticket_order;

DROP TABLE IF EXISTS screening;

DROP TABLE IF EXISTS hall;

DROP TABLE IF EXISTS movie;

DROP TABLE IF EXISTS cinema;

DROP TABLE IF EXISTS channel_app;

DROP TABLE IF EXISTS users;

CREATE TABLE users (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  phone VARCHAR(20) NOT NULL,
  nickname VARCHAR(64) NOT NULL DEFAULT '',
  level TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_phone (phone)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE cinema (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(64) NOT NULL,
  address VARCHAR(255) NOT NULL DEFAULT '',
  longitude DECIMAL(10, 6) NOT NULL,
  latitude DECIMAL(10, 6) NOT NULL,
  status TINYINT NOT NULL DEFAULT 1
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE movie (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  title VARCHAR(128) NOT NULL,
  duration_min INT NOT NULL,
  poster_url VARCHAR(255) NOT NULL DEFAULT ''
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE hall (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  cinema_id BIGINT NOT NULL,
  name VARCHAR(32) NOT NULL,
  row_count INT NOT NULL,
  col_count INT NOT NULL,
  KEY idx_cinema (cinema_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE screening (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  movie_id BIGINT NOT NULL,
  hall_id BIGINT NOT NULL,
  start_time DATETIME NOT NULL,
  end_time DATETIME NOT NULL,
  price DECIMAL(10, 2) NOT NULL,
  status TINYINT NOT NULL DEFAULT 1,
  KEY idx_hall_start (hall_id, start_time),
  KEY idx_movie (movie_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE ticket_order (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(64) NOT NULL,
  screening_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  channel_code VARCHAR(32) NOT NULL DEFAULT 'APP',
  seat_offsets VARCHAR(255) NOT NULL,
  seat_labels VARCHAR(255) NOT NULL DEFAULT '',
  amount DECIMAL(10, 2) NOT NULL,
  status VARCHAR(16) NOT NULL,
  expire_at DATETIME NOT NULL,
  pay_time DATETIME DEFAULT NULL,
  request_id VARCHAR(64) DEFAULT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_order_no (order_no),
  UNIQUE KEY uk_channel_request (channel_code, request_id),
  KEY idx_screening_status (screening_id, status),
  KEY idx_user (user_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE seat_occupy_log (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  screening_id BIGINT NOT NULL,
  order_no VARCHAR(64) NOT NULL,
  seat_offsets VARCHAR(255) NOT NULL DEFAULT '',
  action VARCHAR(16) NOT NULL,
  result VARCHAR(32) NOT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_order_no (order_no),
  KEY idx_screening_time (screening_id, create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE channel_app (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  channel_code VARCHAR(32) NOT NULL,
  app_key VARCHAR(64) NOT NULL,
  app_secret VARCHAR(128) NOT NULL,
  quota_per_sec INT NOT NULL DEFAULT 50,
  status TINYINT NOT NULL DEFAULT 1,
  UNIQUE KEY uk_app_key (app_key),
  UNIQUE KEY uk_channel_code (channel_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE reconcile_diff (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  biz_date DATE NOT NULL,
  screening_id BIGINT DEFAULT NULL,
  order_no VARCHAR(64) DEFAULT NULL,
  type VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  detail VARCHAR(255) NOT NULL DEFAULT '',
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY idx_type_status (type, status),
  KEY idx_biz_date (biz_date)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT INTO
  users (phone, nickname, level)
VALUES
  ('13800000001', 'demo', 0),
  ('13800000002', 'vip', 1);

INSERT INTO
  cinema (name, address, longitude, latitude)
VALUES
  ('格网影城·中关村店', '北京市海淀区中关村大街1号', 116.316833, 39.984253),
  ('格网影城·国贸店', '北京市朝阳区建国门外大街1号', 116.458375, 39.908722),
  ('格网影城·望京店', '北京市朝阳区望京街10号', 116.470183, 39.996174);

INSERT INTO
  movie (title, duration_min)
VALUES
  ('星际穿越', 169),
  ('长安三万里', 168),
  ('马达加斯加的企鹅', 92);

INSERT INTO
  hall (cinema_id, name, row_count, col_count)
VALUES
  (1, '1号激光厅', 10, 12),
  (1, '2号厅', 8, 10),
  (2, 'IMAX厅', 12, 16),
  (2, '3号厅', 8, 10),
  (3, '杜比厅', 10, 12);

SET
  @opening_day = CURDATE() + INTERVAL 1 DAY;

INSERT INTO
  screening (movie_id, hall_id, start_time, end_time, price)
SELECT
  m.id,
  slot.hall_id,
  TIMESTAMP(@opening_day, slot.show_time),
  TIMESTAMP(@opening_day, slot.show_time) + INTERVAL m.duration_min MINUTE,
  slot.price
FROM
  (
    SELECT
      1 AS seq,
      1 AS movie_id,
      1 AS hall_id,
      '10:00' AS show_time,
      49.90 AS price
    UNION ALL
    SELECT
      2,
      1,
      3,
      '15:00',
      79.90
    UNION ALL
    SELECT
      3,
      2,
      2,
      '11:00',
      39.90
    UNION ALL
    SELECT
      4,
      3,
      4,
      '14:00',
      59.90
    UNION ALL
    SELECT
      5,
      2,
      5,
      '18:45',
      69.90
  ) slot
  JOIN movie m ON m.id = slot.movie_id
ORDER BY
  slot.seq;

INSERT INTO
  channel_app (channel_code, app_key, app_secret, quota_per_sec)
VALUES
  ('TUANGOU', 'demo-app-key', 'demo-app-secret-please-change', 50);
