/**
 * Admin Login view in Khmer supporting local email/password and Google OAuth2 sign-in (SRP / DIP).
 */
export function createLoginView({ authService, onAuthenticated }) {
  const viewEl = document.getElementById("loginView");
  const errorEl = document.getElementById("loginError");
  const formEl = document.getElementById("loginForm");
  const emailEl = document.getElementById("email");
  const passwordEl = document.getElementById("password");
  const submitBtn = document.getElementById("loginSubmitBtn");
  const submitLabel = document.getElementById("loginSubmitLabel");
  const togglePwdBtn = document.getElementById("togglePwdBtn");
  const googleDivider = document.getElementById("googleDivider");
  const googleBtnWrap = document.getElementById("googleBtnWrap");

  const STRICT_EMAIL_REGEX = /^(?!.*\.\.)(?=.{3,254}$)[A-Za-z0-9](?:[A-Za-z0-9._%+-]{0,62}[A-Za-z0-9])?@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,63}$/;

  const EYE_OPEN_SVG = `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"/><circle cx="12" cy="12" r="3"/></svg>`;
  const EYE_OFF_SVG = `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"/><line x1="1" y1="1" x2="23" y2="23"/></svg>`;

  function syncPwdToggleUi(visible) {
    if (!togglePwdBtn) return;
    togglePwdBtn.innerHTML = visible ? EYE_OFF_SVG : EYE_OPEN_SVG;
    togglePwdBtn.setAttribute("aria-pressed", visible ? "true" : "false");
    togglePwdBtn.setAttribute("aria-label", visible ? "Hide password" : "Show password");
  }

  function setLoading(loading, labelText = "កំពុងចូល...") {
    if (submitBtn) submitBtn.disabled = loading;
    if (submitLabel) submitLabel.textContent = loading ? labelText : "ចូលគណនីសុវត្ថិភាព";
  }

  function setError(message) {
    if (!errorEl) return;
    if (message) {
      errorEl.textContent = message;
      errorEl.style.display = "block";
    } else {
      errorEl.textContent = "";
      errorEl.style.display = "none";
    }
  }

  function show(message = "") {
    if (passwordEl) {
      passwordEl.type = "password";
      syncPwdToggleUi(false);
    }
    viewEl?.classList.remove("hidden");
    setError(message);
    requestAnimationFrame(() => {
      if (emailEl && !emailEl.value.trim()) {
        emailEl.focus();
      } else {
        passwordEl?.focus();
      }
    });
  }

  function hide() {
    viewEl?.classList.add("hidden");
    if (passwordEl) {
      passwordEl.type = "password";
      syncPwdToggleUi(false);
    }
    setError("");
  }

  async function initGoogleSignIn() {
    try {
      const cfg = await authService.getOAuthConfig();
      if (!cfg?.googleClientId) return;

      const waitForGsi = setInterval(() => {
        if (window.google?.accounts?.id) {
          clearInterval(waitForGsi);
          window.google.accounts.id.initialize({
            client_id: cfg.googleClientId,
            callback: async (response) => {
              setError("");
              setLoading(true, "កំពុងផ្ទៀងផ្ទាត់ Google...");
              try {
                await authService.loginWithGoogle(response.credential);
                onAuthenticated?.();
              } catch (err) {
                show(err.message || "ការចូលគណនី Google បរាជ័យ។");
              } finally {
                setLoading(false);
              }
            }
          });
          googleDivider?.classList.remove("hidden");
          if (googleBtnWrap) {
            googleBtnWrap.classList.remove("hidden");
            const btnWidth = Math.min(356, Math.max(240, window.innerWidth - 96));
            const isDark = document.documentElement.getAttribute("data-theme") === "dark";
            window.google.accounts.id.renderButton(googleBtnWrap, {
              theme: isDark ? "filled_black" : "outline",
              size: "large",
              width: btnWidth
            });
          }
        }
      }, 300);
      setTimeout(() => clearInterval(waitForGsi), 10000);
    } catch (_) {
      // Google OAuth is optional; fall back silently to local email/password login
    }
  }

  function mount() {
    syncPwdToggleUi(false);

    togglePwdBtn?.addEventListener("click", () => {
      if (!passwordEl) return;
      const showPwd = passwordEl.type === "password";
      passwordEl.type = showPwd ? "text" : "password";
      syncPwdToggleUi(showPwd);
    });

    emailEl?.addEventListener("input", () => setError(""));
    passwordEl?.addEventListener("input", () => setError(""));

    formEl?.addEventListener("submit", async (e) => {
      e.preventDefault();
      setError("");
      const email = (emailEl?.value || "").trim();
      if (!STRICT_EMAIL_REGEX.test(email)) {
        setError("ទម្រង់អ៊ីមែលមិនត្រឹមត្រូវ (ឧទាហរណ៍ admin@gmail.com)។");
        emailEl?.focus();
        return;
      }
      setLoading(true, "កំពុងចូល...");
      try {
        await authService.loginWithPassword(email, passwordEl.value);
        onAuthenticated?.();
      } catch (err) {
        show(err.message || "អ៊ីមែល ឬពាក្យសម្ងាត់មិនត្រឹមត្រូវ។");
      } finally {
        setLoading(false);
      }
    });

    initGoogleSignIn();
  }

  return { mount, show, hide };
}
