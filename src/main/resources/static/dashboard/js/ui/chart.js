import { escapeHtml } from "../core/formatters.js";

/**
 * Responsive, Dependency-Free SVG Chart Component (SRP / OCP).
 * Renders statistical trends (Line / Area / Bar) with Khmer captions.
 */
export function renderTrendChart(containerId, trends, { title = "ស្ថិតិនិន្នាការប្រព័ន្ធ", height = 220 } = {}) {
  const container = document.getElementById(containerId);
  if (!container) return;

  if (!trends || trends.length === 0) {
    container.innerHTML = `<div class="empty-state">គ្មានទិន្នន័យស្ថិតិ</div>`;
    return;
  }

  const svgWidth = 600;
  const svgHeight = height;
  const padding = { top: 30, right: 20, bottom: 40, left: 45 };

  const chartW = svgWidth - padding.left - padding.right;
  const chartH = svgHeight - padding.top - padding.bottom;

  const maxUsers = Math.max(...trends.map((t) => t.users || 0), 10);
  const maxMessages = Math.max(...trends.map((t) => t.messages || 0), 10);
  const maxSoc = Math.max(...trends.map((t) => t.socEvents || 0), 5);
  const maxY = Math.max(maxUsers, maxMessages, maxSoc);

  // Compute points for SVG paths
  const pointsUsers = trends.map((t, idx) => {
    const x = padding.left + (idx / (trends.length - 1 || 1)) * chartW;
    const y = padding.top + chartH - ((t.users || 0) / maxY) * chartH;
    return { x, y, label: t.date, val: t.users || 0 };
  });

  const pointsMsgs = trends.map((t, idx) => {
    const x = padding.left + (idx / (trends.length - 1 || 1)) * chartW;
    const y = padding.top + chartH - ((t.messages || 0) / maxY) * chartH;
    return { x, y, label: t.date, val: t.messages || 0 };
  });

  const pointsSoc = trends.map((t, idx) => {
    const x = padding.left + (idx / (trends.length - 1 || 1)) * chartW;
    const y = padding.top + chartH - ((t.socEvents || 0) / maxY) * chartH;
    return { x, y, label: t.date, val: t.socEvents || 0 };
  });

  const pathUsersStr = pointsUsers.map((p, i) => `${i === 0 ? "M" : "L"} ${p.x} ${p.y}`).join(" ");
  const areaUsersStr = `${pathUsersStr} L ${pointsUsers[pointsUsers.length - 1].x} ${padding.top + chartH} L ${padding.left} ${padding.top + chartH} Z`;

  const pathMsgsStr = pointsMsgs.map((p, i) => `${i === 0 ? "M" : "L"} ${p.x} ${p.y}`).join(" ");
  const pathSocStr = pointsSoc.map((p, i) => `${i === 0 ? "M" : "L"} ${p.x} ${p.y}`).join(" ");

  // Y-axis grid lines (4 lines)
  const gridLines = [0, 0.33, 0.66, 1].map((pct) => {
    const y = padding.top + chartH * (1 - pct);
    const val = Math.round(maxY * pct);
    return `
      <line x1="${padding.left}" y1="${y}" x2="${svgWidth - padding.right}" y2="${y}" stroke="var(--border)" stroke-dasharray="3,3" />
      <text x="${padding.left - 8}" y="${y + 4}" text-anchor="end" fill="var(--muted)" font-size="10.5">${val}</text>
    `;
  }).join("");

  // X-axis labels
  const xLabels = pointsUsers.map((p) => `
    <text x="${p.x}" y="${padding.top + chartH + 20}" text-anchor="middle" fill="var(--muted)" font-size="11">${escapeHtml(p.label)}</text>
  `).join("");

  // Data dots
  const dotsUsers = pointsUsers.map((p) => `
    <circle cx="${p.x}" cy="${p.y}" r="4" fill="var(--primary)" stroke="var(--surface)" stroke-width="2">
      <title>${escapeHtml(p.label)}: ${p.val} អ្នកប្រើប្រាស់</title>
    </circle>
  `).join("");

  const dotsMsgs = pointsMsgs.map((p) => `
    <circle cx="${p.x}" cy="${p.y}" r="3.5" fill="var(--success)" stroke="var(--surface)" stroke-width="2">
      <title>${escapeHtml(p.label)}: ${p.val} សារ</title>
    </circle>
  `).join("");

  const dotsSoc = pointsSoc.map((p) => `
    <circle cx="${p.x}" cy="${p.y}" r="3" fill="var(--danger)" stroke="var(--surface)" stroke-width="1.8">
      <title>${escapeHtml(p.label)}: ${p.val} ព្រឹត្តិការណ៍ SOC</title>
    </circle>
  `).join("");

  container.innerHTML = `
    <div class="chart-box">
      <div class="chart-header">
        <h4 class="chart-title">${escapeHtml(title)}</h4>
        <div class="chart-legend">
          <span class="legend-item"><span class="legend-dot" style="background:var(--primary)"></span>អ្នកប្រើប្រាស់ (Users)</span>
          <span class="legend-item"><span class="legend-dot" style="background:var(--success)"></span>សារប្រព័ន្ធ (Messages)</span>
          <span class="legend-item"><span class="legend-dot" style="background:var(--danger)"></span>ព្រឹត្តិការណ៍ SOC</span>
        </div>
      </div>
      <div class="chart-svg-wrap">
        <svg viewBox="0 0 ${svgWidth} ${svgHeight}" preserveAspectRatio="xMidYMid meet" class="chart-svg">
          <defs>
            <linearGradient id="userGradient" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stop-color="var(--primary)" stop-opacity="0.32" />
              <stop offset="100%" stop-color="var(--primary)" stop-opacity="0.0" />
            </linearGradient>
          </defs>

          <!-- Grid Lines & Axis -->
          <g class="grid">${gridLines}</g>
          <g class="x-axis">${xLabels}</g>

          <!-- Area Fill -->
          <path d="${areaUsersStr}" fill="url(#userGradient)" />

          <!-- Paths -->
          <path d="${pathUsersStr}" fill="none" stroke="var(--primary)" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round" />
          <path d="${pathMsgsStr}" fill="none" stroke="var(--success)" stroke-width="2" stroke-dasharray="4,2" stroke-linecap="round" stroke-linejoin="round" />
          <path d="${pathSocStr}" fill="none" stroke="var(--danger)" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" opacity="0.88" />

          <!-- Dots -->
          <g class="dots">${dotsUsers}${dotsMsgs}${dotsSoc}</g>
        </svg>
      </div>
    </div>
  `;
}
