package com.gridticket.controller;

import com.gridticket.common.Result;
import com.gridticket.domain.ReconcileDiff;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.MetricsService;
import com.gridticket.service.ReconcileService;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Demo / ops endpoints. In this single-node teaching project they are left open; production would
 * require an admin token or disable them.
 */
@RestController
@RequestMapping("/internal")
public class InternalController {

    private final ReconcileService reconcileService;
    private final MetricsService metricsService;
    private final SeatOps seatOps;

    public InternalController(
            ReconcileService reconcileService, MetricsService metricsService, SeatOps seatOps) {
        this.reconcileService = reconcileService;
        this.metricsService = metricsService;
        this.seatOps = seatOps;
    }

    @PostMapping("/reconcile/run")
    public Result<Map<String, Integer>> runReconcile(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date) {
        return Result.ok(reconcileService.run(date == null ? LocalDate.now() : date));
    }

    @GetMapping("/reconcile/summary")
    public Result<Map<String, Long>> summary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date) {
        return Result.ok(reconcileService.summary(date == null ? LocalDate.now() : date));
    }

    @GetMapping("/reconcile/diffs")
    public Result<List<ReconcileDiff>> diffs(@RequestParam(defaultValue = "50") int limit) {
        return Result.ok(reconcileService.recentDiffs(limit));
    }

    @GetMapping("/stats")
    public Result<Map<String, Long>> stats() {
        return Result.ok(metricsService.snapshot());
    }

    /**
     * One-click token-bucket demo: fires n requests against a throw-away bucket (capacity tokens,
     * refill = capacity/sec) and reports how many were allowed. Uses its own bucket key so it never
     * consumes a real user's quota.
     */
    @PostMapping("/demo/rate-limit")
    public Result<Map<String, Object>> demoRateLimit(
            @RequestParam(defaultValue = "100") int n,
            @RequestParam(defaultValue = "20") int capacity) {
        int count = Math.max(1, Math.min(n, 2000));
        int cap = Math.max(1, Math.min(capacity, 500));
        String bucketKey = "bucket:demo:" + System.nanoTime();
        int allowed = 0;
        int denied = 0;
        long lastLeft = 0;
        for (int i = 0; i < count; i++) {
            long[] res = seatOps.tryAcquire(bucketKey, cap, cap);
            if (res[0] == 1L) {
                allowed++;
            } else {
                denied++;
            }
            lastLeft = res[1];
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requests", count);
        out.put("capacity", cap);
        out.put("refillPerSecond", cap);
        out.put("allowed", allowed);
        out.put("denied", denied);
        out.put("tokensLeft", lastLeft);
        return Result.ok(out);
    }
}
