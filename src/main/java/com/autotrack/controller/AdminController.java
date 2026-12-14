package com.autotrack.controller;

import com.autotrack.service.AdminAuthService;
import com.autotrack.service.DynamicConfigService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Separate Admin Panel controller for managing runtime environment variables,
 * secrets, OAuth credentials, and hosting migration settings at /admin.
 */
@Controller
@RequestMapping("/admin")
public class AdminController {

    private static final String PREFIX = "cfg_";

    private final DynamicConfigService dynamicConfigService;
    private final AdminAuthService adminAuthService;
    private final Environment environment;

    public AdminController(DynamicConfigService dynamicConfigService,
                           AdminAuthService adminAuthService,
                           Environment environment) {
        this.dynamicConfigService = dynamicConfigService;
        this.adminAuthService = adminAuthService;
        this.environment = environment;
    }

    @GetMapping
    public String adminRoot(Authentication authentication, HttpServletRequest request, Model model) {
        if (!isAdminAuthenticated(authentication)) {
            return "admin/login";
        }
        populateDashboardModel(model, request);
        return "admin/dashboard";
    }

    @GetMapping("/login")
    public String adminLogin(Authentication authentication) {
        if (isAdminAuthenticated(authentication)) {
            return "redirect:/admin";
        }
        return "admin/login";
    }

