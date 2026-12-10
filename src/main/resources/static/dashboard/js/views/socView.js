import { escapeHtml, formatTime, severityPill } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * SOC & Security tab view with Khmer terminology (SRP / LSP).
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
    if (countPill) countPill.textContent = `${filtered.length} ព្រឹត្តិការណ៍`;

    renderTable(
      "socEventsTable",
      ["ពេលវេលា", "កម្រិត", "ព្រឹត្តិការណ៍", "IP", "អ៊ីមែល", "ព័ត៌មានលម្អិត", "សកម្មភាព"],
      filtered.map((e) => [
        formatTime(e.createdAt),
        severityPill(e.severity),
        `<code>${escapeHtml(e.eventType)}</code>`,
        e.ipAddress ? `<code>${escapeHtml(e.ipAddress)}</code>` : "—",
        escapeHtml(e.email || "—"),
        `<div class="details-cell" title="${escapeHtml(e.details)}">${escapeHtml(e.details || e.path || "—")}</div>`,
        e.ipAddress
          ? `<button class="btn btn-sm btn-danger" data-action="ban-ip" data-ip="${escapeHtml(e.ipAddress)}">បិទ IP</button>`
          : "—"
      ]),
      "មិនរកឃើញព្រឹត្តិការណ៍សន្តិសុខដែលត្រូវគ្នានោះទេ"
    );
  }

  return {
    id: "soc",
    title: "សន្តិសុខ SOC",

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
      if (posture) {
        posture.className = "posture-banner " + (alertsCount > 0 ? "alert" : "safe");
      }
      const postureTitle = document.getElementById("postureTitle");
      if (postureTitle) {
        postureTitle.textContent = alertsCount > 0
          ? `ការព្រមានសកម្ម៖ មានការព្រមានកម្រិតខ្ពស់/គ្រោះថ្នាក់ចំនួន ${alertsCount} ក្នុង ២៤ម៉ោង`
          : "ស្ថានភាពសន្តិសុខ៖ ប្រព័ន្ធមានសុវត្ថិភាព & ត្រូវបានការពារ";
      }
      const postureDesc = document.getElementById("postureDesc");
      if (postureDesc) {
        postureDesc.textContent =
          `មាន ${soc.activeBlockedIpsCount ?? 0} IP ត្រូវបានបិទ · ការបិទអ៊ីមែលក្លែងក្លាយ (Disposable Email Blocker): ${soc.disposableEmailBlockingEnabled ? "បើក" : "បិទ"}`;
      }

      renderTable(
        "blockedIpsTable",
        ["IP", "មូលហេតុ", "ផុតកំណត់", "សកម្មភាព"],
        (soc.blockedIps || []).map((b) => [
          `<code>${escapeHtml(b.ipAddress)}</code>`,
          `<div class="details-cell details-cell-compact" title="${escapeHtml(b.reason)}">${escapeHtml(b.reason)}</div>`,
          b.expiresAt ? formatTime(b.expiresAt) : `<span class="pill danger">អចិន្ត្រៃយ៍</span>`,
          `<button class="btn btn-sm" data-action="unban-ip" data-ip="${escapeHtml(b.ipAddress)}">ដកបម្រាម</button>`
        ]),
        "គ្មានអាសយដ្ឋាន IP ត្រូវបិទនៅពេលនេះទេ"
      );

      renderTable(
        "topOffendersTable",
        ["IP", "ព្រឹត្តិការណ៍ (២៤ម៉ោង)", "ស្ថានភាព", "សកម្មភាព"],
        (soc.topOffendingIps || []).map((o) => [
          `<code>${escapeHtml(o.ipAddress)}</code>`,
          `<strong>${escapeHtml(o.eventCount24h)}</strong>`,
          o.blocked ? `<span class="pill danger">បានបិទ</span>` : `<span class="pill warn">តាមដាន</span>`,
          o.blocked
            ? `<button class="btn btn-sm" data-action="unban-ip" data-ip="${escapeHtml(o.ipAddress)}">ដកបម្រាម</button>`
            : `<button class="btn btn-sm btn-danger" data-action="ban-ip" data-ip="${escapeHtml(o.ipAddress)}">បិទ IP</button>`
        ]),
        "គ្មាន IP សង្ស័យក្នុងរយៈពេល ២៤ ម៉ោងចុងក្រោយទេ"
      );

      renderEvents();
    }
  };
}
