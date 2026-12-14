package com.autotrack.service;

import com.autotrack.config.DynamicClientRegistrationRepository;
import com.autotrack.model.SystemConfig;
import com.autotrack.repository.SystemConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.client.registration.ClientRegistration;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DynamicConfigServiceTest {

    private Map<String, SystemConfig> store;
    private SystemConfigRepository repository;
    private MockEnvironment env;
    private DynamicConfigService service;

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        repository = mock(SystemConfigRepository.class);

        when(repository.findByConfigKey(anyString())).thenAnswer(inv ->
                Optional.ofNullable(store.get(inv.getArgument(0))));
        when(repository.findAllByOrderByCategoryAscConfigKeyAsc()).thenAnswer(inv ->
                new ArrayList<>(store.values()));
        when(repository.save(any(SystemConfig.class))).thenAnswer(inv -> {
            SystemConfig cfg = inv.getArgument(0);
            store.put(cfg.getConfigKey(), cfg);
            return cfg;
        });
        doAnswer(inv -> {
            SystemConfig cfg = inv.getArgument(0);
            store.remove(cfg.getConfigKey());
            return null;
        }).when(repository).delete(any(SystemConfig.class));

        env = new MockEnvironment();
        env.setProperty("QWEN_MODEL", "qwen-turbo");
        service = new DynamicConfigService(repository, env);
        service.loadAllFromDatabase();
    }

    @Test
    void encryptsSecretsAtRestAndMasksInViews() {
        service.saveConfig("QWEN_API_KEY", "sk-secret-value-9876", true, "AI", "Qwen key", "admin@test.com");

        SystemConfig raw = store.get("QWEN_API_KEY");
        assertNotNull(raw);
        assertTrue(raw.isSecret());
        assertTrue(raw.getConfigValue().startsWith("enc:v1:"));
        assertNotEquals("sk-secret-value-9876", raw.getConfigValue());

        assertEquals("sk-secret-value-9876", service.get("QWEN_API_KEY"));
        assertEquals("sk-secret-value-9876", service.getEffectiveSecret("QWEN_API_KEY"));

        DynamicConfigService.ConfigEntryView view = service.getAllViews().stream()
                .filter(v -> "QWEN_API_KEY".equals(v.key()))
                .findFirst()
                .orElseThrow();

        assertEquals("", view.value());
        assertEquals("••••••••9876", view.maskedValue());
        assertEquals("DATABASE", view.source());
        assertTrue(view.configured());
    }

    @Test
    void batchSavePreservesExistingSecretWhenBlankAndResetRestoresFallback() {
        service.saveConfig("GITHUB_CLIENT_SECRET", "super-secret-1234", true, "OAUTH", "Secret", "admin");
        service.saveConfig("QWEN_MODEL", "qwen-max", false, "AI", "Model", "admin");

        Map<String, String> batch = new LinkedHashMap<>();
        batch.put("GITHUB_CLIENT_SECRET", ""); // blank means keep existing secret
        batch.put("APP_BASE_URL", "https://new-host.up.railway.app/");
        service.saveBatch(batch, "admin");

        assertEquals("super-secret-1234", service.get("GITHUB_CLIENT_SECRET"));
        assertEquals("https://new-host.up.railway.app/", service.get("APP_BASE_URL"));

        service.resetConfig("QWEN_MODEL");
        assertEquals("qwen-turbo", service.get("QWEN_MODEL"));
    }

    @Test
    void importsEnvBlockAndExportsWithOrWithoutSecrets() {
        String envBlock = """
                # comment
                export GITHUB_CLIENT_ID="ov-12345"
                GITHUB_CLIENT_SECRET='sec-9999'
                ADMIN_PASSWORD_HASH=should-be-ignored
                CUSTOM_FLAG=enabled
                """;

        int count = service.importEnvText(envBlock, "admin");
        assertEquals(3, count);
        assertEquals("ov-12345", service.get("GITHUB_CLIENT_ID"));
        assertEquals("sec-9999", service.get("GITHUB_CLIENT_SECRET"));
        assertEquals("enabled", service.get("CUSTOM_FLAG"));
        assertNull(service.getInternal(DynamicConfigService.INTERNAL_ADMIN_PASSWORD_HASH));

        String redacted = service.exportAsEnv(false);
        assertTrue(redacted.contains("GITHUB_CLIENT_ID=ov-12345"));
        assertTrue(redacted.contains("GITHUB_CLIENT_SECRET=__SET_IN_ADMIN_PANEL__"));
        assertFalse(redacted.contains("sec-9999"));

        String full = service.exportAsEnv(true);
        assertTrue(full.contains("GITHUB_CLIENT_SECRET=sec-9999"));
    }

    @Test
    void dynamicClientRegistrationRebuildsLiveOnConfigUpdate() {
        DynamicClientRegistrationRepository repo = new DynamicClientRegistrationRepository(service);
        ClientRegistration initial = repo.findByRegistrationId("github");
        assertNotNull(initial);
        assertEquals("unconfigured-client-id", initial.getClientId());

        service.saveConfig("GITHUB_CLIENT_ID", "live-client-id", false, "OAUTH", "", "admin");
        service.saveConfig("GITHUB_CLIENT_SECRET", "live-client-secret", true, "OAUTH", "", "admin");
        service.saveConfig("APP_BASE_URL", "https://galactico.up.railway.app", false, "HOSTING", "", "admin");

        ClientRegistration updated = repo.findByRegistrationId("github");
        assertEquals("live-client-id", updated.getClientId());
        assertEquals("live-client-secret", updated.getClientSecret());
        assertEquals("https://galactico.up.railway.app/login/oauth2/code/github", updated.getRedirectUri());
    }
}
