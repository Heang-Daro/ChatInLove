/**
 * SOC threat-response actions (Ban/Unban IP, Purge Spam Bots) (SRP / ISP).
 */
export function createSocService(apiClient) {
  return {
    banIp({ ipAddress, reason, durationHours }) {
      return apiClient.post("/api/soc/block-ip", {
        ipAddress,
        reason: reason || "Manual ban",
        durationHours: durationHours || null
      });
    },
    unbanIp(ipAddress) {
      return apiClient.del(`/api/soc/block-ip/${encodeURIComponent(ipAddress)}`);
    },
    purgeSpamUsers(domain) {
      return apiClient.post("/api/soc/purge-spam-users", { domain });
    }
  };
}
