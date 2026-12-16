package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.domain.DiffType;
import com.gridticket.domain.LogAction;
import com.gridticket.domain.OrderStatus;
import com.gridticket.domain.ReconcileDiff;
import com.gridticket.domain.Screening;
import com.gridticket.domain.SeatOccupyLog;
import com.gridticket.domain.TicketOrder;
import com.gridticket.dto.ScreeningMeta;
import com.gridticket.mapper.ReconcileDiffMapper;
import com.gridticket.mapper.ScreeningMapper;
import com.gridticket.mapper.SeatOccupyLogMapper;
import com.gridticket.mapper.TicketOrderMapper;
import com.gridticket.redis.SeatOps;

import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Three-way reconciliation: Redis bitmap (real-time truth) / seat_occupy_log (ledger) /
 * ticket_order (business truth). With a single occupation bit, an unmatched seat cannot be
 * distinguished from an in-flight booking.
 */
@Slf4j
@Service
public class ReconcileService {

    private final ScreeningMapper screeningMapper;
    private final TicketOrderMapper orderMapper;
    private final SeatOccupyLogMapper logMapper;
    private final ReconcileDiffMapper diffMapper;
    private final ScreeningCacheService cache;
    private final SeatOps seatOps;
    private final MetricsService metrics;

    public ReconcileService(
            ScreeningMapper screeningMapper,
            TicketOrderMapper orderMapper,
            SeatOccupyLogMapper logMapper,
            ReconcileDiffMapper diffMapper,
            ScreeningCacheService cache,
            SeatOps seatOps,
            MetricsService metrics) {
        this.screeningMapper = screeningMapper;
        this.orderMapper = orderMapper;
        this.logMapper = logMapper;
        this.diffMapper = diffMapper;
        this.cache = cache;
        this.seatOps = seatOps;
        this.metrics = metrics;
    }

    public Map<String, Integer> run(LocalDate date) {
        Map<String, Integer> summary = new LinkedHashMap<>();
        summary.put(DiffType.ORPHAN_SEAT, 0);
        summary.put(DiffType.LOST_SEAT, 0);
        summary.put(DiffType.LOG_MISMATCH, 0);

        List<Screening> screenings = screeningMapper.selectList(null);
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);

