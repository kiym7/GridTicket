USE gridticket;

ALTER TABLE seat_release_task
  ADD COLUMN dead_at DATETIME(6) DEFAULT NULL AFTER done_at,
  ADD KEY idx_release_live (done_at, dead_at, next_attempt_at);
