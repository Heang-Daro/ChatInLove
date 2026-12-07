import { escapeHtml, formatTime, initials } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";

/**
 * Users & Conversations directory tab with search & filter chips (SRP / LSP).
 */
export function createDirectoryView() {
  let selectedUserFilter = "ALL";
  let lastData = null;

  function renderUsers() {
    const users = lastData?.recentUsers || [];
    const q = (document.getElementById("userSearchInput")?.value || "").trim().toLowerCase();

    const filtered = users.filter((u) => {
      if (selectedUserFilter === "ONLINE" && !u.online) return false;
      if (selectedUserFilter === "ADMIN" && u.role !== "ADMIN") return false;
      if (selectedUserFilter === "FCM" && !u.hasFcmToken) return false;
      if (selectedUserFilter === "NO_FCM" && u.hasFcmToken) return false;
      if (q && !`${u.username} ${u.email}`.toLowerCase().includes(q)) return false;
      return true;
    });

    renderTable(
      "usersTable",
      ["User", "Role", "Push Token", "Status", "Joined"],
      filtered.map((u) => [
        `<div class="user-cell"><span class="avatar avatar-sm">${escapeHtml(initials(u.username))}</span><div><div style="font-weight:600">${escapeHtml(u.username)}</div><div class="user-cell-sub">${escapeHtml(u.email)}</div></div></div>`,
        `<span class="pill ${u.role === "ADMIN" ? "accent" : ""}">${escapeHtml(u.role)}</span>`,
        u.hasFcmToken ? `<span class="pill ok">FCM Ready</span>` : `<span class="pill warn">None</span>`,
        u.online ? `<span class="pill ok"><span class="dot"></span>Online</span>` : `<span class="pill">Offline</span>`,
        formatTime(u.createdAt)
      ]),
      "No matching users"
    );
  }

  function renderConversations() {
    const convs = lastData?.recentConversations || [];
    const q = (document.getElementById("convSearchInput")?.value || "").trim().toLowerCase();
    const filtered = convs.filter((c) => !q || `${c.name} ${c.type}`.toLowerCase().includes(q));

    renderTable(
      "conversationsTable",
      ["Conversation", "Type", "Status", "Background", "Last Message"],
      filtered.map((c) => [
        `<span style="font-weight:600">${escapeHtml(c.name)}</span>`,
        `<span class="pill ${c.type === "GROUP" ? "accent" : ""}">${escapeHtml(c.type)}</span>`,
        escapeHtml(c.status),
        c.backgroundTemplate ? `<code>${escapeHtml(c.backgroundTemplate)}</code>` : "—",
        formatTime(c.lastMessageAt)
      ]),
      "No matching conversations"
    );
  }

  return {
    id: "directory",
    title: "Users & Chats",

    mount() {
      document.querySelectorAll("#userFilterChips .chip").forEach((chip) => {
        chip.addEventListener("click", () => {
          selectedUserFilter = chip.dataset.uf;
          document.querySelectorAll("#userFilterChips .chip").forEach((c) => c.classList.toggle("active", c === chip));
          renderUsers();
        });
      });
      document.getElementById("userSearchInput")?.addEventListener("input", renderUsers);
      document.getElementById("convSearchInput")?.addEventListener("input", renderConversations);
    },

    render(data) {
      lastData = data;
      renderUsers();
      renderConversations();
    }
  };
}
