package com.autotrack.controller;

import com.autotrack.config.DynamicClientRegistrationRepository;
import com.autotrack.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.main.web-application-type=servlet",
                "spring.autoconfigure.exclude=",
                "spring.datasource.enabled=true",
                "spring.jpa.enabled=true",
                "spring.sql.init.mode=never",
                "spring.datasource.initialization-mode=never",
                "spring.jpa.hibernate.ddl-auto=create-drop"
        }
)
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:application-test.properties")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdminSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DynamicConfigService dynamicConfigService;

    @Autowired
    private DynamicClientRegistrationRepository clientRegistrationRepository;

    @MockBean
    private BacklogService backlogService;
    @MockBean
    private TimelineService timelineService;
    @MockBean
    private ProjectService projectService;
    @MockBean
    private UserService userService;
    @MockBean
    private SprintService sprintService;

    @Test
    void unauthenticatedGetAdminRendersLoginPageAndProtectsEndpoints() throws Exception {
        mockMvc.perform(get("/admin"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Sign in to Admin Panel")));

        mockMvc.perform(get("/admin/api/reveal/QWEN_API_KEY"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/admin/login"));

        mockMvc.perform(post("/admin/config/save").with(csrf()).param("cfg_APP_BASE_URL", "https://evil.test"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("**/admin/login"));
    }

    @Test
    @WithMockUser(username = "member", roles = {"MEMBER"})
    void nonAdminUserIsDeniedAccessToAdminApi() throws Exception {
        mockMvc.perform(get("/admin/config/export"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/login?denied=true"));
    }

    @Test
    void adminCanSignInSaveSecretsAndUpdateCredentials() throws Exception {
        // 1. Login with requested default admin credentials
        MvcResult loginResult = mockMvc.perform(post("/admin/login")
                        .with(csrf())
                        .param("email", "misbah244176@gmail.com")
                        .param("password", "69698080"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"))
                .andReturn();

        MockHttpSession adminSession = (MockHttpSession) loginResult.getRequest().getSession(false);
        assertNotNull(adminSession);

        // 2. Dashboard renders for authenticated admin
        mockMvc.perform(get("/admin").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Galactico Admin Control Plane")));

        // 3. Save secrets & hosting URL via Admin Panel
        mockMvc.perform(post("/admin/config/save")
                        .session(adminSession)
                        .with(csrf())
                        .param("cfg_APP_BASE_URL", "https://galactico-prod.up.railway.app")
                        .param("cfg_GITHUB_CLIENT_ID", "ov23-railway-id")
                        .param("cfg_GITHUB_CLIENT_SECRET", "railway-secret-999")
                        .param("cfg_QWEN_API_KEY", "sk-qwen-live-key"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin?saved=true"));

        // 4. Verify live propagation into DynamicConfigService and OAuth2 ClientRegistration
        assertEquals("https://galactico-prod.up.railway.app", dynamicConfigService.get("APP_BASE_URL"));
        assertEquals("sk-qwen-live-key", dynamicConfigService.get("QWEN_API_KEY"));
        var reg = clientRegistrationRepository.findByRegistrationId("github");
        assertEquals("ov23-railway-id", reg.getClientId());
        assertEquals("railway-secret-999", reg.getClientSecret());
        assertEquals("https://galactico-prod.up.railway.app/login/oauth2/code/github", reg.getRedirectUri());

        // 5. Reveal endpoint works for authenticated admin
        mockMvc.perform(get("/admin/api/reveal/QWEN_API_KEY").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("sk-qwen-live-key"));

        // 6. Change admin password and verify old password fails while new password succeeds
        mockMvc.perform(post("/admin/credentials")
                        .session(adminSession)
                        .with(csrf())
                        .param("currentPassword", "69698080")
                        .param("newPassword", "newAdminPass123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin?credsUpdated=true"));

        mockMvc.perform(post("/admin/login")
                        .with(csrf())
                        .param("email", "misbah244176@gmail.com")
                        .param("password", "69698080"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/login?error=true"));

        mockMvc.perform(post("/admin/login")
                        .with(csrf())
                        .param("email", "misbah244176@gmail.com")
                        .param("password", "newAdminPass123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"));
    }
}
