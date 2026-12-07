const THEME_KEY = "chatinlove_dashboard_theme";

/**
 * Dark / Light theme controller persisted in localStorage (SRP).
 */
export function initTheme(toggleBtnId = "themeBtn") {
  const btn = document.getElementById(toggleBtnId);

  function apply(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    localStorage.setItem(THEME_KEY, theme);
    if (btn) btn.textContent = theme === "light" ? "Dark" : "Light";
  }

  apply(localStorage.getItem(THEME_KEY) || "dark");

  btn?.addEventListener("click", () => {
    const next = document.documentElement.getAttribute("data-theme") === "light" ? "dark" : "light";
    apply(next);
  });
}
