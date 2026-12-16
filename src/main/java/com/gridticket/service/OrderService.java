package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.LogAction;
import com.gridticket.domain.OrderStatus;
import com.gridticket.domain.SeatOccupyLog;
import com.gridticket.domain.TicketOrder;
import com.gridticket.dto.OrderCreateRequest;
import com.gridticket.dto.OrderVO;
import com.gridticket.dto.ScreeningMeta;
import com.gridticket.dto.SeatRef;
import com.gridticket.mapper.SeatOccupyLogMapper;
import com.gridticket.mapper.TicketOrderMapper;
import com.gridticket.redis.RedisKeys;
import com.gridticket.redis.SeatOps;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.connection.RedisZSetCommands.ZAddArgs;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
public class OrderService {

    private static final int MAX_SEATS_PER_ORDER = 6;

    private final TicketOrderMapper orderMapper;
    private final SeatOccupyLogMapper logMapper;
    private final SeatOps seatOps;
    private final ScreeningCacheService screeningCache;
    private final TransactionTemplate txTemplate;
    private final StringRedisTemplate redis;
    private final MetricsService metrics;
    private final SeatReleaseService releases;

    @Value("${gridticket.order.expire-minutes:15}")
    private long expireMinutes;

    public OrderService(
            TicketOrderMapper orderMapper,
            SeatOccupyLogMapper logMapper,
            SeatOps seatOps,
            ScreeningCacheService screeningCache,
            TransactionTemplate txTemplate,
            StringRedisTemplate redis,
            MetricsService metrics,
            SeatReleaseService releases) {
        this.orderMapper = orderMapper;
        this.logMapper = logMapper;
        this.seatOps = seatOps;
        this.screeningCache = screeningCache;
        this.txTemplate = txTemplate;
        this.redis = redis;
        this.metrics = metrics;
        this.releases = releases;
    }

