import { createApiClient } from "./core/apiClient.js";
import { createStore } from "./core/state.js";
import { formatClockTime, formatTime, initials } from "./core/formatters.js";
import { createAuthService } from "./services/authService.js";
import { createDashboardService } from "./services/dashboardService.js";
import { createSocService } from "./services/socService.js";
import { createDatabaseService } from "./services/databaseService.js";
import { createToast } from "./ui/toast.js";
import { initTheme } from "./ui/theme.js";
import { createModalController } from "./ui/modal.js";
import { createLoginView } from "./views/loginView.js";
import { createOverviewView } from "./views/overviewView.js";
import { createSocView } from "./views/socView.js";
import { createLiveMonitorView } from "./views/liveMonitorView.js";
import { createDirectoryView } from "./views/directoryView.js";
import { createDatabaseView } from "./views/databaseView.js";
import { createMyBotsView } from "./views/myBotsView.js";

/**
 * Composition Root (DIP / OCP).
 * Wires services, state store, UI controllers, and pluggable tab views together.
 */
const POLL_INTERVAL_MS = 10000;

const store = createStore({
  overview: null,
  activeTab: "overview",
  autoRefresh: true
});

const toast = createToast("toastStack");
initTheme("themeBtn");

const dashboardEl = document.getElementById("dashboardView");
const sidebarEl = document.getElementById("sidebar");
const sidebarOverlayEl = document.getElementById("sidebarOverlay");

let refreshTimer = null;
let isFetching = false;
let authService;
let loginView;

function stopPolling() {
  if (refreshTimer) {
    clearInterval(refreshTimer);
    refreshTimer = null;
  }
}

function startPolling() {
  stopPolling();
  if (store.getState().autoRefresh) {
    refreshTimer = setInterval(loadOverview, POLL_INTERVAL_MS);
  }
}

function showLoginScreen(message = "") {
  stopPolling();
  dashboardEl?.classList.add("hidden");
  loginView?.show(message);
}

function showDashboardScreen() {
  loginView?.hide();
  dashboardEl?.classList.remove("hidden");
  loadOverview();
  startPolling();
}

const apiClient = createApiClient({
  getToken: () => authService?.getToken(),
  onUnauthorized: () => {
    authService?.clearToken();
    showLoginScreen("ការចូលប្រើប្រាស់បានផុតកំណត់។ សូមចូលគណនីម្តងទៀត។");
  },
  onForbidden: () => {
    authService?.clearToken();
    showLoginScreen("ត្រូវការសិទ្ធិជា Admin។ សូមបន្ថែមអ៊ីមែលរបស់អ្នកទៅកាន់ ADMIN_EMAILS ក្នុង Render Environment Variables។");
  }
});

authService = createAuthService(apiClient);
const dashboardService = createDashboardService(apiClient);
const socService = createSocService(apiClient);
const databaseService = createDatabaseService(apiClient);

const modals = createModalController({
  socService,
  toast,
  onMutated: () => loadOverview()
});

loginView = createLoginView({
  authService,
  onAuthenticated: showDashboardScreen
});

// Register tab views
const overviewView = createOverviewView({ dashboardService });
const socView = createSocView();
const liveMonitorView = createLiveMonitorView();
const directoryView = createDirectoryView({ dashboardService, toast });
const databaseView = createDatabaseView({ databaseService, toast });
const myBotsView = createMyBotsView({ dashboardService, toast });

const views = [overviewView, socView, liveMonitorView, directoryView, databaseView, myBotsView];
const viewMap = new Map(views.map((v) => [v.id, v]));

function closeMobileSidebar() {
  sidebarEl?.classList.remove("open");
  sidebarOverlayEl?.classList.add("hidden");
  document.getElementById("menuBtn")?.setAttribute("aria-expanded", "false");
}

function switchTab(tabId) {
  const view = viewMap.get(tabId);
  if (!view) return;
  store.setState({ activeTab: tabId });

  const pageTitle = document.getElementById("pageTitle");
  if (pageTitle) pageTitle.textContent = view.title;

  document.querySelectorAll(".nav-item[data-nav]").forEach((btn) => {
    const isActive = btn.dataset.nav === tabId;
    btn.classList.toggle("active", isActive);
    if (isActive) {
      btn.setAttribute("aria-current", "page");
    } else {
      btn.removeAttribute("aria-current");
    }
  });
  views.forEach((v) => {
    document.getElementById(`tab-${v.id}`)?.classList.toggle("hidden", v.id !== tabId);
  });
  view.onActivate?.();
  closeMobileSidebar();
}

