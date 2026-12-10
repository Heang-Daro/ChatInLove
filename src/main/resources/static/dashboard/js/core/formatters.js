/**
 * Pure formatting and HTML-escaping helpers in Khmer & English (SRP).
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
  if (isNaN(d.getTime())) return escapeHtml(iso);
  return d.toLocaleString("km-KH", {
    year: "numeric",
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit"
  });
}

export function formatClockTime(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  if (isNaN(d.getTime())) return escapeHtml(iso);
  return d.toLocaleTimeString("km-KH", { hour: "numeric", minute: "2-digit" });
}

export function formatUptime(sec) {
  if (sec == null) return "--";
  const d = Math.floor(sec / 86400);
  const h = Math.floor((sec % 86400) / 3600);
  const m = Math.floor((sec % 3600) / 60);
  return d > 0 ? `${d}ថ្ងៃ ${h}ម៉ោង ${m}នាទី` : `${h}ម៉ោង ${m}នាទី`;
}

export function severityPill(sev) {
  let label = "ទាប";
  let cls = "ok";

  if (sev === "CRITICAL") {
    label = "គ្រោះថ្នាក់ខ្លាំង";
    cls = "danger";
  } else if (sev === "HIGH") {
    label = "ខ្ពស់";
    cls = "danger";
  } else if (sev === "MEDIUM") {
    label = "មធ្យម";
    cls = "warn";
  }

  return `<span class="pill ${cls}">${escapeHtml(label)}</span>`;
}