        for (Screening s : screenings) {
            long sid = s.getId();
            ReconcileDiff previousAlert =
                    diffMapper.selectOne(
                            Wrappers.<ReconcileDiff>lambdaQuery()
                                    .eq(ReconcileDiff::getScreeningId, sid)
                                    .eq(ReconcileDiff::getType, DiffType.ORPHAN_SEAT)
                                    .eq(ReconcileDiff::getStatus, "OPEN")
                                    .orderByDesc(ReconcileDiff::getId)
                                    .last("LIMIT 1"));
            ScreeningMeta meta = cache.getMeta(sid);
            int totalSeats = meta.getRows() * meta.getCols();
            byte[] raw = seatOps.seatBitmap(sid);
            Set<Integer> occupied = decode(raw, totalSeats);

            List<TicketOrder> active =
                    orderMapper.selectList(
                            Wrappers.<TicketOrder>lambdaQuery()
                                    .eq(TicketOrder::getScreeningId, sid)
                                    .in(
                                            TicketOrder::getStatus,
                                            OrderStatus.PENDING_PAY,
                                            OrderStatus.PAID));
            Set<Integer> activeOffsets = new HashSet<>();
            for (TicketOrder o : active) {
                for (int off : OrderService.parseOffsets(o.getSeatOffsets())) {
                    activeOffsets.add(off);
                }
            }

            // 1) A booking can commit immediately after this snapshot. Record evidence only.
            Set<Integer> orphan = new HashSet<>(occupied);
            orphan.removeAll(activeOffsets);
            if (!orphan.isEmpty()) {
                String detail =
                        "待复核座位 "
                                + orphan.size()
                                + " 个，offset（最多显示 12 个）"
                                + orphan.stream().sorted().limit(12).toList();
                if (previousAlert == null || !detail.equals(previousAlert.getDetail())) {
                    insertDiff(date, sid, null, DiffType.ORPHAN_SEAT, "OPEN", detail);
                }
                summary.merge(DiffType.ORPHAN_SEAT, 1, Integer::sum);
            } else if (previousAlert != null) {
                // Close observations predating this scan after the bitmap and orders match again.
                diffMapper.update(
                        null,
                        Wrappers.<ReconcileDiff>lambdaUpdate()
                                .eq(ReconcileDiff::getScreeningId, sid)
                                .eq(ReconcileDiff::getType, DiffType.ORPHAN_SEAT)
                                .eq(ReconcileDiff::getStatus, "OPEN")
                                .le(ReconcileDiff::getId, previousAlert.getId())
                                .set(ReconcileDiff::getStatus, "RESOLVED"));
            }

            // 2) active order whose seat bit is 0
            for (TicketOrder o : active) {
                List<Integer> missing = new ArrayList<>();
                for (int off : OrderService.parseOffsets(o.getSeatOffsets())) {
                    if (!occupied.contains(off)) {
                        missing.add(off);
                    }
                }
                if (missing.isEmpty()) {
                    continue;
                }
                if (OrderStatus.PAID.equals(o.getStatus())) {
                    boolean restored =
                            seatOps.mark(
                                    sid,
                                    o.getOrderNo(),
                                    missing.stream().mapToInt(Integer::intValue).toArray());
                    insertDiff(
                            date,
                            sid,
                            o.getOrderNo(),
                            DiffType.LOST_SEAT,
                            restored ? "FIXED" : "OPEN",
                            restored
                                    ? "re-marked " + missing.size() + " seat(s) for paid order"
                                    : "seat ownership conflict");
                } else {
                    insertDiff(
                            date,
                            sid,
                            o.getOrderNo(),
                            DiffType.LOST_SEAT,
                            "OPEN",
                            "PENDING_PAY order missing " + missing.size() + " seat(s), alert only");
                }
                summary.merge(DiffType.LOST_SEAT, 1, Integer::sum);
            }

            // 3) ledger count vs order count for the day -> alert only
            long occupyLogs =
                    logMapper.selectCount(
                            Wrappers.<SeatOccupyLog>lambdaQuery()
                                    .eq(SeatOccupyLog::getScreeningId, sid)
                                    .eq(SeatOccupyLog::getAction, LogAction.OCCUPY)
                                    .between(SeatOccupyLog::getCreateTime, dayStart, dayEnd));
            long dayOrders =
                    orderMapper.selectCount(
                            Wrappers.<TicketOrder>lambdaQuery()
                                    .eq(TicketOrder::getScreeningId, sid)
                                    .between(TicketOrder::getCreateTime, dayStart, dayEnd));
            if (occupyLogs < dayOrders) {
                insertDiff(
                        date,
                        sid,
                        null,
                        DiffType.LOG_MISMATCH,
                        "OPEN",
                        "occupy logs=" + occupyLogs + " < orders=" + dayOrders);
                summary.merge(DiffType.LOG_MISMATCH, 1, Integer::sum);
            }
        }
        metrics.reconcileDiff();
        return summary;
    }

    private void insertDiff(
            LocalDate date,
            long screeningId,
            String orderNo,
            String type,
            String status,
            String detail) {
        ReconcileDiff d = new ReconcileDiff();
        d.setBizDate(date);
        d.setScreeningId(screeningId);
        d.setOrderNo(orderNo);
        d.setType(type);
        d.setStatus(status);
        d.setDetail(detail);
        d.setCreateTime(LocalDateTime.now());
        diffMapper.insert(d);
    }

    public static Set<Integer> decode(byte[] raw, int totalSeats) {
        Set<Integer> occupied = new HashSet<>();
        for (int i = 0; i < totalSeats; i++) {
            int byteIndex = i >> 3;
            if (byteIndex >= raw.length) break;
            int bit = (raw[byteIndex] >> (7 - (i & 7))) & 1;
            if (bit == 1) {
                occupied.add(i);
            }
        }
        return occupied;
    }

    /** Newest diffs first, for the ops page. */
    public List<ReconcileDiff> recentDiffs(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return diffMapper.selectList(
                Wrappers.<ReconcileDiff>lambdaQuery()
                        .orderByDesc(ReconcileDiff::getId)
                        .last("limit " + n));
    }

    public Map<String, Long> summary(LocalDate date) {
        Map<String, Long> res = new LinkedHashMap<>();
        for (String type :
                List.of(DiffType.ORPHAN_SEAT, DiffType.LOST_SEAT, DiffType.LOG_MISMATCH)) {
            res.put(
                    type,
                    diffMapper.selectCount(
                            Wrappers.<ReconcileDiff>lambdaQuery()
                                    .eq(ReconcileDiff::getBizDate, date)
                                    .eq(ReconcileDiff::getType, type)));
        }
        return res;
    }
}
