package com.autotrack.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.support.SpringFactoriesLoader;
import org.springframework.mock.env.MockEnvironment;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RailwayEnvironmentPostProcessorTest {

    private final RailwayEnvironmentPostProcessor processor = new RailwayEnvironmentPostProcessor();

    @Test
    void convertsRailwayDatabaseUrlAndDecodesCredentials() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATABASE_URL", "postgresql://pguser:p%40ss%3Aword@postgres.railway.internal:5432/railway?sslmode=require");
        env.setProperty("PORT", "8080");
        env.setProperty("RAILWAY_PUBLIC_DOMAIN", "galactico-prod.up.railway.app");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("8080", env.getProperty("server.port"));
        assertEquals("jdbc:postgresql://postgres.railway.internal:5432/railway?sslmode=require",
                env.getProperty("spring.datasource.url"));
        assertEquals("pguser", env.getProperty("spring.datasource.username"));
        assertEquals("p@ss:word", env.getProperty("spring.datasource.password"));
        assertEquals("https://galactico-prod.up.railway.app", env.getProperty("app.base-url"));
        assertEquals("https://galactico-prod.up.railway.app/login/oauth2/code/github",
                env.getProperty("spring.security.oauth2.client.registration.github.redirect-uri"));
    }

    @Test
    void buildsJdbcUrlFromPgVariablesWhenDatabaseUrlMissing() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("PGHOST", "monorail.proxy.rlwy.net");
        env.setProperty("PGPORT", "12345");
        env.setProperty("PGDATABASE", "railway");
        env.setProperty("PGUSER", "postgres");
        env.setProperty("PGPASSWORD", "secret");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://monorail.proxy.rlwy.net:12345/railway",
                env.getProperty("spring.datasource.url"));
        assertEquals("postgres", env.getProperty("spring.datasource.username"));
        assertEquals("secret", env.getProperty("spring.datasource.password"));
        assertEquals("{baseUrl}/login/oauth2/code/{registrationId}",
                env.getProperty("spring.security.oauth2.client.registration.github.redirect-uri"));
    }

    @Test
    void respectsExplicitJdbcDbUrlAndExplicitAppUrls() {
        MockEnvironment env = new MockEnvironment();
        Map<String, Object> props = new HashMap<>();
        props.put("DB_URL", "jdbc:postgresql://custom-host:5432/galactico");
        props.put("DATABASE_URL", "postgresql://ignored:ignored@other:5432/ignored");
        props.put("APP_BASE_URL", "https://custom.galactico.dev/");
        props.put("RAILWAY_PUBLIC_DOMAIN", "ignored.up.railway.app");
        props.put("OAUTH_REDIRECT_URI", "https://custom.galactico.dev/custom/callback");
        env.getPropertySources().addFirst(new MapPropertySource("testProps", props));

        processor.postProcessEnvironment(env, new SpringApplication());

        assertNull(env.getProperty("spring.datasource.url"));
        assertEquals("https://custom.galactico.dev", env.getProperty("app.base-url"));
        assertNull(env.getProperty("spring.security.oauth2.client.registration.github.redirect-uri"));
    }

    @Test
    void convertsLibpqUriProvidedInDbUrl() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DB_URL", "postgres://alice:wonder@db.internal:5432/appdb");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertEquals("jdbc:postgresql://db.internal:5432/appdb", env.getProperty("spring.datasource.url"));
        assertEquals("alice", env.getProperty("spring.datasource.username"));
        assertEquals("wonder", env.getProperty("spring.datasource.password"));
    }

    @Test
    void skipsOverridesUnderTestProfile() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("test");
        env.setProperty("DATABASE_URL", "postgresql://u:p@host:5432/db");
        env.setProperty("PORT", "9090");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertFalse(env.getPropertySources().contains(RailwayEnvironmentPostProcessor.PROPERTY_SOURCE_NAME));
        assertNull(env.getProperty("server.port"));
    }

    @Test
    void registeredInSpringFactories() {
        var names = SpringFactoriesLoader.loadFactoryNames(
                EnvironmentPostProcessor.class,
                getClass().getClassLoader());
        assertTrue(names.contains(RailwayEnvironmentPostProcessor.class.getName()));
    }
}
