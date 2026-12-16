(() => {
  "use strict";
  const paths = {
    ticket:
      '<path d="M3 5.5h18v4a2.5 2.5 0 0 0 0 5v4H3v-4a2.5 2.5 0 0 0 0-5z"/><path d="M15 6v2m0 3v2m0 3v2"/>',
    user: '<circle cx="12" cy="8" r="3.2"/><path d="M5 20v-2a7 7 0 0 1 14 0v2"/>',
    pin: '<path d="M19 10c0 5-7 11-7 11S5 15 5 10a7 7 0 1 1 14 0z"/><circle cx="12" cy="10" r="2.3"/>',
    clock: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7v5l3.5 2"/>',
    right: '<path d="m9 5 7 7-7 7"/>',
    left: '<path d="m15 5-7 7 7 7"/>',
    arrow: '<path d="M4 12h15m-6-6 6 6-6 6"/>',
    sliders:
      '<path d="M3 7h5m5 0h8M3 17h10m5 0h3"/><circle cx="10.5" cy="7" r="2.5"/><circle cx="15.5" cy="17" r="2.5"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
  };
  function icon(name) {
    return `<svg class="icon" aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">${paths[name]}</svg>`;
  }
  const header = document.getElementById("siteHeader");
  const page = header.dataset.page;
  const brand = `<a href="/" class="brand" aria-label="GridTicket 首页"><span class="brand-mark">${icon("ticket")}</span><span>Grid<span class="brand-gold">Ticket</span></span></a>`;
  header.innerHTML = `<div class="container nav-inner">${brand}<nav aria-label="主导航"><a class="${page === "home" ? "active" : ""}" href="/">电影首页</a><a href="/#cinemas">附近影院</a><a class="${page === "orders" ? "active" : ""}" href="/orders.html">我的订单</a></nav><button type="button" id="accountBtn" class="account-btn">${icon("user")}<span></span></button></div>`;
  if (page === "ops") {
    const currentPage = document.createElement("a");
    currentPage.href = "/ops.html";
    currentPage.className = "active";
    currentPage.setAttribute("aria-current", "page");
    currentPage.textContent = "运维面板";
    header.querySelector("nav").append(currentPage);
  }
  document.getElementById("siteFooter").innerHTML =
    `<div class="container foot-inner">${brand}<span>影院选座与购票</span><a href="/ops.html">Redis 运维面板 ↗</a></div>`;
  document.querySelectorAll("[data-icon]").forEach((el) => {
    el.innerHTML = icon(el.dataset.icon);
  });

  const dialog = document.createElement("dialog");
  dialog.className = "login-dialog";
  dialog.setAttribute("aria-labelledby", "loginHeading");
  dialog.innerHTML = `<form id="loginForm"><button class="dialog-close" type="button" aria-label="关闭">${icon("close")}</button><div class="eyebrow">GRIDTICKET</div><h2 id="loginHeading">账号登录</h2><label for="gtPhone">手机号</label><input id="gtPhone" type="tel" autocomplete="tel" required maxlength="20" value="13800000001"><p>演示账号使用固定验证码 1234。</p><p id="loginError" role="alert"></p><button class="btn btn-gold" type="submit">登录</button></form>`;
  document.body.append(dialog);
  const notice = document.createElement("div");
  notice.className = "site-toast";
  notice.setAttribute("role", "status");
  document.body.append(notice);
  let toastTimer;
  function toast(text) {
    notice.textContent = text;
    notice.classList.add("visible");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => notice.classList.remove("visible"), 3200);
  }
  const loggedIn = () => !!localStorage.getItem("gt_token");
  function renderUser() {
    document.querySelector("#accountBtn span").textContent = loggedIn()
      ? "切换账号"
      : "登录";
  }
  function authChanged() {
    renderUser();
    window.dispatchEvent(new Event("gt-auth"));
  }
  async function api(path, opts = {}) {
    const token = localStorage.getItem("gt_token");
    const headers = new Headers(opts.headers);
    if (opts.body) headers.set("Content-Type", "application/json");
    if (token) headers.set("Authorization", "Bearer " + token);
    const res = await fetch(path, { ...opts, headers });
    const body = await res.json().catch(() => ({}));
    if (!res.ok || body.code !== 0) {
      if (
        res.status === 401 &&
        token &&
        token === localStorage.getItem("gt_token")
      ) {
        localStorage.removeItem("gt_token");
        authChanged();
      }
      const error = new Error(body.message || "请求失败，请稍后重试");
      error.code = body.code;
      error.status = res.status;
      throw error;
    }
    return body.data;
  }
  const post = (path, body) =>
    api(path, { method: "POST", body: JSON.stringify(body) });
  function openLogin() {
    dialog.querySelector("#loginHeading").textContent = loggedIn()
      ? "切换账号"
      : "账号登录";
    dialog.querySelector("#loginError").textContent = "";
    if (!dialog.open) dialog.showModal();
    dialog.querySelector("input").focus();
  }
  document.getElementById("accountBtn").onclick = openLogin;
  dialog.querySelector(".dialog-close").onclick = () => dialog.close();
  dialog.addEventListener("click", (e) => {
    if (e.target === dialog) dialog.close();
  });
  dialog.querySelector("form").onsubmit = async (event) => {
    event.preventDefault();
    const submit = dialog.querySelector('[type="submit"]');
    submit.disabled = true;
    try {
      const data = await post("/api/login", {
        phone: dialog.querySelector("input").value.trim(),
        code: "1234",
      });
      localStorage.setItem("gt_token", data.token);
      dialog.close();
      authChanged();
      toast("已登录 · " + data.nickname);
    } catch (e) {
      dialog.querySelector("#loginError").textContent = e.message;
    } finally {
      submit.disabled = false;
    }
  };
  window.addEventListener("storage", (event) => {
    if (!event.key || event.key === "gt_token") authChanged();
  });
  renderUser();
  window.GT = { api, post, loggedIn, openLogin, toast, icon };
})();
