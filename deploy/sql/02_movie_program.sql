-- Run against the database initialized by 01_schema.sql.
SET NAMES utf8mb4;

CREATE TEMPORARY TABLE movie_program (
  slot_no INT PRIMARY KEY,
  title VARCHAR(128) NOT NULL,
  duration_min INT NOT NULL,
  poster_file VARCHAR(128) NOT NULL,
  price DECIMAL(10, 2) NOT NULL,
  hall_id BIGINT NOT NULL,
  show_time TIME NOT NULL
) DEFAULT CHARSET = utf8mb4;

-- Each film has a distinct daily time slot in one of the five seed halls.
INSERT INTO
  movie_program
VALUES
  (1, '星际穿越', 169, 'interstellar.jpg', 49.90, 1, '10:00'),
  (2, '长安三万里', 168, 'chang-an.webp', 39.90, 2, '11:00'),
  (3, '马达加斯加的企鹅', 92, 'penguins-of-madagascar.webp', 59.90, 4, '14:00'),
  (4, '蜡笔小新：我们的恐龙日记', 106, 'crayon-shin-chan.jpg', 39.90, 3, '11:00'),
  (5, '千与千寻', 125, 'spirited-away.png', 39.90, 5, '11:30'),
  (6, '盗梦空间', 148, 'inception.jpg', 49.90, 2, '17:15'),
  (7, '复仇者联盟4：终局之战', 181, 'avengers-endgame.webp', 69.90, 3, '18:30'),
  (8, '飞驰人生2', 121, 'pegasus-2.jpg', 49.90, 4, '19:00'),
  (9, '寻梦环游记', 105, 'coco.jpg', 39.90, 5, '16:30'),
  (10, '龙猫', 86, 'my-neighbor-totoro.jpg', 39.90, 4, '10:30'),
  (11, '机器人总动员', 98, 'wall-e.jpg', 39.90, 1, '16:30'),
  (12, '疯狂动物城', 108, 'zootopia.webp', 39.90, 2, '14:30'),
  (13, '头脑特工队', 95, 'inside-out.webp', 39.90, 5, '14:15'),
  (14, '坏蛋联盟', 100, 'the-bad-guys.jpg', 39.90, 3, '13:00'),
  (15, '哪吒之魔童降世', 110, 'ne-zha.jpg', 39.90, 1, '14:00');

START TRANSACTION;

-- Serialize two imports on a stable 01_schema seed row before reading the catalogue.
SELECT
  id INTO @program_lock
FROM
  hall
WHERE
  id = 1 FOR
UPDATE;

INSERT INTO
  movie (title, duration_min, poster_url)
SELECT
  p.title,
  p.duration_min,
  CONCAT('/img/posters/', p.poster_file)
FROM
  movie_program p
WHERE
  NOT EXISTS (
    SELECT
      1
    FROM
      movie m
    WHERE
      m.title = p.title
  )
ORDER BY
  p.slot_no;

UPDATE movie m
JOIN movie_program p ON p.title = m.title
SET
  m.poster_url = CONCAT('/img/posters/', p.poster_file);

-- Keep historical movie IDs and clear only URLs of removed local posters.
UPDATE movie
SET
  poster_url = ''
WHERE
  poster_url IN (
    '/img/posters/wandering-earth-2.jpg',
    '/img/posters/dune-part-two.jpg',
    '/img/posters/sponge-out-of-water.webp',
    '/img/posters/the-godfather.webp',
    '/img/posters/the-avengers.jpg'
  );

-- Reuse unsold demo screenings when the new running time fits the hall.
CREATE TEMPORARY TABLE movie_replacements AS
SELECT
  old.id AS old_id,
  MIN(new_movie.id) AS new_id
FROM
  movie old
  JOIN movie new_movie ON new_movie.title = CASE old.title
    WHEN '海绵宝宝' THEN '蜡笔小新：我们的恐龙日记'
    WHEN '流浪地球2' THEN '马达加斯加的企鹅'
    WHEN '沙丘2' THEN '复仇者联盟4：终局之战'
    WHEN '教父' THEN '复仇者联盟4：终局之战'
    WHEN '复仇者联盟' THEN '复仇者联盟4：终局之战'
  END
GROUP BY
  old.id;

UPDATE screening s
JOIN movie_replacements r ON r.old_id = s.movie_id
JOIN movie replacement ON replacement.id = r.new_id
LEFT JOIN ticket_order booked ON booked.screening_id = s.id
LEFT JOIN seat_occupy_log ledger ON ledger.screening_id = s.id
LEFT JOIN screening other ON other.hall_id = s.hall_id
AND other.id <> s.id
AND other.start_time < s.start_time + INTERVAL replacement.duration_min MINUTE
AND other.end_time > s.start_time
SET
  s.movie_id = replacement.id,
  s.end_time = s.start_time + INTERVAL replacement.duration_min MINUTE
WHERE
  s.status = 1
  AND s.start_time > NOW()
  AND TIME(s.start_time) >= '10:00'
  AND s.start_time + INTERVAL replacement.duration_min MINUTE <= TIMESTAMP(DATE(s.start_time), '23:00')
  AND booked.id IS NULL
  AND ledger.id IS NULL
  AND other.id IS NULL;

UPDATE screening s
JOIN movie_replacements r ON s.movie_id = r.old_id
SET
  s.status = 0
WHERE
  s.status = 1;

