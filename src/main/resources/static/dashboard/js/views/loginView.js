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
    viewEl?.classList.remove("hidden");
    setError(message);
  }

  function hide() {
    viewEl?.classList.add("hidden");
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
              try {
                await authService.loginWithGoogle(response.credential);
                onAuthenticated?.();
              } catch (err) {
                show(err.message || "ការចូលគណនី Google បរាជ័យ។");
              }
            }
          });
          googleDivider?.classList.remove("hidden");
          if (googleBtnWrap) {
            googleBtnWrap.classList.remove("hidden");
            const btnWidth = Math.min(356, Math.max(240, window.innerWidth - 96));
            window.google.accounts.id.renderButton(googleBtnWrap, {
              theme: "filled_black",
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
    togglePwdBtn?.addEventListener("click", () => {
      if (!passwordEl) return;
      passwordEl.type = passwordEl.type === "password" ? "text" : "password";
    });

    formEl?.addEventListener("submit", async (e) => {
      e.preventDefault();
      setError("");
      const email = (emailEl?.value || "").trim();
      if (!STRICT_EMAIL_REGEX.test(email)) {
        setError("ទម្រង់អ៊ីមែលមិនត្រឹមត្រូវ (ឧទាហរណ៍ admin@gmail.com)។");
        emailEl?.focus();
        return;
      }
      if (submitBtn) submitBtn.disabled = true;
      if (submitLabel) submitLabel.textContent = "កំពុងចូល...";
      try {
        await authService.loginWithPassword(email, passwordEl.value);
        onAuthenticated?.();
      } catch (err) {
        show(err.message || "អ៊ីមែល ឬពាក្យសម្ងាត់មិនត្រឹមត្រូវ។");
      } finally {
        if (submitBtn) submitBtn.disabled = false;
        if (submitLabel) submitLabel.textContent = "ចូលគណនីសុវត្ថិភាព";
      }
    });

    initGoogleSignIn();
  }

  return { mount, show, hide };
}
