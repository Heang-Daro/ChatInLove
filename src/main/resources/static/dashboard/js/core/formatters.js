/**
 * Pure formatting and HTML-escaping helpers (SRP).
 */
export function escapeHtml(val) {
  if (val === null || val === undefined) return "";
  return String(val)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

export function initials(name) {
  const s = (name || "?").trim();
  const parts = s.split(/\s+/);
  return ((parts[0]?.[0] || "") + (parts[1]?.[0] || parts[0]?.[1] || "")).toUpperCase() || "?";
}

export function formatTime(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  return isNaN(d.getTime()) ? escapeHtml(iso) : d.toLocaleString();
}

export function formatClockTime(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  return isNaN(d.getTime())
    ? escapeHtml(iso)
    : d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
}

export function formatUptime(sec) {
  if (sec == null) return "--";
  const d = Math.floor(sec / 86400);
  const h = Math.floor((sec % 86400) / 3600);
  const m = Math.floor((sec % 3600) / 60);
  return d > 0 ? `${d}d ${h}h ${m}m` : `${h}h ${m}m`;
}

export function severityPill(sev) {
  const cls = (sev === "CRITICAL" || sev === "HIGH")
    ? "danger"
    : (sev === "MEDIUM" ? "warn" : "ok");
  return `<span class="pill ${cls}">${escapeHtml(sev)}</span>`;
}
