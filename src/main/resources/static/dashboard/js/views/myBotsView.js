import { escapeHtml, formatTime, initials } from "../core/formatters.js";

/**
 * Admin-Owned Bots configuration view (SRP / OCP).
 * Fetches ONLY bots owned by the currently logged-in Admin account (never other users' bots).
 */
export function createMyBotsView({ dashboardService, toast }) {
  let latestRequestId = 0;
  let botsCache = [];

  const TOGGLES = [
    { key: "isOfficial", label: "Official App Bot (isOfficial)" },
    { key: "isVerified", label: "Verified Badge (isVerified)" },
    { key: "isFeatured", label: "Featured Bot (isFeatured)" },
    { key: "receiveAllGroupMessages", label: "ស្ដាប់សារ Group ទាំងអស់ (receiveAllGroupMessages)" },
    { key: "allowVoice", label: "អនុញ្ញាតសំឡេង (allowVoice)" },
    { key: "allowFiles", label: "អនុញ្ញាតឯកសារ/រូបភាព (allowFiles)" },
    { key: "allowCalls", label: "អនុញ្ញាតការហៅ (allowCalls)" },
    { key: "allowGroupInvite", label: "អនុញ្ញាតអញ្ជើញចូល Group (allowGroupInvite)" },
    { key: "isActive", label: "ដំណើរការ (isActive)" }
  ];

  function renderBots(bots) {
    const container = document.getElementById("myBotsContainer");
    const countBadge = document.getElementById("navMyBotsBadge");
    if (countBadge) {
      countBadge.textContent = String(bots.length);
    }
    if (!container) return;

    if (!bots.length) {
      container.innerHTML =
        `<div class="empty-state-stack">` +
          `<span>មិនទាន់មាន Bot ដែលជាកម្មសិទ្ធិរបស់គណនី Admin នេះទេ។</span>` +
        `</div>`;
      return;
    }

    container.innerHTML = bots
      .map((bot) => {
        const badges = [
          bot.isOfficial ? `<span class="pill accent">Official</span>` : `<span class="pill">Standard</span>`,
          bot.isVerified ? `<span class="pill ok">Verified</span>` : "",
          bot.isActive ? `<span class="pill ok">Active</span>` : `<span class="pill warn">Disabled</span>`
        ]
          .filter(Boolean)
          .join(" ");

        const toggleRows = TOGGLES.map(
          ({ key, label }) => `
            <label style="display:flex;align-items:center;justify-content:space-between;gap:12px;padding:8px 10px;border:1px solid var(--border);border-radius:10px;background:var(--bg-surface);cursor:pointer;">
              <span style="font-size:0.86rem;color:var(--text-primary);">${escapeHtml(label)}</span>
              <input type="checkbox" data-bot-toggle="${escapeHtml(bot.id)}" data-field="${escapeHtml(key)}" ${bot[key] ? "checked" : ""} />
            </label>`
        ).join("");

        return `
          <div class="card" data-my-bot-card="${escapeHtml(bot.id)}" style="margin-bottom:16px;">
            <div class="card-head" style="flex-wrap:wrap;gap:12px;">
              <div class="user-cell">
                <span class="avatar avatar-sm">${escapeHtml(initials(bot.name || bot.username))}</span>
                <div>
                  <div class="user-cell-name">${escapeHtml(bot.name)} <span style="color:var(--text-muted);font-weight:400;">@${escapeHtml(bot.username)}</span></div>
                  <div class="user-cell-sub">Bot ID: ${escapeHtml(bot.id)} • បង្កើត៖ ${escapeHtml(formatTime(bot.createdAt))}</div>
                </div>
              </div>
              <div class="status-group">${badges}</div>
            </div>
            <div style="display:grid;grid-template-columns:repeat(auto-fit,minmax(240px,1fr));gap:10px;margin:14px 0;">
              ${toggleRows}
            </div>
            <div style="display:flex;justify-content:flex-end;gap:10px;">
              <button type="button" class="btn btn-primary btn-sm" data-save-my-bot="${escapeHtml(bot.id)}">
                រក្សាទុកការកំណត់
              </button>
            </div>
          </div>`;
      })
      .join("");

    container.querySelectorAll("[data-save-my-bot]").forEach((btn) => {
      btn.addEventListener("click", () => handleSaveBot(btn.dataset.saveMyBot, btn));
    });
  }

  async function handleSaveBot(botId, btn) {
    if (!botId) return;
    const card = document.querySelector(`[data-my-bot-card="${CSS.escape(botId)}"]`);
    if (!card) return;

    const payload = {};
    card.querySelectorAll(`[data-bot-toggle="${CSS.escape(botId)}"]`).forEach((input) => {
      payload[input.dataset.field] = Boolean(input.checked);
    });

    const originalLabel = btn.textContent;
    btn.disabled = true;
    btn.textContent = "កំពុងរក្សាទុក...";
    try {
      const updated = await dashboardService.updateMyAdminBot(botId, payload);
      botsCache = botsCache.map((b) => (b.id === botId ? updated : b));
      renderBots(botsCache);
      toast?.show(`បានរក្សាទុកការកំណត់សម្រាប់ @${updated.username}`, "ok");
    } catch (err) {
      toast?.show(err.message || "បរាជ័យក្នុងការរក្សាទុកការកំណត់ Bot", "danger");
    } finally {
      btn.disabled = false;
      btn.textContent = originalLabel;
    }
  }

  async function loadMyBots() {
    const requestId = ++latestRequestId;
    const container = document.getElementById("myBotsContainer");
    if (container) {
      container.innerHTML = `<div class="empty-state-stack"><span>កំពុងទាញយក Bot របស់ Admin...</span></div>`;
    }
    try {
      const data = await dashboardService.fetchMyAdminBots();
      if (requestId !== latestRequestId) return;
      botsCache = Array.isArray(data) ? data : [];
      renderBots(botsCache);
    } catch (err) {
      if (requestId !== latestRequestId) return;
      if (container) {
        container.innerHTML = `<div class="empty-state-stack"><span>បរាជ័យក្នុងការទាញយក Bot របស់អ្នក</span></div>`;
      }
      if (err.status !== 401 && err.status !== 403) {
        toast?.show(err.message || "បរាជ័យក្នុងការទាញយក Bot របស់ Admin", "danger");
      }
    }
  }

  function init() {
    document.getElementById("refreshMyBotsBtn")?.addEventListener("click", loadMyBots);
  }

  return {
    id: "my-bots",
    title: "Bot របស់ខ្ញុំ (Admin)",
    mount: init,
    onActivate: () => loadMyBots(),
    render: () => {}
  };
}
