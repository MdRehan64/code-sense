/* =========================================================
   CodeSense frontend — vanilla JS
   Talks ONLY to the existing REST API. No business logic here.
   ========================================================= */

/* ---------------- CONFIG ---------------- */
const CONFIG = {
  // Local files and localhost use your own server; the published site uses Render.
  API_BASE: ["", "localhost", "127.0.0.1"].includes(location.hostname)
    ? "http://localhost:8080/api"
    : "https://code-sense-imsc.onrender.com/api",
  HEALTH_POLL_MS: 15000,
  HISTORY_LIMIT: 20,
  ANALYTICS_LIMIT: 10000,
  IDLE_LIMIT_MS: 120000, // a longer pause is not counted as programming time
};

const EXAMPLE_CLASS_NAME = "Main";
const EXAMPLE_SOURCE = `public class Main {
    public static void main(String[] args) {
        int a = 10;
        int b = 0;
        System.out.println("Result: " + (a / b));
    }
}
`;

/* ---------------- STATE ---------------- */
const state = {
  view: "evaluate",
  evaluating: false,
  historyItems: [],
  selectedHistoryId: null,
};

/* ---------------- DOM ---------------- */
const dom = {
  tabs: document.querySelectorAll(".tab"),
  tabIndicator: document.querySelector(".tab-indicator"),
  views: {
    evaluate: document.getElementById("view-evaluate"),
    history: document.getElementById("view-history"),
    journey: document.getElementById("view-journey"),
    analytics: document.getElementById("view-analytics"),
  },
  connDot: document.getElementById("connDot"),
  connText: document.getElementById("connText"),

  classNameInput: document.getElementById("classNameInput"),
  codeEditor: document.getElementById("codeEditor"),
  languageSelect: document.getElementById("languageSelect"),
  lineNumbers: document.getElementById("lineNumbers"),
  editorMeta: document.getElementById("editorMeta"),
  resetExampleBtn: document.getElementById("resetExampleBtn"),

  evaluateBtn: document.getElementById("evaluateBtn"),
  evaluateBtnIcon: document.getElementById("evaluateBtnIcon"),
  evaluateBtnLabel: document.getElementById("evaluateBtnLabel"),

  resultBody: document.getElementById("resultBody"),
  durationChip: document.getElementById("durationChip"),

  historyList: document.getElementById("historyList"),
  refreshHistoryBtn: document.getElementById("refreshHistoryBtn"),
  historyDetailBody: document.getElementById("historyDetailBody"),
  historyDurationChip: document.getElementById("historyDurationChip"),

  statTotal: document.getElementById("statTotal"),
  statSuccessRate: document.getElementById("statSuccessRate"),
  statAvgDuration: document.getElementById("statAvgDuration"),
  statAiAvail: document.getElementById("statAiAvail"),
  statusBars: document.getElementById("statusBars"),
  aiShare: document.getElementById("aiShare"),
  aiShareNote: document.getElementById("aiShareNote"),
  highlight: document.getElementById("highlight"),
  cursorPos: document.getElementById("cursorPos"),
  userName: document.getElementById("userName"),
  authBtn: document.getElementById("authBtn"),
  authDialog: document.getElementById("authDialog"),
  authForm: document.getElementById("authForm"),
  authTitle: document.getElementById("authTitle"),
  authUser: document.getElementById("authUser"),
  authPass: document.getElementById("authPass"),
  authError: document.getElementById("authError"),
  authSubmit: document.getElementById("authSubmit"),
  authSwitch: document.getElementById("authSwitch"),
  authClose: document.getElementById("authClose"),
  googleBtn: document.getElementById("googleBtn"),
  themeBtn: document.getElementById("themeBtn"),
  aiStack: document.getElementById("aiStack"),
  aiLegend: document.getElementById("aiLegend"),
  analyticsEmpty: document.getElementById("analyticsEmpty"),
  analyticsGrid: document.querySelector(".analytics-grid"),

  toastStack: document.getElementById("toastStack"),

  monthBody: document.getElementById("monthBody"),
  monthLabel: document.getElementById("monthLabel"),
  monthSummary: document.getElementById("monthSummary"),
  prevMonthBtn: document.getElementById("prevMonthBtn"),
  nextMonthBtn: document.getElementById("nextMonthBtn"),
};

/* ---------------- Session ---------------- */
const Session = {
  token: null,
  username: "",
  save(token, username) {
    this.token = token;
    this.username = username;
    try {
      if (token) localStorage.setItem("codesense.session", JSON.stringify({ token, username }));
      else localStorage.removeItem("codesense.session");
    } catch { /* stays logged in until the tab closes */ }
  },
  load() {
    try {
      const saved = JSON.parse(localStorage.getItem("codesense.session"));
      if (saved) { this.token = saved.token; this.username = saved.username; }
    } catch { /* guest */ }
  },
};

