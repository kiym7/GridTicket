(() => {
  "use strict";
  const $ = (id) => document.getElementById(id);
  const labels = {
    WAITING: "排队中",
    ASSIGNING: "正在分配座位",
    MATCHED: "已留座，请查看订单",
    CANCELLED: "已取消",
    EXPIRED: "已过期",
  };
  let entries = [];

  function render() {
    const active = entries.filter((entry) =>
      ["WAITING", "ASSIGNING", "MATCHED"].includes(entry.state),
    );
    $("waitPanel").hidden = !active.length;
    $("waitEntries").replaceChildren(
      ...active.map((entry) => {
        const row = document.createElement("div");
        row.className = "tk-wait-row";
        const text = document.createElement("span");
        text.textContent =
          `场次 ${entry.screeningId} · ${entry.partySize} 人 · ` +
          `${entry.zone} · ${labels[entry.state] || entry.state}`;
        row.append(text);
        if (entry.state === "MATCHED" && entry.orderNo) {
          const link = document.createElement("a");
          link.href = "/orders.html";
          link.className = "tk-link-btn";
          link.textContent = "查看订单";
          row.append(link);
        } else {
          const button = document.createElement("button");
          button.type = "button";
          button.className = "tk-link-btn";
          button.textContent = "取消候补";
          button.addEventListener("click", () => cancel(entry.id));
          row.append(button);
        }
        return row;
      }),
    );
  }

  async function load() {
    if (!GT.loggedIn()) {
      entries = [];
      $("waitPanel").hidden = true;
      return;
    }
    try {
      const data = await GT.api("/api/waitlist");
      entries = Array.isArray(data) ? data : [];
      $("waitMessage").textContent = "";
      render();
    } catch (error) {
      $("waitMessage").textContent = error.message;
    }
  }

  async function cancel(id) {
    try {
      await GT.post(`/api/waitlist/${id}/cancel`);
      $("waitMessage").textContent = "已取消候补";
      await load();
    } catch (error) {
      $("waitMessage").textContent = error.message;
    }
  }

  window.addEventListener("gt-auth", load);
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) load();
  });
  setInterval(() => {
    if (!document.hidden) load();
  }, 10000);
  load();
})();
