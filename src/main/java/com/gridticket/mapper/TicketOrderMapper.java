package com.gridticket.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gridticket.domain.TicketOrder;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface TicketOrderMapper extends BaseMapper<TicketOrder> {
    @Update(
            """
            UPDATE ticket_order o
            JOIN screening s ON s.id = o.screening_id
            SET o.status='PAID', o.pay_time=NOW(6), o.update_time=NOW(6)
            WHERE o.order_no=#{orderNo}
              AND o.status='PENDING_PAY'
              AND o.expire_at > NOW(6)
              AND s.start_time > NOW(6)
            """)
    int payBeforeDeadline(@Param("orderNo") String orderNo);

    @Update(
            """
            UPDATE ticket_order SET status='EXPIRED', update_time=NOW(6)
            WHERE order_no=#{orderNo} AND status='PENDING_PAY' AND expire_at <= NOW(6)
            """)
    int expireIfDue(@Param("orderNo") String orderNo);
}
