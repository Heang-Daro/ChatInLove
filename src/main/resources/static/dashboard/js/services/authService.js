const TOKEN_KEY = "chatinlove_dashboard_jwt";

/**
 * Handles JWT token storage, local password login, and Google OAuth2 login (SRP).
 */
export function createAuthService(apiClient) {
  return {
    getToken() {
      return localStorage.getItem(TOKEN_KEY);
    },
    setToken(token) {
      localStorage.setItem(TOKEN_KEY, token);
    },
    clearToken() {
      localStorage.removeItem(TOKEN_KEY);
    },
    async loginWithPassword(email, password) {
      const data = await apiClient.post("/api/auth/login", { email, password }, { auth: false });
      const token = data.accessToken || data.token;
      if (!token) throw new Error("Login returned no access token.");
      this.setToken(token);
      return data;
    },
    async loginWithGoogle(idToken) {
      const data = await apiClient.post(
        "/api/auth/login",
        { provider: "GOOGLE", idToken },
        { auth: false }
      );
      const token = data.accessToken || data.token;
      if (!token) throw new Error("Google sign-in returned no access token.");
      this.setToken(token);
      return data;
    },
    async getOAuthConfig() {
      return apiClient.get("/api/auth/oauth-config", { auth: false });
    }
  };
}
