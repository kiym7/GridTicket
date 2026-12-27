USE gridticket;

-- Add two future showtimes for every movie that currently has no future screening.
-- Safe to run repeatedly; it only inserts when a movie lacks any future show.
INSERT INTO screening (movie_id, hall_id, start_time, end_time, price, status)
SELECT
  m.id,
  ((m.id - 1) % 5) + 1,
  TIMESTAMP(CURDATE() + INTERVAL 1 DAY, slot.show_time),
  TIMESTAMP(CURDATE() + INTERVAL 1 DAY, slot.show_time) + INTERVAL m.duration_min MINUTE,
  CASE ((m.id - 1) % 5)
    WHEN 2 THEN 59.90
    WHEN 4 THEN 69.90
    ELSE 49.90
  END,
  1
FROM movie m
CROSS JOIN (
  SELECT '10:00:00' AS show_time
  UNION ALL
  SELECT '14:30:00'
) slot
WHERE NOT EXISTS (
  SELECT 1
  FROM screening s
  WHERE s.movie_id = m.id
    AND s.status = 1
    AND s.start_time > NOW()
);