/* ---------------- API ---------------- */
async function request(path, { method = "GET", body, keepalive } = {}) {
  const headers = {};
  if (body) headers["Content-Type"] = "application/json";
  if (Session.token) headers["Authorization"] = `Bearer ${Session.token}`;
  const res = await fetch(`${CONFIG.API_BASE}${path}`, {
    method, headers, keepalive,
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(200000),
  });
  const data = await safeJson(res);
  if (!res.ok) {
    if (res.status === 401 && Session.token) { Session.save(null, ""); showUser(); }
    throw new ApiError(res.status, data?.error || "Request failed");
  }
  return data;
}

const Api = {
  health: () => request("/health"),
  startRun: (className, sourceCode, language) => request("/run", { method: "POST", body: { className, sourceCode, language } }),
  pollRun: (id, from) => request(`/run/${id}?from=${from}`),
  sendRun: (id, action, body) => request(`/run/${id}/${action}`, { method: "POST", body }),
  recentHistory: async (limit) => (await request(`/history?limit=${limit}`)).evaluations || [],
  historyById: (id) => request(`/history/${encodeURIComponent(id)}`),
  analytics: (limit) => request(`/analytics?limit=${limit}`),
  month: (query) => request(`/activity?${query}`),
  addTime: (day, millis, keepalive) => request("/activity", { method: "POST", body: { day, millis }, keepalive }),
};

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function safeJson(res) {
  try { return await res.json(); } catch { return null; }
}

/* ---------------- UTILS ---------------- */
const Utils = {
  escapeHtml(str) {
    if (str === null || str === undefined) return "";
    return String(str)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;");
  },

  formatDuration(ms) {
    if (ms === null || ms === undefined || isNaN(ms)) return "—";
    if (ms < 1000) return `${Math.round(ms)} ms`;
    return `${(ms / 1000).toFixed(2)} s`;
  },

  formatTimestamp(iso) {
    if (!iso) return "";
    try {
      const d = new Date(iso);
      return d.toLocaleString(undefined, {
        month: "short", day: "numeric", hour: "2-digit", minute: "2-digit",
      });
    } catch { return iso; }
  },

  statusMeta(status) {
    const map = {
      SUCCESS: { label: "Success", cls: "status-SUCCESS" },
      COMPILE_ERROR: { label: "Compile Error", cls: "status-COMPILE_ERROR" },
      RUNTIME_ERROR: { label: "Runtime Error", cls: "status-RUNTIME_ERROR" },
      TIMEOUT: { label: "Timeout", cls: "status-TIMEOUT" },
    };
    return map[status] || { label: status || "Unknown", cls: "status-RUNTIME_ERROR" };
  },

  animateCounter(el, targetValue, opts = {}) {
    const isInt = opts.decimals === undefined;
    const decimals = opts.decimals || 0;
    const suffix = opts.suffix || "";
    const duration = 700;
    const start = performance.now();
    const from = 0;
    function tick(now) {
      const p = Math.min(1, (now - start) / duration);
      const eased = 1 - Math.pow(1 - p, 3);
      const value = from + (targetValue - from) * eased;
      el.textContent = (isInt ? Math.round(value) : value.toFixed(decimals)) + suffix;
      if (p < 1) requestAnimationFrame(tick);
    }
    requestAnimationFrame(tick);
  },

  toast(message, type = "info") {
    const el = document.createElement("div");
    el.className = `toast ${type}`;
    el.textContent = message;
    dom.toastStack.appendChild(el);
    setTimeout(() => {
      el.classList.add("leaving");
      setTimeout(() => el.remove(), 300);
    }, 3800);
  },
};

/* ---------------- RENDER: Evaluate ---------------- */
function renderSkeleton(container) {
  container.innerHTML = `
    <div class="skeleton">
      <div class="bar" style="width:35%"></div>
      <div class="bar" style="width:90%"></div>
      <div class="bar" style="width:75%"></div>
      <div class="bar" style="width:60%"></div>
    </div>`;
}

