package org.dr.service.auth;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dr.exception.DuplicateResourceException;
import org.dr.exception.InvalidCredentialsException;
import org.dr.model.User;
import org.dr.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class LocalAuthProviderBridge implements AuthProviderBridge {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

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

        if (command.registration()) {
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

        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new InvalidCredentialsException("Invalid email or password"));
        if (!passwordEncoder.matches(command.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException("Invalid email or password");
        }
        log.info("User logged in (LOCAL): {}", user.getEmail());
        return new AuthOutcome(user, false);
    }
}
