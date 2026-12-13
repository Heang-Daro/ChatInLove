import { escapeHtml, formatTime, initials } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * Live Monitor tab view in Khmer: WebSocket presence, active calls, and live GPS locations (SRP / LSP).
 */
export function createLiveMonitorView() {
  return {
    id: "live",
    title: "តាមដានផ្ទាល់",

    mount() {},

    render(data) {
      const online = data.onlineUsers || [];
      const calls = data.activeCalls || [];
      const locs = data.activeLiveLocations || [];

      document.getElementById("liveOnlinePill").textContent = `${online.length} អនឡាញ`;
      document.getElementById("liveCallsPill").textContent = `${calls.length} ការហៅ`;
      document.getElementById("liveLocPill").textContent = `${locs.length} ទីតាំងសកម្ម`;

      renderTable(
        "onlineUsersTable",
        ["អ្នកប្រើប្រាស់", "ស្ថានភាព"],
        online.map((u) => [
          `<div class="user-cell"><span class="avatar avatar-sm">${escapeHtml(initials(u.username))}</span><div><div class="user-cell-name">${escapeHtml(u.username)}</div><div class="user-cell-sub">${escapeHtml(u.email)}</div></div></div>`,
          `<span class="pill ok"><span class="dot pulse"></span>អនឡាញ</span>`
        ]),
        "គ្មានអ្នកប្រើប្រាស់កំពុងតភ្ជាប់តាម WebSocket ទេ"
      );

      renderTable(
        "activeCallsTable",
        ["ប្រភេទ", "មេឌៀ", "ស្ថានភាព", "អ្នកហៅ → គោលដៅ", "ចាប់ផ្តើម"],
        calls.map((c) => [
          escapeHtml(c.kind),
          `<span class="pill accent">${escapeHtml(c.callType)}</span>`,
          `<span class="pill ${c.status === "ACTIVE" ? "ok" : "warn"}">${escapeHtml(c.status)}</span>`,
          `${escapeHtml(c.caller)} → ${escapeHtml(c.target)}`,
          formatTime(c.createdAt)
        ]),
        "គ្មានការហៅសកម្ម ឬកំពុងរោទិ៍ទេ"
      );

      renderTable(
        "liveLocationsTable",
        ["អ្នកប្រើប្រាស់", "កូអរដោនេ GPS", "ចំណងជើង", "ផុតកំណត់", "ផែនទី"],
        locs.map((l) => {
          const lat = Number(l.latitude);
          const lng = Number(l.longitude);
          const hasCoords = Number.isFinite(lat) && Number.isFinite(lng);
          return [
            `<span class="user-cell-name">${escapeHtml(l.username)}</span>`,
            hasCoords ? `<code>${lat.toFixed(5)}, ${lng.toFixed(5)}</code>` : "—",
            escapeHtml(l.label || "—"),
            formatTime(l.expiresAt),
            hasCoords
              ? `<a class="btn btn-sm" target="_blank" rel="noopener noreferrer" href="https://www.google.com/maps?q=${encodeURIComponent(lat)},${encodeURIComponent(lng)}">ផែនទី ↗</a>`
              : "—"
          ];
        }),
        "គ្មានការចែករំលែកទីតាំង GPS សកម្មនៅពេលនេះទេ"
      );
    }
  };
}
