package org.dr.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.dr.model.User;
import org.dr.model.enums.SecuritySeverity;
import org.dr.service.AdminDatabaseService;
import org.dr.service.SocSecurityService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * ADMIN-only endpoints for inspecting database tables, filtering by Flyway migration version,
 * browsing paginated table rows, and downloading CSV/JSON exports.
 */
@RestController
@RequestMapping("/api/admin/database")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminDatabaseController {

    private final AdminDatabaseService adminDatabaseService;
    private final SocSecurityService socSecurityService;

    @GetMapping("/overview")
    public ResponseEntity<Object> getOverview(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        return ResponseEntity.ok(adminDatabaseService.getDatabaseOverview());
    }

    @GetMapping("/tables/{tableName}/rows")
    public ResponseEntity<Object> getTableRows(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String tableName,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;
        Map<String, Object> data = adminDatabaseService.getTableData(tableName, page, size, search, sortBy, sortDir);
        socSecurityService.auditAdminAction(
                "DATABASE_TABLE_READ",
                principal.getEmail(),
                SocSecurityService.extractClientIp(request),
                "/api/admin/database/tables/" + tableName + "/rows",
                "SUCCESS",
                "page=" + page + " size=" + size,
                SecuritySeverity.LOW,
                false
        );
        return ResponseEntity.ok(data);
    }

    @GetMapping("/tables/{tableName}/export")
    public ResponseEntity<Object> exportTable(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request,
            @PathVariable String tableName,
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "1000") int limit) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;

        String ip = SocSecurityService.extractClientIp(request);
        AdminDatabaseService.ExportPayload payload = adminDatabaseService.exportTableData(
                tableName, format, search, limit, principal.getEmail(), ip);

        return buildDownloadResponse(payload);
    }

    @GetMapping("/migrations/export")
    public ResponseEntity<Object> exportSchemaAndMigrations(
            @AuthenticationPrincipal User principal,
            HttpServletRequest request) {
        ResponseEntity<Object> guard = checkAdmin(principal, request);
        if (guard != null) return guard;

        String ip = SocSecurityService.extractClientIp(request);
        AdminDatabaseService.ExportPayload payload = adminDatabaseService.exportSchemaSnapshot(
                principal.getEmail(), ip);

        return buildDownloadResponse(payload);
    }

    private ResponseEntity<Object> buildDownloadResponse(AdminDatabaseService.ExportPayload payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(payload.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(payload.filename(), StandardCharsets.UTF_8)
                .build());
        headers.add("Access-Control-Expose-Headers", "Content-Disposition");
        return ResponseEntity.ok().headers(headers).body(payload.content());
    }

    private ResponseEntity<Object> checkAdmin(User principal, HttpServletRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!socSecurityService.verifyAdminAccess(principal, request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "status", "403",
                    "error", "FORBIDDEN",
                    "message", "Admin role required"
            ));
        }
        return null;
    }
}
