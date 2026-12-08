/**
 * HTTP API client abstraction (DIP / SRP).
 * Services depend on this client rather than raw fetch/localStorage directly.
 */
export function createApiClient({ getToken, onUnauthorized, onForbidden }) {
  async function request(url, { method = "GET", body, auth = true } = {}) {
    const headers = {};
    if (body !== undefined) {
      headers["Content-Type"] = "application/json";
    }
    if (auth) {
      const token = getToken();
      if (token) headers["Authorization"] = `Bearer ${token}`;
    }

    const res = await fetch(url, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined
    });

    if (auth && res.status === 401) {
      onUnauthorized?.();
      throw new ApiError(401, "Session expired. Please sign in again.");
    }
    if (auth && res.status === 403) {
      onForbidden?.();
      throw new ApiError(403, "Admin access required. Add your email to ADMIN_EMAILS in Render Environment Variables.");
    }

    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new ApiError(res.status, data.message || `Request failed (${res.status})`, data);
    }
    return data;
  }

  async function download(url) {
    const headers = {};
    const token = getToken();
    if (token) headers["Authorization"] = `Bearer ${token}`;

    const res = await fetch(url, { method: "GET", headers });
    if (res.status === 401) {
      onUnauthorized?.();
      throw new ApiError(401, "Session expired. Please sign in again.");
    }
    if (res.status === 403) {
      onForbidden?.();
      throw new ApiError(403, "Admin access required.");
    }
    if (!res.ok) {
      const errData = await res.json().catch(() => ({}));
      throw new ApiError(res.status, errData.message || `Export failed (${res.status})`, errData);
    }

    const disposition = res.headers.get("Content-Disposition") || "";
    const match = disposition.match(/filename\*?=(?:UTF-8''|")?([^";]+)/i);
    const filename = match ? decodeURIComponent(match[1].replace(/"/g, "")) : "export.dat";
    const blob = await res.blob();
    return { blob, filename };
  }

  return {
    get: (url, opts) => request(url, { ...opts, method: "GET" }),
    post: (url, body, opts) => request(url, { ...opts, method: "POST", body }),
    del: (url, opts) => request(url, { ...opts, method: "DELETE" }),
    download
  };
}

export class ApiError extends Error {
  constructor(status, message, payload = null) {
    super(message);
    this.status = status;
    this.payload = payload;
  }
}
