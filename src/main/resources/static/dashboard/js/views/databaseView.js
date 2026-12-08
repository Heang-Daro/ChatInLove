import { escapeHtml, formatTime } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * Database & Tables Explorer view with Flyway migration-version filtering,
 * live paginated row browsing, schema inspection, and CSV/JSON export (SRP / LSP).
 */
export function createDatabaseView({ databaseService, toast }) {
  let overview = null;
  let selectedMigration = "ALL"; // e.g. "ALL" or "V17"
  let selectedTable = null;
  let inspectorMode = "rows"; // "rows" | "schema"
  let currentPage = 0;
  let pageSize = 25;
  let sortDir = "desc";
  let rowSearch = "";
  let lastTableData = null;
  let searchDebounce = null;
  let isLoadingOverview = false;

  function formatCellValue(col, val) {
    if (val === null || val === undefined) {
      return `<span class="null-val">NULL</span>`;
    }
    const str = typeof val === "object" ? JSON.stringify(val) : String(val);
    if (str === "***REDACTED***" || col.sensitive) {
      return `<span class="redacted-val">${escapeHtml(str)}</span>`;
    }
    if (str.length > 72) {
      return `<div class="details-cell" title="${escapeHtml(str)}">${escapeHtml(str)}</div>`;
    }
    return escapeHtml(str);
  }

  function renderMigrationControls() {
    const migrations = overview?.migrations || [];
    const selectEl = document.getElementById("dbMigrationSelect");
    const chipsEl = document.getElementById("dbMigrationChips");

    if (selectEl) {
      const options = [`<option value="ALL">All Migration Versions (${migrations.length})</option>`];
      for (const m of migrations) {
        const countLabel = m.allTablesAffected
          ? "all tables"
          : `${(m.affectedTables || []).length} table(s)`;
        options.push(
          `<option value="${escapeHtml(m.version)}" ${selectedMigration === m.version ? "selected" : ""}>` +
          `${escapeHtml(m.version)} — ${escapeHtml(m.description)} (${countLabel})</option>`
        );
      }
      selectEl.innerHTML = options.join("");
    }

    if (chipsEl) {
      const latest = migrations.slice(0, 6);
      const chips = [
        `<button class="chip ${selectedMigration === "ALL" ? "active" : ""}" data-db-action="filter-mig" data-version="ALL">All</button>`,
        ...latest.map((m) =>
          `<button class="chip ${selectedMigration === m.version ? "active" : ""}" data-db-action="filter-mig" data-version="${escapeHtml(m.version)}">${escapeHtml(m.version)}</button>`
        )
      ];
      chipsEl.innerHTML = chips.join("");
    }

    const noticeEl = document.getElementById("dbFilterNotice");
    if (noticeEl) {
      if (selectedMigration === "ALL") {
        noticeEl.classList.add("hidden");
      } else {
        const mig = migrations.find((m) => m.version === selectedMigration);
        const created = (mig?.createdTables || []).join(", ") || "none";
        const altered = mig?.allTablesAffected
          ? "All tables with timestamp columns"
          : ((mig?.alteredTables || []).join(", ") || "none");
        noticeEl.innerHTML =
          `<div><strong>Filtered by ${escapeHtml(selectedMigration)}</strong> — ${escapeHtml(mig?.description || "")}` +
          `<div class="page-sub">Created: <code>${escapeHtml(created)}</code> · Altered/Indexed: <code>${escapeHtml(altered)}</code></div></div>` +
          `<button class="btn btn-sm" data-db-action="filter-mig" data-version="ALL">Clear Filter</button>`;
        noticeEl.classList.remove("hidden");
      }
    }
  }

  function renderTablesList() {
    const tables = overview?.tables || [];
    const q = (document.getElementById("dbTableSearch")?.value || "").trim().toLowerCase();

    const filtered = tables.filter((t) => {
      if (selectedMigration !== "ALL") {
        const versions = t.migrationVersions || [];
        if (!versions.includes(selectedMigration)) return false;
      }
      if (q && !t.tableName.toLowerCase().includes(q)) return false;
      return true;
    });

    const countPill = document.getElementById("dbTablesCountPill");
    if (countPill) countPill.textContent = `${filtered.length} / ${tables.length} tables`;

    renderTable(
      "dbTablesTable",
      ["Table", "Rows", "Cols", "Size", "Migrations", "Actions"],
      filtered.map((t) => {
        const isSelected = selectedTable === t.tableName;
        const versionsHtml = (t.migrationVersions || []).length > 0
          ? (t.migrationVersions || []).map((v) =>
              `<button class="version-tag ${selectedMigration === v ? "active" : ""}" data-db-action="filter-mig" data-version="${escapeHtml(v)}" title="Filter by ${escapeHtml(v)}">${escapeHtml(v)}</button>`
            ).join(" ")
          : `<span class="pill">${escapeHtml(t.introducedInVersion || "JPA")}</span>`;

        return [
          `<button class="btn btn-ghost btn-sm ${isSelected ? "row-active" : ""}" data-db-action="browse" data-table="${escapeHtml(t.tableName)}" style="font-weight:700;padding:0 6px">` +
            `<code>${escapeHtml(t.tableName)}</code></button>`,
          `<strong>${Number(t.rowCount ?? 0).toLocaleString()}</strong>`,
          escapeHtml(t.columnCount ?? 0),
          escapeHtml(t.sizePretty || "—"),
          `<div class="version-tags">${versionsHtml}</div>`,
          `<div style="display:flex;gap:5px">` +
            `<button class="btn btn-sm ${isSelected ? "btn-primary" : ""}" data-db-action="browse" data-table="${escapeHtml(t.tableName)}">Browse</button>` +
            `<button class="btn btn-sm" data-db-action="export-csv" data-table="${escapeHtml(t.tableName)}" title="Download CSV">CSV</button>` +
            `<button class="btn btn-sm" data-db-action="export-json" data-table="${escapeHtml(t.tableName)}" title="Download JSON">JSON</button>` +
          `</div>`
        ];
      }),
      selectedMigration === "ALL"
        ? "No matching tables found"
        : `No tables were created or modified in ${selectedMigration}`
    );
  }

  function renderMigrationsList() {
    const migrations = overview?.migrations || [];
    const pill = document.getElementById("dbMigrationsCountPill");
    if (pill) pill.textContent = `${migrations.length} versions`;

    renderTable(
      "dbMigrationsTable",
      ["Version", "Description", "Tables", "Status", "Installed", "Action"],
      migrations.map((m) => {
        const active = selectedMigration === m.version;
        const statusPill = m.applied
          ? (m.success === false
              ? `<span class="pill danger">Failed</span>`
              : `<span class="pill ok">Applied</span>`)
          : `<span class="pill warn">Script Only</span>`;
        const tableCount = m.allTablesAffected ? "All" : (m.affectedTables || []).length;

        return [
          `<span class="pill ${active ? "accent" : ""}">${escapeHtml(m.version)}</span>`,
          `<div class="details-cell" style="max-width:220px" title="${escapeHtml(m.script)}">${escapeHtml(m.description)}</div>`,
          `<strong>${escapeHtml(tableCount)}</strong>`,
          statusPill,
          m.installedOn ? formatTime(m.installedOn) : "—",
          `<button class="btn btn-sm ${active ? "btn-primary" : ""}" data-db-action="filter-mig" data-version="${escapeHtml(active ? "ALL" : m.version)}">${active ? "Clear" : "Filter"}</button>`
        ];
      }),
      "No Flyway migrations found"
    );
  }

  function renderInspector() {
    const card = document.getElementById("dbInspectorCard");
    if (!selectedTable || !lastTableData) {
      card?.classList.add("hidden");
      return;
    }
    card?.classList.remove("hidden");

    const titleEl = document.getElementById("dbInspectorTitle");
    const countPill = document.getElementById("dbInspectorCountPill");
    const pageInfo = document.getElementById("dbPageInfo");
    const prevBtn = document.getElementById("dbPrevPageBtn");
    const nextBtn = document.getElementById("dbNextPageBtn");
    const modeRowsBtn = document.getElementById("dbModeRowsBtn");
    const modeSchemaBtn = document.getElementById("dbModeSchemaBtn");
    const paginationBar = document.getElementById("dbPaginationBar");

    if (titleEl) titleEl.innerHTML = `Table Explorer: <code>${escapeHtml(lastTableData.tableName)}</code>`;
    if (countPill) countPill.textContent = `${Number(lastTableData.totalRows ?? 0).toLocaleString()} rows`;

    modeRowsBtn?.classList.toggle("active", inspectorMode === "rows");
    modeSchemaBtn?.classList.toggle("active", inspectorMode === "schema");

    const columns = lastTableData.columns || [];

    if (inspectorMode === "schema") {
      paginationBar?.classList.add("hidden");
      renderTable(
        "dbInspectorTable",
        ["Column", "Data Type", "Key", "Nullable", "Default", "Privacy"],
        columns.map((c) => [
          `<code>${escapeHtml(c.name)}</code>`,
          escapeHtml(c.type),
          c.primaryKey ? `<span class="pill accent">PK</span>` : "—",
          c.nullable ? `<span class="pill">YES</span>` : `<span class="pill warn">NOT NULL</span>`,
          c.defaultValue ? `<code>${escapeHtml(c.defaultValue)}</code>` : "—",
          c.sensitive ? `<span class="pill danger">Redacted</span>` : `<span class="pill ok">Visible</span>`
        ]),
        "No columns found"
      );
      return;
    }

    paginationBar?.classList.remove("hidden");
    const rows = lastTableData.rows || [];
    const headers = columns.map((c) => c.name);
    renderTable(
      "dbInspectorTable",
      headers,
      rows.map((r) => columns.map((c) => formatCellValue(c, r[c.name]))),
      rowSearch ? `No rows matching "${rowSearch}" in ${lastTableData.tableName}` : `Table ${lastTableData.tableName} is empty`
    );

    const totalRows = lastTableData.totalRows ?? 0;
    const totalPages = Math.max(1, lastTableData.totalPages ?? 1);
    const startIdx = totalRows === 0 ? 0 : currentPage * pageSize + 1;
    const endIdx = Math.min(totalRows, (currentPage + 1) * pageSize);

    if (pageInfo) {
      pageInfo.textContent = `Page ${currentPage + 1} of ${totalPages} · Showing ${startIdx}–${endIdx} of ${totalRows.toLocaleString()} rows`;
    }
    if (prevBtn) prevBtn.disabled = currentPage <= 0;
    if (nextBtn) nextBtn.disabled = currentPage + 1 >= totalPages;
  }

  async function loadTable(tableName, resetPage = false) {
    if (!tableName) return;
    selectedTable = tableName;
    if (resetPage) currentPage = 0;
    renderTablesList();

    try {
      lastTableData = await databaseService.fetchTableRows(tableName, {
        page: currentPage,
        size: pageSize,
        search: rowSearch,
        sortDir
      });
      renderInspector();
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
      const sizePill = document.getElementById("dbSizePill");
      const latestPill = document.getElementById("dbLatestVersionPill");
      const navBadge = document.getElementById("navDbBadge");

      if (enginePill) {
        enginePill.innerHTML = `<span class="dot"></span>${escapeHtml(db.productName || "Database")} (${escapeHtml(db.schema || "public")})`;
      }
      if (sizePill) sizePill.textContent = `Size: ${db.databaseSizePretty || "—"}`;
      if (latestPill) latestPill.textContent = `Latest Migration: ${summary.latestMigrationVersion || "—"}`;
      if (navBadge) navBadge.textContent = summary.tableCount ?? 0;

      document.getElementById("dbKpiTables").textContent = summary.tableCount ?? 0;
      document.getElementById("dbKpiRows").textContent = Number(summary.totalRows ?? 0).toLocaleString();
      document.getElementById("dbKpiMigrations").textContent =
        `${summary.appliedMigrations ?? 0} / ${summary.migrationCount ?? 0}`;
      document.getElementById("dbKpiLatest").textContent = summary.latestMigrationVersion || "—";

      renderMigrationControls();
      renderTablesList();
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
      toast.show(`Preparing ${format.toUpperCase()} export for ${tableName}...`, "ok");
      const activeSearch = tableName === selectedTable ? rowSearch : "";
      const filename = await databaseService.exportTable(tableName, {
        format,
        search: activeSearch,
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

      // Delegated clicks inside Database tab
      section.addEventListener("click", async (e) => {
        const btn = e.target.closest("[data-db-action]");
        if (!btn) return;
        const action = btn.dataset.dbAction;
        if (action === "filter-mig") {
          selectedMigration = btn.dataset.version || "ALL";
          renderMigrationControls();
          renderTablesList();
          renderMigrationsList();
        } else if (action === "browse") {
          rowSearch = "";
          const searchEl = document.getElementById("dbRowSearchInput");
          if (searchEl) searchEl.value = "";
          await loadTable(btn.dataset.table, true);
          document.getElementById("dbInspectorCard")?.scrollIntoView({ behavior: "smooth", block: "nearest" });
        } else if (action === "export-csv") {
          await handleExport(btn.dataset.table, "csv");
        } else if (action === "export-json") {
          await handleExport(btn.dataset.table, "json");
        }
      });

      document.getElementById("dbMigrationSelect")?.addEventListener("change", (e) => {
        selectedMigration = e.target.value || "ALL";
        renderMigrationControls();
        renderTablesList();
        renderMigrationsList();
      });

      document.getElementById("dbTableSearch")?.addEventListener("input", renderTablesList);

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
        renderInspector();
      });
      document.getElementById("dbModeSchemaBtn")?.addEventListener("click", () => {
        inspectorMode = "schema";
        renderInspector();
      });

      document.getElementById("dbRowSearchInput")?.addEventListener("input", (e) => {
        clearTimeout(searchDebounce);
        searchDebounce = setTimeout(() => {
          rowSearch = e.target.value.trim();
          loadTable(selectedTable, true);
        }, 320);
      });

      document.getElementById("dbPageSizeSelect")?.addEventListener("change", (e) => {
        pageSize = parseInt(e.target.value, 10) || 25;
        loadTable(selectedTable, true);
      });

      document.getElementById("dbSortDirBtn")?.addEventListener("click", (e) => {
        sortDir = sortDir === "desc" ? "asc" : "desc";
        e.currentTarget.textContent = sortDir === "desc" ? "Newest ↓" : "Oldest ↑";
        loadTable(selectedTable, true);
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
    },

    onActivate() {
      loadOverview(false);
    },

    refresh() {
      return loadOverview(false);
    },

    render() {
      // Database overview is fetched lazily on tab activation or manual refresh
      // so the 10-second live SOC polling stays lightweight.
    }
  };
}
