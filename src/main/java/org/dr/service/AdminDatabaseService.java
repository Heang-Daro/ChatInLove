package org.dr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.exception.ResourceNotFoundException;
import org.dr.model.enums.SecuritySeverity;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only Admin Database & Flyway Migration Explorer service.
 * <ul>
 *   <li>Discovers live tables, row counts, column schemas, and PostgreSQL sizes safely via JDBC metadata.</li>
 *   <li>Correlates Flyway migration files ({@code V*.sql}) and {@code flyway_schema_history} with affected tables
 *       so admins can filter tables by migration version.</li>
 *   <li>Provides SQL-injection-proof paginated table browsing and CSV/JSON export with sensitive-column redaction.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminDatabaseService {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9_]+$");
    private static final Pattern MIGRATION_FILENAME = Pattern.compile("^V(\\d+(?:\\.\\d+)*)[_]+(.+)\\.sql$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CREATE_TABLE_PATTERN = Pattern.compile(
            "(?i)\\bCREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?(?:[a-zA-Z0-9_]+\\.)?\"?([a-zA-Z0-9_]+)\"?");
    private static final Pattern ALTER_TABLE_PATTERN = Pattern.compile(
            "(?i)\\bALTER\\s+TABLE\\s+(?:IF\\s+EXISTS\\s+)?(?:ONLY\\s+)?(?:[a-zA-Z0-9_]+\\.)?\"?([a-zA-Z0-9_]+)\"?");
    private static final Pattern CREATE_INDEX_PATTERN = Pattern.compile(
            "(?i)\\bCREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+(?:CONCURRENTLY\\s+)?(?:IF\\s+NOT\\s+EXISTS\\s+)?[a-zA-Z0-9_\"\\.]*\\s+ON\\s+(?:ONLY\\s+)?(?:[a-zA-Z0-9_]+\\.)?\"?([a-zA-Z0-9_]+)\"?");

    private static final Set<String> FULL_REDACT_COLUMNS = Set.of(
            "password_hash", "refresh_token_hash"
    );
    private static final Set<String> MASK_PREFIX_COLUMNS = Set.of(
            "bot_token", "bot_token_hash", "webhook_secret", "fcm_token", "voip_token"
    );

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final SocSecurityService socSecurityService;
    private final ObjectMapper objectMapper;

    public Map<String, Object> getDatabaseOverview() {
        DbContext ctx = inspectDbContext();
        List<MigrationRecord> migrations = loadMigrations(ctx);
        Map<String, TableMigrationMeta> tableMigMeta = buildTableMigrationIndex(migrations);

        List<String> tableNames = listSchemaTables(ctx);
        Map<String, TableSizeInfo> pgSizes = ctx.isPostgres() ? fetchPostgresTableSizes(ctx.schema()) : Map.of();

        List<Map<String, Object>> tableRows = new ArrayList<>();
        long totalRowsAcrossTables = 0;

        for (String tableName : tableNames) {
            long rowCount = countTableRowsSafe(tableName, ctx);
            totalRowsAcrossTables += Math.max(0, rowCount);
            int columnCount = countColumnsSafe(ctx, tableName);

            TableMigrationMeta meta = tableMigMeta.get(tableName.toLowerCase(Locale.ROOT));
            List<String> versions = new ArrayList<>();
            if (meta != null) {
                versions.addAll(meta.touchedVersions());
            }
            // Also include any global migration (e.g. V7 UTC timestamptz) if table existed beforehand
            for (MigrationRecord m : migrations) {
                if (m.allTablesAffected()
                        && !"flyway_schema_history".equalsIgnoreCase(tableName)
                        && !versions.contains(m.version())
                        && (meta == null || compareVersions(meta.introducedInVersion(), m.version()) <= 0)) {
                    versions.add(m.version());
                }
            }
            versions.sort(AdminDatabaseService::compareVersions);

            String introducedIn = (meta != null && meta.introducedInVersion() != null)
                    ? "V" + meta.introducedInVersion()
                    : ("flyway_schema_history".equalsIgnoreCase(tableName) ? "Flyway" : "JPA");
            String latestVersion = versions.isEmpty() ? introducedIn : "V" + versions.get(versions.size() - 1);

            TableSizeInfo sizeInfo = pgSizes.get(tableName.toLowerCase(Locale.ROOT));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tableName", tableName);
            row.put("rowCount", rowCount);
            row.put("columnCount", columnCount);
            row.put("sizeBytes", sizeInfo != null ? sizeInfo.bytes() : null);
            row.put("sizePretty", sizeInfo != null ? sizeInfo.pretty() : "—");
            row.put("introducedInVersion", introducedIn);
            row.put("latestMigrationVersion", latestVersion);
            row.put("migrationVersions", versions.stream().map(v -> "V" + v).toList());
            tableRows.add(row);
        }

        // Convert migrations to DTO maps (newest first for convenient viewing)
        List<Map<String, Object>> migrationDtos = new ArrayList<>();
        List<MigrationRecord> sortedDesc = new ArrayList<>(migrations);
        sortedDesc.sort((a, b) -> compareVersions(b.version(), a.version()));
        for (MigrationRecord m : sortedDesc) {
            List<String> affected = m.allTablesAffected()
                    ? tableNames.stream().filter(t -> !"flyway_schema_history".equalsIgnoreCase(t)).toList()
                    : new ArrayList<>(m.affectedTables());
            Map<String, Object> dto = new LinkedHashMap<>();
            dto.put("version", "V" + m.version());
            dto.put("rawVersion", m.version());
            dto.put("description", m.description());
            dto.put("script", m.script());
            dto.put("applied", m.applied());
            dto.put("success", m.success());
            dto.put("installedOn", m.installedOn());
            dto.put("executionTimeMs", m.executionTimeMs());
            dto.put("createdTables", new ArrayList<>(m.createdTables()));
            dto.put("alteredTables", new ArrayList<>(m.alteredTables()));
            dto.put("affectedTables", affected);
            dto.put("allTablesAffected", m.allTablesAffected());
            migrationDtos.add(dto);
        }

        String latestMigration = sortedDesc.isEmpty() ? "—" : "V" + sortedDesc.get(0).version();
        long appliedCount = migrations.stream().filter(MigrationRecord::applied).count();

        Map<String, Object> dbInfo = new LinkedHashMap<>();
        dbInfo.put("productName", ctx.productName());
        dbInfo.put("productVersion", ctx.productVersion());
        dbInfo.put("schema", ctx.schema());
        dbInfo.put("isPostgres", ctx.isPostgres());
        dbInfo.put("databaseSizePretty", ctx.isPostgres() ? fetchPostgresDatabaseSizePretty() : "In-Memory");

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("tableCount", tableRows.size());
        summary.put("totalRows", totalRowsAcrossTables);
        summary.put("migrationCount", migrations.size());
        summary.put("appliedMigrations", appliedCount);
        summary.put("latestMigrationVersion", latestMigration);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", Instant.now());
        result.put("database", dbInfo);
        result.put("summary", summary);
        result.put("migrations", migrationDtos);
        result.put("tables", tableRows);
        return result;
    }

    public Map<String, Object> getTableData(String rawTableName,
                                            int page,
                                            int size,
                                            String search,
                                            String sortBy,
                                            String sortDir) {
        DbContext ctx = inspectDbContext();
        String tableName = requireValidTableName(rawTableName, ctx);
        List<ColumnInfo> columns = loadTableColumns(ctx, tableName);

        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(size, 1), 100);
        int offset = safePage * safeSize;

        String orderByCol = resolveOrderColumn(columns, sortBy);
        String direction = "asc".equalsIgnoreCase(sortDir) ? "ASC" : "DESC";

        QueryFilter filter = buildSearchFilter(columns, search, ctx.isPostgres());
        String quotedTable = quoteIdent(tableName, ctx.isPostgres());

        String countSql = "SELECT COUNT(*) FROM " + quotedTable + filter.whereClause();
        Long totalRowsObj = jdbcTemplate.queryForObject(countSql, Long.class, filter.params().toArray());
        long totalRows = totalRowsObj != null ? totalRowsObj : 0L;

        StringBuilder dataSql = new StringBuilder("SELECT * FROM ")
                .append(quotedTable)
                .append(filter.whereClause());
        if (orderByCol != null) {
            dataSql.append(" ORDER BY ")
                    .append(quoteIdent(orderByCol, ctx.isPostgres()))
                    .append(" ")
                    .append(direction);
        }
        dataSql.append(" LIMIT ? OFFSET ?");

        List<Object> queryParams = new ArrayList<>(filter.params());
        queryParams.add(safeSize);
        queryParams.add(offset);

        List<Map<String, Object>> rows = jdbcTemplate.query(
                dataSql.toString(),
                (rs, rowNum) -> extractSanitizedRow(rs, columns),
                queryParams.toArray()
        );

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("tableName", tableName);
        response.put("content", rows);
        response.put("rows", rows);
        response.put("number", safePage);
        response.put("page", safePage);
        response.put("size", safeSize);
        response.put("totalElements", totalRows);
        response.put("totalRows", totalRows);
        response.put("totalPages", (int) Math.ceil((double) totalRows / safeSize));
        response.put("sortBy", orderByCol);
        response.put("sortDir", direction.toLowerCase(Locale.ROOT));
        response.put("columns", columns.stream().map(ColumnInfo::toMap).toList());
        return response;
    }

    public ExportPayload exportTableData(String rawTableName,
                                         String format,
                                         String search,
                                         int limit,
                                         String adminEmail,
                                         String clientIp) {
        DbContext ctx = inspectDbContext();
        String tableName = requireValidTableName(rawTableName, ctx);
        List<ColumnInfo> columns = loadTableColumns(ctx, tableName);

        int safeLimit = Math.min(Math.max(limit, 1), 5000);
        String orderByCol = resolveOrderColumn(columns, null);
        QueryFilter filter = buildSearchFilter(columns, search, ctx.isPostgres());
        String quotedTable = quoteIdent(tableName, ctx.isPostgres());

        StringBuilder sql = new StringBuilder("SELECT * FROM ")
                .append(quotedTable)
                .append(filter.whereClause());
        if (orderByCol != null) {
            sql.append(" ORDER BY ").append(quoteIdent(orderByCol, ctx.isPostgres())).append(" DESC");
        }
        sql.append(" LIMIT ?");

        List<Object> params = new ArrayList<>(filter.params());
        params.add(safeLimit);

        List<Map<String, Object>> rows = jdbcTemplate.query(
                sql.toString(),
                (rs, rowNum) -> extractSanitizedRow(rs, columns),
                params.toArray()
        );

        boolean asCsv = "csv".equalsIgnoreCase(format);
        String ext = asCsv ? "csv" : "json";
        String contentType = asCsv ? "text/csv; charset=UTF-8" : "application/json; charset=UTF-8";
        String filename = tableName + "_" + Instant.now().toString().replaceAll("[:.]", "-") + "." + ext;

        byte[] contentBytes;
        if (asCsv) {
            contentBytes = buildCsvBytes(columns, rows);
        } else {
            try {
                Map<String, Object> envelope = new LinkedHashMap<>();
                envelope.put("table", tableName);
                envelope.put("exportedAt", Instant.now().toString());
                envelope.put("rowCount", rows.size());
                envelope.put("columns", columns.stream().map(ColumnInfo::name).toList());
                envelope.put("rows", rows);
                contentBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(envelope);
            } catch (Exception e) {
                throw new IllegalStateException("Failed to serialize JSON export", e);
            }
        }

        String exportDetails = "Exported " + rows.size() + " row(s) from table '" + tableName + "' as " + ext.toUpperCase(Locale.ROOT);
        socSecurityService.auditAdminAction(
                "DATABASE_DATA_EXPORTED",
                adminEmail,
                clientIp,
                "/api/admin/database/tables/" + tableName + "/export",
                "SUCCESS",
                exportDetails,
                SecuritySeverity.MEDIUM,
                true
        );

        return new ExportPayload(filename, contentType, contentBytes);
    }

    public ExportPayload exportSchemaSnapshot(String adminEmail, String clientIp) {
        Map<String, Object> overview = getDatabaseOverview();
        try {
            byte[] bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(overview);
            String filename = "chatinlove_schema_migrations_" + Instant.now().toString().replaceAll("[:.]", "-") + ".json";
            socSecurityService.auditAdminAction(
                    "DATABASE_SCHEMA_EXPORTED",
                    adminEmail,
                    clientIp,
                    "/api/admin/database/migrations/export",
                    "SUCCESS",
                    "Exported database schema and Flyway migration history snapshot",
                    SecuritySeverity.LOW,
                    true
            );
            return new ExportPayload(filename, "application/json; charset=UTF-8", bytes);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize schema export", e);
        }
    }

    // ── Metadata & Migration Parsing Helpers ───────────────────────────────────

    private DbContext inspectDbContext() {
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData md = conn.getMetaData();
            String product = md.getDatabaseProductName();
            String version = md.getDatabaseProductVersion();
            boolean isPg = product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
            String schema = conn.getSchema();
            if (schema == null || schema.isBlank()) {
                schema = isPg ? "public" : "PUBLIC";
            }
            return new DbContext(product, version, schema, isPg);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not inspect database metadata: " + e.getMessage(), e);
        }
    }

    private List<String> listSchemaTables(DbContext ctx) {
        List<String> tables = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData md = conn.getMetaData();
            try (ResultSet rs = md.getTables(null, ctx.schema(), "%", new String[]{"TABLE"})) {
                while (rs.next()) {
                    String name = rs.getString("TABLE_NAME");
                    if (name != null && SAFE_IDENTIFIER.matcher(name).matches()) {
                        tables.add(ctx.isPostgres() ? name : name.toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (SQLException e) {
            log.warn("[AdminDB] Failed listing tables: {}", e.getMessage());
        }
        Collections.sort(tables);
        return tables;
    }

    private String requireValidTableName(String rawTableName, DbContext ctx) {
        if (rawTableName == null || !SAFE_IDENTIFIER.matcher(rawTableName.trim()).matches()) {
            throw new ResourceNotFoundException("Invalid table name");
        }
        String candidate = rawTableName.trim();
        for (String existing : listSchemaTables(ctx)) {
            if (existing.equalsIgnoreCase(candidate)) {
                return existing;
            }
        }
        throw new ResourceNotFoundException("Table not found: " + candidate);
    }

    private List<ColumnInfo> loadTableColumns(DbContext ctx, String tableName) {
        Set<String> primaryKeys = new HashSet<>();
        List<ColumnInfo> columns = new ArrayList<>();
        String lookupTable = ctx.isPostgres() ? tableName : tableName.toUpperCase(Locale.ROOT);

        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData md = conn.getMetaData();
            try (ResultSet pkRs = md.getPrimaryKeys(null, ctx.schema(), lookupTable)) {
                while (pkRs.next()) {
                    String col = pkRs.getString("COLUMN_NAME");
                    if (col != null) primaryKeys.add(col.toLowerCase(Locale.ROOT));
                }
            }
            try (ResultSet colRs = md.getColumns(null, ctx.schema(), lookupTable, "%")) {
                while (colRs.next()) {
                    String rawName = colRs.getString("COLUMN_NAME");
                    if (rawName == null) continue;
                    String normalized = rawName.toLowerCase(Locale.ROOT);
                    String typeName = colRs.getString("TYPE_NAME");
                    int nullableInt = colRs.getInt("NULLABLE");
                    String defaultVal = colRs.getString("COLUMN_DEF");
                    boolean sensitive = FULL_REDACT_COLUMNS.contains(normalized) || MASK_PREFIX_COLUMNS.contains(normalized);
                    columns.add(new ColumnInfo(
                            normalized,
                            typeName != null ? typeName : "VARCHAR",
                            nullableInt != DatabaseMetaData.columnNoNulls,
                            primaryKeys.contains(normalized),
                            defaultVal,
                            sensitive
                    ));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed loading columns for " + tableName + ": " + e.getMessage(), e);
        }
        return columns;
    }

    private int countColumnsSafe(DbContext ctx, String tableName) {
        try {
            return loadTableColumns(ctx, tableName).size();
        } catch (Exception e) {
            return 0;
        }
    }

    private long countTableRowsSafe(String tableName, DbContext ctx) {
        try {
            Long cnt = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + quoteIdent(tableName, ctx.isPostgres()),
                    Long.class
            );
            return cnt != null ? cnt : 0L;
        } catch (Exception e) {
            log.debug("[AdminDB] Count failed for {}: {}", tableName, e.getMessage());
            return 0L;
        }
    }

    private Map<String, TableSizeInfo> fetchPostgresTableSizes(String schema) {
        Map<String, TableSizeInfo> map = new HashMap<>();
        try {
            jdbcTemplate.query(
                    "SELECT tablename, " +
                    "pg_total_relation_size(quote_ident(schemaname) || '.' || quote_ident(tablename)) AS total_bytes, " +
                    "pg_size_pretty(pg_total_relation_size(quote_ident(schemaname) || '.' || quote_ident(tablename))) AS pretty_size " +
                    "FROM pg_tables WHERE schemaname = ?",
                    rs -> {
                        String tbl = rs.getString("tablename");
                        long bytes = rs.getLong("total_bytes");
                        String pretty = rs.getString("pretty_size");
                        if (tbl != null) {
                            map.put(tbl.toLowerCase(Locale.ROOT), new TableSizeInfo(bytes, pretty));
                        }
                    },
                    schema
            );
        } catch (Exception e) {
            log.debug("[AdminDB] Could not fetch Postgres table sizes: {}", e.getMessage());
        }
        return map;
    }

    private String fetchPostgresDatabaseSizePretty() {
        try {
            String pretty = jdbcTemplate.queryForObject(
                    "SELECT pg_size_pretty(pg_database_size(current_database()))",
                    String.class
            );
            return pretty != null ? pretty : "—";
        } catch (Exception e) {
            return "—";
        }
    }

    private List<MigrationRecord> loadMigrations(DbContext ctx) {
        Map<String, MigrationRecord> byVersion = new LinkedHashMap<>();

        // 1. Parse classpath Flyway SQL migration scripts to map versions -> created/altered tables
        try {
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            Resource[] resources = resolver.getResources("classpath*:db/migration/V*.sql");
            for (Resource resource : resources) {
                String filename = resource.getFilename();
                if (filename == null) continue;
                Matcher m = MIGRATION_FILENAME.matcher(filename);
                if (!m.matches()) continue;

                String version = m.group(1);
                String desc = m.group(2).replace('_', ' ').trim();
                String sql = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                ParsedSqlTables parsed = parseSqlTables(sql);

                byVersion.put(version, new MigrationRecord(
                        version,
                        desc,
                        filename,
                        false,
                        null,
                        null,
                        null,
                        parsed.createdTables(),
                        parsed.alteredTables(),
                        parsed.allTablesAffected()
                ));
            }
        } catch (IOException e) {
            log.warn("[AdminDB] Could not scan classpath migrations: {}", e.getMessage());
        }

        // 2. Overlay runtime status from flyway_schema_history if present
        try {
            jdbcTemplate.query(
                    "SELECT version, description, script, installed_on, execution_time, success " +
                    "FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank ASC",
                    rs -> {
                        String version = rs.getString("version");
                        if (version == null || version.isBlank()) return;
                        String desc = rs.getString("description");
                        String script = rs.getString("script");
                        Timestamp installedTs = rs.getTimestamp("installed_on");
                        Instant installedOn = installedTs != null ? installedTs.toInstant() : null;
                        int execMs = rs.getInt("execution_time");
                        boolean success = rs.getBoolean("success");

                        MigrationRecord existing = byVersion.get(version);
                        if (existing != null) {
                            byVersion.put(version, new MigrationRecord(
                                    version,
                                    desc != null && !desc.isBlank() ? desc : existing.description(),
                                    script != null && !script.isBlank() ? script : existing.script(),
                                    true,
                                    success,
                                    installedOn,
                                    execMs,
                                    existing.createdTables(),
                                    existing.alteredTables(),
                                    existing.allTablesAffected()
                            ));
                        } else {
                            byVersion.put(version, new MigrationRecord(
                                    version,
                                    desc != null ? desc : "",
                                    script != null ? script : "",
                                    true,
                                    success,
                                    installedOn,
                                    execMs,
                                    Set.of(),
                                    Set.of(),
                                    false
                            ));
                        }
                    }
            );
        } catch (Exception e) {
            log.debug("[AdminDB] flyway_schema_history not available (e.g. H2 test): {}", e.getMessage());
        }

        List<MigrationRecord> list = new ArrayList<>(byVersion.values());
        list.sort((a, b) -> compareVersions(a.version(), b.version()));
        return list;
    }

    static ParsedSqlTables parseSqlTables(String rawSql) {
        if (rawSql == null || rawSql.isBlank()) {
            return new ParsedSqlTables(Set.of(), Set.of(), false);
        }
        // Strip SQL comments so commented-out examples are not misread as DDL
        String cleaned = rawSql
                .replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("(?m)--.*$", " ");

        Set<String> created = new LinkedHashSet<>();
        Set<String> altered = new LinkedHashSet<>();

        Matcher cm = CREATE_TABLE_PATTERN.matcher(cleaned);
        while (cm.find()) {
            String tbl = cm.group(1).toLowerCase(Locale.ROOT);
            if (!isSqlKeyword(tbl)) created.add(tbl);
        }

        Matcher am = ALTER_TABLE_PATTERN.matcher(cleaned);
        while (am.find()) {
            String tbl = am.group(1).toLowerCase(Locale.ROOT);
            if (!isSqlKeyword(tbl) && !created.contains(tbl)) altered.add(tbl);
        }

        Matcher im = CREATE_INDEX_PATTERN.matcher(cleaned);
        while (im.find()) {
            String tbl = im.group(1).toLowerCase(Locale.ROOT);
            if (!isSqlKeyword(tbl) && !created.contains(tbl)) altered.add(tbl);
        }

        boolean allTablesAffected = cleaned.toLowerCase(Locale.ROOT).contains("information_schema.tables")
                && cleaned.toLowerCase(Locale.ROOT).contains("execute format");

        return new ParsedSqlTables(created, altered, allTablesAffected);
    }

    private static boolean isSqlKeyword(String token) {
        return token.equals("if") || token.equals("exists") || token.equals("only") || token.equals("table");
    }

    private Map<String, TableMigrationMeta> buildTableMigrationIndex(List<MigrationRecord> migrations) {
        Map<String, String> introduced = new HashMap<>();
        Map<String, Set<String>> touched = new HashMap<>();

        for (MigrationRecord m : migrations) {
            for (String t : m.createdTables()) {
                introduced.putIfAbsent(t, m.version());
                touched.computeIfAbsent(t, k -> new LinkedHashSet<>()).add(m.version());
            }
            for (String t : m.alteredTables()) {
                touched.computeIfAbsent(t, k -> new LinkedHashSet<>()).add(m.version());
            }
        }

        Map<String, TableMigrationMeta> index = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : touched.entrySet()) {
            index.put(entry.getKey(), new TableMigrationMeta(
                    introduced.get(entry.getKey()),
                    new ArrayList<>(entry.getValue())
            ));
        }
        return index;
    }

    // ── Query, Redaction & CSV Helpers ─────────────────────────────────────────

    private QueryFilter buildSearchFilter(List<ColumnInfo> columns, String search, boolean isPostgres) {
        if (search == null || search.isBlank()) {
            return new QueryFilter("", List.of());
        }
        String likePattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
        List<String> predicates = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        String castType = isPostgres ? "TEXT" : "VARCHAR";

        for (ColumnInfo col : columns) {
            if (col.sensitive()) continue;
            predicates.add("LOWER(CAST(" + quoteIdent(col.name(), isPostgres) + " AS " + castType + ")) LIKE ?");
            params.add(likePattern);
        }

        if (predicates.isEmpty()) {
            return new QueryFilter("", List.of());
        }
        return new QueryFilter(" WHERE " + String.join(" OR ", predicates), params);
    }

    private String resolveOrderColumn(List<ColumnInfo> columns, String requestedSortBy) {
        if (requestedSortBy != null && !requestedSortBy.isBlank()) {
            for (ColumnInfo col : columns) {
                if (col.name().equalsIgnoreCase(requestedSortBy.trim())) {
                    return col.name();
                }
            }
        }
        for (String preferred : List.of("created_at", "updated_at", "blocked_at", "installed_rank", "started_at")) {
            for (ColumnInfo col : columns) {
                if (col.name().equalsIgnoreCase(preferred)) return col.name();
            }
        }
        for (ColumnInfo col : columns) {
            if (col.primaryKey()) return col.name();
        }
        return columns.isEmpty() ? null : columns.get(0).name();
    }

    private Map<String, Object> extractSanitizedRow(ResultSet rs, List<ColumnInfo> columns) throws SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        ResultSetMetaData rsMeta = rs.getMetaData();
        int colCount = rsMeta.getColumnCount();

        for (int i = 1; i <= colCount; i++) {
            String colName = rsMeta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            Object raw = rs.getObject(i);
            row.put(colName, sanitizeCellValue(colName, raw));
        }
        return row;
    }

    private Object sanitizeCellValue(String colName, Object raw) {
        if (raw == null) return null;

        if (FULL_REDACT_COLUMNS.contains(colName)) {
            return "***REDACTED***";
        }
        if (MASK_PREFIX_COLUMNS.contains(colName)) {
            String s = String.valueOf(raw);
            if (s.isBlank()) return "";
            int visible = Math.min(8, s.length());
            return s.substring(0, visible) + "***";
        }

        if (raw instanceof Timestamp ts) {
            return ts.toInstant().toString();
        }
        if (raw instanceof OffsetDateTime odt) {
            return odt.withOffsetSameInstant(ZoneOffset.UTC).toInstant().toString();
        }
        if (raw instanceof java.sql.Date d) {
            return d.toString();
        }
        if (raw instanceof byte[] bytes) {
            return "<binary " + bytes.length + " bytes>";
        }
        // Handle PostgreSQL PGobject (e.g. JSONB) cleanly without a hard compile dependency
        if (raw.getClass().getName().equals("org.postgresql.util.PGobject")) {
            return raw.toString();
        }
        return raw;
    }

    private byte[] buildCsvBytes(List<ColumnInfo> columns, List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        // UTF-8 BOM so Microsoft Excel renders Khmer/Unicode text properly
        sb.append('\uFEFF');
        List<String> headers = columns.stream().map(ColumnInfo::name).toList();
        for (int i = 0; i < headers.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(escapeCsv(headers.get(i)));
        }
        sb.append("\r\n");

        for (Map<String, Object> row : rows) {
            for (int i = 0; i < headers.size(); i++) {
                if (i > 0) sb.append(',');
                Object val = row.get(headers.get(i));
                sb.append(escapeCsv(val != null ? String.valueOf(val) : ""));
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String escapeCsv(String value) {
        if (value == null) return "";
        String safe = value;
        // Mitigate spreadsheet formula injection when CSV is opened in Excel/LibreOffice
        if (!safe.isEmpty()) {
            char first = safe.charAt(0);
            if (first == '=' || first == '+' || first == '@' || first == '\t' || first == '\r'
                    || (first == '-' && (safe.length() == 1 || !Character.isDigit(safe.charAt(1))))) {
                safe = "'" + safe;
            }
        }
        boolean needsQuotes = safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r");
        if (!needsQuotes) return safe;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }

    private static String quoteIdent(String identifier, boolean isPostgres) {
        if (!SAFE_IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Unsafe SQL identifier");
        }
        return isPostgres ? "\"" + identifier + "\"" : identifier;
    }

    static int compareVersions(String v1, String v2) {
        if (v1 == null && v2 == null) return 0;
        if (v1 == null) return -1;
        if (v2 == null) return 1;
        String[] p1 = v1.replaceFirst("(?i)^v", "").split("\\.");
        String[] p2 = v2.replaceFirst("(?i)^v", "").split("\\.");
        int max = Math.max(p1.length, p2.length);
        for (int i = 0; i < max; i++) {
            int n1 = i < p1.length ? parseIntSafe(p1[i]) : 0;
            int n2 = i < p2.length ? parseIntSafe(p2[i]) : 0;
            if (n1 != n2) return Integer.compare(n1, n2);
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ── Internal Records ───────────────────────────────────────────────────────

    private record DbContext(String productName, String productVersion, String schema, boolean isPostgres) {}
    private record TableSizeInfo(long bytes, String pretty) {}
    private record QueryFilter(String whereClause, List<Object> params) {}
    private record TableMigrationMeta(String introducedInVersion, List<String> touchedVersions) {}

    record ParsedSqlTables(Set<String> createdTables, Set<String> alteredTables, boolean allTablesAffected) {}

    private record MigrationRecord(
            String version,
            String description,
            String script,
            boolean applied,
            Boolean success,
            Instant installedOn,
            Integer executionTimeMs,
            Set<String> createdTables,
            Set<String> alteredTables,
            boolean allTablesAffected
    ) {
        Set<String> affectedTables() {
            Set<String> all = new LinkedHashSet<>(createdTables);
            all.addAll(alteredTables);
            return all;
        }
    }

    private record ColumnInfo(
            String name,
            String type,
            boolean nullable,
            boolean primaryKey,
            String defaultValue,
            boolean sensitive
    ) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", name);
            m.put("type", type);
            m.put("nullable", nullable);
            m.put("primaryKey", primaryKey);
            m.put("defaultValue", defaultValue);
            m.put("sensitive", sensitive);
            return m;
        }
    }

    public record ExportPayload(String filename, String contentType, byte[] content) {}
}
