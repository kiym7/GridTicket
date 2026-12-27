package com.gridticket.service;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.redis.SeatOps;
import com.gridticket.service.AdjacentSeats.Block;
import com.gridticket.service.AdjacentSeats.Zone;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

@Slf4j
@Service
public class WaitlistService {
    private final JdbcTemplate db;
    private final SeatOps seats;
    private final OrderService orders;
    private final TransactionTemplate tx;
    private final long holdMinutes;

    public WaitlistService(JdbcTemplate db, SeatOps seats, OrderService orders, TransactionTemplate tx,
            @Value("${gridticket.order.expire-minutes:15}") long holdMinutes) {
        this.db = db;
        this.seats = seats;
        this.orders = orders;
        this.tx = tx;
        this.holdMinutes = holdMinutes;
    }

    public record Entry(long id, long screeningId, int partySize, Zone zone, String state, String orderNo) {}
    public record Recommendation(Block block) {}
    private record Show(int rows, int cols, int status, BigDecimal price, LocalDateTime start, LocalDateTime now) {
        boolean open() { return status == 1 && start.isAfter(now); }
    }
    private record Task(Entry entry, long user, String reservedOrder, Integer firstOffset) {}

    private static final RowMapper<Task> TASK = (rs, i) -> {
        String state = rs.getString("state");
        String no = rs.getString("order_no");
        Entry entry = new Entry(rs.getLong("id"), rs.getLong("screening_id"), rs.getInt("party_size"),
                Zone.valueOf(rs.getString("zone")), state, "MATCHED".equals(state) ? no : null);
        return new Task(entry, rs.getLong("user_id"), no, rs.getObject("planned_offset", Integer.class));
    };

    private Show show(long screening) {
        var rows = db.query("""
                SELECT h.row_count,h.col_count,s.status,s.price,s.start_time,NOW(6)
                FROM screening s JOIN hall h ON h.id=s.hall_id WHERE s.id=?
                """, (rs,i) -> new Show(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getBigDecimal(4),
                        rs.getTimestamp(5).toLocalDateTime(), rs.getTimestamp(6).toLocalDateTime()), screening);
        if (rows.isEmpty()) throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
        return rows.getFirst();
    }

