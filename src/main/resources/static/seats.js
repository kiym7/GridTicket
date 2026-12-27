(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const {
    money,
    localTime,
    countdown,
    withDeadline,
    remaining,
    timeLabel,
    badge,
    seatLabels,
  } = TicketUI;
  const rawId = new URLSearchParams(location.search).get("screeningId") ?? "1";
  const screeningId =
    /^[1-9]\d*$/.test(rawId) && Number.isSafeInteger(Number(rawId))
      ? Number(rawId)
      : null;
  const selected = new Set();
  let meta = null,
    mapReady = false,
    readingMap = false;
  let mapVersion = 0;
  let order = null,
    requestId = null;
  let operation = "",
    authVersion = 0,
    orderRead = 0,
    nextOrderCheck = 0;
  let lastMapCheck = 0;
  let waitRequest = null;

  function resetSuggestion() {
    waitRequest = null;
    $("suggestion").textContent = "";
    $("joinWaitlist").hidden = true;
    $("waitlistLink").hidden = true;
  }

  function purchaseError(text = "") {
    $("purchaseError").textContent = text;
    $("purchaseError").hidden = !text;
  }

  function offsetLabel(offset) {
    return (
      Math.floor(offset / meta.cols) +
      1 +
      "排" +
      ((offset % meta.cols) + 1) +
      "座"
    );
  }

  function occupied(offset) {
    const byte =
      Number.parseInt(
        meta.occupiedHex.slice((offset >> 3) * 2, (offset >> 3) * 2 + 2),
        16,
      ) || 0;
    return ((byte >> (7 - (offset & 7))) & 1) === 1;
  }

  function isContiguous(offsets) {
    if (offsets.size <= 1) return true;
    const sorted = [...offsets].sort((a, b) => a - b);
    const row = Math.floor(sorted[0] / meta.cols);
    for (let i = 1; i < sorted.length; i++) {
      if (
        Math.floor(sorted[i] / meta.cols) !== row ||
        sorted[i] !== sorted[i - 1] + 1
      )
        return false;
    }
    return true;
  }

  function paintSeat(button, offset) {
    const label = offsetLabel(offset);
    const held = occupied(offset);
    button.disabled = held || meta.status !== 1 || !!order;
    button.classList.toggle("is-held", held);
    button.setAttribute("aria-pressed", String(selected.has(offset)));
    button.title =
      label + (held ? " · 已占" : selected.has(offset) ? " · 已选" : " · 可选");
    button.setAttribute("aria-label", button.title);
  }

  function measureMap() {
    const scroller = $("mapScroll");
    $("scrollHint").hidden = scroller.scrollWidth <= scroller.clientWidth + 1;
  }

  function drawMap() {
    const focused = document.activeElement?.dataset.offset;
    const content = document.createDocumentFragment();
    let held = 0;
    for (let row = 1; row <= meta.rows; row++) {
      const line = document.createElement("div");
      line.className = "tk-seat-row";
      const rowLabel = document.createElement("span");
      rowLabel.className = "tk-row-no";
      rowLabel.textContent = row + "排";
      line.append(rowLabel);
      for (let col = 1; col <= meta.cols; col++) {
        const offset = (row - 1) * meta.cols + col - 1;
        const button = document.createElement("button");
        button.type = "button";
        button.className = "tk-seat";
        button.dataset.offset = String(offset);
        button.textContent = col;
        if (occupied(offset)) held++;
        paintSeat(button, offset);
        line.append(button);
      }
      content.append(line);
    }
    $("hall").replaceChildren(content);
    if (focused !== undefined)
      $("hall")
        .querySelector(`[data-offset="${focused}"]`)
        ?.focus({ preventScroll: true });
    $("availability").textContent =
      meta.status === 1
        ? "可选 " +
          (meta.rows * meta.cols - held) +
          " / " +
          meta.rows * meta.cols
        : "本场暂停销售";
    requestAnimationFrame(measureMap);
  }

  function drawSelection() {
    const offsets = [...selected].sort((a, b) => a - b);
    $("pickCount").textContent = offsets.length;
    if (!offsets.length) {
      $("pickSeats").textContent = "请在座位图中选择";
      return;
    }
    $("pickSeats").replaceChildren(
      ...offsets.map((offset) => {
        const tag = document.createElement("span");
        tag.textContent = offsetLabel(offset);
        return tag;
      }),
    );
  }

  function primary(label, disabled, hint) {
    for (const id of ["orderBtn", "mobileBuy"]) {
      $(id).textContent = label;
      $(id).disabled = disabled || !!operation;
    }
    $("purchaseHint").textContent = hint;
  }

  function drawCheckout() {
    $("seatAssistant").hidden = !!order || meta?.status !== 1;
    $("seatAssistant").inert = !!operation || !mapReady;
    $("selectionDetails").hidden = !!order;
    $("orderDetails").hidden = !order;
    $("allOrders").hidden = !order;
    $("cancelBtn").hidden = order?.status !== "PENDING_PAY";
    $("refundBtn").hidden = order?.status !== "PAID";
    $("summaryHeading").textContent = order ? "订单明细" : "选座明细";
    $("summaryLabel").textContent = order ? "YOUR TICKET" : "YOUR SELECTION";
    $("showId").textContent = screeningId || "—";
    $("unitPrice").textContent = money(meta?.price);
    $("hall").inert = !!operation || !!order || !mapReady;
    const total = order
      ? money(order.amount)
      : meta
        ? money((selected.size * Math.round(Number(meta.price) * 100)) / 100)
        : "—";
    $("totalPrice").textContent = total;
    $("mobileTotal").textContent = total;
    $("refreshMap").disabled = !screeningId || !!operation || readingMap;
    if (order) {
      badge($("orderStatus"), order.status);
      $("orderNo").textContent = order.orderNo;
      $("orderSeats").textContent = seatLabels(order.seatLabels);
      $("orderTime").textContent = timeLabel(order);
      if (order.status === "PENDING_PAY") {
        const expired = remaining(order) === 0;
        $("cancelBtn").disabled = expired || !!operation;
        $("refundBtn").disabled = true;
        primary(
          operation === "pay" ? "支付中…" : "模拟支付",
          expired,
          "请在倒计时结束前完成模拟支付。",
        );
      } else {
        $("refundBtn").disabled = order.status !== "PAID" || !!operation;
        primary(
          "继续选座",
          false,
          order.status === "PAID"
            ? "已支付订单可在本页或「我的订单」申请退票。"
            : "",
        );
      }
      return;
    }
    drawSelection();
    if (!meta || !mapReady)
      primary(readingMap ? "正在加载…" : "座位图不可用", true, "");
    else if (meta.status !== 1)
      primary("场次不可售", true, "可通过首页选择其他场次。");
    else if (!GT.loggedIn())
      primary("登录后购票", false, "登录后即可选座下单。");
    else
      primary(
        operation === "create" ? "正在下单…" : "确认下单",
        !selected.size,
        "单笔订单最多 6 个座位，且需同排连续。",
      );
  }

  async function loadMap(force = false) {
    if (!screeningId || (readingMap && !force)) return;
    const version = ++mapVersion;
    readingMap = true;
    lastMapCheck = Date.now();
    $("refreshMap").disabled = true;
    try {
      const data = await GT.api("/api/screenings/" + screeningId + "/seats");
      if (version !== mapVersion) return;
      if (
        !data ||
        String(data.screeningId) !== String(screeningId) ||
        !Number.isInteger(data.rows) ||
        !Number.isInteger(data.cols) ||
        data.rows < 1 ||
        data.cols < 1 ||
        typeof data.occupiedHex !== "string"
      ) {
        throw new Error("座位图数据不完整");
      }
      const changed =
        !meta ||
        data.rows !== meta.rows ||
        data.cols !== meta.cols ||
        data.occupiedHex !== meta.occupiedHex ||
        data.status !== meta.status;
      if (meta && (data.rows !== meta.rows || data.cols !== meta.cols))
        selected.clear();
      meta = data;
      mapReady = true;
      $("title").textContent = data.movieTitle || "选择座位";
      $("subtitle").textContent = [
        data.hallName,
        localTime(data.startTime),
        `${data.rows} 排 × ${data.cols} 座`,
      ]
        .filter(Boolean)
        .join("　·　");
      $("mapContent").hidden = false;
      $("mapMessage").hidden = true;
      let removed = false;
      for (const offset of selected)
        if (occupied(offset)) {
          selected.delete(offset);
          removed = true;
        }
      if (removed) {
        requestId = null;
        if (!isContiguous(selected)) {
          selected.clear();
          GT.toast("部分座位已被占用，已清空选择");
        } else {
          GT.toast("部分座位已被占用，已从选择中移除");
        }
      }
      if (changed) drawMap();
      else measureMap();
    } catch (error) {
      if (version !== mapVersion) return;
      mapReady = false;
      $("mapContent").hidden = true;
      $("mapMessage").hidden = false;
      $("mapMessage").textContent =
        "暂时无法读取座位图。" + error.message + "。请刷新座位或切换场次。";
      if (!meta) $("subtitle").textContent = "场次 " + screeningId;
    } finally {
      if (version === mapVersion) {
        readingMap = false;
        drawCheckout();
      }
    }
  }

  function updateOrder(result) {
    order = withDeadline(result);
    nextOrderCheck =
      Date.now() +
      (remaining(order) > 0 ? Math.min(10000, remaining(order) * 1000) : 3000);
  }

  async function checkOrder() {
    if (!order || operation || order.status !== "PENDING_PAY") return;
    const check = ++orderRead;
    nextOrderCheck = Infinity;
    try {
      const data = await GT.api(
        "/api/order/" + encodeURIComponent(order.orderNo),
      );
      if (check !== orderRead) return;
      updateOrder(data);
      purchaseError();
      if (data.status !== "PENDING_PAY") await loadMap(true);
    } catch (error) {
      if (check !== orderRead) return;
      purchaseError("订单状态更新失败。" + error.message);
      nextOrderCheck = Date.now() + 5000;
    } finally {
      if (check === orderRead) drawCheckout();
    }
  }

  async function mutate(action) {
    if (operation) return;
    const version = authVersion;
    operation = action;
    orderRead++;
    purchaseError();
    drawCheckout();
    try {
      if (action === "create") {
        const seats = [...selected]
          .sort((a, b) => a - b)
          .map((offset) => ({
            row: Math.floor(offset / meta.cols) + 1,
            col: (offset % meta.cols) + 1,
          }));
        requestId ??=
          globalThis.crypto?.randomUUID?.() ||
          Date.now().toString(36) + Math.random().toString(36).slice(2);
        const result = await GT.post("/api/order", {
          screeningId,
          seats,
          requestId,
        });
        if (version !== authVersion) return;
        updateOrder(result);
        requestId = null;
        selected.clear();
        drawMap();
        GT.toast("订单已创建");
        await loadMap(true);
        if (
          version === authVersion &&
          window.matchMedia("(max-width: 700px)").matches
        ) {
          $("summary").scrollIntoView({ block: "start" });
        }
      } else if (action === "refund") {
        const result = await GT.post(
          "/api/order/" + encodeURIComponent(order.orderNo) + "/refund",
        );
        if (version !== authVersion) return;
        GT.toast(
          "已退款 ¥" +
            Number(result.refundAmount).toFixed(2) +
            "（手续费 ¥" +
            Number(result.fee).toFixed(2) +
            "）",
        );
        const updated = await GT.api(
          "/api/order/" + encodeURIComponent(order.orderNo),
        );
        if (version !== authVersion) return;
        updateOrder(updated);
        await loadMap(true);
      } else {
        const result = await GT.post(
          "/api/order/" + encodeURIComponent(order.orderNo) + "/" + action,
        );
        if (version !== authVersion) return;
        updateOrder(result);
        GT.toast("订单状态已更新");
        await loadMap(true);
      }
    } catch (error) {
      if (version !== authVersion) return;
      const failLabel = {
        create: "下单未完成",
        pay: "支付未完成",
        cancel: "取消未完成",
        refund: "退票未完成",
      }[action];
      purchaseError(
        failLabel +
          "。" +
          error.message +
          (action === "create" ? "。请在我的订单确认结果后再试。" : ""),
      );
      GT.toast(failLabel + " · " + error.message);
      if (action === "create") {
        await loadMap(true);
      }
      if (order) nextOrderCheck = 0;
    } finally {
      if (version === authVersion) {
        operation = "";
        drawCheckout();
      }
    }
  }

  function primaryAction() {
    if (operation) return;
    if (order && order.status !== "PENDING_PAY") {
      order = null;
      purchaseError();
      if (meta) drawMap();
      drawCheckout();
      loadMap();
      if (window.matchMedia("(max-width: 700px)").matches)
        $("hallTitle").scrollIntoView({ block: "start" });
    } else if (!GT.loggedIn()) GT.openLogin();
    else if (order && remaining(order) > 0) mutate("pay");
    else if (!order && mapReady && meta.status === 1 && selected.size) {
      mutate("create");
    }
  }

  $("hall").addEventListener("click", (event) => {
    const button = event.target.closest("button[data-offset]");
    if (!button || button.disabled || operation || order || !mapReady) return;
    const offset = Number(button.dataset.offset);
    const next = new Set(selected);
    if (next.has(offset)) next.delete(offset);
    else if (next.size < 6) next.add(offset);
    else {
      GT.toast("单笔订单最多选择 6 个座位");
      return;
    }
    if (!isContiguous(next)) {
      GT.toast("同一订单的座位必须在同一排且连续，不能隔位选座");
      return;
    }
    selected.clear();
    for (const value of next) selected.add(value);
    requestId = null;
    purchaseError();
    paintSeat(button, offset);
    drawCheckout();
  });

  $("hall").addEventListener("keydown", (event) => {
    if (!event.target.matches(".tk-seat") || !meta) return;
    const steps = {
      ArrowLeft: -1,
      ArrowRight: 1,
      ArrowUp: -meta.cols,
      ArrowDown: meta.cols,
    };
    const step = steps[event.key];
    if (!step) return;
    event.preventDefault();
    const start = Number(event.target.dataset.offset);
    for (let i = start + step; i >= 0 && i < meta.rows * meta.cols; i += step) {
      if (
        Math.abs(step) === 1 &&
        meta.cols !== 1 &&
        Math.floor(i / meta.cols) !== Math.floor(start / meta.cols)
      )
        break;
      const next = $("hall").querySelector(`[data-offset="${i}"]`);
      if (!next.disabled) {
        next.focus();
        break;
      }
    }
  });

  async function findGroup(join) {
    if (operation || order || !mapReady) return;
    if (join && !GT.loggedIn()) { GT.openLogin(); return; }
    const version = authVersion;
    const partySize = Number($("partySize").value);
    const zone = $("seatZone").value;
    operation = join ? "waitlist" : "recommend";
    drawCheckout();
    try {
      if (join) {
        waitRequest ??= globalThis.crypto?.randomUUID?.() || Date.now().toString(36) + Math.random().toString(36).slice(2);
        const entry = await GT.post("/api/waitlist", { screeningId, partySize, zone, requestId: waitRequest });
        if (version !== authVersion) return;
        selected.clear();
        requestId = null;
        drawMap();
        $("suggestion").textContent = entry.state === "MATCHED" ? "已为你留座，请查看订单。" : "候补已登记，可在我的订单中查看进度。";
        $("joinWaitlist").hidden = true;
        $("waitlistLink").hidden = false;
      } else {
        resetSuggestion();
        const result = await GT.api('/api/screenings/' + screeningId + '/recommendation?partySize=' + partySize + '&zone=' + zone);
        if (version !== authVersion) return;
        const block = result.block;
        if (!block) {
          $("suggestion").textContent = "暂无整组连座。候补成功会自动生成待支付订单，需在倒计时内支付。";
          $("joinWaitlist").hidden = false;
          return;
        }
        await loadMap(true);
        if (version !== authVersion || !mapReady) return;
        const start = (block.row - 1) * meta.cols + block.firstCol - 1;
        const group = Array.from({length: partySize}, (_, i) => start + i);
        if (group.some(occupied)) throw new Error("这组座位刚被选走，请重新推荐");
        selected.clear();
        for (const seat of group) selected.add(seat);
        requestId = null;
        drawMap();
        $("suggestion").textContent = '已选第 ' + block.row + ' 排 ' + block.firstCol + '–' + block.lastCol + ' 座，确认下单后留座。';
      }
    } catch (error) {
      if (version === authVersion) {
        $("suggestion").textContent = error.message;
        if (join) $("waitlistLink").hidden = false;
      }
    } finally {
      if (version === authVersion) { operation = ""; drawCheckout(); }
    }
  }
  $("partySize").addEventListener("change", resetSuggestion);
  $("seatZone").addEventListener("change", resetSuggestion);
  $("suggestSeats").addEventListener("click", () => findGroup(false));
  $("joinWaitlist").addEventListener("click", () => findGroup(true));
  $("orderBtn").addEventListener("click", primaryAction);
  $("mobileBuy").addEventListener("click", primaryAction);
  $("cancelBtn").addEventListener("click", () => {
    if (order?.status === "PENDING_PAY" && remaining(order)) mutate("cancel");
  });
  $("refundBtn").addEventListener("click", () => {
    if (
      order?.status === "PAID" &&
      !operation &&
      window.confirm(
        "退票规则：开场前 24 小时以上免手续费，2–24 小时收 10%，2 小时内收 20%，开场后不可退。确认申请退票？",
      )
    )
      mutate("refund");
  });
  $("refreshMap").addEventListener("click", () => loadMap());
  $("screeningId").value = rawId;
  $("screeningForm").addEventListener("submit", (event) => {
    event.preventDefault();
    if (operation) return;
    const url = new URL(location.href);
    url.searchParams.set("screeningId", $("screeningId").value.trim());
    location.assign(url);
  });
  window.addEventListener("gt-auth", () => {
    authVersion++;
    resetSuggestion();
    orderRead++;
    order = requestId = null;
    operation = "";
    purchaseError();
    if (meta) drawMap();
    drawCheckout();
    loadMap();
  });
  window.addEventListener("resize", measureMap);

  function tick() {
    if (document.hidden || operation) return;
    if (order?.status === "PENDING_PAY") {
      $("orderTime").textContent = timeLabel(order);
      if (remaining(order) === 0 && !$("orderBtn").disabled) drawCheckout();
      if (Date.now() >= nextOrderCheck) checkOrder();
    } else if (screeningId && Date.now() - lastMapCheck >= 20000) loadMap();
  }
  document.addEventListener("visibilitychange", tick);
  setInterval(tick, 1000);
  drawCheckout();
  if (screeningId) loadMap();
  else {
    $("mapMessage").textContent = "场次编号无效，请切换场次后重新查询。";
    $("subtitle").textContent = "请选择有效场次";
    $("screeningSwitch").open = true;
  }
})();
