package com.autotrack.service;

import org.springframework.core.env.Environment;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Isolated authentication service for the /admin environment & secret management panel.
 * Supports database-persisted credential updates plus ADMIN_EMAIL / ADMIN_PASSWORD env overrides.
 */
@Service
public class AdminAuthService implements UserDetailsService {

    static final String DEFAULT_ADMIN_EMAIL = "misbah244176@gmail.com";
    // BCrypt hash for initial admin bootstrap password
    static final String DEFAULT_ADMIN_PASSWORD_HASH = "$2a$10$BX8.HqqPeOUCUVvY/3th/eAjEFlak2MSjvW.0wP8xRv3SMFE.x/YS";

    private final DynamicConfigService dynamicConfigService;
    private final Environment environment;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AdminAuthService(DynamicConfigService dynamicConfigService, Environment environment) {
        this.dynamicConfigService = dynamicConfigService;
        this.environment = environment;
    }

    public PasswordEncoder getPasswordEncoder() {
        return passwordEncoder;
    }

    public String getEffectiveAdminEmail() {
        String dbEmail = dynamicConfigService.getInternal(DynamicConfigService.INTERNAL_ADMIN_EMAIL);
        if (dbEmail != null && !dbEmail.isBlank()) {
            return dbEmail.trim();
        }
        String envEmail = environment.getProperty("ADMIN_EMAIL");
        if (envEmail != null && !envEmail.isBlank()) {
            return envEmail.trim();
        }
        return DEFAULT_ADMIN_EMAIL;
    }

    public String getEffectivePasswordHash() {
        String dbHash = dynamicConfigService.getInternal(DynamicConfigService.INTERNAL_ADMIN_PASSWORD_HASH);
        if (dbHash != null && !dbHash.isBlank()) {
            return dbHash.trim();
        }
        String envHash = environment.getProperty("ADMIN_PASSWORD_HASH");
        if (envHash != null && !envHash.isBlank()) {
            return envHash.trim();
        }
        String envPlain = environment.getProperty("ADMIN_PASSWORD");
        if (envPlain != null && !envPlain.isBlank()) {
            String trimmed = envPlain.trim();
            if (trimmed.startsWith("$2a$") || trimmed.startsWith("$2b$") || trimmed.startsWith("$2y$")) {
                return trimmed;
            }
            return passwordEncoder.encode(trimmed);
        }
        return DEFAULT_ADMIN_PASSWORD_HASH;
    }

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        String effectiveEmail = getEffectiveAdminEmail();
        if (email == null || !effectiveEmail.equalsIgnoreCase(email.trim())) {
            throw new UsernameNotFoundException("Invalid administrator email");
        }
        return User.withUsername(effectiveEmail)
                .password(getEffectivePasswordHash())
                .roles("ADMIN")
                .build();
    }

    public void updateCredentials(String currentPassword, String newEmail, String newPassword) {
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, getEffectivePasswordHash())) {
            throw new IllegalArgumentException("Current password is incorrect");
        }

        String actor = getEffectiveAdminEmail();
        boolean changed = false;

        if (newEmail != null && !newEmail.trim().isEmpty()) {
            String normalizedEmail = newEmail.trim();
            if (!normalizedEmail.contains("@") || normalizedEmail.length() < 5) {
                throw new IllegalArgumentException("Please enter a valid admin email address");
            }
            dynamicConfigService.saveInternalConfig(
                    DynamicConfigService.INTERNAL_ADMIN_EMAIL,
                    normalizedEmail,
                    false,
                    actor
            );
            actor = normalizedEmail;
            changed = true;
        }

        if (newPassword != null && !newPassword.trim().isEmpty()) {
            if (newPassword.trim().length() < 6) {
                throw new IllegalArgumentException("New password must be at least 6 characters");
            }
            String hashed = passwordEncoder.encode(newPassword.trim());
            dynamicConfigService.saveInternalConfig(
                    DynamicConfigService.INTERNAL_ADMIN_PASSWORD_HASH,
                    hashed,
                    true,
                    actor
            );
            changed = true;
        }

        if (!changed) {
            throw new IllegalArgumentException("Provide a new email or new password to update");
        }
    }
}
