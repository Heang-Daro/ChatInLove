import { escapeHtml } from "../../core/formatters.js";
import { renderTable } from "../../ui/table.js";

function formatGridCell(col, val) {
  if (val === null || val === undefined) {
    return `<span class="null-val">NULL</span>`;
  }
  if (typeof val === "boolean") {
    return `<span class="${val ? "db-bool-true" : "db-bool-false"}">${val}</span>`;
  }
  const str = typeof val === "object" ? JSON.stringify(val) : String(val);
  if (str === "***REDACTED***" || col.sensitive) {
    return `<span class="redacted-val">${escapeHtml(str)}</span>`;
  }
  const lowerType = (col.type || "").toLowerCase();
  if (lowerType.includes("json") && (str.startsWith("{") || str.startsWith("["))) {
    const preview = str.length > 42 ? str.slice(0, 42) + "…" : str;
    return `<span class="db-json-pill" title="${escapeHtml(str)}">${escapeHtml(preview)}</span>`;
  }
  const preview = str.length > 64 ? str.slice(0, 64) + "…" : str;
  return `<span title="${escapeHtml(str)}">${escapeHtml(preview)}</span>`;
}

/**
 * Renders the Database Studio spreadsheet grid, schema definition table,
 * and pagination bar (SRP).
 */
