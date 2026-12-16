package com.gridticket.job;

import com.gridticket.service.ReconcileService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Slf4j
@Component
public class ReconcileJob {

    private final ReconcileService reconcileService;

    public ReconcileJob(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(fixedDelay = 300000, initialDelay = 60000)
    public void run() {
        try {
            log.info("reconcile summary: {}", reconcileService.run(LocalDate.now()));
        } catch (Exception e) {
            log.error("reconcile job failed", e);
        }
    }
}
