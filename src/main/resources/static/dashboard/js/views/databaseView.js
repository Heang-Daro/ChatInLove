import { escapeHtml, formatTime } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";
import { createMigrationSheetController } from "./database/migrationSheet.js";
import { createRowDrawerController } from "./database/rowDrawer.js";
import { renderDatabaseSpreadsheet } from "./database/spreadsheetGrid.js";

const TABLE_ICON_SVG =
  `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">` +
  `<rect x="3" y="3" width="18" height="18" rx="2"/>` +
  `<line x1="3" y1="9" x2="21" y2="9"/>` +
  `<line x1="9" y1="21" x2="9" y2="9"/></svg>`;

/**
 * Khmer Studio Layout coordinator for Database & Tables (SRP / LSP):
 * delegates Migration Sheet, Row Inspector Drawer, and Spreadsheet Grid rendering
 * to focused UI modules.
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
  let searchDebounce = null;
  let isLoadingOverview = false;
  let isLoadingTable = false;
  let isLoadingMore = false;
  let tableRequestId = 0;

  const rowDrawer = createRowDrawerController({ toast });
  const migrationSheet = createMigrationSheetController({
    onSelectMigration: applyMigrationSelection
  });

  function switchSubTab(subTab) {
    activeSubTab = subTab;
    document.getElementById("dbEditorPane")?.classList.toggle("hidden", subTab !== "editor");
    document.getElementById("dbMigrationsPane")?.classList.toggle("hidden", subTab !== "migrations");
    document.getElementById("dbTabEditorBtn")?.classList.toggle("active", subTab === "editor");
    document.getElementById("dbTabMigrationsBtn")?.classList.toggle("active", subTab === "migrations");
  }

  async function applyMigrationSelection(version) {
    selectedMigration = version || "ALL";
    migrationSheet.renderControls(overview?.migrations || [], selectedMigration);
    renderTableTree();
    renderMigrationsList();
    renderSelectedTableMeta();
    migrationSheet.close();
    const matching = getFilteredTables();
    if (matching.length > 0 && !matching.some((t) => t.tableName === selectedTable)) {
      await loadTable(matching[0].tableName, true);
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
    if (selectedTable && lastTableData) {
      renderSelectedTableMeta();
    }
    renderDatabaseSpreadsheet({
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
    });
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

      migrationSheet.renderControls(overview?.migrations || [], selectedMigration);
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
        if (copyBtn) {
          await rowDrawer.copyColumn(parseInt(copyBtn.dataset.dbCopyCol, 10));
          return;
        }

        const actionBtn = e.target.closest("[data-db-action]");
        if (actionBtn) {
          const action = actionBtn.dataset.dbAction;
          if (action === "filter-mig") {
            selectedMigration = actionBtn.dataset.version || "ALL";
            migrationSheet.renderControls(overview?.migrations || [], selectedMigration);
            renderTableTree();
            renderMigrationsList();
            renderSelectedTableMeta();
          } else if (action === "inspect-mig") {
            selectedMigration = actionBtn.dataset.version || "ALL";
            switchSubTab("editor");
            migrationSheet.renderControls(overview?.migrations || [], selectedMigration);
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
        if (rowTr && lastTableData) {
          const rowIndex = parseInt(rowTr.dataset.dbRowIdx, 10);
          rowDrawer.open({
            tableName: lastTableData.tableName,
            absoluteRowNumber: loadedStartPage * pageSize + rowIndex + 1,
            columns: lastTableData.columns || [],
            row: loadedRows[rowIndex]
          });
        }
      });

      migrationSheet.bindEvents({
        getMigrations: () => overview?.migrations || [],
        getSelectedMigration: () => selectedMigration
      });
      rowDrawer.bindEvents();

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

      document.addEventListener("keydown", (e) => {
        if (e.key === "Escape") {
          migrationSheet.close();
          rowDrawer.close();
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