function buildResultHtml(record, options = {}) {
  const meta = Utils.statusMeta(record.status);
  const hideSourceNote = options.hideSourceNote !== false;

  let html = `<span class="status-badge ${meta.cls}"><span class="dot"></span>${meta.label}</span>`;

  html += `<div class="result-section">
    <div class="result-section-head">
      <span class="label">Program Output</span>
      ${record.stdout ? `<button class="copy-btn" data-copy="stdout">Copy</button>` : ""}
    </div>
    <div class="code-block" id="stdoutBlock">${record.stdout ? Utils.escapeHtml(record.stdout) : "<em style='color:var(--text-tertiary)'>No output produced.</em>"}</div>
  </div>`;

  if (record.stderr) {
    html += `<div class="result-section">
      <div class="result-section-head">
        <span class="label">Compiler / Runtime Error</span>
        <button class="copy-btn" data-copy="stderr">Copy</button>
      </div>
      <div class="code-block error" id="stderrBlock">${Utils.escapeHtml(record.stderr)}</div>
    </div>`;
  }

  if (record.aiRequestStatus === "AVAILABLE" && record.aiHint) {
    html += `<div class="result-section">
      <div class="ai-card">
        <div class="ai-card-head">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="10"></circle><path d="M12 16v-4M12 8h.01"></path></svg>
          AI Diagnostic
        </div>
        <p>${Utils.escapeHtml(record.aiHint)}</p>
        ${record.aiSuggestedFix ? `<div class="fix-label">Suggested Direction</div><p>${Utils.escapeHtml(record.aiSuggestedFix)}</p>` : ""}
      </div>
    </div>`;
  } else if (record.aiRequestStatus === "UNAVAILABLE") {
    html += `<div class="result-section">
      <div class="ai-card unavailable">
        <div class="ai-card-head">AI Diagnostic</div>
        <p>${Utils.escapeHtml(record.aiHint || "AI diagnostics are currently unavailable.")}</p>
      </div>
    </div>`;
  }

  if (record.sourceCode) {
    html += `<div class="result-section">
      <div class="result-section-head"><span class="label">Source</span></div>
      <pre class="code-block source">${highlightJava(record.sourceCode)}</pre>
    </div>`;
  }

  return html;
}

function renderEvaluateResult(record) {
  dom.resultBody.innerHTML = buildResultHtml(record);
  dom.durationChip.hidden = false;
  dom.durationChip.textContent = Utils.formatDuration(record.durationMillis);
  attachCopyHandlers(dom.resultBody, record);
}

function attachCopyHandlers(container, record) {
  container.querySelectorAll(".copy-btn").forEach((btn) => {
    btn.addEventListener("click", async () => {
      const field = btn.getAttribute("data-copy");
      const text = record[field] || "";
      try {
        await navigator.clipboard.writeText(text);
        btn.textContent = "Copied!";
        btn.classList.add("copied");
        setTimeout(() => { btn.textContent = "Copy"; btn.classList.remove("copied"); }, 1500);
      } catch {
        Utils.toast("Could not copy to clipboard.", "error");
      }
    });
  });
}

/* ---------------- Editor ---------------- */

const SAMPLES = {
  c: '#include <stdio.h>\n\nint main(void) {\n    int n;\n    printf("Enter a number: ");\n    scanf("%d", &n);\n    printf("Square = %d\\n", n * n);\n    return 0;\n}\n',
  cpp: '#include <iostream>\nusing namespace std;\n\nint main() {\n    int n;\n    cout << "Enter a number: ";\n    cin >> n;\n    cout << "Square = " << n * n << endl;\n}\n',
  python: 'n = int(input("Enter a number: "))\nprint("Square =", n * n)\n',
};
/* what was typed in each language, so switching does not lose it */
const drafts = {};
let currentLanguage = "java";

function changeLanguage() {
  drafts[currentLanguage] = dom.codeEditor.value;
  currentLanguage = dom.languageSelect.value;
  dom.codeEditor.value = drafts[currentLanguage] ?? SAMPLES[currentLanguage] ?? EXAMPLE_SOURCE;
  const isJava = currentLanguage === "java";
  const suffix = dom.classNameInput.parentElement.querySelector(".suffix");
  dom.classNameInput.style.display = suffix.style.display = isJava ? "" : "none";
  dom.classNameInput.parentElement.querySelector('label[for="classNameInput"]').style.display = isJava ? "" : "none";
  refreshLineNumbers();
}
const JAVA_TOKENS = /(\/\/.*|\/\*[\s\S]*?(?:\*\/|$))|("(?:\\.|[^"\\\n])*"?|'(?:\\.|[^'\\\n])*'?)|\b(abstract|boolean|break|byte|case|catch|char|class|continue|default|do|double|else|enum|extends|final|finally|float|for|if|implements|import|instanceof|int|interface|long|new|package|private|protected|public|record|return|short|static|super|switch|this|throw|throws|try|var|void|while|true|false|null)\b|\b(\d[\d_.]*[fFdDlL]?)\b|\b([A-Z]\w*)\b|\b([a-z_]\w*)(?=\s*\()/g;
const TOKEN_CLASSES = ["com", "str", "kw", "num", "type", "fn"];

function highlightJava(code) {
  let out = "", last = 0;
  for (const m of code.matchAll(JAVA_TOKENS)) {
    const cls = TOKEN_CLASSES[m.slice(1).findIndex((g) => g !== undefined)];
    out += Utils.escapeHtml(code.slice(last, m.index)) + `<span class="tok-${cls}">${Utils.escapeHtml(m[0])}</span>`;
    last = m.index + m[0].length;
  }
  return out + Utils.escapeHtml(code.slice(last));
}

