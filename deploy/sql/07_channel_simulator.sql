USE gridticket;

-- Standalone channel simulator used by channel-simulator/server.py.
INSERT INTO channel_app (channel_code, app_key, app_secret, quota_per_sec, notify_url, status)
VALUES ('OTA_SIM', 'sim-app-key', 'sim-app-secret-change-me', 30,
        'http://localhost:8090/channel/notify', 1)
ON DUPLICATE KEY UPDATE
  app_key = VALUES(app_key),
  app_secret = VALUES(app_secret),
  quota_per_sec = VALUES(quota_per_sec),
  notify_url = VALUES(notify_url),
  status = VALUES(status);
