package com.autotrack.service;

import com.autotrack.model.SystemConfig;
import com.autotrack.repository.SystemConfigRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central runtime configuration service backed by PostgreSQL (encrypted at rest for secrets)
 * with fallback to Spring Environment / OS environment variables and default values.
 */
@Service
public class DynamicConfigService {

    private static final Logger logger = LoggerFactory.getLogger(DynamicConfigService.class);
    private static final String ENC_PREFIX = "enc:v1:";
    private static final String PROPERTY_SOURCE_NAME = "adminDatabaseConfig";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    public static final String INTERNAL_ADMIN_EMAIL = "ADMIN_EMAIL";
    public static final String INTERNAL_ADMIN_PASSWORD_HASH = "ADMIN_PASSWORD_HASH";

    private static final Set<String> INTERNAL_KEYS = Set.of(
            INTERNAL_ADMIN_EMAIL,
            INTERNAL_ADMIN_PASSWORD_HASH
    );

    public record ConfigDefinition(
            String key,
            String category,
            String label,
            String description,
            boolean secret,
            String defaultValue,
            List<String> springPropertyAliases
    ) {}

    public record ConfigEntryView(
            String key,
            String category,
            String label,
            String description,
            boolean secret,
            String value,
            String maskedValue,
            boolean configured,
            String source,
            LocalDateTime updatedAt,
            String updatedBy,
            boolean custom
    ) {}