function renderShellChrome(data) {
  const stats = data.stats || {};
  const soc = data.soc || {};
  const cu = data.currentUser || {};

  const avatarEl = document.getElementById("adminAvatar");
  const nameEl = document.getElementById("adminName");
  const emailEl = document.getElementById("adminEmail");
  const syncEl = document.getElementById("lastSyncText");
  const socBadge = document.getElementById("navSocBadge");
  const liveBadge = document.getElementById("navLiveBadge");
  const usersBadge = document.getElementById("navUsersBadge");

  if (avatarEl) avatarEl.textContent = initials(cu.username || cu.email);
  if (nameEl) nameEl.textContent = cu.username || "Admin";
  if (emailEl) emailEl.textContent = cu.email || "";
  if (syncEl) {
    syncEl.textContent = `បានធ្វើបច្ចុប្បន្នភាព ${formatClockTime(data.serverTime)}`;
    syncEl.title = formatTime(data.serverTime);
  }

  if (socBadge) {
    const highCount = soc.highCriticalAlerts24h ?? 0;
    socBadge.textContent = highCount;
    socBadge.className = "nav-badge" + (highCount > 0 ? " danger" : "");
  }
  if (liveBadge) liveBadge.textContent = stats.onlineUsers ?? 0;
  if (usersBadge) usersBadge.textContent = stats.totalUsers ?? 0;
}

let lastRenderedOverview = null;
store.subscribe((state) => {
  if (state.overview && state.overview !== lastRenderedOverview) {
    lastRenderedOverview = state.overview;
    renderShellChrome(state.overview);
    views.forEach((v) => v.render(state.overview));
  }
});

async function loadOverview() {
  if (!authService.getToken()) {
    showLoginScreen();
    return;
  }
  if (isFetching) return;
  isFetching = true;
  const refreshBtn = document.getElementById("refreshBtn");
  const spinStartedAt = Date.now();
  refreshBtn?.classList.add("is-spinning");
  try {
    const data = await dashboardService.fetchOverview();
    store.setState({ overview: data });
  } catch (err) {
    if (err.status !== 401 && err.status !== 403) {
      console.error("[Dashboard] Failed to fetch overview:", err);
    }
  } finally {
    const remainingSpinMs = Math.max(0, 420 - (Date.now() - spinStartedAt));
    if (remainingSpinMs > 0) {
      setTimeout(() => refreshBtn?.classList.remove("is-spinning"), remainingSpinMs);
    } else {
      refreshBtn?.classList.remove("is-spinning");
    }
    isFetching = false;
  }
}

// ── Global Event Delegation ──
document.addEventListener("click", (e) => {
  const navEl = e.target.closest("[data-nav]");
  if (navEl) {
    switchTab(navEl.dataset.nav);
    return;
  }

  const actionEl = e.target.closest("[data-action]");
  if (!actionEl) return;

  switch (actionEl.dataset.action) {
    case "open-ban":
      modals.openBan();
      break;
    case "open-purge":
      modals.openPurge();
      break;
    case "ban-ip":
      modals.openBan(actionEl.dataset.ip || "");
      break;
    case "unban-ip":
      modals.promptUnban(actionEl.dataset.ip || "");
      break;
  }
});

// ── Shell Controls ──
document.getElementById("menuBtn")?.addEventListener("click", (e) => {
  const isOpen = sidebarEl?.classList.toggle("open");
  sidebarOverlayEl?.classList.toggle("hidden", !isOpen);
  e.currentTarget?.setAttribute("aria-expanded", String(Boolean(isOpen)));
});
sidebarOverlayEl?.addEventListener("click", closeMobileSidebar);

const autoRefreshBtn = document.getElementById("autoRefreshBtn");
autoRefreshBtn?.addEventListener("click", () => {
  const next = !store.getState().autoRefresh;
  store.setState({ autoRefresh: next });

  const label = document.getElementById("autoRefreshLabel");
  const dot = document.getElementById("liveDot");
  autoRefreshBtn.classList.toggle("is-paused", !next);
  autoRefreshBtn.setAttribute("aria-pressed", String(next));
  if (label) label.textContent = next ? "ផ្ទាល់" : "ផ្អាក";
  if (dot) {
    dot.classList.toggle("pulse", next);
  }
  if (next) {
    loadOverview();
    startPolling();
  } else {
    stopPolling();
  }
});

document.getElementById("refreshBtn")?.addEventListener("click", async () => {
  await loadOverview();
  if (store.getState().activeTab === "database") {
    await databaseView.refresh();
  }
  toast.show("បានធ្វើបច្ចុប្បន្នភាពទិន្នន័យ", "ok");
});

document.getElementById("logoutBtn")?.addEventListener("click", () => {
  authService.clearToken();
  showLoginScreen();
});

// ── Bootstrap ──
loginView.mount();
views.forEach((v) => v.mount({ store, toast, modals, switchTab }));

if (authService.getToken()) {
  showDashboardScreen();
} else {
  showLoginScreen();
}
