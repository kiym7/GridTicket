(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const labels = {
    occupyOk: "占座成功",
    occupyConflict: "座位冲突",
    rateLimited: "限流拒绝",
    orderPaid: "支付成功",
    orderExpired: "超时释放",
    reconcileDiff: "对账执行次数",
  };
  const types = {
    ORPHAN_SEAT: "孤立占座",
    LOST_SEAT: "缺失占座",
    LOG_MISMATCH: "流水不符",
  };
  let statsRequest = 0,
    diffsRequest = 0;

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
    const time = (diff.createTime || "").replace("T", " ").slice(0, 19);
    for (const text of [
      time,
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
      const rows = diffs.map(diffRow);
      if (!rows.length) {
        const cell = element("td", "暂无差异记录");
        cell.colSpan = 6;
        cell.className = "empty-row";
        const row = document.createElement("tr");
        row.append(cell);
        rows.push(row);
      }
      $("diffs").replaceChildren(...rows);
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
  $("rateForm").addEventListener("submit", async (event) => {
    event.preventDefault();
    const button = $("runRateLimit");
    if (button.disabled) return;
    button.disabled = true;
    $("rateResult").hidden = true;
    showMessage("rateError", "");
    try {
      const query = new URLSearchParams(new FormData(event.currentTarget));
      const result = await GT.post("/internal/demo/rate-limit?" + query);
      $("rateCounts").textContent =
        `放行 ${result.allowed} 次 · 拒绝 ${result.denied} 次`;
      $("allowedBar").style.width =
        `${(100 * result.allowed) / result.requests}%`;
      $("rateDetails").textContent =
        `共 ${result.requests} 次请求 · 容量 ${result.capacity} · 每秒补充 ${result.refillPerSecond} · 剩余 ${result.tokensLeft} 枚`;
      $("rateResult").hidden = false;
    } catch (error) {
      showMessage("rateError", "演示失败。" + error.message);
    } finally {
      button.disabled = false;
    }
  });
  $("refreshStats").addEventListener("click", loadStats);
  $("refreshDiffs").addEventListener("click", loadDiffs);
  loadStats();
  loadDiffs();
})();
