const THEME_KEY = "chatinlove_dashboard_theme";

/**
 * Dark / Light theme controller persisted in localStorage (SRP).
 */
export function initTheme(toggleBtnId = "themeBtn") {
  const btn = document.getElementById(toggleBtnId);
  const themeMeta = document.querySelector('meta[name="theme-color"]');

  function apply(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    localStorage.setItem(THEME_KEY, theme);
    const nextLabel = theme === "light" ? "Switch to Dark theme" : "Switch to Light theme";
    if (btn) {
      btn.setAttribute("aria-label", nextLabel);
      btn.setAttribute("title", nextLabel);
      btn.setAttribute("aria-pressed", String(theme === "light"));
    }
    if (themeMeta) {
      themeMeta.setAttribute("content", theme === "light" ? "#F8FAFC" : "#090D16");
    }
  }

  apply(localStorage.getItem(THEME_KEY) || "dark");

  btn?.addEventListener("click", () => {
    const next = document.documentElement.getAttribute("data-theme") === "light" ? "dark" : "light";
    apply(next);
  });
}
