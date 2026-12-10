import { escapeHtml, formatTime, formatUptime, severityPill } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";
import { renderTrendChart } from "../ui/chart.js";

/**
 * Overview tab view with Khmer labels and graphical trend charts (SRP / LSP).
 */
export function createOverviewView({ dashboardService }) {
  async function loadCharts() {
    try {
      if (!dashboardService) return;
      const chartData = await dashboardService.fetchCharts();
      if (chartData && chartData.dailyTrends) {
        renderTrendChart("overviewChartContainer", chartData.dailyTrends, {
          title: "ស្ថិតិ និងនិន្នាការប្រព័ន្ធ (៧ ថ្ងៃចុងក្រោយ)",
          height: 230
        });
      }
    } catch (err) {
      console.debug("[Overview] Chart load error:", err);
    }
  }

  return {
    id: "overview",
    title: "ទិដ្ឋភាពទូទៅ",

    mount() {},

    onActivate() {
      loadCharts();
    },

    render(data) {
      const stats = data.stats || {};
      const soc = data.soc || {};
      const totalCalls = (stats.activePrivateCalls ?? 0) + (stats.activeGroupCalls ?? 0);

      const fcmPill = document.getElementById("fcmPill");
      if (fcmPill) {
        fcmPill.innerHTML = data.firebaseInitialized
          ? `<span class="dot"></span>FCM រួចរាល់`
          : `<span class="dot"></span>FCM មិនដំណើរការ`;
        fcmPill.className = "pill " + (data.firebaseInitialized ? "ok" : "warn");
      }
      const uptimePill = document.getElementById("uptimePill");
      if (uptimePill) {
        uptimePill.textContent = `ពេលវេលាដំណើរការ: ${formatUptime(data.uptimeSeconds)}`;
      }

      document.getElementById("kpiTotalUsers").textContent = (stats.totalUsers ?? 0).toLocaleString();
      document.getElementById("kpiOnlineFoot").textContent = `${(stats.onlineUsers ?? 0).toLocaleString()} កំពុងអនឡាញ`;
      document.getElementById("kpiActiveCalls").textContent = totalCalls;
      document.getElementById("kpiCallsFoot").textContent =
        `${stats.activePrivateCalls ?? 0} ផ្ទាល់ខ្លួន · ${stats.activeGroupCalls ?? 0} ក្រុម`;
      document.getElementById("kpiLiveLocations").textContent = stats.activeLiveLocations ?? 0;
      document.getElementById("kpiMessages").textContent = (stats.totalMessages ?? 0).toLocaleString();
      document.getElementById("kpiConvsFoot").textContent = `${(stats.totalConversations ?? 0).toLocaleString()} ការសន្ទនា`;
      document.getElementById("kpiSocAlerts").textContent = soc.events24h ?? 0;
      document.getElementById("kpiSocFoot").textContent = `${soc.highCriticalAlerts24h ?? 0} គ្រោះថ្នាក់/ខ្ពស់`;
      document.getElementById("kpiBlockedIps").textContent = soc.activeBlockedIpsCount ?? 0;

      renderTable(
        "overviewAlertsTable",
        ["កម្រិត", "ព្រឹត្តិការណ៍", "IP", "ពេលវេលា"],
        (soc.recentEvents || []).slice(0, 6).map((e) => [
          severityPill(e.severity),
          `<code>${escapeHtml(e.eventType)}</code>`,
          e.ipAddress ? `<code>${escapeHtml(e.ipAddress)}</code>` : "—",
          formatTime(e.createdAt)
        ]),
        "គ្មានការព្រមានសន្តិសុខត្រូវបានកត់ត្រាទេ"
      );

      const livePreview = [
        ...(data.activeCalls || []).map((c) => [
          `<span class="pill accent">ការហៅ ${escapeHtml(c.kind)}</span>`,
          `${escapeHtml(c.caller)} → ${escapeHtml(c.target)}`,
          `<span class="pill ${c.status === "ACTIVE" ? "ok" : "warn"}">${escapeHtml(c.status)}</span>`
        ]),
        ...(data.onlineUsers || []).slice(0, 5).map((u) => [
          `<span class="pill ok"><span class="dot"></span>អនឡាញ</span>`,
          escapeHtml(u.username),
          escapeHtml(u.email)
        ])
      ];
      renderTable(
        "overviewLiveTable",
        ["សកម្មភាព", "ព័ត៌មានលម្អិត", "ស្ថានភាព"],
        livePreview,
        "គ្មានការហៅសកម្ម ឬអ្នកអនឡាញនៅពេលនេះទេ"
      );
    }
  };
}
