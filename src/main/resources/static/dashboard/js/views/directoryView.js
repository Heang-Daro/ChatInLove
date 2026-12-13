import { escapeHtml, formatTime, initials } from "../core/formatters.js";
import { renderTable } from "../ui/table.js";
import { createPaginationController } from "../ui/pagination.js";

/**
 * Users & Conversations directory view with Spring Data Pageable server-side pagination (SRP / LSP).
 */
export function createDirectoryView({ dashboardService, toast }) {
  let selectedUserFilter = "ALL";
  let userSearchTerm = "";
  let convSearchTerm = "";

  let usersPagination = null;
  let convsPagination = null;

  async function loadUsers({ page = 0, size = 10, requestId } = {}) {
    renderTable("usersTable", ["អ្នកប្រើប្រាស់", "តួនាទី", "Push Token", "ស្ថានភាព", "ថ្ងៃចុះឈ្មោះ"], [], "កំពុងផ្ទុកទិន្នន័យអ្នកប្រើប្រាស់...");

    try {
      const data = await dashboardService.fetchUsers({
        page,
        size,
        search: userSearchTerm,
        filter: selectedUserFilter
      });

      if (requestId && !usersPagination.isLatestRequest(requestId)) return;

      const users = data.content || data.rows || [];
      renderTable(
        "usersTable",
        ["អ្នកប្រើប្រាស់", "តួនាទី", "Push Token", "ស្ថានភាព", "ថ្ងៃចុះឈ្មោះ"],
        users.map((u) => [
          `<div class="user-cell"><span class="avatar avatar-sm">${escapeHtml(initials(u.username))}</span><div><div class="user-cell-name">${escapeHtml(u.username)}</div><div class="user-cell-sub">${escapeHtml(u.email)}</div></div></div>`,
          `<span class="pill ${u.role === "ADMIN" ? "accent" : ""}">${escapeHtml(u.role)}</span>`,
          u.hasFcmToken ? `<span class="pill ok">FCM រួចរាល់</span>` : `<span class="pill warn">គ្មាន</span>`,
          u.online ? `<span class="pill ok"><span class="dot"></span>អនឡាញ</span>` : `<span class="pill">អូហ្វឡាញ</span>`,
          formatTime(u.createdAt)
        ]),
        "មិនរកឃើញអ្នកប្រើប្រាស់ដែលត្រូវគ្នានោះទេ"
      );

      usersPagination.render(data);
    } catch (err) {
      const el = document.getElementById("usersTable");
      if (el) {
        el.innerHTML =
          `<div class="empty-state-stack">` +
            `<span>បរាជ័យក្នុងការផ្ទុកទិន្នន័យអ្នកប្រើប្រាស់</span>` +
            `<button type="button" class="btn btn-sm" id="retryUsersBtn">ព្យាយាមម្តងទៀត</button>` +
          `</div>`;
        document.getElementById("retryUsersBtn")?.addEventListener("click", () => {
          loadUsers({ page, size, requestId: usersPagination?.nextRequestId() });
        });
      }
      if (err.status !== 401 && err.status !== 403) {
        toast?.show("បរាជ័យក្នុងការផ្ទុកទិន្នន័យអ្នកប្រើប្រាស់", "danger");
      }
    }
  }

  async function loadConversations({ page = 0, size = 10, requestId } = {}) {
    renderTable("conversationsTable", ["ការសន្ទនា", "ប្រភេទ", "ស្ថានភាព", "រូបភាពផ្ទៃខាងក្រោយ", "សារចុងក្រោយ"], [], "កំពុងផ្ទុកទិន្នន័យការសន្ទនា...");

    try {
      const data = await dashboardService.fetchConversations({
        page,
        size,
        search: convSearchTerm
      });

      if (requestId && !convsPagination.isLatestRequest(requestId)) return;

      const convs = data.content || data.rows || [];
      renderTable(
        "conversationsTable",
        ["ការសន្ទនា", "ប្រភេទ", "ស្ថានភាព", "រូបភាពផ្ទៃខាងក្រោយ", "សារចុងក្រោយ"],
        convs.map((c) => [
          `<span class="user-cell-name">${escapeHtml(c.name)}</span>`,
          `<span class="pill ${c.type === "GROUP" ? "accent" : ""}">${escapeHtml(c.type)}</span>`,
          `<span class="pill ok">${escapeHtml(c.status)}</span>`,
          c.backgroundTemplate ? `<code>${escapeHtml(c.backgroundTemplate)}</code>` : "—",
          formatTime(c.lastMessageAt || c.updatedAt)
        ]),
        "មិនរកឃើញការសន្ទនាដែលត្រូវគ្នានោះទេ"
      );

      convsPagination.render(data);
    } catch (err) {
      const el = document.getElementById("conversationsTable");
      if (el) {
        el.innerHTML =
          `<div class="empty-state-stack">` +
            `<span>បរាជ័យក្នុងការផ្ទុកទិន្នន័យការសន្ទនា</span>` +
            `<button type="button" class="btn btn-sm" id="retryConvsBtn">ព្យាយាមម្តងទៀត</button>` +
          `</div>`;
        document.getElementById("retryConvsBtn")?.addEventListener("click", () => {
          loadConversations({ page, size, requestId: convsPagination?.nextRequestId() });
        });
      }
      if (err.status !== 401 && err.status !== 403) {
        toast?.show("បរាជ័យក្នុងការផ្ទុកទិន្នន័យការសន្ទនា", "danger");
      }
    }
  }

  return {
    id: "directory",
    title: "អ្នកប្រើប្រាស់ & ឆាត",

    mount({ toast: t }) {
      usersPagination = createPaginationController({
        containerId: "usersPaginationBar",
        onPageChange: ({ page, size, requestId }) => loadUsers({ page, size, requestId })
      });

      convsPagination = createPaginationController({
        containerId: "convsPaginationBar",
        onPageChange: ({ page, size, requestId }) => loadConversations({ page, size, requestId })
      });

      document.querySelectorAll("#userFilterChips .chip").forEach((chip) => {
        chip.addEventListener("click", () => {
          selectedUserFilter = chip.dataset.uf;
          document.querySelectorAll("#userFilterChips .chip").forEach((c) => c.classList.toggle("active", c === chip));
          const reqId = usersPagination.nextRequestId();
          loadUsers({ page: 0, size: usersPagination.getPageSize(), requestId: reqId });
        });
      });

      let userSearchTimeout;
      document.getElementById("userSearchInput")?.addEventListener("input", (e) => {
        clearTimeout(userSearchTimeout);
        userSearchTimeout = setTimeout(() => {
          userSearchTerm = e.target.value.trim();
          const reqId = usersPagination.nextRequestId();
          loadUsers({ page: 0, size: usersPagination.getPageSize(), requestId: reqId });
        }, 300);
      });

      let convSearchTimeout;
      document.getElementById("convSearchInput")?.addEventListener("input", (e) => {
        clearTimeout(convSearchTimeout);
        convSearchTimeout = setTimeout(() => {
          convSearchTerm = e.target.value.trim();
          const reqId = convsPagination.nextRequestId();
          loadConversations({ page: 0, size: convsPagination.getPageSize(), requestId: reqId });
        }, 300);
      });
    },

    onActivate() {
      const reqIdUser = usersPagination?.nextRequestId();
      const reqIdConv = convsPagination?.nextRequestId();
      loadUsers({
        page: usersPagination?.getCurrentPage() || 0,
        size: usersPagination?.getPageSize() || 10,
        requestId: reqIdUser
      });
      loadConversations({
        page: convsPagination?.getCurrentPage() || 0,
        size: convsPagination?.getPageSize() || 10,
        requestId: reqIdConv
      });
    },

    render() {}
  };
}
