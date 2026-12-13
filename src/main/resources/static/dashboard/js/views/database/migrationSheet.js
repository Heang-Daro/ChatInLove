import { escapeHtml } from "../../core/formatters.js";

const CHECK_ICON_SVG =
  `<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">` +
  `<polyline points="20 6 9 17 4 12"/></svg>`;

/**
 * Flyway Migration Version Picker sheet & controls (SRP).
 */
export function createMigrationSheetController({ onSelectMigration }) {
  function renderOptions(migrations, selectedMigration) {
    const listEl = document.getElementById("dbMigrationOptionList");
    if (!listEl) return;

    const q = (document.getElementById("dbMigrationSearchInput")?.value || "").trim().toLowerCase();
    const items = [];

    if (!q || "គ្រប់កំណែ migration ទាំងអស់".includes(q) || "all".includes(q)) {
      const isAll = selectedMigration === "ALL";
      items.push(
        `<button type="button" class="mig-option ${isAll ? "active" : ""}" role="option" aria-selected="${isAll}" data-mig-option="ALL">` +
          `<span class="mig-option-left">` +
            `<span class="mig-option-ver">ALL</span>` +
            `<span class="mig-option-text"><span class="mig-option-desc">គ្រប់កំណែ Migration ទាំងអស់</span></span>` +
          `</span>` +
          `<span class="mig-option-meta">` +
            `<span class="mig-option-tbl">${migrations.length} កំណែ</span>` +
            `<span class="mig-option-check">${CHECK_ICON_SVG}</span>` +
          `</span>` +
        `</button>`
      );
    }

    for (const m of migrations) {
      const ver = String(m.version || "");
      const desc = String(m.description || "");
      if (q && !ver.toLowerCase().includes(q) && !desc.toLowerCase().includes(q)) {
        continue;
      }
      const active = selectedMigration === m.version;
      const countLabel = m.allTablesAffected ? "គ្រប់តារាង" : `${(m.affectedTables || []).length} តារាង`;
      items.push(
        `<button type="button" class="mig-option ${active ? "active" : ""}" role="option" aria-selected="${active}" data-mig-option="${escapeHtml(ver)}">` +
          `<span class="mig-option-left">` +
            `<span class="mig-option-ver">${escapeHtml(ver)}</span>` +
            `<span class="mig-option-text"><span class="mig-option-desc">${escapeHtml(desc)}</span></span>` +
          `</span>` +
          `<span class="mig-option-meta">` +
            `<span class="mig-option-tbl">${escapeHtml(countLabel)}</span>` +
            `<span class="mig-option-check">${CHECK_ICON_SVG}</span>` +
          `</span>` +
        `</button>`
      );
    }

    listEl.innerHTML = items.length > 0
      ? items.join("")
      : `<div class="empty-state">មិនរកឃើញកំណែ Migration ដែលត្រូវនឹង "${escapeHtml(q)}"</div>`;
  }

  function renderControls(migrations, selectedMigration) {
    const badgeEl = document.getElementById("dbMigrationPickerBadge");
    const labelEl = document.getElementById("dbMigrationPickerLabel");
    const sheetCountEl = document.getElementById("dbMigrationSheetCount");
    const noticeEl = document.getElementById("dbFilterNotice");
    const tabCount = document.getElementById("dbMigTabCount");

    if (tabCount) tabCount.textContent = String(migrations.length);
    if (sheetCountEl) sheetCountEl.textContent = String(migrations.length);

    if (selectedMigration === "ALL") {
      if (badgeEl) badgeEl.textContent = "ALL";
      if (labelEl) labelEl.textContent = `គ្រប់កំណែ Migration (${migrations.length})`;
    } else {
      const mig = migrations.find((m) => m.version === selectedMigration);
      if (badgeEl) badgeEl.textContent = selectedMigration;
      if (labelEl) labelEl.textContent = mig?.description || selectedMigration;
    }

    renderOptions(migrations, selectedMigration);

    if (noticeEl) {
      if (selectedMigration === "ALL") {
        noticeEl.classList.add("hidden");
      } else {
        const mig = migrations.find((m) => m.version === selectedMigration);
        noticeEl.innerHTML =
          `<span title="${escapeHtml(mig?.description || "")}">តម្រង: ${escapeHtml(selectedMigration)}</span>` +
          `<button class="btn btn-ghost btn-sm db-filter-clear-btn" type="button" data-db-action="filter-mig" data-version="ALL">✕</button>`;
        noticeEl.classList.remove("hidden");
      }
    }
  }

  function open(migrations, selectedMigration) {
    const backdrop = document.getElementById("dbMigrationSheetBackdrop");
    const triggerBtn = document.getElementById("dbMigrationPickerBtn");
    const searchEl = document.getElementById("dbMigrationSearchInput");
    if (!backdrop) return;

    if (searchEl) searchEl.value = "";
    renderOptions(migrations, selectedMigration);
    backdrop.classList.remove("hidden");
    triggerBtn?.setAttribute("aria-expanded", "true");
    if (searchEl && window.innerWidth >= 768) {
      searchEl.focus();
    }
  }

  function close() {
    document.getElementById("dbMigrationSheetBackdrop")?.classList.add("hidden");
    document.getElementById("dbMigrationPickerBtn")?.setAttribute("aria-expanded", "false");
  }

  function bindEvents({ getMigrations, getSelectedMigration }) {
    document.getElementById("dbMigrationPickerBtn")?.addEventListener("click", () => {
      open(getMigrations(), getSelectedMigration());
    });
    document.getElementById("dbMigrationSheetCloseBtn")?.addEventListener("click", close);
    document.getElementById("dbMigrationSheetBackdrop")?.addEventListener("click", (e) => {
      if (e.target.id === "dbMigrationSheetBackdrop") close();
    });
    document.getElementById("dbMigrationSearchInput")?.addEventListener("input", () => {
      renderOptions(getMigrations(), getSelectedMigration());
    });
    document.getElementById("dbMigrationOptionList")?.addEventListener("click", async (e) => {
      const opt = e.target.closest("[data-mig-option]");
      if (!opt) return;
      await onSelectMigration(opt.dataset.migOption);
    });
  }

  return { renderControls, open, close, bindEvents };
}
