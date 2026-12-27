(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const { badge, money, remaining, seatLabels, timeLabel, withDeadline } =
    TicketUI;
  const closed = new Set(["CANCELLED", "EXPIRED", "REFUNDED"]);
  let orders = null,
    filter = "ALL",
    requestVersion = 0,
    reading = false;
  let busyOrder = null,
    lastRead = 0,
    nextRead = 0,
    readError = "";

  function message(text) {
    $("ordersError").textContent = text;
    $("ordersError").hidden = !text;
  }

  function showState(title, description, action = "") {
    $("listState").hidden = false;
    $("stateTitle").textContent = title;
    $("stateDescription").textContent = description;
    $("stateButton").hidden = !action || action === "browse";
    $("stateButton").textContent =
      { login: "登录账号", retry: "重新加载", all: "查看全部订单" }[action] ||
      "";
    $("stateButton").dataset.action = action;
    $("browseLink").hidden = action !== "browse";
  }

  function tickCard(card, order) {
    const line = card.querySelector('[data-role="time"]');
    line.textContent = timeLabel(order);
    line.hidden = !line.textContent;
    for (const button of card.querySelectorAll("[data-action]"))
      button.disabled =
        !!busyOrder ||
        (order.status === "PENDING_PAY" && remaining(order) === 0);
  }

  function makeCard(order) {
    const card = $("orderTemplate").content.firstElementChild.cloneNode(true);
    const field = (key) => card.querySelector(`[data-role="${key}"]`);
    card.dataset.number = order.orderNo;
    badge(field("status"), order.status);
    field("number").textContent = order.orderNo;
    field("seats").textContent = seatLabels(order.seatLabels);
    field("price").textContent = money(order.amount);
    field("screening").textContent = "场次 " + order.screeningId + " ↗";
    field("screening").href =
      "/seats.html?screeningId=" + encodeURIComponent(order.screeningId);
    field("screening").setAttribute(
      "aria-label",
      "查看场次 " + order.screeningId + " 的座位图",
    );
    const actions = field("actions");
    actions.hidden =
      order.status !== "PENDING_PAY" && order.status !== "PAID";
    actions.querySelector('[data-action="pay"]').hidden =
      order.status !== "PENDING_PAY";
    actions.querySelector('[data-action="cancel"]').hidden =
      order.status !== "PENDING_PAY";
    actions.querySelector('[data-action="refund"]').hidden =
      order.status !== "PAID";
    tickCard(card, order);
    return card;
  }

  function render() {
    const focused = document.activeElement;
    const focusNumber = focused?.closest("[data-number]")?.dataset.number;
    const focusAction = focused?.dataset.action;
    $("list").replaceChildren();
    $("refreshOrders").hidden = !GT.loggedIn();
    $("refreshOrders").disabled = reading || !!busyOrder;
    $("orderTools").hidden = !orders?.length;
    if (!GT.loggedIn()) {
      showState(
        "登录后查看电影票",
        "在这里查看订单、完成支付或取消待支付订单。",
        "login",
      );
      return;
    }
    if (!orders) {
      if (readError) showState("订单加载失败", readError, "retry");
      else showState("正在读取订单…", "");
      return;
    }
    if (!orders.length) {
      showState("还没有购票记录", "选一部电影，找到喜欢的座位吧。", "browse");
      return;
    }
    const visible = orders.filter(
      (o) =>
        filter === "ALL" ||
        filter === o.status ||
        (filter === "CLOSED" && closed.has(o.status)),
    );
    for (const button of $("orderTools").querySelectorAll("[data-filter]"))
      button.setAttribute(
        "aria-pressed",
        String(button.dataset.filter === filter),
      );
    $("orderCount").textContent = visible.length + " 笔订单";
    if (!visible.length) {
      showState("本分类暂无订单", "", "all");
      return;
    }
    $("listState").hidden = true;
    $("list").append(...visible.map(makeCard));
    if (focusAction && focusNumber) {
      const next = Array.from($("list").children).find(
        (card) => card.dataset.number === focusNumber,
      );
      next
        ?.querySelector(`[data-action="${focusAction}"]`)
        ?.focus({ preventScroll: true });
    }
  }

  async function load() {
    if (!GT.loggedIn() || reading || busyOrder) return;
    const version = ++requestVersion;
    reading = true;
    $("refreshOrders").disabled = true;
    lastRead = Date.now();
    try {
      const data = await GT.api("/api/orders");
      if (version !== requestVersion) return;
      if (!Array.isArray(data)) throw new Error("订单数据不完整");
      orders = data.map(withDeadline);
      readError = "";
      message("");
      // Ask the server again when the first pending countdown expires. The expiry job may still be running.
      const pending = orders.filter((o) => o.status === "PENDING_PAY");
      const interval = pending.reduce(
        (seconds, order) => Math.min(seconds, remaining(order) || 3),
        10,
      );
      nextRead = Date.now() + interval * 1000;
    } catch (error) {
      if (version !== requestVersion) return;
      readError = error.message;
      if (orders) message("订单暂未更新。" + error.message);
      nextRead = Date.now() + 10000;
    } finally {
      if (version === requestVersion) {
        reading = false;
        render();
      }
    }
  }

  async function change(order, action) {
    if (busyOrder) return;
    if (action === "refund") {
      if (order.status !== "PAID") return;
      if (
        !window.confirm(
          "退票规则：开场前 24 小时以上免手续费，2–24 小时收 10%，2 小时内收 20%，开场后不可退。确认申请退票？",
        )
      )
        return;
    } else if (order.status !== "PENDING_PAY" || !remaining(order)) {
      return;
    }
    const version = ++requestVersion;
    busyOrder = order.orderNo;
    reading = false;
    message("");
    render();
    try {
      const result = await GT.post(
        "/api/order/" + encodeURIComponent(order.orderNo) + "/" + action,
      );
      if (version !== requestVersion) return;
      if (action === "refund") {
        GT.toast(
          "已退款 ¥" +
            Number(result.refundAmount).toFixed(2) +
            "（手续费 ¥" +
            Number(result.fee).toFixed(2) +
            "）",
        );
      } else {
        const updated = withDeadline(result);
        orders = orders.map((o) => (o.orderNo === updated.orderNo ? updated : o));
        GT.toast("订单状态已更新");
      }
    } catch (error) {
      if (version !== requestVersion) return;
      const fail =
        action === "refund"
          ? "退票未完成。"
          : action === "pay"
            ? "支付未完成。"
            : "取消未完成。";
      GT.toast(fail + error.message);
    } finally {
      if (version === requestVersion) {
        busyOrder = null;
        render();
        load();
      }
    }
  }

  function tick() {
    if (!GT.loggedIn() || document.hidden || busyOrder) return;
    for (const card of $("list").children) {
      const order = orders?.find((o) => o.orderNo === card.dataset.number);
      if (order?.status === "PENDING_PAY") tickCard(card, order);
    }
    if (Date.now() >= nextRead && !reading) load();
  }

  function reset() {
    requestVersion++;
    busyOrder = null;
    reading = false;
    orders = null;
    readError = "";
    filter = "ALL";
    message("");
    render();
    load();
  }

  $("list").addEventListener("click", (event) => {
    const button = event.target.closest("button[data-action]");
    const order =
      button &&
      orders?.find(
        (o) => o.orderNo === button.closest("[data-number]").dataset.number,
      );
    if (order) change(order, button.dataset.action);
  });
  $("orderTools").addEventListener("click", (event) => {
    const target = event.target.closest("[data-filter]");
    if (target) {
      filter = target.dataset.filter;
      render();
    }
  });
  $("stateButton").addEventListener("click", (event) => {
    switch (event.currentTarget.dataset.action) {
      case "login":
        GT.openLogin();
        break;
      case "retry":
        load();
        break;
      case "all":
        filter = "ALL";
        render();
        break;
    }
  });
  $("refreshOrders").addEventListener("click", load);
  window.addEventListener("gt-auth", reset);
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden && Date.now() - lastRead > 3000) load();
  });
  setInterval(tick, 1000);
  reset();
})();
