package com.autotrack.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.Profiles;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Adapts Railway-injected environment variables (PORT, DATABASE_URL, PGHOST/PGUSER/...,
 * RAILWAY_PUBLIC_DOMAIN) into standard Spring Boot properties without breaking local Docker or tests.
 */
public class RailwayEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String PROPERTY_SOURCE_NAME = "railwayEnvironmentOverrides";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.acceptsProfiles(Profiles.of("test"))) {
            return;
        }

        Map<String, Object> overrides = new LinkedHashMap<>();

        configurePort(environment, overrides);
        configureDatabase(environment, overrides);
        configureBaseUrlAndOAuth(environment, overrides);

        if (!overrides.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides));
        }
    }

    private void configurePort(ConfigurableEnvironment env, Map<String, Object> overrides) {
        String port = firstNonBlank(env.getProperty("PORT"), env.getProperty("SERVER_PORT"));
        if (port != null) {
            overrides.put("server.port", port);
        }
    }

    private void configureDatabase(ConfigurableEnvironment env, Map<String, Object> overrides) {
        String currentDatasourceUrl = trimToNull(env.getProperty("spring.datasource.url"));
        if (currentDatasourceUrl != null && currentDatasourceUrl.startsWith("jdbc:h2:")) {
            return;
        }

        String explicitDbUrl = firstNonBlank(env.getProperty("DB_URL"), env.getProperty("SPRING_DATASOURCE_URL"));
        String explicitUser = firstNonBlank(env.getProperty("DB_USERNAME"), env.getProperty("SPRING_DATASOURCE_USERNAME"));
        String explicitPass = firstNonBlank(env.getProperty("DB_PASSWORD"), env.getProperty("SPRING_DATASOURCE_PASSWORD"));

        if (explicitDbUrl != null) {
            if (isLibpqPostgresUri(explicitDbUrl)) {
                ParsedPostgresUri parsed = parsePostgresUri(explicitDbUrl);
                overrides.put("spring.datasource.url", parsed.jdbcUrl);
                if (explicitUser == null && parsed.username != null) {
                    overrides.put("spring.datasource.username", parsed.username);
                }
                if (explicitPass == null && parsed.password != null) {
                    overrides.put("spring.datasource.password", parsed.password);
                }
            }
            return;
        }

        String databaseUrl = trimToNull(env.getProperty("DATABASE_URL"));
        if (databaseUrl != null) {
            ParsedPostgresUri parsed = parsePostgresUri(databaseUrl);
            overrides.put("spring.datasource.url", parsed.jdbcUrl);
            if (explicitUser == null && parsed.username != null) {
                overrides.put("spring.datasource.username", parsed.username);
            }
            if (explicitPass == null && parsed.password != null) {
                overrides.put("spring.datasource.password", parsed.password);
            }
            return;
        }

        String pgHost = trimToNull(env.getProperty("PGHOST"));
        if (pgHost != null) {
            String pgPort = firstNonBlank(env.getProperty("PGPORT"), "5432");
            String pgDb = firstNonBlank(env.getProperty("PGDATABASE"), env.getProperty("DB_NAME"), "railway");
            overrides.put("spring.datasource.url", "jdbc:postgresql://" + pgHost + ":" + pgPort + "/" + pgDb);

            String pgUser = trimToNull(env.getProperty("PGUSER"));
            String pgPass = trimToNull(env.getProperty("PGPASSWORD"));
            if (explicitUser == null && pgUser != null) {
                overrides.put("spring.datasource.username", pgUser);
            }
            if (explicitPass == null && pgPass != null) {
                overrides.put("spring.datasource.password", pgPass);
            }
        }
    }

    private void configureBaseUrlAndOAuth(ConfigurableEnvironment env, Map<String, Object> overrides) {
        String explicitBaseUrl = firstNonBlank(env.getProperty("APP_BASE_URL"), env.getProperty("BASE_URL"));
        String railwayDomain = trimToNull(env.getProperty("RAILWAY_PUBLIC_DOMAIN"));

        String resolvedBaseUrl = null;
        if (explicitBaseUrl != null) {
            resolvedBaseUrl = stripTrailingSlashes(explicitBaseUrl);
        } else if (railwayDomain != null) {
            resolvedBaseUrl = normalizeHttpsUrl(railwayDomain);
        }

        if (resolvedBaseUrl != null) {
            overrides.put("app.base-url", resolvedBaseUrl);
            overrides.put("APP_BASE_URL", resolvedBaseUrl);
            overrides.put("BASE_URL", resolvedBaseUrl);
        }

        String explicitRedirect = trimToNull(env.getProperty("OAUTH_REDIRECT_URI"));
        if (explicitRedirect == null) {
            if (resolvedBaseUrl != null) {
                overrides.put("spring.security.oauth2.client.registration.github.redirect-uri",
                        resolvedBaseUrl + "/login/oauth2/code/github");
            } else {
                overrides.put("spring.security.oauth2.client.registration.github.redirect-uri",
                        "{baseUrl}/login/oauth2/code/{registrationId}");
            }
        }
    }

    static boolean isLibpqPostgresUri(String url) {
        return url.startsWith("postgres://") || url.startsWith("postgresql://");
    }

    static ParsedPostgresUri parsePostgresUri(String rawUrl) {
        String candidate = rawUrl.trim();
        if (candidate.startsWith("jdbc:")) {
            candidate = candidate.substring(5);
        }

        URI uri = URI.create(candidate);
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Invalid PostgreSQL URL (missing host): " + rawUrl);
        }

        StringBuilder jdbc = new StringBuilder("jdbc:postgresql://").append(host);
        if (uri.getPort() > 0) {
            jdbc.append(":").append(uri.getPort());
        }
        String path = uri.getRawPath();
        jdbc.append((path == null || path.isEmpty()) ? "/railway" : path);
        if (uri.getRawQuery() != null && !uri.getRawQuery().isBlank()) {
            jdbc.append("?").append(uri.getRawQuery());
        }

        String username = null;
        String password = null;
        String userInfo = uri.getRawUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) {
            int colonIdx = userInfo.indexOf(':');
            if (colonIdx >= 0) {
                username = urlDecode(userInfo.substring(0, colonIdx));
                password = urlDecode(userInfo.substring(colonIdx + 1));
            } else {
                username = urlDecode(userInfo);
            }
        }

        return new ParsedPostgresUri(jdbc.toString(), username, password);
    }

    private static String urlDecode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static String normalizeHttpsUrl(String domainOrUrl) {
        String normalized = stripTrailingSlashes(domainOrUrl);
        if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
            return normalized;
        }
        return "https://" + normalized;
    }

    private static String stripTrailingSlashes(String value) {
        return value.replaceAll("/+$", "");
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            String trimmed = trimToNull(candidate);
            if (trimmed != null) {
                return trimmed;
            }
        }
        return null;
    }

    static final class ParsedPostgresUri {
        final String jdbcUrl;
        final String username;
        final String password;

        ParsedPostgresUri(String jdbcUrl, String username, String password) {
            this.jdbcUrl = jdbcUrl;
            this.username = username;
            this.password = password;
        }
    }
}
