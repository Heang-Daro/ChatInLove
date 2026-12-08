import { escapeHtml, formatTime } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

const TABLE_ICON_SVG =
  `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">` +
  `<rect x="3" y="3" width="18" height="18" rx="2"/>` +
  `<line x1="3" y1="9" x2="21" y2="9"/>` +
  `<line x1="9" y1="21" x2="9" y2="9"/></svg>`;

/**
 * Supabase / DBeaver-style Database & Tables Studio view (SRP / LSP):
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
  let pageSize = 25;
  let sortBy = "";
  let sortDir = "desc";
  let rowSearch = "";
  let lastTableData = null;
  let inspectedRow = null;
  let searchDebounce = null;
  let isLoadingOverview = false;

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

  function renderMigrationControls() {
    const migrations = overview?.migrations || [];
    const selectEl = document.getElementById("dbMigrationSelect");
    const noticeEl = document.getElementById("dbFilterNotice");
    const tabCount = document.getElementById("dbMigTabCount");

    if (tabCount) tabCount.textContent = String(migrations.length);

    if (selectEl) {
      const options = [`<option value="ALL">All Migration Versions (${migrations.length})</option>`];
      for (const m of migrations) {
        const countLabel = m.allTablesAffected ? "all tables" : `${(m.affectedTables || []).length} tbl`;
        options.push(
          `<option value="${escapeHtml(m.version)}" ${selectedMigration === m.version ? "selected" : ""}>` +
          `${escapeHtml(m.version)} · ${escapeHtml(m.description)} (${countLabel})</option>`
        );
      }
      selectEl.innerHTML = options.join("");
    }

    if (noticeEl) {
      if (selectedMigration === "ALL") {
        noticeEl.classList.add("hidden");
      } else {
        const mig = migrations.find((m) => m.version === selectedMigration);
        noticeEl.innerHTML =
          `<span title="${escapeHtml(mig?.description || "")}">Filtered: ${escapeHtml(selectedMigration)}</span>` +
          `<button class="btn btn-ghost btn-sm" style="height:20px;padding:0 5px;font-size:11px" data-db-action="filter-mig" data-version="ALL">✕</button>`;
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
      treeEl.innerHTML = `<div class="empty-state" style="padding:20px 10px">No matching tables</div>`;
      return;
    }

    treeEl.innerHTML = filtered.map((t) => {
      const active = selectedTable === t.tableName;
      const latestVer = t.latestMigrationVersion || t.introducedInVersion || "";
      return (
        `<button class="db-tree-item ${active ? "active" : ""}" data-db-action="browse" data-table="${escapeHtml(t.tableName)}" title="${escapeHtml(t.tableName)} (${Number(t.columnCount ?? 0)} cols · ${escapeHtml(t.sizePretty || "—")})">` +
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
    if (pill) pill.textContent = `${migrations.length} versions`;

    renderTable(
      "dbMigrationsTable",
      ["Version", "Description", "Created Tables", "Altered / Indexed", "Status", "Installed", "Action"],
      migrations.map((m) => {
        const active = selectedMigration === m.version;
        const statusPill = m.applied
          ? (m.success === false ? `<span class="pill danger">Failed</span>` : `<span class="pill ok">Applied</span>`)
          : `<span class="pill warn">Script</span>`;
        const createdText = (m.createdTables || []).length > 0
          ? m.createdTables.map((t) => `<code>${escapeHtml(t)}</code>`).join(" ")
          : "—";
        const alteredText = m.allTablesAffected
          ? `<span class="pill accent">All timestamp tables</span>`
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
          `<button class="btn btn-sm ${active ? "btn-primary" : ""}" data-db-action="inspect-mig" data-version="${escapeHtml(m.version)}">Inspect Tables →</button>`
        ];
      }),
      "No Flyway migrations found"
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
        : "Select a table";
    }
    if (versionsEl) {
      const vers = meta?.migrationVersions || [];
      versionsEl.innerHTML = vers.map((v) =>
        `<button class="version-tag ${selectedMigration === v ? "active" : ""}" data-db-action="filter-mig" data-version="${escapeHtml(v)}" title="Filter sidebar by ${escapeHtml(v)}">${escapeHtml(v)}</button>`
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
      container.innerHTML = `<div class="empty-state">Select a table from the left sidebar to inspect its data.</div>`;
      return;
    }

    renderSelectedTableMeta();

    const totalRows = lastTableData.totalRows ?? 0;
    const columns = lastTableData.columns || [];
    if (countPill) countPill.textContent = `${Number(totalRows).toLocaleString()} rows · ${columns.length} cols`;

    if (sortHint) {
      sortHint.textContent = lastTableData.sortBy
        ? `Sorted by ${lastTableData.sortBy} (${(lastTableData.sortDir || "desc").toUpperCase()}) · Click row for full detail`
        : "Click any column header to sort · Click row for full detail";
    }

    if (inspectorMode === "schema") {
      paginationBar?.classList.add("hidden");
      renderTable(
        "dbInspectorTable",
        ["#", "Column Name", "Data Type", "Key", "Nullable", "Default", "Privacy"],
        columns.map((c, idx) => [
          String(idx + 1),
          `<code>${escapeHtml(c.name)}</code>`,
          `<code>${escapeHtml(c.type)}</code>`,
          c.primaryKey ? `<span class="db-col-pk">PK</span>` : "—",
          c.nullable ? `<span class="pill">NULL</span>` : `<span class="pill warn">NOT NULL</span>`,
          c.defaultValue ? `<code>${escapeHtml(c.defaultValue)}</code>` : "—",
          c.sensitive ? `<span class="pill danger">Redacted</span>` : `<span class="pill ok">Visible</span>`
        ]),
        "No columns found"
      );
      return;
    }

    paginationBar?.classList.remove("hidden");
    const rows = lastTableData.rows || [];
    const activeSortCol = lastTableData.sortBy || "";
    const activeSortDir = lastTableData.sortDir || "desc";

    if (rows.length === 0) {
      container.innerHTML = `<div class="empty-state">${escapeHtml(
        rowSearch ? `No rows matching "${rowSearch}" in ${lastTableData.tableName}` : `Table "${lastTableData.tableName}" has 0 rows`
      )}</div>`;
    } else {
      const theadCells = [
        `<th class="db-rownum-col">#</th>`,
        ...columns.map((col) => {
          const isSorted = activeSortCol.toLowerCase() === col.name.toLowerCase();
          const arrow = isSorted ? (activeSortDir === "asc" ? "↑" : "↓") : "";
          return (
            `<th>` +
              `<button class="db-col-btn" data-db-action="sort-col" data-col="${escapeHtml(col.name)}" title="Sort by ${escapeHtml(col.name)}">` +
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

      const baseRowNum = currentPage * pageSize;
      const tbodyRows = rows.map((r, idx) => {
        const cells = [
          `<td class="db-rownum-col">${baseRowNum + idx + 1}</td>`,
          ...columns.map((c) => `<td>${formatGridCell(c, r[c.name])}</td>`)
        ].join("");
        return `<tr data-db-row-idx="${idx}">${cells}</tr>`;
      }).join("");

      container.innerHTML = `<table class="db-grid"><thead><tr>${theadCells}</tr></thead><tbody>${tbodyRows}</tbody></table>`;
    }

    const totalPages = Math.max(1, lastTableData.totalPages ?? 1);
    const startIdx = totalRows === 0 ? 0 : currentPage * pageSize + 1;
    const endIdx = Math.min(totalRows, (currentPage + 1) * pageSize);

    if (pageInfo) {
      pageInfo.textContent = `Showing ${startIdx}–${endIdx} of ${totalRows.toLocaleString()} rows · Page ${currentPage + 1} of ${totalPages}`;
    }
    if (firstBtn) firstBtn.disabled = currentPage <= 0;
    if (prevBtn) prevBtn.disabled = currentPage <= 0;
    if (nextBtn) nextBtn.disabled = currentPage + 1 >= totalPages;
    if (lastBtn) lastBtn.disabled = currentPage + 1 >= totalPages;
  }

  function openRowDrawer(rowIndex) {
    const rows = lastTableData?.rows || [];
    const columns = lastTableData?.columns || [];
    const row = rows[rowIndex];
    if (!row) return;
    inspectedRow = row;

    const backdrop = document.getElementById("dbRowDrawerBackdrop");
    const titleEl = document.getElementById("dbRowDrawerTitle");
    const subEl = document.getElementById("dbRowDrawerSub");
    const bodyEl = document.getElementById("dbRowDrawerBody");

    if (titleEl) titleEl.textContent = `${lastTableData.tableName} · Row #${currentPage * pageSize + rowIndex + 1}`;
    if (subEl) subEl.textContent = `${columns.length} columns — click Copy to copy any field value`;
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
              `<button class="btn btn-sm btn-ghost" data-db-copy-col="${idx}">Copy</button>` +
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

  async function loadTable(tableName, resetPage = false) {
    if (!tableName) return;
    if (selectedTable !== tableName) {
      sortBy = "";
      sortDir = "desc";
    }
    selectedTable = tableName;
    if (resetPage) currentPage = 0;
    renderTableTree();
    renderSelectedTableMeta();

    const container = document.getElementById("dbInspectorTable");
    if (container) container.innerHTML = `<div class="empty-state">Loading ${escapeHtml(tableName)}...</div>`;

    try {
      lastTableData = await databaseService.fetchTableRows(tableName, {
        page: currentPage,
        size: pageSize,
        search: rowSearch,
        sortBy,
        sortDir
      });
      renderSpreadsheet();
    } catch (err) {
      toast.show(err.message || `Failed to load table ${tableName}`, "danger");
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
      if (tablesPill) tablesPill.textContent = `${summary.tableCount ?? 0} tables`;
      if (rowsPill) rowsPill.textContent = `${Number(summary.totalRows ?? 0).toLocaleString()} rows`;
      if (sizePill) sizePill.textContent = `Size: ${db.databaseSizePretty || "—"}`;
      if (latestPill) latestPill.textContent = `Latest: ${summary.latestMigrationVersion || "—"}`;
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
        toast.show("Database metadata refreshed", "ok");
      }
    } catch (err) {
      if (err.status !== 401 && err.status !== 403) {
        toast.show(err.message || "Failed to load database overview", "danger");
      }
    } finally {
      isLoadingOverview = false;
    }
  }

  async function handleExport(tableName, format) {
    if (!tableName) return;
    try {
      toast.show(`Exporting ${tableName} as ${format.toUpperCase()}...`, "ok");
      const filename = await databaseService.exportTable(tableName, {
        format,
        search: rowSearch,
        limit: 2000
      });
      toast.show(`Downloaded ${filename}`, "ok");
    } catch (err) {
      toast.show(err.message || `Export failed for ${tableName}`, "danger");
    }
  }

  return {
    id: "database",
    title: "Database & Tables",

    mount() {
      const section = document.getElementById("tab-database");
      if (!section) return;

      // Delegated clicks inside Database Studio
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
            toast.show(`Copied ${col.name}`, "ok");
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

      document.getElementById("dbMigrationSelect")?.addEventListener("change", async (e) => {
        selectedMigration = e.target.value || "ALL";
        renderMigrationControls();
        renderTableTree();
        renderMigrationsList();
        renderSelectedTableMeta();
        const matching = getFilteredTables();
        if (matching.length > 0 && !matching.some((t) => t.tableName === selectedTable)) {
          await loadTable(matching[0].tableName, true);
        }
      });

      document.getElementById("dbTableSearch")?.addEventListener("input", renderTableTree);
      document.getElementById("dbRefreshBtn")?.addEventListener("click", () => loadOverview(true));

      document.getElementById("dbExportSchemaBtn")?.addEventListener("click", async () => {
        try {
          const filename = await databaseService.exportSchemaSnapshot();
          toast.show(`Downloaded ${filename}`, "ok");
        } catch (err) {
          toast.show(err.message || "Failed to export schema", "danger");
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

      document.getElementById("dbPageSizeSelect")?.addEventListener("change", (e) => {
        pageSize = parseInt(e.target.value, 10) || 25;
        loadTable(selectedTable, true);
      });

      document.getElementById("dbFirstPageBtn")?.addEventListener("click", () => {
        if (currentPage > 0) {
          currentPage = 0;
          loadTable(selectedTable, false);
        }
      });
      document.getElementById("dbPrevPageBtn")?.addEventListener("click", () => {
        if (currentPage > 0) {
          currentPage--;
          loadTable(selectedTable, false);
        }
      });
      document.getElementById("dbNextPageBtn")?.addEventListener("click", () => {
        const totalPages = lastTableData?.totalPages ?? 1;
        if (currentPage + 1 < totalPages) {
          currentPage++;
          loadTable(selectedTable, false);
        }
      });
      document.getElementById("dbLastPageBtn")?.addEventListener("click", () => {
        const totalPages = Math.max(1, lastTableData?.totalPages ?? 1);
        if (currentPage + 1 < totalPages) {
          currentPage = totalPages - 1;
          loadTable(selectedTable, false);
        }
      });

      // Row Inspector Drawer controls
      document.getElementById("dbCloseDrawerBtn")?.addEventListener("click", closeRowDrawer);
      document.getElementById("dbRowDrawerBackdrop")?.addEventListener("click", (e) => {
        if (e.target.id === "dbRowDrawerBackdrop") closeRowDrawer();
      });
      document.getElementById("dbCopyRowJsonBtn")?.addEventListener("click", async () => {
        if (!inspectedRow) return;
        await navigator.clipboard?.writeText(JSON.stringify(inspectedRow, null, 2));
        toast.show("Copied full row JSON", "ok");
      });
      document.addEventListener("keydown", (e) => {
        if (e.key === "Escape") closeRowDrawer();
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
