(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const labels = {
    occupyOk: "占座成功",
    occupyConflict: "座位冲突",
    quotaRejected: "渠道配额拒绝",
    trafficRejected: "高并发限流拒绝",
    orderPaid: "支付成功",
    orderExpired: "超时释放",
    releaseDone: "释放成功",
    releaseRetry: "释放重试",
    releaseDead: "释放死信",
    orderRefunded: "退款成功",
    notifyDone: "回调成功",
    notifyRetry: "回调重试",
    notifyDead: "回调死信",
    reconcileDiff: "对账执行次数",
    dbReleasePending: "DB待释放",
    dbReleaseDone: "DB已释放",
    dbReleaseDead: "DB释放死信",
    dbNotifyPending: "DB待回调",
    dbNotifyDone: "DB回调完成",
    dbNotifyDead: "DB回调死信",
  };
  const types = {
    ORPHAN_SEAT: "孤立占座",
    LOST_SEAT: "缺失占座",
    LOG_MISMATCH: "流水不符",
  };
  let statsRequest = 0,
    diffsRequest = 0,
    financeRequest = 0;

  function showMessage(id, text) {
    const element = $(id);
    element.textContent = text;
    element.hidden = !text;
  }
  function element(tag, text) {
    const el = document.createElement(tag);
    el.textContent = text;
    return el;
  }
  function money(value) {
    const n = Number(value);
    return Number.isFinite(n) ? "¥" + n.toFixed(2) : "—";
  }
  function time(value) {
    return value ? String(value).replace("T", " ").slice(0, 19) : "—";
  }
  function emptyRow(body, columnCount, text) {
    const cell = element("td", text);
    cell.colSpan = columnCount;
    cell.className = "empty-row";
    const row = document.createElement("tr");
    row.append(cell);
    body.replaceChildren(row);
  }
  function makeRow(cells) {
    const row = document.createElement("tr");
    for (const text of cells) row.append(element("td", text ?? "—"));
    return row;
  }

  const counters = new Map();
  for (const [key, label] of Object.entries(labels)) {
    const metric = document.createElement("div");
    metric.className = "metric";
    const value = element("dd", "—");
    const title = element("dt", label);
    title.append(element("code", key));
    metric.append(title, value);
    $("stats").append(metric);
    counters.set(key, value);
  }

  async function loadStats() {
    const request = ++statsRequest;
    $("refreshStats").disabled = true;
    try {
      const stats = await GT.api("/internal/stats");
      if (request !== statsRequest) return;
      for (const [key, value] of counters)
        value.textContent = stats[key]?.toLocaleString("zh-CN") ?? "—";
      $("statsTime").textContent =
        "更新于 " + new Date().toLocaleTimeString("zh-CN", { hour12: false });
      showMessage("statsError", "");
    } catch (error) {
      if (request === statsRequest)
        showMessage("statsError", "指标刷新失败。" + error.message);
    } finally {
      if (request === statsRequest) $("refreshStats").disabled = false;
    }
  }

  function diffRow(diff) {
    const row = document.createElement("tr");
    for (const text of [
      time(diff.createTime),
      diff.screeningId,
      diff.orderNo,
      types[diff.type] ?? diff.type,
    ])
      row.append(element("td", text ?? "—"));
    const status = element(
      "span",
      { FIXED: "已修复", OPEN: "待处理", RESOLVED: "已核实" }[diff.status] ??
        diff.status,
    );
    status.className = "state-chip";
    if (diff.status === "FIXED" || diff.status === "OPEN")
      status.classList.add(diff.status.toLowerCase());
    const cell = document.createElement("td");
    cell.append(status);
    row.append(cell, element("td", diff.detail || "—"));
    return row;
  }

  async function loadDiffs() {
    const request = ++diffsRequest;
    $("refreshDiffs").disabled = true;
    try {
      const diffs = await GT.api("/internal/reconcile/diffs?limit=30");
      if (request !== diffsRequest) return;
      if (!diffs.length) {
        emptyRow($("diffs"), 6, "暂无差异记录");
      } else {
        $("diffs").replaceChildren(...diffs.map(diffRow));
      }
      $("diffNote").classList.remove("error");
      showMessage(
        "diffNote",
        diffs.length ? `显示最近 ${diffs.length} 条记录` : "",
      );
    } catch (error) {
      if (request !== diffsRequest) return;
      $("diffNote").classList.add("error");
      showMessage("diffNote", "差异记录刷新失败。" + error.message);
    } finally {
      if (request === diffsRequest) $("refreshDiffs").disabled = false;
    }
  }

  async function loadFinancePanel() {
    const request = ++financeRequest;
    $("refreshFinance").disabled = true;
    try {
      const [summary, refunds, tasks, sim, releaseTasks] = await Promise.all([
        GT.api("/internal/finance/summary"),
        GT.api("/internal/refunds?limit=20"),
        GT.api("/internal/notify-tasks?limit=20"),
        GT.api("/internal/channel-sim/overview?limit=20"),
        GT.api("/internal/release-tasks?limit=20"),
      ]);
      if (request !== financeRequest) return;
      showMessage("financeError", "");
      $("financeSummary").textContent =
        `${summary.date} · 支付 ${summary.paidCount} 笔 / ${money(summary.paidAmount)}` +
        ` · 退款 ${summary.refundCount} 笔 / ${money(summary.refundAmount)}` +
        `（手续费 ${money(summary.feeAmount)}） · 净额 ${money(summary.netAmount)}`;

      if (!refunds.length) emptyRow($("refunds"), 5, "暂无退款流水");
      else
        $("refunds").replaceChildren(
          ...refunds.map((r) =>
            makeRow([
              time(r.createTime),
              r.refundNo,
              r.orderNo,
              money(r.refundAmount),
              money(r.fee),
            ]),
          ),
        );

      if (!tasks.length) emptyRow($("notifyTasks"), 5, "暂无回调任务");
      else
        $("notifyTasks").replaceChildren(
          ...tasks.map((t) =>
            makeRow([
              t.eventType,
              t.orderNo,
              t.status,
              t.attempts,
              t.lastError || "—",
            ]),
          ),
        );

      if (sim.online) {
        $("simStatus").textContent =
          `在线 · ${sim.channelCode} · appKey=${sim.appKey} · 回调 ${sim.notifyUrl}`;
        $("simStatus").classList.remove("error");
      } else {
        $("simStatus").textContent =
          "离线：请启动 python channel-simulator/server.py";
        $("simStatus").classList.add("error");
      }
      const callbacks = sim.callbacks || [];
      if (!callbacks.length) emptyRow($("simCallbacks"), 5, "暂无已接收回调");
      else
        $("simCallbacks").replaceChildren(
          ...callbacks.map((e) =>
            makeRow([
              e.eventId,
              e.eventType,
              e.orderNo,
              money(e.payload?.refundAmount),
              time(e.receivedAt),
            ]),
          ),
        );

      const simOrders = sim.orders || [];
      if (!simOrders.length) emptyRow($("simOrders"), 5, "暂无本地订单");
      else
        $("simOrders").replaceChildren(
          ...simOrders.map((o) =>
            makeRow([
              o.orderNo,
              o.status,
              o.screeningId,
              money(o.amount),
              money(o.refundAmount),
            ]),
          ),
        );

      const releases = releaseTasks || [];
      if (!releases.length) emptyRow($("releaseTasks"), 5, "暂无释放任务");
      else
        $("releaseTasks").replaceChildren(
          ...releases.map((r) => {
            const state = r.dead_at ? "DEAD" : r.done_at ? "DONE" : "PENDING";
            return makeRow([
              r.order_no,
              r.reason,
              r.attempts,
              state,
              r.last_error || "—",
            ]);
          }),
        );
    } catch (error) {
      if (request === financeRequest)
        showMessage("financeError", "退款与回调数据刷新失败。" + error.message);
    } finally {
      if (request === financeRequest) $("refreshFinance").disabled = false;
    }
  }

  $("runReconcile").addEventListener("click", async (event) => {
    const button = event.currentTarget;
    button.disabled = true;
    $("reconcileResult").classList.remove("error");
    showMessage("reconcileResult", "正在核对座位与订单…");
    try {
      const result = await GT.post("/internal/reconcile/run");
      const counts = Object.entries(types).map(
        ([key, label]) => `${label} ${result[key]} 条`,
      );
      showMessage(
        "reconcileResult",
        "本次对账完成。" + counts.join("，") + "。",
      );
      await Promise.all([loadStats(), loadDiffs()]);
    } catch (error) {
      $("reconcileResult").classList.add("error");
      showMessage("reconcileResult", "对账失败。" + error.message);
    } finally {
      button.disabled = false;
    }
  });


  const dialogTriggers = {
    openDiffs: "diffsDialog",
    openRefunds: "refundsDialog",
    openNotifyTasks: "notifyDialog",
    openSim: "simDialog",
    openReleases: "releaseDialog",
  };
  for (const [buttonId, dialogId] of Object.entries(dialogTriggers)) {
    const button = $(buttonId);
    const dialog = $(dialogId);
    if (!button || !dialog) continue;
    button.addEventListener("click", () => {
      if (typeof dialog.showModal === "function") dialog.showModal();
      else dialog.setAttribute("open", "");
    });
  }
  document.querySelectorAll("[data-close-dialog]").forEach((button) => {
    button.addEventListener("click", () => button.closest("dialog")?.close());
  });
  document.querySelectorAll("dialog.ops-dialog").forEach((dialog) => {
    dialog.addEventListener("click", (event) => {
      if (event.target === dialog) dialog.close();
    });
  });

  $("refreshStats").addEventListener("click", loadStats);
  $("refreshDiffs").addEventListener("click", loadDiffs);
  $("refreshFinance").addEventListener("click", loadFinancePanel);
  loadStats();
  loadDiffs();
  loadFinancePanel();
})();
