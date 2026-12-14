package com.autotrack.config;

import com.autotrack.service.DynamicConfigService;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dynamic OAuth2 ClientRegistrationRepository backed by DynamicConfigService.
 * Rebuilds GitHub OAuth registrations automatically whenever secrets or redirect URIs
 * are changed in the Admin Panel, and safely uses placeholders if unconfigured so the app
 * can still boot and serve /admin on a fresh hosting platform.
 */
@Component
public class DynamicClientRegistrationRepository implements ClientRegistrationRepository, Iterable<ClientRegistration> {

    private final DynamicConfigService configService;
    private volatile long cachedVersion = -1L;
    private volatile Map<String, ClientRegistration> registrations = Map.of();

    public DynamicClientRegistrationRepository(DynamicConfigService configService) {
        this.configService = configService;
        rebuildIfNeeded();
    }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) {
        rebuildIfNeeded();
        return registrations.get(registrationId);
    }

    @Override
    public Iterator<ClientRegistration> iterator() {
        rebuildIfNeeded();
        return registrations.values().iterator();
    }

    private void rebuildIfNeeded() {
        long currentVersion = configService.getVersion();
        if (currentVersion == cachedVersion && !registrations.isEmpty()) {
            return;
        }
        synchronized (this) {
            currentVersion = configService.getVersion();
            if (currentVersion == cachedVersion && !registrations.isEmpty()) {
                return;
            }

            Map<String, ClientRegistration> next = new LinkedHashMap<>();
            next.put("github", buildGithubRegistration());
            next.put("github-extension", buildExtensionRegistration());
            this.registrations = Map.copyOf(next);
            this.cachedVersion = currentVersion;
        }
    }

    private ClientRegistration buildGithubRegistration() {
        String clientId = nonEmptyOrFallback(configService.get("GITHUB_CLIENT_ID"), "unconfigured-client-id");
        String clientSecret = nonEmptyOrFallback(configService.get("GITHUB_CLIENT_SECRET"), "unconfigured-client-secret");

        String redirectUri;
        if (configService.hasDatabaseOverride("OAUTH_REDIRECT_URI")) {
            redirectUri = configService.get("OAUTH_REDIRECT_URI");
        } else if (configService.hasDatabaseOverride("APP_BASE_URL")) {
            String baseUrl = configService.get("APP_BASE_URL");
            redirectUri = baseUrl.replaceAll("/+$", "") + "/login/oauth2/code/github";
        } else {
            redirectUri = configService.get("OAUTH_REDIRECT_URI");
            if (redirectUri == null || redirectUri.isBlank()) {
                String baseUrl = configService.get("APP_BASE_URL");
                if (baseUrl != null && !baseUrl.isBlank() && !baseUrl.contains("localhost")) {
                    redirectUri = baseUrl.replaceAll("/+$", "") + "/login/oauth2/code/github";
                } else {
                    redirectUri = "{baseUrl}/login/oauth2/code/{registrationId}";
                }
            }
        }

        return CommonOAuth2Provider.GITHUB.getBuilder("github")
                .clientId(clientId)
                .clientSecret(clientSecret)
                .scope("read:user", "user:email")
                .redirectUri(redirectUri)
                .build();
    }

    private ClientRegistration buildExtensionRegistration() {
        String clientId = nonEmptyOrFallback(configService.get("GITHUB_EXTENSION_CLIENT_ID"), "unconfigured-extension-client-id");
        String clientSecret = nonEmptyOrFallback(configService.get("GITHUB_EXTENSION_CLIENT_SECRET"), "unconfigured-extension-client-secret");
        String redirectUri = nonEmptyOrFallback(
                configService.get("OAUTH_EXTENSION_REDIRECT_URI"),
                "vscode://publisher.autotrack"
        );

        return CommonOAuth2Provider.GITHUB.getBuilder("github-extension")
                .clientId(clientId)
                .clientSecret(clientSecret)
                .scope("read:user", "user:email")
                .redirectUri(redirectUri)
                .build();
    }

    private static String nonEmptyOrFallback(String val, String fallback) {
        return (val != null && !val.trim().isEmpty()) ? val.trim() : fallback;
    }
}