DROP TEMPORARY TABLE movie_replacements;

-- Early releases seeded the first five shows at NOW() + a few hours. Move
-- upcoming out-of-hours demo shows in place, keeping their seat maps and orders.
-- These five seed halls are distinct, so the replacements cannot collide either.
CREATE TEMPORARY TABLE daytime_seed_shows AS
WITH
  days AS (
    SELECT
      CURDATE() AS show_day
    UNION
    SELECT
      CURDATE() + INTERVAL 1 DAY
    UNION
    SELECT
      DATE(end_time) + INTERVAL 1 DAY
    FROM
      screening
    WHERE
      end_time >= NOW()
  ),
  candidates AS (
    SELECT
      s.id,
      s.hall_id,
      p.duration_min,
      TIMESTAMP(
        d.show_day,
        CASE s.id
          WHEN 2 THEN '15:00'
          WHEN 5 THEN '18:45'
          ELSE p.show_time
        END
      ) AS starts_at
    FROM
      screening s
      JOIN movie m ON m.id = s.movie_id
      JOIN movie_program p ON p.title = m.title
      CROSS JOIN days d
    WHERE
      (s.id, s.hall_id, p.slot_no) IN ((1, 1, 1), (2, 3, 1), (3, 2, 2), (4, 4, 3), (5, 5, 2))
      AND s.status = 1
      AND s.start_time > NOW()
      AND (
        TIME(s.start_time) < '10:00'
        OR DATE(s.end_time) <> DATE(s.start_time)
        OR TIME(s.end_time) > '23:00'
      )
  )
SELECT
  c.id,
  MIN(c.starts_at) AS start_time,
  MIN(c.starts_at) + INTERVAL c.duration_min MINUTE AS end_time
FROM
  candidates c
WHERE
  c.starts_at > NOW()
  AND NOT EXISTS (
    SELECT
      1
    FROM
      screening other
    WHERE
      other.hall_id = c.hall_id
      AND other.id <> c.id
      AND other.start_time < c.starts_at + INTERVAL c.duration_min MINUTE
      AND other.end_time > c.starts_at
  )
GROUP BY
  c.id,
  c.duration_min;

UPDATE screening s
JOIN daytime_seed_shows t ON t.id = s.id
SET
  s.start_time = t.start_time,
  s.end_time = t.end_time;

DROP TEMPORARY TABLE daytime_seed_shows;

INSERT INTO
  screening (movie_id, hall_id, start_time, end_time, price)
WITH
  program_movies AS (
    SELECT
      p.*,
      (
        SELECT
          MIN(m.id)
        FROM
          movie m
        WHERE
          m.title = p.title
      ) AS movie_id
    FROM
      movie_program p
  ),
  missing AS (
    SELECT
      p.*
    FROM
      program_movies p
    WHERE
      NOT EXISTS (
        SELECT
          1
        FROM
          screening s
          JOIN hall h ON h.id = s.hall_id
          JOIN cinema c ON c.id = h.cinema_id
          AND c.status = 1
        WHERE
          s.movie_id = p.movie_id
          AND s.status = 1
          AND s.start_time > NOW()
          AND s.price > 0
          AND TIME(s.start_time) >= '10:00'
          AND DATE(s.end_time) = DATE(s.start_time)
          AND TIME(s.end_time) <= '23:00'
          AND s.end_time = s.start_time + INTERVAL p.duration_min MINUTE
          AND h.row_count * h.col_count > (
            SELECT
              COALESCE(
                SUM(
                  1 + LENGTH(o.seat_offsets) - LENGTH(
                    REPLACE
                      (o.seat_offsets, ',', '')
                  )
                ),
                0
              )
            FROM
              ticket_order o
            WHERE
              o.screening_id = s.id
              AND o.status IN ('PENDING_PAY', 'PAID')
              AND o.seat_offsets <> ''
          )
      )
  ),
  candidate_days AS (
    -- Try tomorrow first. If it is booked, the day after each existing show
    -- is a candidate too, including the day after the hall's final booking.
    SELECT
      CURDATE() + INTERVAL 1 DAY AS show_day
    UNION
    SELECT
      DATE(end_time) + INTERVAL 1 DAY
    FROM
      screening
    WHERE
      end_time >= CURDATE() + INTERVAL 1 DAY
  ),
  slots AS (
    SELECT
      m.*,
      TIMESTAMP(d.show_day, m.show_time) AS starts_at
    FROM
      missing m
      CROSS JOIN candidate_days d
  ),
  free_slots AS (
    SELECT
      x.movie_id,
      x.hall_id,
      MIN(x.starts_at) AS starts_at,
      x.duration_min,
      x.price,
      x.slot_no
    FROM
      slots x
    WHERE
      NOT EXISTS (
        SELECT
          1
        FROM
          screening s
        WHERE
          s.hall_id = x.hall_id
          AND s.start_time < x.starts_at + INTERVAL x.duration_min MINUTE
          AND s.end_time > x.starts_at
      )
    GROUP BY
      x.movie_id,
      x.hall_id,
      x.duration_min,
      x.price,
      x.slot_no
  )
SELECT
  movie_id,
  hall_id,
  starts_at,
  starts_at + INTERVAL duration_min MINUTE,
  price
FROM
  free_slots
ORDER BY
  slot_no;

COMMIT;

DROP TEMPORARY TABLE movie_program;
