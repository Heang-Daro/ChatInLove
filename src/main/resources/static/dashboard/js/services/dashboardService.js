/**
 * Fetches dashboard overview metrics and live snapshots (SRP / ISP).
 */
export function createDashboardService(apiClient) {
  return {
    fetchOverview() {
      return apiClient.get("/api/dashboard/overview");
    }
  };
}