function refreshLineNumbers() {
  const code = dom.codeEditor.value;
  const lines = code.split("\n").length;
  dom.lineNumbers.textContent = Array.from({ length: lines }, (_, i) => i + 1).join("\n");
  dom.editorMeta.textContent = `${lines} line${lines === 1 ? "" : "s"} · UTF-8`;
  dom.highlight.innerHTML = highlightJava(code);
  updateCursor();
  syncEditorScroll();
}

function updateCursor() {
  const before = dom.codeEditor.value.slice(0, dom.codeEditor.selectionStart).split("\n");
  dom.cursorPos.textContent = `Ln ${before.length}, Col ${before[before.length - 1].length + 1}`;
}

function syncEditorScroll() {
  const { scrollTop, scrollLeft } = dom.codeEditor;
  dom.lineNumbers.scrollTop = scrollTop;
  dom.highlight.style.transform = `translate(${-scrollLeft}px, ${-scrollTop}px)`;
}

function loadExample() {
  dom.classNameInput.value = EXAMPLE_CLASS_NAME;
  dom.codeEditor.value = EXAMPLE_SOURCE;
  dom.codeEditor.scrollTop = dom.codeEditor.scrollLeft = 0;
  refreshLineNumbers();
}

/* ---------------- Theme ---------------- */
function applyTheme(theme) {
  document.documentElement.dataset.theme = theme;
  dom.themeBtn.textContent = theme === "dark" ? "Light theme" : "Dark theme";
}

function toggleTheme() {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  applyTheme(next);
  try { localStorage.setItem("codesense.theme", next); } catch { /* not saved */ }
}

/* ---------------- RENDER: History ---------------- */
function renderHistoryList(items) {
  if (!items.length) {
    dom.historyList.innerHTML = `<li class="empty-state" style="min-height:160px">
      <p>No evaluations yet.<br/>Run one from the Evaluate tab.</p></li>`;
    return;
  }

  dom.historyList.innerHTML = items.map((item, i) => {
    const meta = Utils.statusMeta(item.status);
    return `
      <li class="history-item ${item.evaluationId === state.selectedHistoryId ? "selected" : ""}"
          data-id="${Utils.escapeHtml(item.evaluationId)}" role="button" tabindex="0" style="animation-delay:${i * 40}ms">
        <div class="history-item-top">
          <span class="history-item-class">${Utils.escapeHtml(item.className)}</span>
          <span class="mini-badge ${meta.cls}">${meta.label}</span>
        </div>
        <div class="history-item-meta">
          <span>${Utils.formatTimestamp(item.timestamp)}</span>
          <span>•</span>
          <span>${Utils.formatDuration(item.durationMillis)}</span>
        </div>
      </li>`;
  }).join("");

  dom.historyList.querySelectorAll(".history-item").forEach((el) => {
    el.addEventListener("click", () => selectHistoryItem(el.getAttribute("data-id")));
    el.addEventListener("keydown", (e) => {
      if (e.key !== "Enter" && e.key !== " ") return;
      e.preventDefault();
      selectHistoryItem(el.getAttribute("data-id"));
    });
  });
}

/* On narrow screens the panels are stacked, so bring the one that just changed into view. */
function revealOnSmallScreen(element) {
  if (window.matchMedia("(max-width: 1024px)").matches) {
    element.scrollIntoView({ behavior: "smooth", block: "start" });
  }
}

async function selectHistoryItem(id) {
  revealOnSmallScreen(document.getElementById("historyDetailPanel"));
  state.selectedHistoryId = id;
  renderHistoryList(state.historyItems);
  renderSkeleton(dom.historyDetailBody);
  dom.historyDurationChip.hidden = true;

  try {
    const record = await Api.historyById(id);
    if (state.selectedHistoryId !== id) return;
    if (!record) {
      dom.historyDetailBody.innerHTML = `<div class="empty-state"><p>That evaluation could not be found.</p></div>`;
      return;
    }
    dom.historyDetailBody.innerHTML = buildResultHtml(record);
    dom.historyDurationChip.hidden = false;
    dom.historyDurationChip.textContent = Utils.formatDuration(record.durationMillis);
    attachCopyHandlers(dom.historyDetailBody, record);
  } catch (err) {
    dom.historyDetailBody.innerHTML = `<div class="empty-state"><p>Could not load this evaluation.</p></div>`;
    Utils.toast(err.message || "Failed to load evaluation details.", "error");
  }
}

async function loadHistory() {
  if (!Session.token) {
    state.historyItems = [];
    dom.historyList.innerHTML = `<li class="empty-state"><p>Log in to save and see your history.</p></li>`;
    dom.historyDetailBody.innerHTML = `<div class="empty-state"><p>Guest runs are not saved.</p></div>`;
    dom.historyDurationChip.hidden = true;
    return;
  }
  dom.historyList.innerHTML = `<li><div class="skeleton" style="padding:10px"><div class="bar" style="width:70%"></div><div class="bar" style="width:50%"></div></div></li>`;
  try {
    const items = await Api.recentHistory(CONFIG.HISTORY_LIMIT);
    state.historyItems = items;
    renderHistoryList(items);
  } catch (err) {
    dom.historyList.innerHTML = `<li class="empty-state" style="min-height:160px"><p>Could not load history.</p></li>`;
    Utils.toast(err.message || "Failed to load history.", "error");
  }
}