    private Show requireOpen(long screening, int count) {
        Show show = show(screening);
        if (!show.open()) throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "本场已停止候补与推荐");
        if (count < 1 || count > Math.min(6, show.cols))
            throw new BizException(ErrorCode.BAD_REQUEST, "人数超出本场单笔连座范围");
        return show;
    }

    public Recommendation recommend(long screening, int count, Zone zone) {
        Show show = requireOpen(screening, count);
        return new Recommendation(AdjacentSeats.best(seats.seatBitmap(screening), show.rows, show.cols, count, zone).orElse(null));
    }

    public Entry join(long user, long screening, int count, Zone zone, String request) {
        var replay = byRequest(user, request);
        if (!replay.isEmpty()) return sameRequest(replay.getFirst(), screening, count, zone);
        requireOpen(screening, count);
        try {
            db.update("""
                    INSERT INTO seat_waitlist(user_id,screening_id,party_size,zone,request_id,order_no)
                    VALUES(?,?,?,?,?,?)
                    """, user, screening, count, zone.name(), request, "GW" + UUID.randomUUID().toString().replace("-", ""));
        } catch (DuplicateKeyException e) {
            replay = byRequest(user, request);
            if (!replay.isEmpty()) return sameRequest(replay.getFirst(), screening, count, zone);
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "本场已有进行中的候补，请在我的订单中查看");
        }
        return byRequest(user, request).getFirst().entry;
    }

    private List<Task> byRequest(long user, String request) {
        return db.query("SELECT * FROM seat_waitlist WHERE user_id=? AND request_id=?", TASK, user, request);
    }

    private Entry sameRequest(Task task, long screening, int count, Zone zone) {
        Entry e = task.entry;
        if (e.screeningId != screening || e.partySize != count || e.zone != zone)
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT);
        return e;
    }

    public List<Entry> mine(long user) {
        return db.query("SELECT * FROM seat_waitlist WHERE user_id=? ORDER BY active_slot DESC,id DESC LIMIT 50", TASK, user)
                .stream().map(Task::entry).toList();
    }

    public Entry cancel(long user, long id) {
        return tx.execute(status -> {
            var rows = db.query("SELECT * FROM seat_waitlist WHERE id=? AND user_id=? FOR UPDATE", TASK, id, user);
            if (rows.isEmpty()) throw new BizException(ErrorCode.ORDER_NOT_FOUND);
            Task task = rows.getFirst();
            if ("MATCHED".equals(task.entry.state))
                throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "已生成待支付订单，请从订单中取消");
            if (active(task)) close(task, "CANCELLED");
            return db.query("SELECT * FROM seat_waitlist WHERE id=?", TASK, id).getFirst().entry;
        });
    }

    private static boolean active(Task task) {
        return "WAITING".equals(task.entry.state) || "ASSIGNING".equals(task.entry.state);
    }

    private static int[] offsets(Task task) {
        return IntStream.range(task.firstOffset, task.firstOffset + task.entry.partySize).toArray();
    }

    private void close(Task task, String state) {
        if (task.firstOffset != null) seats.release(task.entry.screeningId, task.reservedOrder, offsets(task));
        db.update("UPDATE seat_waitlist SET state=?,planned_offset=NULL WHERE id=?", state, task.entry.id);
    }

    @Scheduled(fixedDelayString = "${gridticket.waitlist.poll-ms:1000}", initialDelayString = "${gridticket.waitlist.poll-ms:1000}")
    public void poll() {
        var due = db.queryForList("""
                SELECT id FROM seat_waitlist WHERE active_slot=1 AND next_check<=NOW(6)
                ORDER BY next_check,id LIMIT 64
                """, Long.class);
        for (long id : due) {
            try {
                // Commit the exact seats and future order number before touching Redis.
                if (Boolean.TRUE.equals(tx.execute(status -> advance(id))))
                    tx.executeWithoutResult(status -> advance(id));
            } catch (RuntimeException e) {
                log.warn("Retrying seat waitlist entry {}", id, e);
                db.update("UPDATE seat_waitlist SET next_check=NOW(6)+INTERVAL 5 SECOND WHERE id=? AND active_slot=1", id);
            }
        }
    }

    private boolean advance(long id) {
        var rows = db.query("""
                SELECT * FROM seat_waitlist WHERE id=? AND active_slot=1 AND next_check<=NOW(6)
                FOR UPDATE SKIP LOCKED
                """, TASK, id);
        if (rows.isEmpty()) return false;
        Task task = rows.getFirst();
        Entry entry = task.entry;
        Show show = show(entry.screeningId);
        if (!show.open()) {
            close(task, "EXPIRED");
            return false;
        }
        if (task.firstOffset == null) {
            var block = AdjacentSeats.best(seats.seatBitmap(entry.screeningId), show.rows, show.cols, entry.partySize, entry.zone);
            if (block.isEmpty()) {
                defer(id);
                return false;
            }
            db.update("UPDATE seat_waitlist SET state='ASSIGNING',planned_offset=? WHERE id=?", block.get().offset(show.cols), id);
            return true;
        }
        int[] offsets = offsets(task);
        long result = seats.occupy(entry.screeningId, task.reservedOrder, offsets);
        if (result == 1) {
            defer(id);
            return false;
        }
        if (result != 0) throw new IllegalStateException("Unable to reserve waitlist seats");
        LocalDateTime deadline = show.now.plusMinutes(holdMinutes);
        orders.insertPending(OrderService.pendingOrder(task.reservedOrder, entry.screeningId, task.user,
                "APP", null, offsets, show.cols, show.price, show.now, deadline.isBefore(show.start) ? deadline : show.start));
        db.update("UPDATE seat_waitlist SET state='MATCHED' WHERE id=?", id);
        return false;
    }

    private void defer(long id) {
        db.update("""
                UPDATE seat_waitlist SET state='WAITING',planned_offset=NULL,next_check=NOW(6)+INTERVAL 4 SECOND
                WHERE id=?
                """, id);
    }
}
