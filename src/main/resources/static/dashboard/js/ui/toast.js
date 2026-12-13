/**
 * Slide-in toast notification component (SRP).
 */
export function createToast(stackId = "toastStack") {
  return {
    show(message, type = "ok") {
      const stack = document.getElementById(stackId);
      if (!stack) return;
      const item = document.createElement("div");
      item.className = `toast-item ${type}`;

      const text = document.createElement("span");
      text.textContent = message;

      const closeBtn = document.createElement("button");
      closeBtn.type = "button";
      closeBtn.className = "toast-close";
      closeBtn.setAttribute("aria-label", "Dismiss notification");
      closeBtn.textContent = "✕";

      const timer = setTimeout(() => item.remove(), 4200);
      closeBtn.addEventListener("click", () => {
        clearTimeout(timer);
        item.remove();
      });

      item.appendChild(text);
      item.appendChild(closeBtn);
      stack.appendChild(item);
    }
  };
}
