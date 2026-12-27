/* The seat checkout and order history use the same server-side order states. */
window.TicketUI = (() => {
  const labels = Object.freeze({
    PENDING_PAY: "待支付",
    PAID: "已支付",
    CANCELLED: "已取消",
    EXPIRED: "已过期",
    REFUNDED: "已退款",
  });

  function money(value) {
    return value == null || !Number.isFinite(Number(value))
      ? "—"
      : "¥" + Number(value).toFixed(2);
  }

  function localTime(value) {
    return value ? String(value).replace("T", " ").slice(0, 16) : "";
  }

  function countdown(seconds) {
    return [Math.floor(seconds / 60), seconds % 60]
      .map((v) => String(v).padStart(2, "0"))
      .join(":");
  }

  function withDeadline(order) {
    return {
      ...order,
      deadline:
        Date.now() + Math.max(0, Number(order.remainSeconds) || 0) * 1000,
    };
  }

  function remaining(order) {
    return Math.max(0, Math.ceil((order.deadline - Date.now()) / 1000));
  }

  function timeLabel(order) {
    if (order.status === "PENDING_PAY") {
      const left = remaining(order);
      return left
        ? "支付剩余 " + countdown(left)
        : "支付时间已到，等待确认订单状态";
    }
    if (order.status === "PAID" && order.payTime)
      return "支付于 " + localTime(order.payTime);
    if (order.status === "REFUNDED") {
      const amount = order.refundAmount != null ? " " + money(order.refundAmount) : "";
      const fee = order.refundFee != null ? "（手续费 " + money(order.refundFee) + "）" : "";
      return "已退款" + amount + fee;
    }
    if (order.status === "EXPIRED") return "付款超时，订单已关闭";
    if (order.status === "CANCELLED") return "订单已取消";
    return "";
  }

  function badge(element, status) {
    element.textContent = labels[status] || status || "状态未知";
    element.dataset.status = status || "";
  }

  function seatLabels(value) {
    return value ? String(value).split(",").join("、") : "座位信息暂无";
  }

  return {
    money,
    localTime,
    countdown,
    withDeadline,
    remaining,
    timeLabel,
    badge,
    seatLabels,
  };
})();
