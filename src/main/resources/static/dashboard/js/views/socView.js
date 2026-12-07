import { escapeHtml, formatTime, severityPill } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * SOC & Security tab view with severity filtering and live search (SRP / LSP).
 */
export function createSocView() {
  let selectedSeverity = "ALL";
  let lastData = null;

  function renderEvents() {
    const events = lastData?.soc?.recentEvents || [];
    const q = (document.getElementById("socSearchInput")?.value || "").trim().toLowerCase();

    const filtered = events.filter((e) => {
      if (selectedSeverity !== "ALL" && e.severity !== selectedSeverity) return false;
      if (q) {
        const hay = `${e.eventType} ${e.ipAddress} ${e.email} ${e.path} ${e.details}`.toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    const countPill = document.getElementById("socEventCountPill");
    if (countPill) countPill.textContent = `${filtered.length} events`;

    renderTable(
      "socEventsTable",
      ["Time", "Severity", "Event", "IP", "Email", "Details", "Action"],
      filtered.map((e) => [
        formatTime(e.createdAt),
        severityPill(e.severity),
        `<code>${escapeHtml(e.eventType)}</code>`,
        e.ipAddress ? `<code>${escapeHtml(e.ipAddress)}</code>` : "—",
        escapeHtml(e.email || "—"),
        `<div class="details-cell" title="${escapeHtml(e.details)}">${escapeHtml(e.details || e.path || "—")}</div>`,
        e.ipAddress
          ? `<button class="btn btn-sm btn-danger" data-action="ban-ip" data-ip="${escapeHtml(e.ipAddress)}">Ban</button>`
          : "—"
      ]),
      "No matching security events"
    );
  }

  return {
    id: "soc",
    title: "SOC & Security",

    mount() {
      document.querySelectorAll("#severityChips .chip").forEach((chip) => {
        chip.addEventListener("click", () => {
          selectedSeverity = chip.dataset.sev;
          document.querySelectorAll("#severityChips .chip").forEach((c) => c.classList.toggle("active", c === chip));
          renderEvents();
        });
      });
      document.getElementById("socSearchInput")?.addEventListener("input", renderEvents);
    },

    render(data) {
      lastData = data;
      const soc = data.soc || {};
      const alertsCount = soc.highCriticalAlerts24h ?? 0;

      const posture = document.getElementById("postureBanner");
      posture.className = "posture-banner " + (alertsCount > 0 ? "alert" : "safe");
      document.getElementById("postureTitle").textContent = alertsCount > 0
        ? `Elevated Activity: ${alertsCount} High/Critical Alert(s) in 24h`
        : "Security Posture: Healthy & Protected";
      document.getElementById("postureDesc").textContent =
        `${soc.activeBlockedIpsCount ?? 0} IP(s) actively blocked · Disposable email blocker ${soc.disposableEmailBlockingEnabled ? "ON" : "OFF"}`;

      renderTable(
        "blockedIpsTable",
        ["IP", "Reason", "Expires", "Action"],
        (soc.blockedIps || []).map((b) => [
          `<code>${escapeHtml(b.ipAddress)}</code>`,
          `<div class="details-cell" style="max-width:200px" title="${escapeHtml(b.reason)}">${escapeHtml(b.reason)}</div>`,
          b.expiresAt ? formatTime(b.expiresAt) : `<span class="pill danger">PERMANENT</span>`,
          `<button class="btn btn-sm" data-action="unban-ip" data-ip="${escapeHtml(b.ipAddress)}">Unban</button>`
        ]),
        "No IPs currently blocked"
      );

      renderTable(
        "topOffendersTable",
        ["IP", "Events (24h)", "Status", "Action"],
        (soc.topOffendingIps || []).map((o) => [
          `<code>${escapeHtml(o.ipAddress)}</code>`,
          `<strong>${escapeHtml(o.eventCount24h)}</strong>`,
          o.blocked ? `<span class="pill danger">BANNED</span>` : `<span class="pill warn">WATCH</span>`,
          o.blocked
            ? `<button class="btn btn-sm" data-action="unban-ip" data-ip="${escapeHtml(o.ipAddress)}">Unban</button>`
            : `<button class="btn btn-sm btn-danger" data-action="ban-ip" data-ip="${escapeHtml(o.ipAddress)}">Ban</button>`
        ]),
        "No suspicious IPs in last 24h"
      );

      renderEvents();
    }
  };
}
