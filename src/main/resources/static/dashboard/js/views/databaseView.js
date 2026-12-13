import { escapeHtml, formatTime } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

const TABLE_ICON_SVG =
  `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">` +
  `<rect x="3" y="3" width="18" height="18" rx="2"/>` +
  `<line x1="3" y1="9" x2="21" y2="9"/>` +
  `<line x1="9" y1="21" x2="9" y2="9"/></svg>`;

const CHECK_ICON_SVG =
  `<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round">` +
  `<polyline points="20 6 9 17 4 12"/></svg>`;

/**
 * Khmer Studio Layout for Database & Tables (SRP / LSP):
 * - Left tables tree sidebar with Flyway migration version filter & search
 * - Right spreadsheet-style data grid with column types, clickable column sort,
 *   sticky row numbers, Data/Definition switcher, CSV/JSON export, and slide-over Row Inspector
 * - Dedicated Flyway Migrations sub-tab
 */
export function createDatabaseView({ databaseService, toast }) {
  let overview = null;
  let activeSubTab = "editor"; // "editor" | "migrations"
  let selectedMigration = "ALL";
  let selectedTable = null;
  let inspectorMode = "rows"; // "rows" | "schema"
  let currentPage = 0;
  let loadedStartPage = 0;
  let loadedRows = [];
  let pageSize = 25;
  let sortBy = "";
  let sortDir = "desc";
  let rowSearch = "";
  let lastTableData = null;
  let inspectedRow = null;
  let searchDebounce = null;
  let isLoadingOverview = false;
  let isLoadingTable = false;
  let isLoadingMore = false;
  let tableRequestId = 0;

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

  function switchSubTab(subTab) {
    activeSubTab = subTab;
    document.getElementById("dbEditorPane")?.classList.toggle("hidden", subTab !== "editor");
    document.getElementById("dbMigrationsPane")?.classList.toggle("hidden", subTab !== "migrations");
    document.getElementById("dbTabEditorBtn")?.classList.toggle("active", subTab === "editor");
    document.getElementById("dbTabMigrationsBtn")?.classList.toggle("active", subTab === "migrations");
  }

  function renderMigrationOptions() {
    const listEl = document.getElementById("dbMigrationOptionList");
    if (!listEl) return;

    const migrations = overview?.migrations || [];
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

  function openMigrationSheet() {
    const backdrop = document.getElementById("dbMigrationSheetBackdrop");
    const triggerBtn = document.getElementById("dbMigrationPickerBtn");
    const searchEl = document.getElementById("dbMigrationSearchInput");
    if (!backdrop) return;

    if (searchEl) searchEl.value = "";
    renderMigrationOptions();
    backdrop.classList.remove("hidden");
    triggerBtn?.setAttribute("aria-expanded", "true");
    if (searchEl && window.innerWidth >= 768) {
      searchEl.focus();
    }
  }

  function closeMigrationSheet() {
    document.getElementById("dbMigrationSheetBackdrop")?.classList.add("hidden");
    document.getElementById("dbMigrationPickerBtn")?.setAttribute("aria-expanded", "false");
  }

  async function applyMigrationSelection(version) {
    selectedMigration = version || "ALL";
    renderMigrationControls();
    renderTableTree();
    renderMigrationsList();
    renderSelectedTableMeta();
    closeMigrationSheet();
    const matching = getFilteredTables();
    if (matching.length > 0 && !matching.some((t) => t.tableName === selectedTable)) {
      await loadTable(matching[0].tableName, true);
    }
  }

  function renderMigrationControls() {
    const migrations = overview?.migrations || [];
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

    renderMigrationOptions();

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

  function getFilteredTables() {
    const tables = overview?.tables || [];
    const q = (document.getElementById("dbTableSearch")?.value || "").trim().toLowerCase();
    return tables.filter((t) => {
      if (selectedMigration !== "ALL" && !(t.migrationVersions || []).includes(selectedMigration)) {
        return false;
      }
      if (q && !t.tableName.toLowerCase().includes(q)) return false;
      return true;
    });
  }

  function renderTableTree() {
    const treeEl = document.getElementById("dbTableTree");
    const countPill = document.getElementById("dbTablesCountPill");
    const tables = overview?.tables || [];
    const filtered = getFilteredTables();

    if (countPill) countPill.textContent = `${filtered.length}/${tables.length}`;
    if (!treeEl) return;

    if (filtered.length === 0) {
      treeEl.innerHTML = `<div class="empty-state" style="padding:20px 10px">មិនរកឃើញតារាង</div>`;
      return;
    }

    treeEl.innerHTML = filtered.map((t) => {
      const active = selectedTable === t.tableName;
      const latestVer = t.latestMigrationVersion || t.introducedInVersion || "";
      return (
        `<button class="db-tree-item ${active ? "active" : ""}" data-db-action="browse" data-table="${escapeHtml(t.tableName)}" title="${escapeHtml(t.tableName)} (${Number(t.columnCount ?? 0)} កូឡោន · ${escapeHtml(t.sizePretty || "—")})">` +
          TABLE_ICON_SVG +
          `<span class="db-tree-name">${escapeHtml(t.tableName)}</span>` +
          (latestVer ? `<span class="db-tree-ver">${escapeHtml(latestVer)}</span>` : "") +
          `<span class="db-tree-count">${Number(t.rowCount ?? 0).toLocaleString()}</span>` +
        `</button>`
      );
    }).join("");
  }

  function renderMigrationsList() {
    const migrations = overview?.migrations || [];
    const pill = document.getElementById("dbMigrationsCountPill");
    if (pill) pill.textContent = `${migrations.length} កំណែ`;

    renderTable(
      "dbMigrationsTable",
      ["កំណែ", "ការពិពណ៌នា", "តារាងបង្កើត", "កែប្រែ / សន្ទស្សន៍", "ស្ថានភាព", "ថ្ងៃដំឡើង", "សកម្មភាព"],
      migrations.map((m) => {
        const active = selectedMigration === m.version;
        const statusPill = m.applied
          ? (m.success === false ? `<span class="pill danger">បរាជ័យ</span>` : `<span class="pill ok">បានអនុវត្ត</span>`)
          : `<span class="pill warn">Script</span>`;
        const createdText = (m.createdTables || []).length > 0
          ? m.createdTables.map((t) => `<code>${escapeHtml(t)}</code>`).join(" ")
          : "—";
        const alteredText = m.allTablesAffected
          ? `<span class="pill accent">គ្រប់តារាង Timestamp</span>`
          : ((m.alteredTables || []).length > 0
              ? m.alteredTables.map((t) => `<code>${escapeHtml(t)}</code>`).join(" ")
              : "—");

        return [
          `<span class="pill ${active ? "accent" : ""}">${escapeHtml(m.version)}</span>`,
          `<div class="details-cell" style="max-width:240px" title="${escapeHtml(m.script)}">${escapeHtml(m.description)}</div>`,
          createdText,
          alteredText,
          statusPill,
          m.installedOn ? formatTime(m.installedOn) : "—",
          `<button class="btn btn-sm ${active ? "btn-primary" : ""}" data-db-action="inspect-mig" data-version="${escapeHtml(m.version)}">ពិនិត្យតារាង →</button>`
        ];
      }),
      "មិនរកឃើញប្រវត្តិ Flyway Migration ទេ"
    );
  }

  function renderSelectedTableMeta() {
    const titleEl = document.getElementById("dbInspectorTitle");
    const versionsEl = document.getElementById("dbSelectedTableVersions");
    const schema = overview?.database?.schema || "public";
    const meta = (overview?.tables || []).find((t) => t.tableName === selectedTable);

    if (titleEl) {
      titleEl.innerHTML = selectedTable
        ? `<span class="db-breadcrumb-schema">${escapeHtml(schema)} /</span> <code>${escapeHtml(selectedTable)}</code>`
        : "ជ្រើសរើសតារាង";
    }
    if (versionsEl) {
      const vers = meta?.migrationVersions || [];
      versionsEl.innerHTML = vers.map((v) =>
        `<button class="version-tag ${selectedMigration === v ? "active" : ""}" data-db-action="filter-mig" data-version="${escapeHtml(v)}" title="តម្រងតាម ${escapeHtml(v)}">${escapeHtml(v)}</button>`
      ).join("");
    }
  }

  function renderSpreadsheet() {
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

    renderSelectedTableMeta();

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

  function openRowDrawer(rowIndex) {
    const rows = loadedRows;
    const columns = lastTableData?.columns || [];
    const row = rows[rowIndex];
    if (!row) return;
    inspectedRow = row;

    const backdrop = document.getElementById("dbRowDrawerBackdrop");
    const titleEl = document.getElementById("dbRowDrawerTitle");
    const subEl = document.getElementById("dbRowDrawerSub");
    const bodyEl = document.getElementById("dbRowDrawerBody");

    if (titleEl) titleEl.textContent = `${lastTableData.tableName} · ជួរដេកទី #${loadedStartPage * pageSize + rowIndex + 1}`;
    if (subEl) subEl.textContent = `មាន ${columns.length} កូឡោន — ចុចលើតម្លៃដើម្បីចម្លង (Copy)`;
    if (bodyEl) {
      bodyEl.innerHTML = columns.map((col, idx) => {
        const raw = row[col.name];
        const formatted = formatPrettyValue(raw);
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

  function closeRowDrawer() {
    document.getElementById("dbRowDrawerBackdrop")?.classList.add("hidden");
    inspectedRow = null;
  }

  async function loadTable(tableName, resetPageOrOpts = false) {
    if (!tableName) return;
    const opts = typeof resetPageOrOpts === "object" && resetPageOrOpts !== null
      ? resetPageOrOpts
      : { resetPage: Boolean(resetPageOrOpts) };
    const append = Boolean(opts.append);
    const resetPage = Boolean(opts.resetPage);

    if (selectedTable !== tableName) {
      sortBy = "";
      sortDir = "desc";
    }
    const targetPage = resetPage
      ? 0
      : (typeof opts.page === "number" ? Math.max(0, opts.page) : currentPage);

    if (append && (isLoadingTable || isLoadingMore)) return;

    const reqId = ++tableRequestId;
    const prevSelectedTable = selectedTable;
    selectedTable = tableName;
    isLoadingTable = !append;
    isLoadingMore = append;

    renderTableTree();
    renderSelectedTableMeta();

    const container = document.getElementById("dbInspectorTable");
    if (append) {
      renderSpreadsheet();
    } else if (container && (!lastTableData || prevSelectedTable !== tableName)) {
      container.innerHTML = `<div class="empty-state">កំពុងផ្ទុកទិន្នន័យ ${escapeHtml(tableName)}...</div>`;
    } else {
      // Disable pagination buttons while loading without collapsing table scroll
      ["dbFirstPageBtn", "dbPrevPageBtn", "dbNextPageBtn", "dbLastPageBtn"].forEach((id) => {
        const el = document.getElementById(id);
        if (el) el.disabled = true;
      });
    }

    try {
      const data = await databaseService.fetchTableRows(tableName, {
        page: targetPage,
        size: pageSize,
        search: rowSearch,
        sortBy,
        sortDir
      });
      if (reqId !== tableRequestId) return;

      const pageRows = data.content || data.rows || [];
      lastTableData = data;
      currentPage = typeof data.number === "number" ? data.number : targetPage;

      if (append) {
        loadedRows = [...loadedRows, ...pageRows];
      } else {
        loadedStartPage = currentPage;
        loadedRows = pageRows;
        if (container) container.scrollTop = 0;
      }

      isLoadingTable = false;
      isLoadingMore = false;
      renderSpreadsheet();
    } catch (err) {
      if (reqId !== tableRequestId) return;
      isLoadingTable = false;
      isLoadingMore = false;
      renderSpreadsheet();
      toast.show(err.message || `បរាជ័យក្នុងការផ្ទុកតារាង ${tableName}`, "danger");
    }
  }

  function loadMoreIfAvailable() {
    if (!selectedTable || !lastTableData || inspectorMode !== "rows") return;
    if (isLoadingTable || isLoadingMore) return;
    const totalRows = lastTableData.totalElements ?? lastTableData.totalRows ?? 0;
    const totalPages = Math.max(1, Number(lastTableData.totalPages ?? Math.ceil(totalRows / pageSize)) || 1);
    if (currentPage + 1 < totalPages) {
      loadTable(selectedTable, { page: currentPage + 1, append: true });
    }
  }

  async function loadOverview(showToastOnSuccess = false) {
    if (isLoadingOverview) return;
    isLoadingOverview = true;
    try {
      overview = await databaseService.fetchOverview();
      const db = overview.database || {};
      const summary = overview.summary || {};

      const enginePill = document.getElementById("dbEnginePill");
      const tablesPill = document.getElementById("dbTablesSummaryPill");
      const rowsPill = document.getElementById("dbRowsSummaryPill");
      const sizePill = document.getElementById("dbSizePill");
      const latestPill = document.getElementById("dbLatestVersionPill");
      const navBadge = document.getElementById("navDbBadge");

      if (enginePill) {
        enginePill.innerHTML = `<span class="dot"></span>${escapeHtml(db.productName || "Database")} · ${escapeHtml(db.schema || "public")}`;
      }
      if (tablesPill) tablesPill.textContent = `${summary.tableCount ?? 0} តារាង`;
      if (rowsPill) rowsPill.textContent = `${Number(summary.totalRows ?? 0).toLocaleString()} ជួរ`;
      if (sizePill) sizePill.textContent = `ទំហំ: ${db.databaseSizePretty || "—"}`;
      if (latestPill) latestPill.textContent = `កំណែចុងក្រោយ: ${summary.latestMigrationVersion || "—"}`;
      if (navBadge) navBadge.textContent = summary.tableCount ?? 0;

      renderMigrationControls();
      renderTableTree();
      renderMigrationsList();

      if (!selectedTable && (overview.tables || []).length > 0) {
        const defaultTbl = overview.tables.find((t) => t.tableName === "users") || overview.tables[0];
        await loadTable(defaultTbl.tableName, true);
      } else if (selectedTable) {
        await loadTable(selectedTable, false);
      }

      if (showToastOnSuccess) {
        toast.show("បានធ្វើបច្ចុប្បន្នភាពទិន្នន័យមូលដ្ឋានទិន្នន័យ", "ok");
      }
    } catch (err) {
      if (err.status !== 401 && err.status !== 403) {
        toast.show(err.message || "បរាជ័យក្នុងការផ្ទុកទិន្នន័យមូលដ្ឋានទិន្នន័យ", "danger");
      }
    } finally {
      isLoadingOverview = false;
    }
  }

  async function handleExport(tableName, format) {
    if (!tableName) return;
    try {
      toast.show(`កំពុងទាញយក ${tableName} ជា ${format.toUpperCase()}...`, "ok");
      const filename = await databaseService.exportTable(tableName, {
        format,
        search: rowSearch,
        limit: 2000
      });
      toast.show(`បានទាញយក ${filename} រួចរាល់`, "ok");
    } catch (err) {
      toast.show(err.message || `បរាជ័យក្នុងការទាញយក ${tableName}`, "danger");
    }
  }

  return {
    id: "database",
    title: "មូលដ្ឋានទិន្នន័យ",

    mount() {
      const section = document.getElementById("tab-database");
      if (!section) return;

      section.addEventListener("click", async (e) => {
        const subTabBtn = e.target.closest("[data-db-subtab]");
        if (subTabBtn) {
          switchSubTab(subTabBtn.dataset.dbSubtab);
          return;
        }

        const copyBtn = e.target.closest("[data-db-copy-col]");
        if (copyBtn && inspectedRow && lastTableData) {
          const idx = parseInt(copyBtn.dataset.dbCopyCol, 10);
          const col = lastTableData.columns?.[idx];
          if (col) {
            await navigator.clipboard?.writeText(formatPrettyValue(inspectedRow[col.name]));
            toast.show(`បានចម្លង ${col.name}`, "ok");
          }
          return;
        }

        const actionBtn = e.target.closest("[data-db-action]");
        if (actionBtn) {
          const action = actionBtn.dataset.dbAction;
          if (action === "filter-mig") {
            selectedMigration = actionBtn.dataset.version || "ALL";
            renderMigrationControls();
            renderTableTree();
            renderMigrationsList();
            renderSelectedTableMeta();
          } else if (action === "inspect-mig") {
            selectedMigration = actionBtn.dataset.version || "ALL";
            switchSubTab("editor");
            renderMigrationControls();
            renderTableTree();
            renderMigrationsList();
            const matching = getFilteredTables();
            if (matching.length > 0) {
              await loadTable(matching[0].tableName, true);
            }
          } else if (action === "browse") {
            rowSearch = "";
            const searchEl = document.getElementById("dbRowSearchInput");
            if (searchEl) searchEl.value = "";
            await loadTable(actionBtn.dataset.table, true);
          } else if (action === "load-more") {
            loadMoreIfAvailable();
          } else if (action === "sort-col") {
            const colName = actionBtn.dataset.col;
            if (sortBy === colName) {
              sortDir = sortDir === "desc" ? "asc" : "desc";
            } else {
              sortBy = colName;
              sortDir = "asc";
            }
            await loadTable(selectedTable, true);
          }
          return;
        }

        const rowTr = e.target.closest("tr[data-db-row-idx]");
        if (rowTr) {
          openRowDrawer(parseInt(rowTr.dataset.dbRowIdx, 10));
        }
      });

      document.getElementById("dbMigrationPickerBtn")?.addEventListener("click", openMigrationSheet);
      document.getElementById("dbMigrationSheetCloseBtn")?.addEventListener("click", closeMigrationSheet);
      document.getElementById("dbMigrationSheetBackdrop")?.addEventListener("click", (e) => {
        if (e.target.id === "dbMigrationSheetBackdrop") closeMigrationSheet();
      });
      document.getElementById("dbMigrationSearchInput")?.addEventListener("input", renderMigrationOptions);
      document.getElementById("dbMigrationOptionList")?.addEventListener("click", async (e) => {
        const opt = e.target.closest("[data-mig-option]");
        if (!opt) return;
        await applyMigrationSelection(opt.dataset.migOption);
      });

      document.getElementById("dbTableSearch")?.addEventListener("input", renderTableTree);
      document.getElementById("dbRefreshBtn")?.addEventListener("click", () => loadOverview(true));

      document.getElementById("dbExportSchemaBtn")?.addEventListener("click", async () => {
        try {
          const filename = await databaseService.exportSchemaSnapshot();
          toast.show(`បានទាញយក ${filename} រួចរាល់`, "ok");
        } catch (err) {
          toast.show(err.message || "បរាជ័យក្នុងការទាញយក Schema", "danger");
        }
      });

      document.getElementById("dbExportCsvBtn")?.addEventListener("click", () => handleExport(selectedTable, "csv"));
      document.getElementById("dbExportJsonBtn")?.addEventListener("click", () => handleExport(selectedTable, "json"));

      document.getElementById("dbModeRowsBtn")?.addEventListener("click", () => {
        inspectorMode = "rows";
        renderSpreadsheet();
      });
      document.getElementById("dbModeSchemaBtn")?.addEventListener("click", () => {
        inspectorMode = "schema";
        renderSpreadsheet();
      });

      document.getElementById("dbRowSearchInput")?.addEventListener("input", (e) => {
        clearTimeout(searchDebounce);
        searchDebounce = setTimeout(() => {
          rowSearch = e.target.value.trim();
          loadTable(selectedTable, true);
        }, 300);
      });

      document.getElementById("dbPageSizeSeg")?.addEventListener("click", (e) => {
        const btn = e.target.closest("[data-page-size]");
        if (!btn) return;
        const nextSize = parseInt(btn.dataset.pageSize, 10) || 25;
        if (nextSize === pageSize) return;
        pageSize = nextSize;
        document.querySelectorAll("#dbPageSizeSeg [data-page-size]").forEach((el) => {
          el.classList.toggle("active", el === btn);
        });
        loadTable(selectedTable, true);
      });

      document.getElementById("dbFirstPageBtn")?.addEventListener("click", () => {
        if (!isLoadingTable && loadedStartPage > 0) {
          loadTable(selectedTable, { page: 0, append: false });
        }
      });
      document.getElementById("dbPrevPageBtn")?.addEventListener("click", () => {
        if (!isLoadingTable && currentPage > 0) {
          loadTable(selectedTable, { page: Math.max(0, loadedStartPage - 1), append: false });
        }
      });
      document.getElementById("dbNextPageBtn")?.addEventListener("click", () => {
        const totalRows = lastTableData?.totalElements ?? lastTableData?.totalRows ?? 0;
        const totalPages = Math.max(1, Number(lastTableData?.totalPages ?? Math.ceil(totalRows / pageSize)) || 1);
        if (!isLoadingTable && currentPage + 1 < totalPages) {
          loadTable(selectedTable, { page: currentPage + 1, append: false });
        }
      });
      document.getElementById("dbLastPageBtn")?.addEventListener("click", () => {
        const totalRows = lastTableData?.totalElements ?? lastTableData?.totalRows ?? 0;
        const totalPages = Math.max(1, Number(lastTableData?.totalPages ?? Math.ceil(totalRows / pageSize)) || 1);
        if (!isLoadingTable && currentPage + 1 < totalPages) {
          loadTable(selectedTable, { page: totalPages - 1, append: false });
        }
      });

      document.getElementById("dbInspectorTable")?.addEventListener("scroll", (e) => {
        const el = e.currentTarget;
        if (el.scrollTop + el.clientHeight >= el.scrollHeight - 120) {
          loadMoreIfAvailable();
        }
      }, { passive: true });

      document.getElementById("dbCloseDrawerBtn")?.addEventListener("click", closeRowDrawer);
      document.getElementById("dbRowDrawerBackdrop")?.addEventListener("click", (e) => {
        if (e.target.id === "dbRowDrawerBackdrop") closeRowDrawer();
      });
      document.getElementById("dbCopyRowJsonBtn")?.addEventListener("click", async () => {
        if (!inspectedRow) return;
        await navigator.clipboard?.writeText(JSON.stringify(inspectedRow, null, 2));
        toast.show("បានចម្លង JSON ពេញលេញ", "ok");
      });
      document.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
          closeMigrationSheet();
          closeRowDrawer();
        }
      });
    },

    onActivate() {
      loadOverview(false);
    },

    refresh() {
      return loadOverview(false);
    },

    render() {}
  };
}
