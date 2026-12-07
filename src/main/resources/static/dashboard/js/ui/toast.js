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
      item.textContent = message;
      stack.appendChild(item);
      setTimeout(() => item.remove(), 4200);
    }
  };
}