    private static final List<ConfigDefinition> DEFINITIONS = List.of(
            // HOSTING
            new ConfigDefinition("APP_BASE_URL", "HOSTING", "Application Base URL",
                    "Public base URL for webhooks, email links, and OAuth callbacks (e.g. https://your-app.up.railway.app)",
                    false, "", List.of("app.base-url", "APP_BASE_URL", "BASE_URL")),
            new ConfigDefinition("BASE_URL", "HOSTING", "Base URL Alias",
                    "Fallback URL alias used by environment templates",
                    false, "", List.of("BASE_URL", "app.base-url")),
            new ConfigDefinition("SESSION_COOKIE_SECURE", "HOSTING", "Secure Session Cookie",
                    "Set 'true' on HTTPS hosts (Railway/Azure) or 'false' for plain HTTP local testing",
                    false, "true", List.of("server.servlet.session.cookie.secure", "SESSION_COOKIE_SECURE")),

            // OAUTH
            new ConfigDefinition("GITHUB_CLIENT_ID", "OAUTH", "GitHub OAuth Client ID",
                    "Client ID from GitHub Developer Settings > OAuth Apps",
                    false, "", List.of("spring.security.oauth2.client.registration.github.client-id", "GITHUB_CLIENT_ID")),
            new ConfigDefinition("GITHUB_CLIENT_SECRET", "OAUTH", "GitHub OAuth Client Secret",
                    "Client Secret from GitHub Developer Settings > OAuth Apps",
                    true, "", List.of("spring.security.oauth2.client.registration.github.client-secret", "GITHUB_CLIENT_SECRET")),
            new ConfigDefinition("OAUTH_REDIRECT_URI", "OAUTH", "GitHub OAuth Redirect URI",
                    "Leave blank for auto {baseUrl}/login/oauth2/code/{registrationId}, or set explicit callback URL",
                    false, "", List.of("spring.security.oauth2.client.registration.github.redirect-uri", "OAUTH_REDIRECT_URI")),
            new ConfigDefinition("GITHUB_EXTENSION_CLIENT_ID", "OAUTH", "VS Code Extension Client ID",
                    "Separate GitHub OAuth Client ID used by the VS Code extension",
                    false, "", List.of("spring.security.oauth2.client.registration.github-extension.client-id", "GITHUB_EXTENSION_CLIENT_ID")),
            new ConfigDefinition("GITHUB_EXTENSION_CLIENT_SECRET", "OAUTH", "VS Code Extension Client Secret",
                    "Client Secret for the VS Code extension GitHub OAuth app",
                    true, "", List.of("spring.security.oauth2.client.registration.github-extension.client-secret", "GITHUB_EXTENSION_CLIENT_SECRET")),
            new ConfigDefinition("OAUTH_EXTENSION_REDIRECT_URI", "OAUTH", "VS Code Extension Redirect URI",
                    "Callback URI for VS Code extension OAuth flow",
                    false, "vscode://publisher.autotrack", List.of("spring.security.oauth2.client.registration.github-extension.redirect-uri", "OAUTH_EXTENSION_REDIRECT_URI")),
            new ConfigDefinition("GITHUB_API_BASE_URL", "OAUTH", "GitHub API Base URL",
                    "REST API base URL (default https://api.github.com)",
                    false, "https://api.github.com", List.of("github.api.base-url", "GITHUB_API_BASE_URL")),
            new ConfigDefinition("GITHUB_WEBHOOK_SECRET", "OAUTH", "Global GitHub Webhook Secret",
                    "Fallback HMAC secret if a project has no per-project webhook secret",
                    true, "", List.of("GITHUB_WEBHOOK_SECRET")),

            // AI
            new ConfigDefinition("QWEN_API_KEY", "AI", "Qwen AI API Key",
                    "DashScope / OpenAI-compatible API key for AI task assignment",
                    true, "", List.of("qwen.api.key", "QWEN_API_KEY")),
            new ConfigDefinition("QWEN_API_URL", "AI", "Qwen AI Endpoint URL",
                    "Base URL for Qwen OpenAI-compatible chat completions API",
                    false, "https://dashscope.aliyuncs.com/compatible-mode/v1", List.of("qwen.api.url", "QWEN_API_URL")),
            new ConfigDefinition("QWEN_MODEL", "AI", "Qwen AI Model",
                    "Model identifier (e.g. qwen-plus, qwen-turbo, qwen-max)",
                    false, "qwen-plus", List.of("qwen.model", "QWEN_MODEL")),

            // MAIL
            new ConfigDefinition("MAIL_HOST", "MAIL", "SMTP Host",
                    "Outgoing mail server host (e.g. smtp.gmail.com)",
                    false, "smtp.gmail.com", List.of("spring.mail.host", "MAIL_HOST")),
            new ConfigDefinition("MAIL_PORT", "MAIL", "SMTP Port",
                    "Outgoing mail server port (e.g. 587)",
                    false, "587", List.of("spring.mail.port", "MAIL_PORT")),
            new ConfigDefinition("MAIL_USERNAME", "MAIL", "SMTP Username",
                    "Email address used to send team invitations & notifications",
                    false, "", List.of("spring.mail.username", "MAIL_USERNAME")),
            new ConfigDefinition("MAIL_PASSWORD", "MAIL", "SMTP Password / App Password",
                    "SMTP password or Gmail app-specific password",
                    true, "", List.of("spring.mail.password", "MAIL_PASSWORD")),

            // INTEGRATIONS & SECURITY
            new ConfigDefinition("SLACK_WEBHOOK_URL", "INTEGRATIONS", "Slack Incoming Webhook URL",
                    "Optional Slack webhook URL for task & commit notifications",
                    true, "", List.of("slack.webhook.url", "SLACK_WEBHOOK_URL")),
            new ConfigDefinition("JWT_SECRET", "SECURITY", "JWT Signing Secret",
                    "Signing secret (minimum 32 characters)",
                    true, "", List.of("JWT_SECRET")),
            new ConfigDefinition("ENCRYPTION_KEY", "SECURITY", "Application Encryption Key",
                    "AES key (32 characters) for project secrets",
                    true, "", List.of("ENCRYPTION_KEY"))
    );

