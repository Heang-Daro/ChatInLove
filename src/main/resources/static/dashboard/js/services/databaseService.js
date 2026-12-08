/**
 * Admin Database & Flyway Migration Explorer API service (SRP / ISP).
 */
export function createDatabaseService(apiClient) {
  function triggerBrowserDownload(blob, filename) {
    const objectUrl = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = objectUrl;
    anchor.download = filename;
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
    setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
  }

  return {
    fetchOverview() {
      return apiClient.get("/api/admin/database/overview");
    },

    fetchTableRows(tableName, { page = 0, size = 25, search = "", sortBy = "", sortDir = "desc" } = {}) {
      const qs = new URLSearchParams();
      qs.set("page", String(page));
      qs.set("size", String(size));
      qs.set("sortDir", sortDir);
      if (search) qs.set("search", search);
      if (sortBy) qs.set("sortBy", sortBy);
      return apiClient.get(`/api/admin/database/tables/${encodeURIComponent(tableName)}/rows?${qs.toString()}`);
    },

    async exportTable(tableName, { format = "csv", search = "", limit = 1000 } = {}) {
      const qs = new URLSearchParams();
      qs.set("format", format);
      qs.set("limit", String(limit));
      if (search) qs.set("search", search);
      const { blob, filename } = await apiClient.download(
        `/api/admin/database/tables/${encodeURIComponent(tableName)}/export?${qs.toString()}`
      );
      triggerBrowserDownload(blob, filename);
      return filename;
    },

    async exportSchemaSnapshot() {
      const { blob, filename } = await apiClient.download("/api/admin/database/migrations/export");
      triggerBrowserDownload(blob, filename);
      return filename;
    }
  };
}
