package org.dr.service.auth;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.InvalidCredentialsException;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.dr.service.SocSecurityService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Component
@RequiredArgsConstructor
@Slf4j
public class LocalAuthProviderBridge implements AuthProviderBridge {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final SocSecurityService socSecurityService;

    @Override
    public String providerName() {
        return "LOCAL";
    }

    @Override
    public AuthOutcome authenticate(AuthCommand command) {
        if (command.email() == null || command.email().isBlank()) {
            throw new IllegalArgumentException("Email is required");
        }
        if (command.password() == null || command.password().isBlank()) {
            throw new IllegalArgumentException("Password is required");
        }

        String normalizedEmail = command.email().trim().toLowerCase();
        HttpServletRequest request = currentRequest();
        String ip = SocSecurityService.extractClientIp(request);
        String ua = request != null ? request.getHeader("User-Agent") : null;

        if (command.registration()) {
            socSecurityService.validateRegistrationEmail(normalizedEmail, ip, ua);
            if (command.username() == null || command.username().isBlank()) {
                throw new IllegalArgumentException("Username is required");
            }
            if (command.password().length() < 8) {
                throw new IllegalArgumentException("Password must be at least 8 characters");
            }
            if (userRepository.existsByEmail(normalizedEmail)) {
                throw new DuplicateResourceException("Email already registered: " + normalizedEmail);
            }
            User user = User.builder()
                    .email(normalizedEmail)
                    .username(command.username().trim())
                    .passwordHash(passwordEncoder.encode(command.password()))
                    .authProvider("LOCAL")
                    .build();
            user = userRepository.save(user);
            log.info("User registered (LOCAL): {}", user.getEmail());
            return new AuthOutcome(user, true);
        }

        if (socSecurityService.isLoginAccountLocked(normalizedEmail)) {
            socSecurityService.recordFailedLogin(normalizedEmail, ip, ua);
            throw new InvalidCredentialsException("Too many failed login attempts. Please try again later.");
        }

        User user = userRepository.findByEmail(normalizedEmail).orElse(null);
        if (user == null || !passwordEncoder.matches(command.password(), user.getPasswordHash())) {
            socSecurityService.recordFailedLogin(normalizedEmail, ip, ua);
            throw new InvalidCredentialsException("Invalid email or password");
        }

        socSecurityService.recordSuccessfulLogin(normalizedEmail);
        log.info("User logged in (LOCAL): {}", user.getEmail());
        return new AuthOutcome(user, false);
    }

    private HttpServletRequest currentRequest() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        return attrs != null ? attrs.getRequest() : null;
    }
}