    private static final Map<String, ConfigDefinition> DEFINITION_BY_KEY;
    static {
        Map<String, ConfigDefinition> map = new LinkedHashMap<>();
        for (ConfigDefinition def : DEFINITIONS) {
            map.put(def.key(), def);
        }
        DEFINITION_BY_KEY = Collections.unmodifiableMap(map);
    }

    private final SystemConfigRepository repository;
    private final ConfigurableEnvironment environment;
    private final SecretKey masterKey;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, String> dbCache = new ConcurrentHashMap<>();
    private final Map<String, SystemConfig> entityCache = new ConcurrentHashMap<>();
    private final AtomicLong version = new AtomicLong(1);

    public DynamicConfigService(SystemConfigRepository repository, ConfigurableEnvironment environment) {
        this.repository = repository;
        this.environment = environment;
        this.masterKey = deriveMasterKey(environment);
    }

    @PostConstruct
    public void loadAllFromDatabase() {
        try {
            refreshCache();
            logger.info("Loaded {} dynamic configuration overrides from database", dbCache.size());
        } catch (Exception e) {
            logger.warn("Could not preload system_configs table at startup: {}", e.getMessage());
        }
    }

    public synchronized void refreshCache() {
        List<SystemConfig> rows = repository.findAllByOrderByCategoryAscConfigKeyAsc();
        Map<String, String> nextValues = new ConcurrentHashMap<>();
        Map<String, SystemConfig> nextEntities = new ConcurrentHashMap<>();
        Map<String, Object> envOverrides = new LinkedHashMap<>();

        for (SystemConfig row : rows) {
            String key = row.getConfigKey();
            String decrypted = row.isSecret() ? decrypt(row.getConfigValue()) : row.getConfigValue();
            if (decrypted != null) {
                nextValues.put(key, decrypted);
                nextEntities.put(key, row);

                if (!INTERNAL_KEYS.contains(key)) {
                    envOverrides.put(key, decrypted);
                    ConfigDefinition def = DEFINITION_BY_KEY.get(key);
                    if (def != null) {
                        for (String alias : def.springPropertyAliases()) {
                            envOverrides.put(alias, decrypted);
                        }
                    }
                }
            }
        }

        dbCache.clear();
        dbCache.putAll(nextValues);
        entityCache.clear();
        entityCache.putAll(nextEntities);
        syncEnvironmentPropertySource(envOverrides);
        version.incrementAndGet();
    }

