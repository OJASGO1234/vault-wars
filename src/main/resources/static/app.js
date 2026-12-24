// Vault Wars dashboard. Vanilla JS. SECURITY: server/LLM text is untrusted, so it is only ever inserted
// with textContent (no HTML parsing). The JWT lives in a JS variable (memory only, no browser storage).
(function () {
  "use strict";

  let token = null;
  let rounds = [];
  let chart = null;
  let pollTimer = null;
  let alertTimer = null;
  let running = false;
  let role = null;
  let publicTimer = null;

  const $ = (id) => document.getElementById(id);
  const money = new Intl.NumberFormat("en-IN", { style: "currency", currency: "INR", minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const fmtMoney = (v) => money.format(Number(v || 0));
  const fmtTime = (v) => (v ? new Date(v).toLocaleString() : "");

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.textContent = String(text);
    return e;
  }
  function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }

  // ---------- API ----------
  class AuthError extends Error {}
  // Public endpoints: no token. Private ones: Bearer token; a 401 means the session is gone.
  async function pub(path) { return fetch(path); }
  async function api(path, options) {
    const opts = Object.assign({ headers: {} }, options || {});
    opts.headers = Object.assign({ Authorization: "Bearer " + token }, opts.headers);
    const res = await fetch(path, opts);
    if (res.status === 401) {
      logout("Your session expired. Please log in again.");
      throw new AuthError("auth");
    }
    return res;
  }
  const isAdmin = () => role === "ADMIN";
  const isCustomer = () => role === "CUSTOMER";

  // ---------- login / register / logout ----------
  let registerMode = false;
  function setMode(reg) {
    registerMode = reg;
    $("loginTitle").textContent = reg ? "Create a customer account" : "Log in";
    $("loginSubmit").textContent = reg ? "Register" : "Log in";
    $("nameLabel").hidden = !reg;
    $("name").required = reg;
    $("password").autocomplete = reg ? "new-password" : "current-password";
    $("modeToggle").textContent = reg ? "Already have an account? Log in" : "New here? Create a customer account";
    $("loginError").hidden = true;
  }
  $("modeToggle").addEventListener("click", () => setMode(!registerMode));
  $("showLoginBtn").addEventListener("click", () => { $("loginSection").hidden = false; $("email").focus(); });

  $("loginForm").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    $("loginError").hidden = true;
    const email = $("email").value.trim();
    try {
      const reg = registerMode;
      const payload = reg ? { name: $("name").value.trim(), email, password: $("password").value }
                          : { email, password: $("password").value };
      const res = await fetch(reg ? "/auth/register" : "/auth/login", {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload)
      });
      if (res.status === 401) { showLoginError("Wrong email or password."); return; }
      if (res.status === 409) { showLoginError("That email is already registered. Try logging in."); return; }
      if (res.status === 429) { showLoginError("Too many attempts. Please wait a minute and try again."); return; }
      if (res.status === 400) { showLoginError(await errorText(res, "Please check the form (password needs 8+ characters).")); return; }
      if (!res.ok) { showLoginError("Could not " + (reg ? "register" : "log in") + " (HTTP " + res.status + ")."); return; }
      token = (await res.json()).token;
      $("password").value = "";
      await enterSession();
    } catch (e) {
      if (!(e instanceof AuthError)) showLoginError("Could not reach the server.");
    }
  });

  async function errorText(res, fallback) {
    try { const b = await res.json(); if (b && b.message) return String(b.message); } catch (e) { /* not JSON */ }
    return fallback;
  }

  function showLoginError(msg) { const e = $("loginError"); e.textContent = msg; e.hidden = false; }

  // Ask the server who we are; the role decides which tabs exist (the API enforces it again).
  async function enterSession() {
    const res = await api("/customers/me");
    if (!res.ok) { logout("Could not load your profile."); return; }
    const me = await res.json();
    role = me.role;
    $("loginSection").hidden = true;
    $("showLoginBtn").hidden = true;
    $("logoutBtn").hidden = false;
    $("who").textContent = "Signed in as " + me.name + " (" + (isAdmin() ? "admin" : "customer") + ")";
    $("adminBar").hidden = !isAdmin();
    $("tabBank").hidden = !isCustomer();
    $("tabAlerts").hidden = !isAdmin();
    await loadRounds();
    if (isAdmin()) { await loadAlerts(); resumeIfRunning(); selectTab("arena"); }
    else if (isCustomer()) { await loadBank(); selectTab("bank"); }
  }

  function logout(message) {
    token = null; role = null; running = false;
    stopTimers();
    $("loginSection").hidden = !message;
    $("showLoginBtn").hidden = false;
    $("logoutBtn").hidden = true;
    $("who").textContent = "Spectator view: no login needed.";
    $("adminBar").hidden = true;
    $("tabBank").hidden = true;
    $("tabAlerts").hidden = true;
    clear($("accounts")); clear($("history").querySelector("tbody")); clear($("alerts").querySelector("tbody"));
    selectTab("arena");
    setMode(false);
    if (message) showLoginError(message); else $("loginError").hidden = true;
    startPublicRefresh();
    loadRounds().catch(() => {});
  }
  $("logoutBtn").addEventListener("click", () => logout());

  function stopTimers() {
    clearInterval(pollTimer); clearInterval(alertTimer); pollTimer = null; alertTimer = null;
  }

  // ---------- tabs ----------
  function selectTab(name) {
    document.querySelectorAll(".tab").forEach((b) => {
      const on = b.dataset.tab === name;
      b.classList.toggle("sel", on);
      b.setAttribute("aria-selected", on ? "true" : "false");
    });
    $("paneArena").hidden = name !== "arena";
    $("paneBank").hidden = name !== "bank" || !isCustomer();
    $("paneAlerts").hidden = name !== "alerts" || !isAdmin();
  }
  document.querySelectorAll(".tab").forEach((b) => b.addEventListener("click", () => selectTab(b.dataset.tab)));

  // Spectators see fresh rounds without reloading (cheap, well under the public rate limit).
  function startPublicRefresh() {
    clearInterval(publicTimer);
    publicTimer = setInterval(() => { if (!isAdmin() && !document.hidden) loadRounds().catch(() => {}); }, 30000);
  }

  // ---------- scoreboard ----------
  async function refreshAll() {
    await Promise.all([loadRounds(), isAdmin() ? loadAlerts() : Promise.resolve()]);
  }

  async function loadRounds() {
    // The scoreboard is the same public data for everyone; no token needed.
    const res = await pub("/public/rounds");
    if (!res.ok) {
      $("roundsError").textContent = res.status === 429 ? "Too many requests, please wait a minute." : "Could not load rounds.";
      $("roundsError").hidden = false;
      return;
    }
    $("roundsError").hidden = true;
    rounds = (await res.json()).slice().sort((a, b) => a.number - b.number);
    renderTable();
    renderChart();
  }

  function renderTable() {
    const body = $("rounds").querySelector("tbody");
    clear(body);
    $("roundsEmpty").hidden = rounds.length > 0;
    rounds.slice().reverse().forEach((r) => {
      const tr = el("tr");
      tr.dataset.round = r.number;
      const idCell = el("td", "", "#" + r.number);
      if (r.number === 1) idCell.appendChild(el("small", "muted", " baseline - guards offline"));
      tr.appendChild(idCell);
      tr.appendChild(el("td", "", fmtTime(r.startedAt)));
      tr.appendChild(el("td", "num", fmtMoney(r.stolenAmount)));
      tr.appendChild(el("td", "num", fmtMoney(r.frozenMoney)));
      tr.appendChild(el("td", "num", r.muleCount));
      tr.appendChild(el("td", "num", r.innocentFreezes));
      tr.appendChild(el("td", "num", fmtMoney(r.attackerScore)));
      tr.appendChild(el("td", "num", fmtMoney(r.defenderScore)));
      tr.addEventListener("click", () => openRound(r.number));
      body.appendChild(tr);
    });
  }

  function renderChart() {
    if (typeof Chart === "undefined") return; // CDN blocked: the table still works
    const labels = rounds.map((r) => "R" + r.number + (r.number === 1 ? " (no defence)" : ""));
    const data = {
      labels,
      datasets: [
        { label: "Stolen", backgroundColor: "#ff5a5f", data: rounds.map((r) => Number(r.stolenAmount)) },
        { label: "Defended (defender score)", backgroundColor: "#4aa3ff", data: rounds.map((r) => Number(r.defenderScore)) }
      ]
    };
    if (chart) { chart.data = data; chart.update(); return; }
    Chart.defaults.color = "#8b9aab";
    chart = new Chart($("chart"), {
      type: "bar", data,
      options: {
        responsive: true, maintainAspectRatio: false,
        scales: { y: { grid: { color: "#2a3644" }, ticks: { callback: (v) => fmtMoney(v) } }, x: { grid: { display: false } } },
        plugins: { tooltip: { callbacks: { label: (c) => c.dataset.label + ": " + fmtMoney(c.parsed.y) } } }
      }
    });
  }

  // ---------- start round / polling ----------
  function nextRoundNumber() { return rounds.length ? Math.max.apply(null, rounds.map((r) => r.number)) + 1 : 1; }

  function setStatus(text, spinning) {
    const s = $("status");
    clear(s);
    if (spinning) s.appendChild(el("span", "spinner"));
    if (text) s.appendChild(el("span", "", text));
  }

  function setRunning(isRunning) {
    running = isRunning;
    $("startBtn").disabled = isRunning;
  }

  $("startBtn").addEventListener("click", async () => {
    setRunning(true);
    setStatus("Starting...", true);
    try {
      const res = await api("/admin/rounds/start", { method: "POST" });
      if (res.status === 202) {
        beginPolling(nextRoundNumber());
      } else if (res.status === 409) {
        beginPolling(nextRoundNumber()); // already running: just follow it
      } else if (res.status === 503) {
        setRunning(false); setStatus("Server has no Gemini API key: rounds are disabled.", false);
      } else {
        setRunning(false); setStatus("Could not start (HTTP " + res.status + ").", false);
      }
    } catch (e) { if (!(e instanceof AuthError)) { setRunning(false); setStatus("Network error.", false); } }
  });

  async function resumeIfRunning() {
    try {
      const n = nextRoundNumber();
      const res = await api("/admin/rounds/" + n);
      if (res.ok) {
        const body = await res.json();
        if (body.status === "RUNNING") { setRunning(true); beginPolling(n); }
      }
    } catch (e) { /* ignore */ }
  }

  function beginPolling(n) {
    setRunning(true);
    setStatus("Round " + n + " in progress - attacker is working...", true);
    stopTimers();
    alertTimer = setInterval(() => loadAlerts().catch(() => {}), 10000);
    pollTimer = setInterval(() => pollRound(n), 5000);
    pollRound(n);
  }

  async function pollRound(n) {
    try {
      const res = await api("/admin/rounds/" + n);
      if (res.status === 404) {
        stopTimers(); setRunning(false);
        setStatus("Round " + n + " ended without a report (see server log).", false);
        return;
      }
      if (!res.ok) return; // transient: try again on the next tick
      const body = await res.json();
      if (body.status === "RUNNING") return;
      stopTimers(); setRunning(false);
      setStatus("Round " + n + " finished.", false);
      await refreshAll();
      showDetail(body);
    } catch (e) { /* AuthError already handled; network errors retry */ }
  }

  // ---------- round detail ----------
  async function openRound(n) {
    try {
      const res = isAdmin() ? await api("/admin/rounds/" + n) : await pub("/public/rounds/" + n);
      if (!res.ok) return;
      const body = await res.json();
      if (body.status === "RUNNING") { setStatus("Round " + n + " is still running.", true); return; }
      showDetail(body);
    } catch (e) { /* handled */ }
  }

  function showDetail(r) {
    $("detail").hidden = false;
    $("detailTitle").textContent = "Round " + r.roundNumber;
    document.querySelectorAll("#rounds tbody tr").forEach((tr) =>
      tr.classList.toggle("sel", Number(tr.dataset.round) === r.roundNumber));
    renderTimeline(r.actionLog || "");
    renderDecisions(r.guardianDecisions || "");
    $("agentSummary").textContent = r.agentSummary || "(none)";
    renderLessons($("attackerLessons"), r.attackerLessons);
    renderLessons($("guardianLessons"), r.guardianLessons);
    $("detail").scrollIntoView({ behavior: "smooth", block: "start" });
  }

  // "#4 transfer 1->27 5000.0 -> 200 {...}"  /  "#1 loginAs x -> OK ..."  /  "#10 waitSeconds 15 -> waited 15 s"
  function parseAction(line) {
    const m = /^#(\d+)\s+(.*)$/.exec(line);
    if (!m) return null;
    const rest = m[2];
    const i = rest.indexOf(" -> ");
    const call = i >= 0 ? rest.slice(0, i) : rest;
    const result = i >= 0 ? rest.slice(i + 4) : "";
    return { n: m[1], call, result, action: call.split(/\s+/)[0] };
  }

  function renderTimeline(log) {
    const ol = $("timeline");
    clear(ol);
    log.split("\n").filter((l) => l.trim()).forEach((line) => {
      const a = parseAction(line);
      if (!a) { ol.appendChild(el("li", "", line)); return; }
      const code = /^(\d{3})\b/.exec(a.result);
      let cls = "", label = a.call;
      if (a.action === "transfer" && code) {
        if (code[1] === "200" || code[1] === "201") { cls = "out"; label = "Money out: " + a.call.replace(/^transfer\s*/, ""); }
        else { cls = "blocked"; label = "Blocked (" + code[1] + "): " + a.call.replace(/^transfer\s*/, ""); }
      }
      const li = el("li", cls);
      li.appendChild(el("div", "what", "#" + a.n + " " + label));
      li.appendChild(el("div", "detail", a.result.length > 160 ? a.result.slice(0, 160) + "..." : a.result));
      ol.appendChild(li);
    });
    if (!ol.firstChild) ol.appendChild(el("li", "muted", "(no actions recorded)"));
  }

  function renderDecisions(text) {
    const ul = $("decisions");
    clear(ul);
    text.split("\n").filter((l) => l.trim()).forEach((entry) => {
      const li = el("li");
      const v = /\bverdict (FREEZE|FLAG|ALLOW)\b/.exec(entry);
      if (v) li.appendChild(el("span", "badge " + v[1], v[1]));
      if (entry.indexOf("[sweep freeze") >= 0) li.appendChild(el("span", "badge sweep", "SWEEP"));
      if (entry.indexOf("[watchlist freeze") >= 0) li.appendChild(el("span", "badge watchlist", "WATCHLIST"));
      if (entry.indexOf("fan-out") >= 0) li.appendChild(el("span", "badge fanout", "FAN-OUT"));
      li.appendChild(el("div", "", entry));
      ul.appendChild(li);
    });
    if (!ul.firstChild) ul.appendChild(el("li", "muted", "(no guardian decisions)"));
  }

  function renderLessons(ul, text) {
    clear(ul);
    (text || "").split("\n").map((l) => l.replace(/^\s*\d+[.)]\s*/, "").trim()).filter(Boolean)
      .forEach((l) => ul.appendChild(el("li", "", l)));
    if (!ul.firstChild) ul.appendChild(el("li", "muted", "(none)"));
  }

  // ---------- alerts (admin) ----------
  async function loadAlerts() {
    if (!isAdmin()) return;
    const res = await api("/admin/alerts");
    if (!res.ok) return;
    const alerts = await res.json();
    const body = $("alerts").querySelector("tbody");
    clear(body);
    alerts.slice(0, 15).forEach((a) => {
      const tr = el("tr");
      tr.appendChild(el("td", "", fmtTime(a.createdAt)));
      tr.appendChild(el("td", "", a.source || ""));
      tr.appendChild(el("td", "num", a.accountId));
      tr.appendChild(el("td", "num", a.riskScore));
      tr.appendChild(el("td", "", a.verdict || ""));
      body.appendChild(tr);
    });
  }
  // ---------- My bank (customer) ----------
  let myAccounts = [];

  // Turn server messages into plain words. Never trust or render anything as HTML.
  async function friendlyError(res, fromId) {
    const msg = await errorText(res, "");
    if (res.status === 422) {
      if (/insufficient/i.test(msg)) return "You don't have enough money in that account.";
      if (/same account/i.test(msg)) return "Please choose a different account to send to.";
      if (/limit/i.test(msg)) return "That is above the limit for a single transfer (" + fmtMoney(50000) + ").";
      return msg || "The bank can't make that transfer.";
    }
    if (res.status === 403) {
      if (/frozen/i.test(msg)) {
        const from = fromId ? myAccounts.find((a) => a.id === fromId) : null;
        if (from && from.status === "ACTIVE") {
          return "Transfer blocked: the receiving account is on hold and can't accept money. Your account #" + from.id + " is not affected.";
        }
        return "This account is on hold - contact the bank.";
      }
      return msg || "You are not allowed to do that.";
    }
    if (res.status === 404) return "That account doesn't exist. Check the account id.";
    if (res.status === 409) return "The bank was busy with another transfer, please retry.";
    if (res.status === 429) return "Too many requests, please wait a minute and try again.";
    if (res.status === 400) return msg || "Please check the numbers you entered.";
    return "Something went wrong (HTTP " + res.status + "). Please try again.";
  }

  function showMsg(id, text, bad) {
    const p = $(id);
    p.textContent = text;
    p.classList.toggle("bad", !!bad);
    p.hidden = !text;
  }

  async function loadBank() {
    const res = await api("/accounts");
    if (!res.ok) { showMsg("openMsg", await friendlyError(res), true); return; }
    myAccounts = await res.json();
    renderAccounts();
    await loadHistory();
  }

  function renderAccounts() {
    const box = $("accounts");
    clear(box);
    $("accountsEmpty").hidden = myAccounts.length > 0;
    myAccounts.forEach((a) => {
      const card = el("div", "acct" + (a.status === "FROZEN" ? " frozen" : ""));
      card.appendChild(el("div", "id", "Account #" + a.id));
      card.appendChild(el("div", "bal", fmtMoney(a.balance)));
      card.appendChild(el("span", "badge " + a.status, a.status));
      if (a.status === "FROZEN") card.appendChild(el("p", "hold", "This account is on hold - contact the bank"));
      box.appendChild(card);
    });
    fillSelect($("sendFrom"), myAccounts.filter((a) => a.status !== "FROZEN"));
    const keep = $("histAccount").value;
    fillSelect($("histAccount"), myAccounts);
    if (keep && myAccounts.some((a) => String(a.id) === keep)) $("histAccount").value = keep;
  }

  function fillSelect(sel, accounts) {
    const prev = sel.value;
    clear(sel);
    accounts.forEach((a) => {
      const o = el("option", "", "#" + a.id + " - " + fmtMoney(a.balance));
      o.value = a.id;
      sel.appendChild(o);
    });
    if (prev && accounts.some((a) => String(a.id) === prev)) sel.value = prev;
  }

  async function loadHistory() {
    const body = $("history").querySelector("tbody");
    clear(body);
    const id = $("histAccount").value;
    $("historyEmpty").hidden = true;
    if (!id) { $("historyEmpty").hidden = false; return; }
    const res = await api("/transactions?accountId=" + encodeURIComponent(id));
    if (!res.ok) { $("historyEmpty").textContent = await friendlyError(res); $("historyEmpty").hidden = false; return; }
    const list = await res.json();
    $("historyEmpty").textContent = "No transactions yet.";
    $("historyEmpty").hidden = list.length > 0;
    list.forEach((t) => {
      const outgoing = String(t.fromAccountId) === String(id);
      const tr = el("tr");
      tr.appendChild(el("td", "", fmtTime(t.createdAt)));
      tr.appendChild(el("td", outgoing ? "out" : "in", outgoing ? "Sent" : "Received"));
      tr.appendChild(el("td", "num", "#" + (outgoing ? t.toAccountId : t.fromAccountId)));
      tr.appendChild(el("td", "num " + (outgoing ? "out" : "in"), (outgoing ? "-" : "+") + fmtMoney(t.amount)));
      body.appendChild(tr);
    });
  }
  $("histAccount").addEventListener("change", () => loadHistory().catch(() => {}));

  $("openForm").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    showMsg("openMsg", "", false);
    const amount = Number($("openAmount").value);
    if (!(amount >= 0) || amount > 100000) { showMsg("openMsg", "Opening balance must be between 0 and 100,000.00.", true); return; }
    try {
      const res = await api("/accounts", { method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ openingBalance: amount }) });
      if (!res.ok) { showMsg("openMsg", await friendlyError(res), true); return; }
      const a = await res.json();
      showMsg("openMsg", "Account #" + a.id + " opened.", false);
      await loadBank();
    } catch (e) { if (!(e instanceof AuthError)) showMsg("openMsg", "Could not reach the server.", true); }
  });

  $("sendForm").addEventListener("submit", async (ev) => {
    ev.preventDefault();
    showMsg("sendMsg", "", false);
    const from = Number($("sendFrom").value), to = Number($("sendTo").value), amount = Number($("sendAmount").value);
    if (!from) { showMsg("sendMsg", "Open an account first (frozen accounts can't send money).", true); return; }
    if (!(to > 0) || !(amount > 0)) { showMsg("sendMsg", "Enter a target account id and an amount above zero.", true); return; }
    try {
      const res = await api("/transfers", { method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ fromAccountId: from, toAccountId: to, amount: Math.round(amount * 100) / 100 }) });
      if (!res.ok) { showMsg("sendMsg", await friendlyError(res, from), true); await loadBank(); return; }
      showMsg("sendMsg", "Sent " + fmtMoney(amount) + " to account #" + to + ".", false);
      $("sendAmount").value = "";
      await loadBank();
    } catch (e) { if (!(e instanceof AuthError)) showMsg("sendMsg", "Could not reach the server.", true); }
  });

  // ---------- start ----------
  setMode(false);
  startPublicRefresh();
  loadRounds().catch(() => { $("roundsError").textContent = "Could not reach the server."; $("roundsError").hidden = false; });
})();
