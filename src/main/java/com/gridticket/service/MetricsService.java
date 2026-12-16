package com.gridticket.service;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

@Service
public class MetricsService {

    private final LongAdder occupyOk = new LongAdder();
    private final LongAdder occupyConflict = new LongAdder();
    private final LongAdder rateLimited = new LongAdder();
    private final LongAdder orderPaid = new LongAdder();
    private final LongAdder orderExpired = new LongAdder();
    private final LongAdder reconcileDiff = new LongAdder();

    public void occupyOk() {
        occupyOk.increment();
    }

    public void occupyConflict() {
        occupyConflict.increment();
    }

    public void rateLimited() {
        rateLimited.increment();
    }

    public void orderPaid() {
        orderPaid.increment();
    }

    public void orderExpired() {
        orderExpired.increment();
    }

    public void reconcileDiff() {
        reconcileDiff.increment();
    }

    public Map<String, Long> snapshot() {
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("occupyOk", occupyOk.sum());
        m.put("occupyConflict", occupyConflict.sum());
        m.put("rateLimited", rateLimited.sum());
        m.put("orderPaid", orderPaid.sum());
        m.put("orderExpired", orderExpired.sum());
        m.put("reconcileDiff", reconcileDiff.sum());
        return m;
    }
}
