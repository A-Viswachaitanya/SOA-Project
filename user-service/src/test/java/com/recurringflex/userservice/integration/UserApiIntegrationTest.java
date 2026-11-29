package com.recurringflex.userservice.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.recurringflex.userservice.repository.RefreshTokenRepository;
import com.recurringflex.userservice.security.JwtUtil;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Full Spring context (controllers, Spring Security, GatewayAuthFilter, services, JPA) against an
 * in-memory H2 database. Requests carry the headers the API Gateway would add after validating a JWT.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserApiIntegrationTest {

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JwtUtil jwtUtil;

    @Autowired
    private RefreshTokenRepository refreshTokens;

    @Value("${internal.secret}")
    private String internalSecret;

    @Value("${admin.password}")
    private String adminPassword;

    // ---- helpers ----

    private record Account(long id, String username, String password) {}

    // As forwarded by the gateway for a public endpoint
    private MockHttpServletRequestBuilder viaGateway(MockHttpServletRequestBuilder request) {
        return request.header("X-Internal-Secret", internalSecret).contentType(MediaType.APPLICATION_JSON);
    }

    // As forwarded by the gateway after validating the caller's JWT
    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long userId, String role) {
        return viaGateway(request).header("X-User-Id", userId).header("X-User-Role", role);
    }

    private String body(Object value) throws Exception {
        return json.writeValueAsString(value);
    }

    private Account register() throws Exception {
        String username = "user" + SEQ.incrementAndGet();
        String password = "password-" + username;
        String response = mvc.perform(viaGateway(post("/api/users/register"))
                        .content(body(Map.of("username", username, "email", username + "@test.local", "password", password))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new Account(json.readTree(response).get("id").asLong(), username, password);
    }

    private JsonNode login(String username, String password) throws Exception {
        String response = mvc.perform(viaGateway(post("/api/users/login"))
                        .content(body(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response);
    }

    private org.springframework.test.web.servlet.ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(viaGateway(post("/api/users/refresh")).content(body(Map.of("refreshToken", refreshToken))));
    }

    // ---- gateway-only access ----

    @Test
    @DisplayName("Direct call without the gateway's internal secret: 401")
    void directAccessRejected() throws Exception {
        mvc.perform(get("/api/users/1").header("X-User-Id", "1").header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error", containsString("Use the API Gateway")));
    }

    @Test
    @DisplayName("Wrong internal secret: 401")
    void wrongInternalSecretRejected() throws Exception {
        mvc.perform(get("/api/users").header("X-Internal-Secret", "guess").header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Protected endpoint without a forwarded identity: 401")
    void protectedEndpointNeedsIdentity() throws Exception {
        mvc.perform(viaGateway(get("/api/users/1"))).andExpect(status().isUnauthorized());
    }

    // ---- registration and login ----

    @Test
    @DisplayName("Register → login: JWT carries the user's id and USER role; password is never returned")
    void registerAndLogin() throws Exception {
        Account account = register();

        JsonNode auth = login(account.username(), account.password());

        assertEquals("Bearer", auth.get("tokenType").asText());
        assertEquals(900, auth.get("expiresIn").asLong());
        assertFalse(auth.get("refreshToken").asText().isBlank());
        Claims claims = jwtUtil.extractClaims(auth.get("token").asText());
        assertEquals(String.valueOf(account.id()), claims.getSubject());
        assertEquals("USER", claims.get("role", String.class));

        mvc.perform(as(get("/api/users/" + account.id()), account.id(), "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(account.username()))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    @DisplayName("Register ignores a 'role' field: self-registration is always USER")
    void registerCannotChooseRole() throws Exception {
        String username = "sneaky" + SEQ.incrementAndGet();
        mvc.perform(viaGateway(post("/api/users/register"))
                        .content(body(Map.of("username", username, "email", username + "@test.local",
                                "password", "password123", "role", "ADMIN"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    @DisplayName("Register validation: bad email and short password give 400 with field errors")
    void registerValidation() throws Exception {
        mvc.perform(viaGateway(post("/api/users/register"))
                        .content(body(Map.of("username", "ab", "email", "not-an-email", "password", "short"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.email").exists())
                .andExpect(jsonPath("$.details.password").exists())
                .andExpect(jsonPath("$.details.username").exists());
    }

    @Test
    @DisplayName("Register with a taken username: 400")
    void registerDuplicate() throws Exception {
        Account account = register();
        mvc.perform(viaGateway(post("/api/users/register"))
                        .content(body(Map.of("username", account.username(), "email", "other@test.local", "password", "password123"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Username already exists")));
    }

    @Test
    @DisplayName("Wrong password and unknown user get the same 401")
    void loginFailuresLookTheSame() throws Exception {
        Account account = register();
        mvc.perform(viaGateway(post("/api/users/login")).content(body(Map.of("username", account.username(), "password", "wrong-password"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid username or password"));
        mvc.perform(viaGateway(post("/api/users/login")).content(body(Map.of("username", "nobody-here", "password", "wrong-password"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid username or password"));
    }

    @Test
    @DisplayName("Seeded admin can log in and gets the ADMIN role")
    void seededAdminLogin() throws Exception {
        JsonNode auth = login("admin", adminPassword);
        assertEquals("ADMIN", jwtUtil.extractClaims(auth.get("token").asText()).get("role", String.class));
    }

    // ---- refresh tokens ----

    @Test
    @DisplayName("Refresh: returns new tokens and the old refresh token cannot be used again")
    void refreshRotatesTokens() throws Exception {
        Account account = register();
        JsonNode first = login(account.username(), account.password());

        String response = refresh(first.get("refreshToken").asText())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Token refreshed"))
                .andReturn().getResponse().getContentAsString();
        JsonNode second = json.readTree(response);

        assertNotEquals(first.get("refreshToken").asText(), second.get("refreshToken").asText());
        assertNotEquals(first.get("token").asText(), second.get("token").asText());
        assertEquals(String.valueOf(account.id()), jwtUtil.extractClaims(second.get("token").asText()).getSubject());

        refresh(first.get("refreshToken").asText()).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Refresh token reuse: all of the user's sessions are revoked (stolen-token defence)")
    void refreshReuseRevokesEverything() throws Exception {
        Account account = register();
        String stolen = login(account.username(), account.password()).get("refreshToken").asText();
        String otherSession = login(account.username(), account.password()).get("refreshToken").asText();

        String legit = json.readTree(refresh(stolen).andReturn().getResponse().getContentAsString())
                .get("refreshToken").asText();

        // Attacker replays the used token
        refresh(stolen).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Invalid or expired refresh token"));

        // Every session of that user is now dead
        refresh(legit).andExpect(status().isUnauthorized());
        refresh(otherSession).andExpect(status().isUnauthorized());
        assertEquals(0, refreshTokens.countByUserIdAndRevokedFalse(account.id()));
    }

    @Test
    @DisplayName("Refresh with an unknown or missing token: 401 / 400")
    void refreshInvalid() throws Exception {
        refresh("made-up-token").andExpect(status().isUnauthorized());
        mvc.perform(viaGateway(post("/api/users/refresh")).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.refreshToken").exists());
    }

    @Test
    @DisplayName("Logout revokes the user's refresh tokens")
    void logoutRevokesRefreshTokens() throws Exception {
        Account account = register();
        String refreshToken = login(account.username(), account.password()).get("refreshToken").asText();

        mvc.perform(as(post("/api/users/logout"), account.id(), "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Logged out"));

        refresh(refreshToken).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Changing the password ends existing sessions; the new password works")
    void passwordChangeRevokesSessions() throws Exception {
        Account account = register();
        String refreshToken = login(account.username(), account.password()).get("refreshToken").asText();

        mvc.perform(as(put("/api/users/" + account.id()), account.id(), "USER")
                        .content(body(Map.of("password", "a-brand-new-password"))))
                .andExpect(status().isOk());

        refresh(refreshToken).andExpect(status().isUnauthorized());
        login(account.username(), "a-brand-new-password");
    }

    // ---- CRUD and ownership ----

    @Test
    @DisplayName("A USER cannot read, update or delete another user: 403")
    void ownershipEnforced() throws Exception {
        Account alice = register();
        Account bob = register();

        mvc.perform(as(get("/api/users/" + bob.id()), alice.id(), "USER")).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/users/" + bob.id()), alice.id(), "USER").content(body(Map.of("email", "x@test.local"))))
                .andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/users/" + bob.id()), alice.id(), "USER")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("A USER cannot list all users or promote themselves")
    void userCannotEscalate() throws Exception {
        Account alice = register();

        mvc.perform(as(get("/api/users"), alice.id(), "USER")).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/users/" + alice.id()), alice.id(), "USER").content(body(Map.of("role", "ADMIN"))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("ADMIN: list users, promote a user, update and delete them (full CRUD)")
    void adminCrud() throws Exception {
        Account target = register();

        mvc.perform(as(get("/api/users"), 999, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].username", hasItems("admin", target.username())));

        mvc.perform(as(put("/api/users/" + target.id()), 999, "ADMIN")
                        .content(body(Map.of("role", "admin", "email", target.username() + "@new.local"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.email").value(target.username() + "@new.local"));

        mvc.perform(as(get("/api/users/username/" + target.username()), 999, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(target.id()));

        mvc.perform(as(delete("/api/users/" + target.id()), 999, "ADMIN"))
                .andExpect(status().isOk());
        mvc.perform(as(get("/api/users/" + target.id()), 999, "ADMIN"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("A user can delete their own account; their refresh tokens stop working")
    void selfDelete() throws Exception {
        Account account = register();
        String refreshToken = login(account.username(), account.password()).get("refreshToken").asText();

        mvc.perform(as(delete("/api/users/" + account.id()), account.id(), "USER")).andExpect(status().isOk());

        refresh(refreshToken).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Update validation: invalid role value gives 400")
    void updateValidation() throws Exception {
        Account account = register();
        mvc.perform(as(put("/api/users/" + account.id()), 999, "ADMIN").content(body(Map.of("role", "SUPERUSER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.role").exists());
    }
}
