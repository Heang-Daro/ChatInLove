import { escapeHtml } from "../../core/formatters.js";

/**
 * Slide-over Row Inspector Drawer with JSON/field copy support (SRP).
 */
export function createRowDrawerController({ toast }) {
  let inspectedRow = null;
  let inspectedColumns = [];

  function formatPrettyValue(val) {
    if (val === null || val === undefined) return "NULL";
    if (typeof val === "object") return JSON.stringify(val, null, 2);
    const str = String(val);
    const trimmed = str.trim();
    if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
      try {
        return JSON.stringify(JSON.parse(trimmed), null, 2);
      } catch (_) {
        return str;
      }
    }
    return str;
  }

  function open({ tableName, absoluteRowNumber, columns, row }) {
    if (!row) return;
    inspectedRow = row;
    inspectedColumns = columns || [];

    const backdrop = document.getElementById("dbRowDrawerBackdrop");
    const titleEl = document.getElementById("dbRowDrawerTitle");
    const subEl = document.getElementById("dbRowDrawerSub");
    const bodyEl = document.getElementById("dbRowDrawerBody");

    if (titleEl) titleEl.textContent = `${tableName} · ជួរដេកទី #${absoluteRowNumber}`;
    if (subEl) subEl.textContent = `មាន ${inspectedColumns.length} កូឡោន — ចុចលើតម្លៃដើម្បីចម្លង (Copy)`;
    if (bodyEl) {
      bodyEl.innerHTML = inspectedColumns.map((col, idx) => {
        const formatted = formatPrettyValue(row[col.name]);
        return (
          `<div class="drawer-field">` +
            `<div class="drawer-field-head">` +
              `<div class="status-group" style="gap:6px">` +
                `${col.primaryKey ? `<span class="db-col-pk">PK</span>` : ""}` +
                `<span class="drawer-field-name">${escapeHtml(col.name)}</span>` +
                `<span class="db-col-type">${escapeHtml(col.type)}</span>` +
              `</div>` +
              `<button class="btn btn-sm btn-ghost" data-db-copy-col="${idx}">ចម្លង</button>` +
            `</div>` +
            `<pre class="drawer-field-val">${escapeHtml(formatted)}</pre>` +
          `</div>`
        );
      }).join("");
    }
    backdrop?.classList.remove("hidden");
  }

  function close() {
    document.getElementById("dbRowDrawerBackdrop")?.classList.add("hidden");
    inspectedRow = null;
    inspectedColumns = [];
  }

  async function copyColumn(colIndex) {
    if (!inspectedRow) return;
    const col = inspectedColumns[colIndex];
    if (!col) return;
    await navigator.clipboard?.writeText(formatPrettyValue(inspectedRow[col.name]));
    toast.show(`បានចម្លង ${col.name}`, "ok");
  }

  function bindEvents() {
    document.getElementById("dbCloseDrawerBtn")?.addEventListener("click", close);
    document.getElementById("dbRowDrawerBackdrop")?.addEventListener("click", (e) => {
      if (e.target.id === "dbRowDrawerBackdrop") close();
    });
    document.getElementById("dbCopyRowJsonBtn")?.addEventListener("click", async () => {
      if (!inspectedRow) return;
      await navigator.clipboard?.writeText(JSON.stringify(inspectedRow, null, 2));
      toast.show("បានចម្លង JSON ពេញលេញ", "ok");
    });
  }

  return { open, close, copyColumn, bindEvents };
}