    @PostMapping("/config/save")
    public String saveConfigs(@RequestParam Map<String, String> params,
                              RedirectAttributes redirectAttributes) {
        Map<String, String> updates = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (entry.getKey().startsWith(PREFIX)) {
                String configKey = entry.getKey().substring(PREFIX.length());
                updates.put(configKey, entry.getValue());
            }
        }
        dynamicConfigService.saveBatch(updates, adminAuthService.getEffectiveAdminEmail());
        redirectAttributes.addFlashAttribute("statusMessage", "Configuration saved and applied live.");
        return "redirect:/admin?saved=true";
    }

    @PostMapping("/config/custom")
    public String saveCustomConfig(@RequestParam String key,
                                   @RequestParam(required = false, defaultValue = "") String value,
                                   @RequestParam(required = false, defaultValue = "false") boolean secret,
                                   @RequestParam(required = false, defaultValue = "CUSTOM") String category,
                                   @RequestParam(required = false, defaultValue = "Custom environment variable") String description,
                                   RedirectAttributes redirectAttributes) {
        try {
            dynamicConfigService.saveConfig(
                    key, value, secret, category, description, adminAuthService.getEffectiveAdminEmail());
            redirectAttributes.addFlashAttribute("statusMessage", "Saved variable " + key.trim().toUpperCase() + ".");
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin";
    }

    @PostMapping("/config/reset")
    public String resetConfig(@RequestParam String key, RedirectAttributes redirectAttributes) {
        try {
            dynamicConfigService.resetConfig(key);
            redirectAttributes.addFlashAttribute("statusMessage",
                    "Reset " + key + " back to host environment / default value.");
        } catch (IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin";
    }

    @PostMapping("/config/import")
    public String importEnv(@RequestParam String envContent, RedirectAttributes redirectAttributes) {
        int imported = dynamicConfigService.importEnvText(envContent, adminAuthService.getEffectiveAdminEmail());
        redirectAttributes.addFlashAttribute("statusMessage",
                "Imported " + imported + " configuration variable(s) into persistent storage.");
        return "redirect:/admin";
    }

    @GetMapping("/config/export")
    public ResponseEntity<String> exportEnv(@RequestParam(defaultValue = "false") boolean includeSecrets) {
        String content = dynamicConfigService.exportAsEnv(includeSecrets);
        String filename = includeSecrets ? "galactico-with-secrets.env" : "galactico-template.env";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                .contentType(MediaType.TEXT_PLAIN)
                .body(content);
    }

    @GetMapping("/api/reveal/{key}")
    @ResponseBody
    public ResponseEntity<Map<String, String>> revealSecret(@PathVariable String key) {
        try {
            String value = dynamicConfigService.getEffectiveSecret(key);
            return ResponseEntity.ok(Map.of("key", key.toUpperCase(), "value", value != null ? value : ""));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/credentials")
    public String updateAdminCredentials(@RequestParam String currentPassword,
                                         @RequestParam(required = false, defaultValue = "") String newEmail,
                                         @RequestParam(required = false, defaultValue = "") String newPassword,
                                         RedirectAttributes redirectAttributes) {
        try {
            adminAuthService.updateCredentials(currentPassword, newEmail, newPassword);
            redirectAttributes.addFlashAttribute("statusMessage", "Admin credentials updated successfully.");
            return "redirect:/admin?credsUpdated=true";
        } catch (IllegalArgumentException e) {
            return "redirect:/admin?credsError=" + URLEncoder.encode(e.getMessage(), StandardCharsets.UTF_8);
        }
    }

    private void populateDashboardModel(Model model, HttpServletRequest request) {
        List<DynamicConfigService.ConfigEntryView> entries = dynamicConfigService.getAllViews();
        model.addAttribute("entries", entries);
        model.addAttribute("adminEmail", adminAuthService.getEffectiveAdminEmail());
        model.addAttribute("configVersion", dynamicConfigService.getVersion());

        long dbOverridesCount = entries.stream().filter(e -> "DATABASE".equals(e.source())).count();
        long configuredCount = entries.stream().filter(DynamicConfigService.ConfigEntryView::configured).count();
        model.addAttribute("dbOverridesCount", dbOverridesCount);
        model.addAttribute("configuredCount", configuredCount);
        model.addAttribute("totalCount", entries.size());

        String detectedBaseUrl = resolveDetectedBaseUrl(request);
        model.addAttribute("detectedBaseUrl", detectedBaseUrl);
        model.addAttribute("oauthCallbackUrl", detectedBaseUrl + "/login/oauth2/code/github");
        model.addAttribute("githubWebhookUrl", detectedBaseUrl + "/api/webhooks/github");
        model.addAttribute("extensionAuthUrl", detectedBaseUrl + "/api/auth/login-url");

        model.addAttribute("activeProfiles", String.join(", ",
                environment.getActiveProfiles().length > 0 ? environment.getActiveProfiles() : new String[]{"default"}));
        model.addAttribute("serverPort", environment.getProperty("server.port", "5000"));
        model.addAttribute("railwayDomain", environment.getProperty("RAILWAY_PUBLIC_DOMAIN", "Not detected"));
        model.addAttribute("railwayEnv", environment.getProperty("RAILWAY_ENVIRONMENT_NAME",
                environment.getProperty("RAILWAY_ENVIRONMENT", "N/A")));
        model.addAttribute("datasourceSummary", summarizeDatasourceUrl(environment.getProperty("spring.datasource.url", "")));
    }

    private String resolveDetectedBaseUrl(HttpServletRequest request) {
        String configured = dynamicConfigService.get("APP_BASE_URL");
        if (configured != null && !configured.isBlank() && !configured.contains("localhost")) {
            return configured.replaceAll("/+$", "");
        }
        String proto = request.getHeader("X-Forwarded-Proto");
        String scheme = (proto != null && !proto.isBlank()) ? proto.split(",")[0].trim() : request.getScheme();
        String forwardedHost = request.getHeader("X-Forwarded-Host");
        String host = (forwardedHost != null && !forwardedHost.isBlank())
                ? forwardedHost.split(",")[0].trim()
                : request.getHeader("Host");
        if (host != null && !host.isBlank()) {
            return scheme + "://" + host.trim();
        }
        if (configured != null && !configured.isBlank()) {
            return configured.replaceAll("/+$", "");
        }
        return scheme + "://" + request.getServerName() + ":" + request.getServerPort();
    }

    private String summarizeDatasourceUrl(String jdbcUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            return "Not configured";
        }
        int qIdx = jdbcUrl.indexOf('?');
        String base = qIdx > 0 ? jdbcUrl.substring(0, qIdx) : jdbcUrl;
        // Strip any embedded credentials if present
        return base.replaceAll("://[^/@]+@", "://***@");
    }

    private static boolean isAdminAuthenticated(Authentication auth) {
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
