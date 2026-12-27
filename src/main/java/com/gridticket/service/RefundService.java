package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.ChannelApp;
import com.gridticket.domain.OrderStatus;
import com.gridticket.domain.RefundOrder;
import com.gridticket.domain.Screening;
import com.gridticket.domain.TicketOrder;
import com.gridticket.dto.RefundRequest;
import com.gridticket.dto.RefundVO;
import com.gridticket.mapper.ChannelAppMapper;
import com.gridticket.mapper.RefundOrderMapper;
import com.gridticket.mapper.ScreeningMapper;
import com.gridticket.mapper.TicketOrderMapper;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class RefundService {

    private final TicketOrderMapper orderMapper;
    private final ScreeningMapper screeningMapper;
    private final RefundOrderMapper refundMapper;
    private final ChannelAppMapper channelAppMapper;
    private final SeatReleaseService releases;
    private final ChannelNotifyService notifyService;
    private final JdbcTemplate db;
    private final TransactionTemplate txTemplate;
    private final RefundPolicy policy;
    private final MetricsService metrics;

    public RefundService(
            TicketOrderMapper orderMapper,
            ScreeningMapper screeningMapper,
            RefundOrderMapper refundMapper,
            ChannelAppMapper channelAppMapper,
            SeatReleaseService releases,
            ChannelNotifyService notifyService,
            JdbcTemplate db,
            TransactionTemplate txTemplate,
            RefundPolicy policy,
            MetricsService metrics) {
        this.orderMapper = orderMapper;
        this.screeningMapper = screeningMapper;
        this.refundMapper = refundMapper;
        this.channelAppMapper = channelAppMapper;
        this.releases = releases;
        this.notifyService = notifyService;
        this.db = db;
        this.txTemplate = txTemplate;
        this.policy = policy;
        this.metrics = metrics;
    }

    public RefundVO refundByUser(String orderNo, Long userId, RefundRequest req) {
        if (userId == null) {
            throw new BizException(ErrorCode.SIGN_INVALID, "缺少用户信息");
        }
        return refund(orderNo, userId, null, req);
    }

    public RefundVO refundByChannel(String orderNo, ChannelApp channel, RefundRequest req) {
        if (req == null || req.getRequestId() == null || req.getRequestId().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "requestId 不能为空");
        }
        return refund(orderNo, null, channel, req);
    }

    private RefundVO refund(String orderNo, Long userId, ChannelApp channel, RefundRequest req) {
        try {
            RefundOutcome outcome =
                    txTemplate.execute(status -> refundInTx(orderNo, userId, channel, req));
            if (outcome == null) {
                throw new BizException(ErrorCode.INTERNAL, "退票失败");
            }
            if (outcome.created()) {
                metrics.orderRefunded();
            }
            return outcome.vo();
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT);
        }
    }

    private RefundOutcome refundInTx(
            String orderNo, Long userId, ChannelApp channel, RefundRequest req) {
        if (channel != null && req != null && req.getRequestId() != null) {
            RefundOrder byRequest =
                    refundMapper.selectOne(
                            Wrappers.<RefundOrder>lambdaQuery()
                                    .eq(RefundOrder::getChannelCode, channel.getChannelCode())
                                    .eq(RefundOrder::getRequestId, req.getRequestId()));
            if (byRequest != null) {
                if (!byRequest.getOrderNo().equals(orderNo)) {
                    throw new BizException(ErrorCode.IDEMPOTENCY_CONFLICT);
                }
                return new RefundOutcome(toVO(byRequest), false);
            }
        }

        TicketOrder order =
                orderMapper.selectOne(
                        Wrappers.<TicketOrder>lambdaQuery()
                                .eq(TicketOrder::getOrderNo, orderNo)
                                .last("FOR UPDATE"));
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (userId != null && !userId.equals(order.getUserId())) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (channel != null && !channel.getChannelCode().equals(order.getChannelCode())) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (OrderStatus.REFUNDED.equals(order.getStatus())) {
            RefundOrder existing =
                    refundMapper.selectOne(
                            Wrappers.<RefundOrder>lambdaQuery()
                                    .eq(RefundOrder::getOrderNo, orderNo)
                                    .last("FOR UPDATE"));
            if (existing == null) {
                throw new BizException(ErrorCode.INTERNAL, "退款记录缺失");
            }
            return new RefundOutcome(toVO(existing), false);
        }
        if (!OrderStatus.PAID.equals(order.getStatus())) {
            throw new BizException(
                    ErrorCode.ORDER_STATUS_INVALID, "订单当前状态不可退票: " + order.getStatus());
        }

        Screening screening = screeningMapper.selectById(order.getScreeningId());
        if (screening == null) {
            throw new BizException(ErrorCode.SCREENING_NOT_FOUND);
        }
        LocalDateTime dbNow = db.queryForObject("SELECT NOW(6)", LocalDateTime.class);
        if (dbNow == null) {
            throw new BizException(ErrorCode.INTERNAL, "无法获取数据库时间");
        }
        RefundPolicy.Quote quote =
                policy.quote(order.getAmount(), screening.getStartTime(), dbNow);

        int rows =
                orderMapper.update(
                        null,
                        Wrappers.<TicketOrder>lambdaUpdate()
                                .eq(TicketOrder::getOrderNo, orderNo)
                                .eq(TicketOrder::getStatus, OrderStatus.PAID)
                                .set(TicketOrder::getStatus, OrderStatus.REFUNDED)
                                .set(TicketOrder::getUpdateTime, dbNow));
        if (rows != 1) {
            throw new BizException(ErrorCode.ORDER_STATUS_INVALID, "订单状态已变化，请重试");
        }

        RefundOrder refund = new RefundOrder();
        refund.setRefundNo("RF" + UUID.randomUUID().toString().replace("-", ""));
        refund.setOrderNo(orderNo);
        refund.setChannelCode(order.getChannelCode());
        refund.setRequestId(channel == null ? null : req.getRequestId());
        refund.setOriginalAmount(order.getAmount());
        refund.setFeeRate(quote.feeRate());
        refund.setFee(quote.fee());
        refund.setRefundAmount(quote.refundAmount());
        refund.setReason(req == null || req.getReason() == null ? "" : req.getReason().trim());
        refund.setCreateTime(dbNow);
        refundMapper.insert(refund);

        releases.enqueue(order, "REFUND");

        if (!"APP".equals(order.getChannelCode())) {
            ChannelApp orderChannel =
                    channelAppMapper.selectOne(
                            Wrappers.<ChannelApp>lambdaQuery()
                                    .eq(ChannelApp::getChannelCode, order.getChannelCode()));
            notifyService.enqueueRefund(order, refund, orderChannel, dbNow);
        }
        return new RefundOutcome(toVO(refund), true);
    }

    public List<RefundVO> recent(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        List<RefundOrder> rows =
                refundMapper.selectList(
                        Wrappers.<RefundOrder>lambdaQuery()
                                .orderByDesc(RefundOrder::getId)
                                .last("limit " + n));
        List<RefundVO> out = new ArrayList<>();
        for (RefundOrder row : rows) {
            out.add(toVO(row));
        }
        return out;
    }

    private static RefundVO toVO(RefundOrder r) {
        RefundVO vo = new RefundVO();
        vo.setRefundNo(r.getRefundNo());
        vo.setOrderNo(r.getOrderNo());
        vo.setOriginalAmount(r.getOriginalAmount());
        vo.setFeeRate(r.getFeeRate());
        vo.setFee(r.getFee());
        vo.setRefundAmount(r.getRefundAmount());
        vo.setStatus(OrderStatus.REFUNDED);
        vo.setCreateTime(r.getCreateTime());
        return vo;
    }

    private record RefundOutcome(RefundVO vo, boolean created) {}
}