    public OrderVO create(OrderCreateRequest req, Long userId, String channelCode) {
        if (userId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少用户信息");
        }
        if (req.getSeats() == null || req.getSeats().isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择座位");
        }
        if (req.getSeats().size() > MAX_SEATS_PER_ORDER) {
            throw new BizException(ErrorCode.BAD_REQUEST, "单次最多选 " + MAX_SEATS_PER_ORDER + " 个座位");
        }
        if (req.getRequestId() != null) {
            TicketOrder existing = findByRequestId(channelCode, req.getRequestId());
            if (existing != null) {
                return toVO(existing);
            }
        }
        ScreeningMeta meta = screeningCache.getMeta(req.getScreeningId());
        if (meta.getStatus() == null || meta.getStatus() != 1) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "场次不可售");
        }
        List<Integer> offsets = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (SeatRef s : req.getSeats()) {
            if (s.getRow() < 1
                    || s.getRow() > meta.getRows()
                    || s.getCol() < 1
                    || s.getCol() > meta.getCols()) {
                throw new BizException(
                        ErrorCode.BAD_REQUEST, "座位坐标越界: " + s.getRow() + "-" + s.getCol());
            }
            int offset = (s.getRow() - 1) * meta.getCols() + (s.getCol() - 1);
            if (offsets.contains(offset)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "座位重复");
            }
            offsets.add(offset);
            labels.add(s.getRow() + "排" + s.getCol() + "座");
        }
        int[] offsetArr = offsets.stream().mapToInt(Integer::intValue).toArray();

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expireAt = now.plusMinutes(expireMinutes);
        long expireAtMillis = expireAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        String orderNo = "GT" + UUID.randomUUID().toString().replace("-", "");

        long occupyResult =
                seatOps.occupy(meta.getScreeningId(), orderNo, expireAtMillis, offsetArr);
        if (occupyResult == 1) {
            metrics.occupyConflict();
            throw new BizException(ErrorCode.SEAT_OCCUPIED);
        }
        if (occupyResult != 0) {
            throw new BizException(ErrorCode.INTERNAL, "座位锁定失败,请重试");
        }

        TicketOrder order = new TicketOrder();
        order.setOrderNo(orderNo);
        order.setScreeningId(meta.getScreeningId());
        order.setUserId(userId);
        order.setChannelCode(channelCode);
        order.setSeatOffsets(
                offsets.stream().map(String::valueOf).collect(Collectors.joining(",")));
        order.setSeatLabels(String.join(",", labels));
        order.setAmount(meta.getPrice().multiply(BigDecimal.valueOf(offsets.size())));
        order.setStatus(OrderStatus.PENDING_PAY);
        order.setExpireAt(expireAt);
        order.setRequestId(req.getRequestId());
        order.setCreateTime(now);
        order.setUpdateTime(now);

        try {
            txTemplate.executeWithoutResult(
                    status -> {
                        orderMapper.insert(order);
                        insertLog(
                                meta.getScreeningId(),
                                orderNo,
                                order.getSeatOffsets(),
                                LogAction.OCCUPY,
                                "OK");
                    });
        } catch (Exception e) {
            // DB failed after Redis already occupied the seats -> compensate in Redis
            log.warn("create order failed, compensating redis, orderNo={}", orderNo, e);
            compensateRelease(meta.getScreeningId(), orderNo, order.getSeatOffsets(), offsetArr);
            if (e instanceof DuplicateKeyException && req.getRequestId() != null) {
                TicketOrder existing = findByRequestId(channelCode, req.getRequestId());
                if (existing != null) {
                    return toVO(existing);
                }
            }
            throw new BizException(ErrorCode.INTERNAL, "下单失败,请重试");
        }
        metrics.occupyOk();
        return toVO(order);
    }

    private void compensateRelease(
            long screeningId, String orderNo, String seatOffsets, int[] offsets) {
        try {
            seatOps.release(screeningId, orderNo, offsets);
            insertLog(screeningId, orderNo, seatOffsets, LogAction.RELEASE, "COMPENSATE");
        } catch (Exception ex) {
            log.error("compensate release failed, orderNo={}, needs reconcile", orderNo, ex);
        }
    }

    /** pay callback: CAS PENDING_PAY -> PAID, idempotent. Never releases seats. */
    public OrderVO pay(String orderNo) {
        int rows = orderMapper.payBeforeDeadline(orderNo);
        if (rows == 1) {
            redis.opsForZSet().remove(RedisKeys.ORDER_EXPIRE, orderNo);
            TicketOrder paid = requireOrder(orderNo);
            insertLog(
                    paid.getScreeningId(),
                    orderNo,
                    paid.getSeatOffsets(),
                    LogAction.CONFIRM,
                    "PAY");
            metrics.orderPaid();
            return toVO(paid);
        }
        TicketOrder order = requireOrder(orderNo);
        if (OrderStatus.PAID.equals(order.getStatus())) {
            return toVO(order); // idempotent
        }
        if (OrderStatus.PENDING_PAY.equals(order.getStatus())
                || OrderStatus.EXPIRED.equals(order.getStatus())) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "已超过支付截止时间");
        }
        throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "订单当前状态不可支付: " + order.getStatus());
    }

    public OrderVO cancel(String orderNo, Long userId) {
        return txTemplate.execute(
                tx -> {
                    int rows =
                            orderMapper.update(
                                    null,
                                    Wrappers.<TicketOrder>lambdaUpdate()
                                            .eq(TicketOrder::getOrderNo, orderNo)
                                            .eq(TicketOrder::getUserId, userId)
                                            .eq(TicketOrder::getStatus, OrderStatus.PENDING_PAY)
                                            .set(TicketOrder::getStatus, OrderStatus.CANCELLED)
                                            .set(TicketOrder::getUpdateTime, LocalDateTime.now()));
                    TicketOrder order = requireOrder(orderNo);
                    if (!order.getUserId().equals(userId))
                        throw new BizException(ErrorCode.ORDER_NOT_FOUND);
                    if (rows == 1) releases.enqueue(order, "CANCEL");
                    if (OrderStatus.CANCELLED.equals(order.getStatus())
                            || OrderStatus.EXPIRED.equals(order.getStatus())) {
                        return toVO(order);
                    }
                    throw new BizException(
                            ErrorCode.ORDER_STATUS_INVALID, "订单当前状态不可取消: " + order.getStatus());
                });
    }

    /**
     * Called by the expire job. CAS first, release seats only when this call actually wins the
     * transition.
     */
    public void expireOrder(String orderNo) {
        boolean expired =
                Boolean.TRUE.equals(
                        txTemplate.execute(
                                tx -> {
                                    if (orderMapper.expireIfDue(orderNo) == 0) return false;
                                    releases.enqueue(requireOrder(orderNo), "EXPIRE");
                                    return true;
                                }));
        if (expired) {
            metrics.orderExpired();
            return;
        }
        TicketOrder order =
                orderMapper.selectOne(
                        Wrappers.<TicketOrder>lambdaQuery().eq(TicketOrder::getOrderNo, orderNo));
        if (order != null && OrderStatus.PENDING_PAY.equals(order.getStatus())) {
            long deadline =
                    order.getExpireAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            // A stale score can wake us early. XX preserves a concurrent payment's removal.
            redis.execute(
                    (RedisCallback<Boolean>)
                            connection ->
                                    connection
                                            .zSetCommands()
                                            .zAdd(
                                                    RedisKeys.ORDER_EXPIRE.getBytes(
                                                            StandardCharsets.UTF_8),
                                                    deadline,
                                                    orderNo.getBytes(StandardCharsets.UTF_8),
                                                    ZAddArgs.ifExists()));
            return;
        }
        redis.opsForZSet().remove(RedisKeys.ORDER_EXPIRE, orderNo);
    }

    public OrderVO get(String orderNo, Long userId) {
        TicketOrder order = requireOrder(orderNo);
        if (userId != null && !userId.equals(order.getUserId())) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return toVO(order);
    }

    /** Latest 50 orders of the current user. */
    public List<OrderVO> listMine(Long userId) {
        List<TicketOrder> orders =
                orderMapper.selectList(
                        Wrappers.<TicketOrder>lambdaQuery()
                                .eq(TicketOrder::getUserId, userId)
                                .orderByDesc(TicketOrder::getCreateTime)
                                .last("limit 50"));
        List<OrderVO> res = new ArrayList<>();
        for (TicketOrder o : orders) {
            res.add(toVO(o));
        }
        return res;
    }

    /** Mock payment on the app side: same state machine as the channel notify callback. */
    public OrderVO payMine(String orderNo, Long userId) {
        TicketOrder order = requireOrder(orderNo);
        if (userId == null || !userId.equals(order.getUserId())) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return pay(orderNo);
    }

    public void insertLog(
            long screeningId, String orderNo, String seatOffsets, String action, String result) {
        SeatOccupyLog l = new SeatOccupyLog();
        l.setScreeningId(screeningId);
        l.setOrderNo(orderNo);
        l.setSeatOffsets(seatOffsets == null ? "" : seatOffsets);
        l.setAction(action);
        l.setResult(result);
        l.setCreateTime(LocalDateTime.now());
        logMapper.insert(l);
    }

    public TicketOrder findByRequestId(String channelCode, String requestId) {
        return orderMapper.selectOne(
                Wrappers.<TicketOrder>lambdaQuery()
                        .eq(TicketOrder::getChannelCode, channelCode)
                        .eq(TicketOrder::getRequestId, requestId));
    }

    public TicketOrder requireOrder(String orderNo) {
        TicketOrder o =
                orderMapper.selectOne(
                        Wrappers.<TicketOrder>lambdaQuery().eq(TicketOrder::getOrderNo, orderNo));
        if (o == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return o;
    }

    public static int[] parseOffsets(String seatOffsets) {
        if (seatOffsets == null || seatOffsets.isBlank()) return new int[0];
        String[] parts = seatOffsets.split(",");
        int[] r = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            r[i] = Integer.parseInt(parts[i].trim());
        }
        return r;
    }

    public OrderVO toVO(TicketOrder o) {
        OrderVO vo = new OrderVO();
        vo.setOrderNo(o.getOrderNo());
        vo.setScreeningId(o.getScreeningId());
        vo.setSeatOffsets(o.getSeatOffsets());
        vo.setSeatLabels(o.getSeatLabels());
        vo.setAmount(o.getAmount());
        vo.setStatus(o.getStatus());
        vo.setExpireAt(o.getExpireAt());
        vo.setPayTime(o.getPayTime());
        if (o.getExpireAt() != null && OrderStatus.PENDING_PAY.equals(o.getStatus())) {
            long remain = Duration.between(LocalDateTime.now(), o.getExpireAt()).getSeconds();
            vo.setRemainSeconds(Math.max(0, remain));
        }
        return vo;
    }
}
