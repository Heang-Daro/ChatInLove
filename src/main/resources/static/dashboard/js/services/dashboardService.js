/**
 * Fetches dashboard overview metrics, paginated users/chats, and charts (SRP / ISP).
 */
export function createDashboardService(apiClient) {
  return {
    fetchOverview() {
      return apiClient.get("/api/dashboard/overview");
    },

    fetchUsers({ page = 0, size = 10, search = "", filter = "" } = {}) {
      const qs = new URLSearchParams();
      qs.set("page", String(page));
      qs.set("size", String(size));
      if (search) qs.set("search", search);
      if (filter) qs.set("filter", filter);
      return apiClient.get(`/api/dashboard/users?${qs.toString()}`);
    },

    fetchConversations({ page = 0, size = 10, search = "" } = {}) {
      const qs = new URLSearchParams();
      qs.set("page", String(page));
      qs.set("size", String(size));
      if (search) qs.set("search", search);
      return apiClient.get(`/api/dashboard/conversations?${qs.toString()}`);
    },

    fetchCharts() {
      return apiClient.get("/api/dashboard/charts");
    },

    fetchMyAdminBots() {
      return apiClient.get("/api/dashboard/my-bots");
    },

    updateMyAdminBot(botId, payload) {
      return apiClient.post(`/api/dashboard/my-bots/${encodeURIComponent(botId)}`, payload);
    }
  };
}
