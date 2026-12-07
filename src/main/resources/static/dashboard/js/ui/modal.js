/**
 * Manages Ban IP, Purge Spam Bots, and generic Confirm modals (SRP / DIP).
 */
export function createModalController({ socService, toast, onMutated }) {
  const banModal = document.getElementById("banModal");
  const purgeModal = document.getElementById("purgeModal");
  const confirmModal = document.getElementById("confirmModal");

  let pendingConfirmFn = null;

  function closeAll() {
    banModal?.classList.add("hidden");
    purgeModal?.classList.add("hidden");
    confirmModal?.classList.add("hidden");
    pendingConfirmFn = null;
  }

  function openBan(prefillIp = "") {
    document.getElementById("mBanIp").value = prefillIp;
    document.getElementById("mBanReason").value = prefillIp ? "Suspicious activity flagged by SOC" : "";
    document.getElementById("mBanDuration").value = "24";
    banModal?.classList.remove("hidden");
    setTimeout(() => document.getElementById("mBanIp")?.focus(), 50);
  }

  function openPurge() {
    purgeModal?.classList.remove("hidden");
  }

  function openConfirm(title, description, onConfirm) {
    document.getElementById("confirmTitle").textContent = title;
    document.getElementById("confirmDesc").textContent = description;
    pendingConfirmFn = onConfirm;
    confirmModal?.classList.remove("hidden");
  }

  function promptUnban(ip) {
    openConfirm("Unban IP Address", `Remove ${ip} from the active SOC blocklist?`, async () => {
      try {
        await socService.unbanIp(ip);
        toast.show(`Unbanned ${ip}`, "ok");
        onMutated?.();
      } catch (err) {
        toast.show(err.message || "Failed to unban IP", "danger");
      }
    });
  }

  // Bind modal close buttons, backdrop clicks, and Escape key
  document.querySelectorAll("[data-close-modal]").forEach((btn) => {
    btn.addEventListener("click", closeAll);
  });

  [banModal, purgeModal, confirmModal].forEach((backdrop) => {
    backdrop?.addEventListener("click", (e) => {
      if (e.target === backdrop) closeAll();
    });
  });

  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") closeAll();
  });

  document.getElementById("confirmActionBtn")?.addEventListener("click", async () => {
    const fn = pendingConfirmFn;
    closeAll();
    if (fn) await fn();
  });

  document.getElementById("confirmBanBtn")?.addEventListener("click", async () => {
    const ip = document.getElementById("mBanIp").value.trim();
    const reason = document.getElementById("mBanReason").value.trim();
    const dur = document.getElementById("mBanDuration").value;
    if (!ip) {
      toast.show("Please enter an IP address", "danger");
      return;
    }
    closeAll();
    try {
      await socService.banIp({
        ipAddress: ip,
        reason,
        durationHours: dur ? parseInt(dur, 10) : null
      });
      toast.show(`Banned IP ${ip}`, "ok");
      onMutated?.();
    } catch (err) {
      toast.show(err.message || "Failed to ban IP", "danger");
    }
  });

  document.getElementById("confirmPurgeBtn")?.addEventListener("click", async () => {
    const domain = document.getElementById("mPurgeDomain").value;
    closeAll();
    try {
      const result = await socService.purgeSpamUsers(domain);
      toast.show(`Purged ${result.deleted} @${result.domain} spam user(s) (skipped ${result.skipped})`, "ok");
      onMutated?.();
    } catch (err) {
      toast.show(err.message || "Failed to purge spam accounts", "danger");
    }
  });

  return { openBan, openPurge, openConfirm, promptUnban, closeAll };
}
