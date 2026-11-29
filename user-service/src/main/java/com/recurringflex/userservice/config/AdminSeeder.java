package com.recurringflex.userservice.config;

import com.recurringflex.userservice.entity.User;
import com.recurringflex.userservice.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the initial ADMIN account on startup, since self-registration only creates USER accounts.
 * Credentials come from ADMIN_USERNAME / ADMIN_EMAIL / ADMIN_PASSWORD (set in .env); there is no default in the code.
 */
@Component
public class AdminSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminSeeder.class);

    // Same minimum as self-registration
    static final int MIN_PASSWORD_LENGTH = 8;

    private final String username;
    private final String email;
    private final String password;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public AdminSeeder(@Value("${admin.username}") String username,
                       @Value("${admin.email}") String email,
                       @Value("${admin.password}") String password,
                       UserRepository userRepository,
                       PasswordEncoder passwordEncoder) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("admin.password (ADMIN_PASSWORD) must be at least "
                    + MIN_PASSWORD_LENGTH + " characters");
        }
        this.username = username;
        this.email = email;
        this.password = password;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(String... args) {
        if (userRepository.existsByUsername(username)) {
            return;
        }
        User admin = new User();
        admin.setUsername(username);
        admin.setEmail(email);
        admin.setPassword(passwordEncoder.encode(password));
        admin.setRole("ADMIN");
        try {
            userRepository.save(admin);
            log.info("Seeded admin account '{}'", username);
        } catch (DataIntegrityViolationException e) {
            // Another instance created it at the same time
            log.info("Admin account '{}' already exists", username);
        }
    }
}