    private void syncEnvironmentPropertySource(Map<String, Object> envOverrides) {
        if (environment == null) {
            return;
        }
        MutablePropertySources sources = environment.getPropertySources();
        if (sources.contains(PROPERTY_SOURCE_NAME)) {
            sources.remove(PROPERTY_SOURCE_NAME);
        }
        if (!envOverrides.isEmpty()) {
            sources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, envOverrides));
        }
    }

    public long getVersion() {
        return version.get();
    }

    public boolean hasDatabaseOverride(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        return isNonBlank(dbCache.get(key.trim()));
    }

    public List<ConfigDefinition> getDefinitions() {
        return DEFINITIONS;
    }

    public String get(String key) {
        return get(key, null);
    }

    public String get(String key, String fallbackDefault) {
        if (key == null || key.isBlank()) {
            return fallbackDefault;
        }
        String normalizedKey = key.trim();

        String dbVal = dbCache.get(normalizedKey);
        if (isNonBlank(dbVal)) {
            return dbVal;
        }

        // Check OS env & non-DB Spring properties
        String directEnv = readNonDbProperty(normalizedKey);
        if (isNonBlank(directEnv)) {
            return directEnv;
        }

        ConfigDefinition def = DEFINITION_BY_KEY.get(normalizedKey);
        if (def != null) {
            for (String alias : def.springPropertyAliases()) {
                String aliasVal = readNonDbProperty(alias);
                if (isNonBlank(aliasVal) && !isPlaceholderNoise(normalizedKey, aliasVal)) {
                    return aliasVal;
                }
            }
            if (isNonBlank(def.defaultValue()) && (fallbackDefault == null || fallbackDefault.isBlank())) {
                return def.defaultValue();
            }
        }

        return fallbackDefault;
    }

    private String readNonDbProperty(String propKey) {
        if (environment == null) {
            return null;
        }
        for (org.springframework.core.env.PropertySource<?> ps : environment.getPropertySources()) {
            if (PROPERTY_SOURCE_NAME.equals(ps.getName())) {
                continue;
            }
            Object raw = ps.getProperty(propKey);
            if (raw != null) {
                String resolved = environment.resolvePlaceholders(raw.toString()).trim();
                if (!resolved.isEmpty()) {
                    return resolved;
                }
            }
        }
        return null;
    }

    public String getEffectiveSecret(String rawKey) {
        String key = normalizeKey(rawKey);
        if (INTERNAL_KEYS.contains(key)) {
            throw new IllegalArgumentException("Internal admin key cannot be revealed");
        }
        return resolveEffectiveValue(key);
    }

    private String resolveEffectiveValue(String key) {
        String dbVal = dbCache.get(key);
        if (isNonBlank(dbVal)) {
            return dbVal;
        }
        String envVal = resolveEnvOrDefault(key);
        return envVal != null ? envVal : "";
    }

    private boolean isPlaceholderNoise(String key, String value) {
        if (key.contains("CLIENT_ID") && ("test_client_id".equals(value) || "test_extension_client_id".equals(value))) {
            return false; // Keep valid test defaults under test profile, UI marks clearly
        }
        return false;
    }

    @Transactional
    public void saveConfig(String rawKey, String rawValue, boolean secret, String category, String description, String updatedBy) {
        String key = normalizeKey(rawKey);
        if (INTERNAL_KEYS.contains(key)) {
            throw new IllegalArgumentException("Use dedicated admin credential update for key: " + key);
        }

        ConfigDefinition def = DEFINITION_BY_KEY.get(key);
        boolean effectiveSecret = def != null ? def.secret() : secret;
        String effectiveCategory = def != null ? def.category() : (isNonBlank(category) ? category.trim().toUpperCase() : "CUSTOM");
        String effectiveDescription = def != null ? def.description() : description;

        if (rawValue == null || rawValue.trim().isEmpty()) {
            // Blank clears DB override so host env var / default resumes
            repository.findByConfigKey(key).ifPresent(repository::delete);
        } else {
            String trimmedValue = rawValue.trim();
            String storedValue = effectiveSecret ? encrypt(trimmedValue) : trimmedValue;
            SystemConfig entity = repository.findByConfigKey(key).orElseGet(SystemConfig::new);
            entity.setConfigKey(key);
            entity.setConfigValue(storedValue);
            entity.setSecret(effectiveSecret);
            entity.setCategory(effectiveCategory);
            entity.setDescription(effectiveDescription);
            entity.setUpdatedBy(updatedBy);
            repository.save(entity);
        }
        refreshCache();
    }

    @Transactional
    public void saveBatch(Map<String, String> values, String updatedBy) {
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = normalizeKey(entry.getKey());
            if (INTERNAL_KEYS.contains(key)) {
                continue;
            }
            String value = entry.getValue();
            // For secret fields, an empty string submitted from a masked form means "keep existing"
            // unless explicit delete/reset endpoint is called.
            ConfigDefinition def = DEFINITION_BY_KEY.get(key);
            boolean isSecret = def != null ? def.secret() : isLikelySecretKey(key);
            if (isSecret && (value == null || value.trim().isEmpty())) {
                continue;
            }
            saveConfig(key, value, isSecret, def != null ? def.category() : "CUSTOM",
                    def != null ? def.description() : "Custom environment variable", updatedBy);
        }
    }

    @Transactional
    public int importEnvText(String envText, String updatedBy) {
        if (envText == null || envText.isBlank()) {
            return 0;
        }
        int count = 0;
        String[] lines = envText.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("export ")) {
                trimmed = trimmed.substring(7).trim();
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = normalizeKey(trimmed.substring(0, eq));
            if (INTERNAL_KEYS.contains(key)) {
                continue;
            }
            String value = trimmed.substring(eq + 1).trim();
            if ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'"))) {
                if (value.length() >= 2) {
                    value = value.substring(1, value.length() - 1);
                }
            }
            if (!value.isEmpty()) {
                ConfigDefinition def = DEFINITION_BY_KEY.get(key);
                boolean isSecret = def != null ? def.secret() : isLikelySecretKey(key);
                saveConfig(key, value, isSecret, def != null ? def.category() : "CUSTOM",
                        def != null ? def.description() : "Imported from .env", updatedBy);
                count++;
            }
        }
        return count;
    }

    @Transactional
    public void resetConfig(String rawKey) {
        String key = normalizeKey(rawKey);
        if (INTERNAL_KEYS.contains(key)) {
            throw new IllegalArgumentException("Cannot reset internal admin key directly");
        }
        repository.findByConfigKey(key).ifPresent(repository::delete);
        refreshCache();
    }

    @Transactional
    public void saveInternalConfig(String key, String plainValue, boolean secret, String updatedBy) {
        String stored = secret ? encrypt(plainValue) : plainValue;
        SystemConfig entity = repository.findByConfigKey(key).orElseGet(SystemConfig::new);
        entity.setConfigKey(key);
        entity.setConfigValue(stored);
        entity.setSecret(secret);
        entity.setCategory("ADMIN");
        entity.setDescription("Admin Panel authentication setting");
        entity.setUpdatedBy(updatedBy);
        repository.save(entity);
        refreshCache();
    }

    public String getInternal(String key) {
        return dbCache.get(key);
    }

    public List<ConfigEntryView> getAllViews() {
        List<ConfigEntryView> views = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (ConfigDefinition def : DEFINITIONS) {
            seen.add(def.key());
            views.add(buildView(def.key(), def.category(), def.label(), def.description(), def.secret(), false));
        }

        // Append any custom keys stored in DB
        List<String> customKeys = entityCache.keySet().stream()
                .filter(k -> !seen.contains(k) && !INTERNAL_KEYS.contains(k))
                .sorted()
                .toList();

        for (String key : customKeys) {
            SystemConfig row = entityCache.get(key);
            views.add(buildView(
                    key,
                    row.getCategory() != null ? row.getCategory() : "CUSTOM",
                    key,
                    row.getDescription() != null ? row.getDescription() : "Custom environment variable",
                    row.isSecret(),
                    true
            ));
        }
        return views;
    }

    public String exportAsEnv(boolean includeSecrets) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Galactico Runtime Configuration Export\n");
        sb.append("# Generated: ").append(LocalDateTime.now()).append("\n\n");

        String currentCat = null;
        for (ConfigEntryView view : getAllViews()) {
            if (!Objects.equals(currentCat, view.category())) {
                currentCat = view.category();
                sb.append("\n# === ").append(currentCat).append(" ===\n");
            }
            String val = resolveEffectiveValue(view.key());
            if (view.secret() && !includeSecrets) {
                val = val.isEmpty() ? "" : "__SET_IN_ADMIN_PANEL__";
            }
            sb.append(view.key()).append("=").append(val).append("\n");
        }
        return sb.toString();
    }

    private ConfigEntryView buildView(String key, String category, String label, String description, boolean secret, boolean custom) {
        String dbVal = dbCache.get(key);
        SystemConfig row = entityCache.get(key);

        String resolved;
        String source;
        if (isNonBlank(dbVal)) {
            resolved = dbVal;
            source = "DATABASE";
        } else {
            String envVal = resolveEnvOrDefault(key);
            if (isNonBlank(envVal)) {
                resolved = envVal;
                source = isExplicitInSystemEnv(key) ? "ENVIRONMENT" : "DEFAULT";
            } else {
                resolved = "";
                source = "UNSET";
            }
        }

        boolean configured = isNonBlank(resolved);
        String masked = maskValue(resolved, secret);

        return new ConfigEntryView(
                key,
                category,
                label,
                description,
                secret,
                secret ? "" : resolved,
                masked,
                configured,
                source,
                row != null ? row.getUpdatedAt() : null,
                row != null ? row.getUpdatedBy() : null,
                custom
        );
    }

    private String resolveEnvOrDefault(String key) {
        String direct = readNonDbProperty(key);
        if (isNonBlank(direct)) {
            return direct;
        }
        ConfigDefinition def = DEFINITION_BY_KEY.get(key);
        if (def != null) {
            for (String alias : def.springPropertyAliases()) {
                String aliasVal = readNonDbProperty(alias);
                if (isNonBlank(aliasVal)) {
                    return aliasVal;
                }
            }
            return def.defaultValue();
        }
        return "";
    }

    private boolean isExplicitInSystemEnv(String key) {
        if (isNonBlank(System.getenv(key))) {
            return true;
        }
        ConfigDefinition def = DEFINITION_BY_KEY.get(key);
        if (def != null) {
            for (String alias : def.springPropertyAliases()) {
                if (isNonBlank(System.getenv(alias))) {
                    return true;
                }
            }
        }
        return false;
    }

    static String maskValue(String val, boolean secret) {
        if (val == null || val.isEmpty()) {
            return "";
        }
        if (!secret) {
            return val;
        }
        if (val.length() <= 4) {
            return "••••";
        }
        return "••••••••" + val.substring(val.length() - 4);
    }

    private String encrypt(String plainText) {
        if (plainText == null) {
            return null;
        }
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return ENC_PREFIX
                    + Base64.getEncoder().encodeToString(iv)
                    + ":"
                    + Base64.getEncoder().encodeToString(encrypted);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt configuration secret", e);
        }
    }

    private String decrypt(String stored) {
        if (stored == null) {
            return null;
        }
        if (!stored.startsWith(ENC_PREFIX)) {
            return stored;
        }
        try {
            String remainder = stored.substring(ENC_PREFIX.length());
            int sep = remainder.indexOf(':');
            if (sep <= 0) {
                return null;
            }
            byte[] iv = Base64.getDecoder().decode(remainder.substring(0, sep));
            byte[] cipherBytes = Base64.getDecoder().decode(remainder.substring(sep + 1));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, masterKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (Exception e) {
            logger.warn("Could not decrypt secret value (master key may have changed): {}", e.getMessage());
            return null;
        }
    }

    private static SecretKey deriveMasterKey(ConfigurableEnvironment env) {
        String seed = null;
        if (env != null) {
            seed = env.getProperty("CONFIG_MASTER_KEY");
        }
        if (seed == null || seed.isBlank()) {
            seed = System.getenv("CONFIG_MASTER_KEY");
        }
        if (seed == null || seed.isBlank()) {
            seed = "galactico-portable-config-master-key-v1";
        }
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = sha256.digest(seed.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (Exception e) {
            throw new IllegalStateException("Unable to derive AES key", e);
        }
    }

    private static String normalizeKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            throw new IllegalArgumentException("Configuration key cannot be empty");
        }
        String normalized = key.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9_.-]{1,120}")) {
            throw new IllegalArgumentException("Invalid configuration key format: " + key);
        }
        return normalized;
    }

    private static boolean isLikelySecretKey(String key) {
        String upper = key.toUpperCase(Locale.ROOT);
        return upper.contains("SECRET") || upper.contains("KEY") || upper.contains("PASSWORD")
                || upper.contains("TOKEN") || upper.contains("WEBHOOK");
    }

    private static boolean isNonBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }
}