export function renderDatabaseSpreadsheet({
  selectedTable,
  lastTableData,
  inspectorMode,
  loadedRows,
  loadedStartPage,
  currentPage,
  pageSize,
  rowSearch,
  isLoadingTable,
  isLoadingMore
}) {
  const container = document.getElementById("dbInspectorTable");
  const countPill = document.getElementById("dbInspectorCountPill");
  const sortHint = document.getElementById("dbSortHint");
  const pageInfo = document.getElementById("dbPageInfo");
  const firstBtn = document.getElementById("dbFirstPageBtn");
  const prevBtn = document.getElementById("dbPrevPageBtn");
  const nextBtn = document.getElementById("dbNextPageBtn");
  const lastBtn = document.getElementById("dbLastPageBtn");
  const paginationBar = document.getElementById("dbPaginationBar");

  document.getElementById("dbModeRowsBtn")?.classList.toggle("active", inspectorMode === "rows");
  document.getElementById("dbModeSchemaBtn")?.classList.toggle("active", inspectorMode === "schema");

  if (!container) return;
  if (!selectedTable || !lastTableData) {
    container.innerHTML = `<div class="empty-state">សូមជ្រើសរើសតារាងពីផ្ទាំងខាងឆ្វេងដើម្បីពិនិត្យមើលទិន្នន័យ។</div>`;
    return;
  }

  const totalRows = lastTableData.totalElements ?? lastTableData.totalRows ?? 0;
  const columns = lastTableData.columns || [];
  if (countPill) countPill.textContent = `${Number(totalRows).toLocaleString()} ជួរ · ${columns.length} កូឡោន`;

  if (sortHint) {
    sortHint.textContent = lastTableData.sortBy
      ? `តម្រៀបតាម ${lastTableData.sortBy} (${(lastTableData.sortDir || "desc").toUpperCase()}) · ចុចលើជួរដេកដើម្បីមើលលម្អិត`
      : "ចុចលើក្បាលកូឡោនដើម្បីតម្រៀប · ចុចលើជួរដេកដើម្បីមើលលម្អិត";
  }

  if (inspectorMode === "schema") {
    paginationBar?.classList.add("hidden");
    renderTable(
      "dbInspectorTable",
      ["#", "ឈ្មោះកូឡោន", "ប្រភេទទិន្នន័យ", "Key", "អាច Null", "តម្លៃដើម", "សន្តិសុខ"],
      columns.map((c, idx) => [
        String(idx + 1),
        `<code>${escapeHtml(c.name)}</code>`,
        `<code>${escapeHtml(c.type)}</code>`,
        c.primaryKey ? `<span class="db-col-pk">PK</span>` : "—",
        c.nullable ? `<span class="pill">NULL</span>` : `<span class="pill warn">NOT NULL</span>`,
        c.defaultValue ? `<code>${escapeHtml(c.defaultValue)}</code>` : "—",
        c.sensitive ? `<span class="pill danger">លាក់ទិន្នន័យ</span>` : `<span class="pill ok">បង្ហាញ</span>`
      ]),
      "មិនរកឃើញកូឡោន"
    );
    return;
  }

  paginationBar?.classList.remove("hidden");
  const rows = loadedRows;
  const activeSortCol = lastTableData.sortBy || "";
  const activeSortDir = lastTableData.sortDir || "desc";
  const totalPages = Math.max(1, Number(lastTableData.totalPages ?? Math.ceil(totalRows / pageSize)) || 1);
  const hasMorePages = currentPage + 1 < totalPages;

  if (rows.length === 0) {
    container.innerHTML = `<div class="empty-state">${escapeHtml(
      rowSearch ? `មិនរកឃើញជួរដេកដែលត្រូវនឹង "${rowSearch}" ក្នុង ${lastTableData.tableName}` : `តារាង "${lastTableData.tableName}" គ្មានទិន្នន័យទេ`
    )}</div>`;
  } else {
    const theadCells = [
      `<th class="db-rownum-col">#</th>`,
      ...columns.map((col) => {
        const isSorted = activeSortCol.toLowerCase() === col.name.toLowerCase();
        const arrow = isSorted ? (activeSortDir === "asc" ? "↑" : "↓") : "";
        return (
          `<th>` +
            `<button class="db-col-btn" data-db-action="sort-col" data-col="${escapeHtml(col.name)}" title="តម្រៀបតាម ${escapeHtml(col.name)}">` +
              `<span class="db-col-top">` +
                `${col.primaryKey ? `<span class="db-col-pk">PK</span>` : ""}` +
                `${escapeHtml(col.name)}` +
                `${arrow ? `<span class="db-sort-arrow">${arrow}</span>` : ""}` +
              `</span>` +
              `<span class="db-col-type">${escapeHtml(col.type)}</span>` +
            `</button>` +
          `</th>`
        );
      })
    ].join("");

    const baseRowNum = loadedStartPage * pageSize;
    const tbodyRows = rows.map((r, idx) => {
      const cells = [
        `<td class="db-rownum-col">${baseRowNum + idx + 1}</td>`,
        ...columns.map((c) => `<td>${formatGridCell(c, r[c.name])}</td>`)
      ].join("");
      return `<tr data-db-row-idx="${idx}">${cells}</tr>`;
    }).join("");

    const loadMoreHtml = hasMorePages
      ? `<div class="db-load-more-bar">` +
          (isLoadingMore
            ? `<span>កំពុងផ្ទុកទិន្នន័យបន្ថែម...</span>`
            : `<span>រំកិលចុះក្រោម ឬចុចដើម្បីផ្ទុកបន្ថែម (${rows.length.toLocaleString()} / ${Number(totalRows).toLocaleString()} ជួរ)</span>` +
              `<button type="button" class="btn btn-sm" data-db-action="load-more">ផ្ទុកបន្ថែម</button>`) +
        `</div>`
      : "";

    container.innerHTML = `<table class="db-grid"><thead><tr>${theadCells}</tr></thead><tbody>${tbodyRows}</tbody></table>${loadMoreHtml}`;
  }

  const startIdx = totalRows === 0 ? 0 : loadedStartPage * pageSize + 1;
  const endIdx = Math.min(totalRows, loadedStartPage * pageSize + rows.length);

  if (pageInfo) {
    pageInfo.textContent = `បង្ហាញ ${startIdx}–${endIdx} នៃ ${Number(totalRows).toLocaleString()} ជួរ · ទំព័រទី ${currentPage + 1} នៃ ${totalPages}`;
  }
  if (firstBtn) firstBtn.disabled = isLoadingTable || loadedStartPage <= 0;
  if (prevBtn) prevBtn.disabled = isLoadingTable || currentPage <= 0;
  if (nextBtn) nextBtn.disabled = isLoadingTable || !hasMorePages;
  if (lastBtn) lastBtn.disabled = isLoadingTable || !hasMorePages;
}
