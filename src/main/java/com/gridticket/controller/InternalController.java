package com.gridticket.controller;

import com.gridticket.common.Result;
import com.gridticket.domain.ChannelNotifyTask;
import com.gridticket.domain.ReconcileDiff;
import com.gridticket.dto.RefundVO;
import com.gridticket.service.ChannelNotifyService;
import com.gridticket.service.ChannelSimProxyService;
import com.gridticket.service.FinanceService;
import com.gridticket.service.ObservabilityService;
import com.gridticket.service.MetricsService;
import com.gridticket.service.ReconcileService;
import com.gridticket.service.RefundService;
import com.gridticket.service.SeatReleaseService;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Local demo ops endpoints. Production deployments must protect these with an admin token or
 * disable them.
 */
@RestController
@RequestMapping("/internal")
public class InternalController {

    private final ReconcileService reconcileService;
    private final MetricsService metricsService;
    private final RefundService refundService;
    private final ChannelNotifyService channelNotifyService;
    private final FinanceService financeService;
    private final ChannelSimProxyService channelSimService;
    private final SeatReleaseService seatReleaseService;
    private final ObservabilityService observabilityService;

    public InternalController(
            ReconcileService reconcileService,
            MetricsService metricsService,
            RefundService refundService,
            ChannelNotifyService channelNotifyService,
            FinanceService financeService,
            ChannelSimProxyService channelSimService,
            SeatReleaseService seatReleaseService,
            ObservabilityService observabilityService) {
        this.reconcileService = reconcileService;
        this.metricsService = metricsService;
        this.refundService = refundService;
        this.channelNotifyService = channelNotifyService;
        this.financeService = financeService;
        this.channelSimService = channelSimService;
        this.seatReleaseService = seatReleaseService;
        this.observabilityService = observabilityService;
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
        Map<String, Long> out = new java.util.LinkedHashMap<>(metricsService.snapshot());
        out.putAll(observabilityService.dbSnapshot());
        return Result.ok(out);
    }

    @GetMapping("/refunds")
    public Result<List<RefundVO>> refunds(@RequestParam(defaultValue = "50") int limit) {
        return Result.ok(refundService.recent(limit));
    }

    @GetMapping("/notify-tasks")
    public Result<List<ChannelNotifyTask>> notifyTasks(
            @RequestParam(defaultValue = "50") int limit) {
        return Result.ok(channelNotifyService.recent(limit));
    }

    @GetMapping("/finance/summary")
    public Result<Map<String, Object>> financeSummary(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate date) {
        return Result.ok(financeService.summary(date));
    }

    @GetMapping("/channel-sim/overview")
    public Result<Map<String, Object>> channelSimOverview(
            @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(channelSimService.overview(limit));
    }

    @GetMapping("/release-tasks")
    public Result<List<Map<String, Object>>> releaseTasks(
            @RequestParam(defaultValue = "50") int limit) {
        return Result.ok(seatReleaseService.recent(limit));
    }
}