/* ---------------- Programming time (saved in your account) ---------------- */
let pendingTime = {};
let lastActivity = 0;

function dayKey(d) {
  const pad = (n) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

function trackActivity() {
  const now = Date.now();
  const gap = now - lastActivity;
  lastActivity = now;
  if (!Session.token || gap <= 0 || gap > CONFIG.IDLE_LIMIT_MS) return;
  const key = dayKey(new Date(now));
  pendingTime[key] = (pendingTime[key] || 0) + gap;
}

async function flushTime(keepalive = false) {
  if (!Session.token) return;
  const batch = pendingTime;
  pendingTime = {};
  for (const [day, millis] of Object.entries(batch)) {
    try {
      await Api.addTime(day, millis, keepalive);
    } catch {
      pendingTime[day] = (pendingTime[day] || 0) + millis;
    }
  }
}

/* ---------------- RENDER: Monthly activity ---------------- */
let shownMonth = new Date(new Date().getFullYear(), new Date().getMonth(), 1);
let monthData = { runs: [], time: {} };
let monthRequest = 0;

function formatSpent(ms) {
  if (!ms) return "";
  const min = Math.floor(ms / 60000);
  if (min < 1) return "< 1 min";
  return min < 60 ? `${min} min` : `${Math.floor(min / 60)} h ${min % 60} min`;
}

function renderMonth(loadFailed = false) {
  const year = shownMonth.getFullYear();
  const month = shownMonth.getMonth();
  const times = monthData.time;
  const today = dayKey(new Date());

  const runsByDay = {};
  monthData.runs.forEach((item) => {
    const d = new Date(item.timestamp);
    if (!item.timestamp || isNaN(d)) return;
    (runsByDay[dayKey(d)] ||= []).push(item);
  });

  let rows = "";
  let totalRuns = 0, totalTime = 0, activeDays = 0;
  const days = new Date(year, month + 1, 0).getDate();

  for (let day = 1; day <= days; day++) {
    const date = new Date(year, month, day);
    const key = dayKey(date);
    const runs = runsByDay[key] || [];
    const spent = times[key] || 0;
    totalRuns += runs.length;
    totalTime += spent;
    if (runs.length || spent) activeDays++;

    const chips = runs.map((r) =>
      `<button type="button" class="mini-badge run-chip ${Utils.statusMeta(r.status).cls}" data-id="${Utils.escapeHtml(r.evaluationId)}" title="${Utils.escapeHtml(Utils.statusMeta(r.status).label)}">${Utils.escapeHtml(r.className)}</button>`
    ).join("");

    rows += `<tr class="${key === today ? "today" : ""}">
      <td>${date.toLocaleDateString(undefined, { weekday: "short", day: "numeric", month: "short" })}</td>
      <td>${chips}</td>
      <td>${runs.length || ""}</td>
      <td>${formatSpent(spent)}</td>
    </tr>`;
  }

  dom.monthBody.innerHTML = rows;
  dom.monthLabel.textContent = shownMonth.toLocaleDateString(undefined, { month: "long", year: "numeric" });
  dom.monthSummary.textContent = !Session.token
    ? "Log in to save and see your monthly activity."
    : loadFailed
    ? "Could not load your activity."
    : `${activeDays} active day${activeDays === 1 ? "" : "s"} · ${totalRuns} run${totalRuns === 1 ? "" : "s"} · ${formatSpent(totalTime) || "0 min"} programming`;
  dom.nextMonthBtn.disabled = shownMonth >= new Date(new Date().getFullYear(), new Date().getMonth(), 1);
}

async function loadMonth() {
  const id = ++monthRequest;
  monthData = { runs: [], time: {} };
  renderMonth();
  if (!Session.token) return;
  const from = shownMonth;
  const to = new Date(from.getFullYear(), from.getMonth() + 1, 1);
  try {
    await flushTime();
    const data = await Api.month(`month=${dayKey(from).slice(0, 7)}&from=${from.toISOString()}&to=${to.toISOString()}`);
    if (id !== monthRequest) return;
    monthData = data;
    renderMonth();
  } catch {
    if (id === monthRequest) renderMonth(true);
  }
}

function changeMonth(step) {
  shownMonth = new Date(shownMonth.getFullYear(), shownMonth.getMonth() + step, 1);
  loadMonth();
}

/* ---------------- RENDER: Analytics ---------------- */
function renderAnalytics(stats) {
  const total = stats.totalEvaluations || 0;

  if (total === 0) {
    dom.analyticsGrid.querySelectorAll(".stat-card, .dist-panel, .ai-panel").forEach(el => el.style.display = "none");
    dom.analyticsEmpty.hidden = false;
    return;
  }
  dom.analyticsGrid.querySelectorAll(".stat-card, .dist-panel, .ai-panel").forEach(el => el.style.display = "");
  dom.analyticsEmpty.hidden = true;

  Utils.animateCounter(dom.statTotal, total);
  Utils.animateCounter(dom.statSuccessRate, stats.successRate * 100, { decimals: 0, suffix: "%" });
  dom.statAvgDuration.textContent = Utils.formatDuration(stats.averageDurationMillis);

  const aiTotal = stats.aiRequestedCount;
  if (aiTotal > 0) {
    const pct = Math.round((stats.aiAvailableCount / aiTotal) * 100);
    dom.statAiAvail.textContent = `${pct}%`;
  } else {
    dom.statAiAvail.textContent = "N/A";
  }

  const statusData = [
    { label: "Success", count: stats.successfulEvaluations, color: "var(--teal)" },
    { label: "Compile Error", count: stats.compileErrorCount, color: "var(--amber)" },
    { label: "Runtime Error", count: stats.runtimeErrorCount, color: "var(--coral)" },
    { label: "Timeout", count: stats.timeoutCount, color: "var(--violet)" },
  ];
  dom.statusBars.innerHTML = statusData.map(s => `
    <div class="bar-row">
      <div class="bar-label"><span><i class="swatch" style="background:${s.color}"></i>${s.label}</span>
        <span>${s.count} · ${((s.count / total) * 100).toFixed(1)}%</span></div>
      <div class="track"><div class="bar" style="background:${s.color}; width:${(s.count / total) * 100}%"></div></div>
    </div>`).join("");

  dom.aiShare.textContent = `${((aiTotal / total) * 100).toFixed(1)}%`;
  dom.aiShareNote.textContent = `AI requested in ${aiTotal} of ${total} runs`;

  const notRequested = Math.max(0, total - aiTotal);
  const aiSegments = [
    { label: "Available", count: stats.aiAvailableCount, color: "var(--blue)" },
    { label: "Unavailable", count: stats.aiUnavailableCount, color: "var(--text-tertiary)" },
    { label: "Not Requested", count: notRequested, color: "var(--border)" },
  ];
  dom.aiStack.innerHTML = aiSegments.map(s =>
    `<div class="seg" style="background:${s.color}; width:${(s.count / total) * 100}%"></div>`
  ).join("");
  dom.aiLegend.innerHTML = aiSegments.map(s =>
    `<li><span><i class="swatch" style="background:${s.color}"></i>${s.label}</span><span>${s.count}</span></li>`
  ).join("");
}

async function loadAnalytics() {
  if (!Session.token) {
    renderAnalytics({ totalEvaluations: 0 });
    dom.analyticsEmpty.textContent = "Log in to see your analytics.";
    return;
  }
  dom.analyticsEmpty.textContent = "No evaluations yet. Run one from the Evaluate tab.";
  try {
    const stats = await Api.analytics(CONFIG.ANALYTICS_LIMIT);
    renderAnalytics(stats);
  } catch (err) {
    Utils.toast(err.message || "Failed to load analytics.", "error");
  }
}

/* ---------------- Live console ---------------- */
function createConsole() {
  dom.resultBody.innerHTML = `
    <div class="console-bar">
      <span class="label">Console: type here and press Enter</span>
      <span class="head-actions">
        <button type="button" class="copy-btn" data-run="eof" title="Tell the program there is no more input">End input</button>
        <button type="button" class="copy-btn" data-run="stop">Stop</button>
      </span>
    </div>
    <div class="console"><span></span><input aria-label="Program input" autocomplete="off" spellcheck="false" hidden /></div>`;
  const box = dom.resultBody.querySelector(".console");
  return { box, text: box.querySelector("span"), input: box.querySelector("input"), buttons: dom.resultBody.querySelectorAll("[data-run]") };
}

/* Streams output until the program ends, sending each typed line to it. Returns the final record. */
async function runInConsole(className, sourceCode) {
  const language = dom.languageSelect.value;
  const view = createConsole();
  view.text.textContent = "Compiling...\n";
  const { sessionId } = await Api.startRun(className, sourceCode, language);

  view.input.addEventListener("keydown", async (e) => {
    if (e.key !== "Enter") return;
    e.preventDefault();
    const line = view.input.value;
    view.input.value = "";
    trackActivity();
    try { await Api.sendRun(sessionId, "input", { line }); }
    catch { Utils.toast("Could not send input.", "error"); }
  });
  view.box.addEventListener("click", () => { if (!String(getSelection())) view.input.focus(); });
  view.buttons.forEach((btn) => btn.addEventListener("click", () => {
    Api.sendRun(sessionId, btn.dataset.run).catch(() => {});
  }));

  let next = 0;
  for (;;) {
    const data = await Api.pollRun(sessionId, next);
    if (data.output) {
      if (next === 0) view.text.textContent = "";
      view.text.textContent += data.output;
      next = data.next;
      if (view.input.hidden) { view.input.hidden = false; view.input.focus(); }
      view.box.scrollTop = view.box.scrollHeight;
    }
    if (data.done) {
      if (!data.record) throw new Error(data.error || "Evaluation failed.");
      return data.record;
    }
  }
}

/* ---------------- Evaluate flow ---------------- */
async function runEvaluation() {
  if (state.evaluating) return;

  const className = dom.classNameInput.value.trim();
  const sourceCode = dom.codeEditor.value;

  if (!className || !sourceCode.trim()) {
    Utils.toast("Please provide both a class name and source code.", "error");
    return;
  }

  state.evaluating = true;
  dom.evaluateBtn.disabled = true;
  dom.evaluateBtnLabel.textContent = "Evaluating…";
  dom.evaluateBtnIcon.classList.add("spin");
  dom.evaluateBtnIcon.innerHTML = `<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="9" stroke-dasharray="42" stroke-dashoffset="14"></circle></svg>`;
  dom.durationChip.hidden = true;

  try {
    revealOnSmallScreen(document.getElementById("resultPanel"));
    const record = await runInConsole(className, sourceCode);
    if (record.className && dom.languageSelect.value === "java") dom.classNameInput.value = record.className;
    renderEvaluateResult(record);
    if (record.status === "SUCCESS") Utils.toast("Evaluation completed successfully.", "success");
  } catch (err) {
    dom.resultBody.innerHTML = `<div class="empty-state"><p>${Utils.escapeHtml(err.message || "Evaluation failed.")}</p></div>`;
    Utils.toast(err.message || "Evaluation failed.", "error");
  } finally {
    state.evaluating = false;
    dom.evaluateBtn.disabled = false;
    dom.evaluateBtnLabel.textContent = "Evaluate";
    dom.evaluateBtnIcon.classList.remove("spin");
    dom.evaluateBtnIcon.innerHTML = `<svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor"><polygon points="6 4 20 12 6 20 6 4"></polygon></svg>`;
  }
}

/* ---------------- Learn menu ---------------- */
function setLearnMenu(open) {
  document.getElementById("learnMenu").hidden = !open;
  document.getElementById("learnBtn").setAttribute("aria-expanded", String(open));
}
document.getElementById("learnBtn").addEventListener("click", () => setLearnMenu(document.getElementById("learnMenu").hidden));
/* a click outside, on a language, or Escape closes the menu */
document.addEventListener("click", (e) => { if (!e.target.closest("#learnBtn")) setLearnMenu(false); });
document.addEventListener("keydown", (e) => { if (e.key === "Escape") setLearnMenu(false); });

/* ---------------- Navigation ---------------- */
function moveIndicator() {
  const activeTab = [...dom.tabs].find(t => t.dataset.view === state.view);
  if (!activeTab) return;
  dom.tabIndicator.style.width = `${activeTab.offsetWidth}px`;
  dom.tabIndicator.style.transform = `translateX(${activeTab.offsetLeft - 4}px)`;
}

function switchView(viewName) {
  state.view = viewName;
  Object.entries(dom.views).forEach(([name, el]) => el.classList.toggle("active", name === viewName));

  dom.tabs.forEach((tab) => {
    const isActive = tab.dataset.view === viewName;
    tab.classList.toggle("active", isActive);
    tab.setAttribute("aria-selected", String(isActive));
  });

  moveIndicator();

  if (viewName === "history") loadHistory();
  if (viewName === "journey") loadMonth();
  if (viewName === "analytics") loadAnalytics();
}

/* ---------------- Connection health ---------------- */
async function checkHealth() {
  try {
    const data = await Api.health();
    const isUp = data && data.status === "UP";
    dom.connDot.className = `conn-dot ${isUp ? "online" : "offline"}`;
    dom.connText.textContent = isUp ? "System Online" : "Connection Error";
  } catch {
    dom.connDot.className = "conn-dot offline";
    dom.connText.textContent = "Connection Error";
  }
}

/* ---------------- Login / logout ---------------- */
let registering = false;
let googleReady = false;

function showUser() {
  dom.userName.hidden = !Session.token;
  dom.userName.textContent = Session.username;
  dom.authBtn.textContent = Session.token ? "Log out" : "Log in";
}

/* Clears everything belonging to the previous user, then reloads the open tab. */
function sessionChanged() {
  showUser();
  state.selectedHistoryId = null;
  state.historyItems = [];
  pendingTime = {};
  lastActivity = 0;
  monthData = { runs: [], time: {} };
  dom.historyDetailBody.innerHTML = `<div class="empty-state"><p>Select an evaluation to view its details.</p></div>`;
  dom.historyDurationChip.hidden = true;
  switchView(state.view);
}

function setAuthMode(register) {
  registering = register;
  dom.authTitle.textContent = dom.authSubmit.textContent = register ? "Create account" : "Log in";
  dom.authSwitch.textContent = register ? "Already have an account? Log in" : "New here? Create an account";
  dom.authPass.autocomplete = register ? "new-password" : "current-password";
  dom.authError.textContent = "";
}

async function signIn(path, body) {
  dom.authError.textContent = "";
  dom.authSubmit.disabled = true;
  try {
    const data = await request(path, { method: "POST", body });
    Session.save(data.token, data.username);
    dom.authDialog.close();
    dom.authPass.value = "";
    sessionChanged();
    Utils.toast(`Logged in as ${data.username}.`, "success");
  } catch (err) {
    dom.authError.textContent = err instanceof ApiError ? err.message : "Cannot reach the server.";
  } finally {
    dom.authSubmit.disabled = false;
  }
}

async function logOut() {
  await flushTime();
  try { await request("/auth/logout", { method: "POST" }); } catch { /* clear locally anyway */ }
  Session.save(null, "");
  sessionChanged();
}

/* The Google button appears only when the server has GOOGLE_CLIENT_ID set. */
async function setupGoogle() {
  if (googleReady || location.protocol === "file:") return;
  try {
    const { googleClientId } = await request("/auth/config");
    if (!googleClientId) return;
    googleReady = true;
    const script = document.createElement("script");
    script.src = "https://accounts.google.com/gsi/client";
    script.onload = () => {
      google.accounts.id.initialize({
        client_id: googleClientId,
        callback: (response) => signIn("/auth/google", { credential: response.credential }),
      });
      google.accounts.id.renderButton(dom.googleBtn, { theme: "outline", size: "large", width: 298 });
    };
    document.head.appendChild(script);
  } catch { /* username and password still work */ }
}

function initAuth() {
  Session.load();
  showUser();
  dom.authBtn.addEventListener("click", () => {
    if (Session.token) return logOut();
    setAuthMode(false);
    dom.authDialog.showModal();
    setupGoogle();
  });
  dom.authForm.addEventListener("submit", (e) => {
    e.preventDefault();
    signIn(registering ? "/auth/register" : "/auth/login",
      { username: dom.authUser.value, password: dom.authPass.value });
  });
  dom.authSwitch.addEventListener("click", () => setAuthMode(!registering));
  dom.authClose.addEventListener("click", () => dom.authDialog.close());
  setInterval(flushTime, 30000);
  window.addEventListener("pagehide", () => flushTime(true));
  if (Session.token) {
    request("/auth/me").catch(() => { /* an expired session is cleared by request() */ });
  }
}

/* ---------------- Init ---------------- */
function init() {
  loadExample();
  initAuth();

  dom.tabs.forEach((tab) => {
    tab.addEventListener("click", () => {
      switchView(tab.dataset.view);
    });
  });
  window.addEventListener("resize", moveIndicator);
  document.fonts?.ready.then(moveIndicator);
  applyTheme(document.documentElement.dataset.theme);
  dom.themeBtn.addEventListener("click", () => { toggleTheme(); moveIndicator(); });
  ["keyup", "click", "select"].forEach((type) => dom.codeEditor.addEventListener(type, updateCursor));

  dom.codeEditor.addEventListener("input", refreshLineNumbers);
  dom.languageSelect.addEventListener("change", changeLanguage);
  dom.codeEditor.addEventListener("scroll", syncEditorScroll);
  dom.codeEditor.addEventListener("keydown", (e) => {
    if (e.key === "Tab") {
      e.preventDefault();
      const start = dom.codeEditor.selectionStart;
      const end = dom.codeEditor.selectionEnd;
      dom.codeEditor.value = dom.codeEditor.value.slice(0, start) + "    " + dom.codeEditor.value.slice(end);
      dom.codeEditor.selectionStart = dom.codeEditor.selectionEnd = start + 4;
      refreshLineNumbers();
    }
  });

  dom.resetExampleBtn.addEventListener("click", loadExample);
  dom.evaluateBtn.addEventListener("click", runEvaluation);
  dom.refreshHistoryBtn.addEventListener("click", loadHistory);

  dom.prevMonthBtn.addEventListener("click", () => changeMonth(-1));
  dom.nextMonthBtn.addEventListener("click", () => changeMonth(1));
  dom.monthBody.addEventListener("click", (e) => {
    const chip = e.target.closest(".run-chip");
    if (!chip) return;
    // details live on the History tab
    switchView("history");
    selectHistoryItem(chip.dataset.id);
  });
  ["keydown", "input", "pointerdown"].forEach((type) => {
    dom.codeEditor.addEventListener(type, trackActivity);
    dom.classNameInput.addEventListener(type, trackActivity);
  });
  dom.evaluateBtn.addEventListener("click", trackActivity);

  checkHealth();
  setInterval(checkHealth, CONFIG.HEALTH_POLL_MS);

  // Initial indicator position after layout settles
  requestAnimationFrame(() => switchView("evaluate"));
}

document.addEventListener("DOMContentLoaded", init);