package com.gridticket.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DB-backed operational counters. Unlike in-memory MetricsService counters, these survive a
 * restart and show the real task backlog.
 */
@Service
public class ObservabilityService {

    private final JdbcTemplate db;

    public ObservabilityService(JdbcTemplate db) {
        this.db = db;
    }

    public Map<String, Long> dbSnapshot() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put(
                "dbReleasePending",
                count(
                        "SELECT COUNT(*) FROM seat_release_task WHERE done_at IS NULL AND dead_at IS NULL"));
        out.put(
                "dbReleaseDone",
                count("SELECT COUNT(*) FROM seat_release_task WHERE done_at IS NOT NULL"));
        out.put(
                "dbReleaseDead",
                count("SELECT COUNT(*) FROM seat_release_task WHERE dead_at IS NOT NULL"));
        out.put(
                "dbNotifyPending",
                count(
                        "SELECT COUNT(*) FROM channel_notify_task WHERE status IN ('PENDING','SENDING')"));
        out.put(
                "dbNotifyDone",
                count("SELECT COUNT(*) FROM channel_notify_task WHERE status='DONE'"));
        out.put(
                "dbNotifyDead",
                count("SELECT COUNT(*) FROM channel_notify_task WHERE status='DEAD'"));
        return out;
    }

    private long count(String sql) {
        Long value = db.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }
}
