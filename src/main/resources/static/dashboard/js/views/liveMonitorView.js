import { escapeHtml, formatTime, initials } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * Live Monitor tab view: WebSocket presence, active calls, and live GPS locations (SRP / LSP).
 */
export function createLiveMonitorView() {
  return {
    id: "live",
    title: "Live Monitor",

    mount() {},

    render(data) {
      const online = data.onlineUsers || [];
      const calls = data.activeCalls || [];
      const locs = data.activeLiveLocations || [];

      document.getElementById("liveOnlinePill").textContent = `${online.length} online`;
      document.getElementById("liveCallsPill").textContent = `${calls.length} calls`;
      document.getElementById("liveLocPill").textContent = `${locs.length} active`;

      renderTable(
        "onlineUsersTable",
        ["User", "Status"],
        online.map((u) => [
          `<div class="user-cell"><span class="avatar avatar-sm">${escapeHtml(initials(u.username))}</span><div><div style="font-weight:600">${escapeHtml(u.username)}</div><div class="user-cell-sub">${escapeHtml(u.email)}</div></div></div>`,
          `<span class="pill ok"><span class="dot pulse"></span>ONLINE</span>`
        ]),
        "No users currently connected via WebSocket"
      );

      renderTable(
        "activeCallsTable",
        ["Kind", "Media", "Status", "Caller → Target", "Started"],
        calls.map((c) => [
          escapeHtml(c.kind),
          `<span class="pill accent">${escapeHtml(c.callType)}</span>`,
          `<span class="pill ${c.status === "ACTIVE" ? "ok" : "warn"}">${escapeHtml(c.status)}</span>`,
          `${escapeHtml(c.caller)} → ${escapeHtml(c.target)}`,
          formatTime(c.createdAt)
        ]),
        "No active or ringing calls"
      );

      renderTable(
        "liveLocationsTable",
        ["User", "Coordinates", "Label", "Expires", "Map"],
        locs.map((l) => [
          `<span style="font-weight:600">${escapeHtml(l.username)}</span>`,
          `<code>${Number(l.latitude).toFixed(5)}, ${Number(l.longitude).toFixed(5)}</code>`,
          escapeHtml(l.label || "—"),
          formatTime(l.expiresAt),
          `<a class="btn btn-sm" target="_blank" rel="noopener noreferrer" href="https://www.google.com/maps?q=${encodeURIComponent(l.latitude)},${encodeURIComponent(l.longitude)}">Map ↗</a>`
        ]),
        "No active live location sharing sessions"
      );
    }
  };
}
