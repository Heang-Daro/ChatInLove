import { escapeHtml, formatTime, formatUptime, severityPill } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * Overview tab view (SRP / LSP).
 */
export function createOverviewView() {
  return {
    id: "overview",
    title: "Overview",

    mount() {
      // Navigation and modal triggers handled via data-nav / data-action delegation in app.js
    },

    render(data) {
      const stats = data.stats || {};
      const soc = data.soc || {};
      const totalCalls = (stats.activePrivateCalls ?? 0) + (stats.activeGroupCalls ?? 0);

      const fcmPill = document.getElementById("fcmPill");
      fcmPill.innerHTML = data.firebaseInitialized
        ? `<span class="dot"></span>FCM Ready`
        : `<span class="dot"></span>FCM Disabled`;
      fcmPill.className = "pill " + (data.firebaseInitialized ? "ok" : "warn");
      document.getElementById("uptimePill").textContent = `Uptime: ${formatUptime(data.uptimeSeconds)}`;

      document.getElementById("kpiTotalUsers").textContent = stats.totalUsers ?? 0;
      document.getElementById("kpiOnlineFoot").textContent = `${stats.onlineUsers ?? 0} online now`;
      document.getElementById("kpiActiveCalls").textContent = totalCalls;
      document.getElementById("kpiCallsFoot").textContent =
        `${stats.activePrivateCalls ?? 0} private · ${stats.activeGroupCalls ?? 0} group`;
      document.getElementById("kpiLiveLocations").textContent = stats.activeLiveLocations ?? 0;
      document.getElementById("kpiMessages").textContent = stats.totalMessages ?? 0;
      document.getElementById("kpiConvsFoot").textContent = `${stats.totalConversations ?? 0} conversations`;
      document.getElementById("kpiSocAlerts").textContent = soc.events24h ?? 0;
      document.getElementById("kpiSocFoot").textContent = `${soc.highCriticalAlerts24h ?? 0} high/critical`;
      document.getElementById("kpiBlockedIps").textContent = soc.activeBlockedIpsCount ?? 0;

      renderTable(
        "overviewAlertsTable",
        ["Severity", "Event", "IP", "Time"],
        (soc.recentEvents || []).slice(0, 6).map((e) => [
          severityPill(e.severity),
          `<code>${escapeHtml(e.eventType)}</code>`,
          e.ipAddress ? `<code>${escapeHtml(e.ipAddress)}</code>` : "—",
          formatTime(e.createdAt)
        ]),
        "No security alerts recorded — all clear!"
      );

      const livePreview = [
        ...(data.activeCalls || []).map((c) => [
          `<span class="pill accent">${escapeHtml(c.kind)} CALL</span>`,
          `${escapeHtml(c.caller)} → ${escapeHtml(c.target)}`,
          `<span class="pill ${c.status === "ACTIVE" ? "ok" : "warn"}">${escapeHtml(c.status)}</span>`
        ]),
        ...(data.onlineUsers || []).slice(0, 5).map((u) => [
          `<span class="pill ok"><span class="dot"></span>ONLINE</span>`,
          escapeHtml(u.username),
          escapeHtml(u.email)
        ])
      ];
      renderTable(
        "overviewLiveTable",
        ["Activity", "Detail", "State"],
        livePreview,
        "No active calls or online users right now"
      );
    }
  };
}
