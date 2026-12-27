package com.gridticket.service;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

@Service
public class MetricsService {

    private final LongAdder occupyOk = new LongAdder();
    private final LongAdder occupyConflict = new LongAdder();
    private final LongAdder quotaRejected = new LongAdder();
    private final LongAdder trafficRejected = new LongAdder();
    private final LongAdder orderPaid = new LongAdder();
    private final LongAdder orderExpired = new LongAdder();
    private final LongAdder orderRefunded = new LongAdder();
    private final LongAdder releaseDone = new LongAdder();
    private final LongAdder releaseRetry = new LongAdder();
    private final LongAdder releaseDead = new LongAdder();
    private final LongAdder notifyDone = new LongAdder();
    private final LongAdder notifyRetry = new LongAdder();
    private final LongAdder notifyDead = new LongAdder();
    private final LongAdder reconcileDiff = new LongAdder();

    public void occupyOk() {
        occupyOk.increment();
    }

    public void occupyConflict() {
        occupyConflict.increment();
    }

    public void quotaRejected() {
        quotaRejected.increment();
    }

    public void trafficRejected() {
        trafficRejected.increment();
    }

    public void orderPaid() {
        orderPaid.increment();
    }

    public void orderExpired() {
        orderExpired.increment();
    }

    public void orderRefunded() {
        orderRefunded.increment();
    }

    public void releaseDone() {
        releaseDone.increment();
    }

    public void releaseRetry() {
        releaseRetry.increment();
    }

    public void releaseDead() {
        releaseDead.increment();
    }

    public void notifyDone() {
        notifyDone.increment();
    }

    public void notifyRetry() {
        notifyRetry.increment();
    }

    public void notifyDead() {
        notifyDead.increment();
    }

    public void reconcileDiff() {
        reconcileDiff.increment();
    }

    public Map<String, Long> snapshot() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("occupyOk", occupyOk.sum());
        m.put("occupyConflict", occupyConflict.sum());
        m.put("quotaRejected", quotaRejected.sum());
        m.put("trafficRejected", trafficRejected.sum());
        m.put("orderPaid", orderPaid.sum());
        m.put("orderExpired", orderExpired.sum());
        m.put("orderRefunded", orderRefunded.sum());
        m.put("releaseDone", releaseDone.sum());
        m.put("releaseRetry", releaseRetry.sum());
        m.put("releaseDead", releaseDead.sum());
        m.put("notifyDone", notifyDone.sum());
        m.put("notifyRetry", notifyRetry.sum());
        m.put("notifyDead", notifyDead.sum());
        m.put("reconcileDiff", reconcileDiff.sum());
        return m;
    }
}
