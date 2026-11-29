package com.recurringflex.subscriptionservice.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.recurringflex.subscriptionservice.client.PaymentClient;
import com.recurringflex.subscriptionservice.client.UserClient;
import com.recurringflex.subscriptionservice.dto.PaymentRequest;
import com.recurringflex.subscriptionservice.dto.PaymentResponse;
import com.recurringflex.subscriptionservice.dto.UserResponse;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Full Spring context (GatewayAuthFilter, controllers, services, JPA on H2). Only the two remote
 * services are replaced: UserClient and PaymentClient are mocks here (the real Feign clients are
 * covered by ProviderContractTest against the providers' contract stubs).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubscriptionApiIntegrationTest {

    private static final AtomicLong USER_IDS = new AtomicLong(500);
    private static final long ADMIN_ID = 1L;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @MockBean
    private UserClient userClient;

    @MockBean
    private PaymentClient paymentClient;

    @Value("${internal.secret}")
    private String internalSecret;

    @BeforeEach
    void defaultStubs() {
        when(userClient.getUserById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return new UserResponse(id, "user" + id, "user" + id + "@test.local", "USER", LocalDateTime.now());
        });
        paymentsSucceed();
    }

    private void paymentsSucceed() {
        when(paymentClient.processPayment(any())).thenAnswer(inv -> {
            PaymentRequest r = inv.getArgument(0);
            return new PaymentResponse(1L, r.getSubscriptionId(), r.getUserId(), r.getAmount(), "SUCCESS", "TXN-TEST0001", LocalDateTime.now());
        });
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long userId, String role) {
        return request.header("X-Internal-Secret", internalSecret)
                .header("X-User-Id", userId)
                .header("X-User-Role", role)
                .contentType(MediaType.APPLICATION_JSON);
    }

    private long createPlan(String price, int days, boolean active) throws Exception {
        Map<String, Object> plan = Map.of("name", "Plan " + USER_IDS.incrementAndGet(), "description", "test plan",
                "price", price, "durationInDays", days, "active", active);
        String response = mvc.perform(as(post("/api/plans"), ADMIN_ID, "ADMIN").content(json.writeValueAsString(plan)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asLong();
    }

    private long subscribe(long userId, long planId) throws Exception {
        String response = mvc.perform(as(post("/api/subscriptions/subscribe"), userId, "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId, "autoRenew", true))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asLong();
    }

    // ---- access control ----

    @Test
    @DisplayName("Direct call without the internal secret: 401")
    void directAccessRejected() throws Exception {
        mvc.perform(get("/api/plans").header("X-User-Role", "ADMIN")).andExpect(status().isUnauthorized());
    }

    // ---- plans: full CRUD ----

    @Test
    @DisplayName("Plans CRUD as ADMIN: create, read, update, deactivate")
    void planCrud() throws Exception {
        long planId = createPlan("9.99", 30, true);

        mvc.perform(as(get("/api/plans/" + planId), 7, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(9.99))
                .andExpect(jsonPath("$.durationInDays").value(30));

        Map<String, Object> update = Map.of("name", "Premium", "description", "updated", "price", "19.99", "durationInDays", 90, "active", true);
        mvc.perform(as(put("/api/plans/" + planId), ADMIN_ID, "ADMIN").content(json.writeValueAsString(update)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Premium"))
                .andExpect(jsonPath("$.price").value(19.99));

        mvc.perform(as(delete("/api/plans/" + planId), ADMIN_ID, "ADMIN")).andExpect(status().isOk());

        mvc.perform(as(get("/api/plans/" + planId), 7, "USER"))
                .andExpect(jsonPath("$.active").value(false));
        mvc.perform(as(get("/api/plans/active"), 7, "USER"))
                .andExpect(jsonPath("$[*].id", not(hasItem((int) planId))));
        mvc.perform(as(get("/api/plans"), 7, "USER"))
                .andExpect(jsonPath("$[*].id", hasItem((int) planId)));
    }

    @Test
    @DisplayName("A USER cannot create, update or delete plans: 403")
    void userCannotManagePlans() throws Exception {
        long planId = createPlan("5.00", 30, true);
        Map<String, Object> plan = Map.of("name", "Hack", "price", "0", "durationInDays", 365);

        mvc.perform(as(post("/api/plans"), 7, "USER").content(json.writeValueAsString(plan))).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/plans/" + planId), 7, "USER").content(json.writeValueAsString(plan))).andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/plans/" + planId), 7, "USER")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Plan validation: missing name, negative price and zero duration give 400")
    void planValidation() throws Exception {
        Map<String, Object> invalid = new HashMap<>(Map.of("price", "-1", "durationInDays", 0));
        mvc.perform(as(post("/api/plans"), ADMIN_ID, "ADMIN").content(json.writeValueAsString(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.name").exists())
                .andExpect(jsonPath("$.details.price").exists())
                .andExpect(jsonPath("$.details.durationInDays").exists());
    }

    @Test
    @DisplayName("Unknown plan: 404")
    void planNotFound() throws Exception {
        mvc.perform(as(get("/api/plans/987654"), 7, "USER")).andExpect(status().isNotFound());
    }

    // ---- subscribe flow (user-service + payment-service) ----

    @Test
    @DisplayName("Subscribe: verifies the user, charges the plan price, and returns an ACTIVE subscription")
    void subscribeHappyPath() throws Exception {
        long user = USER_IDS.incrementAndGet();
        long planId = createPlan("12.50", 30, true);

        mvc.perform(as(post("/api/subscriptions/subscribe"), user, "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value(user))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.plan.id").value(planId))
                .andExpect(jsonPath("$.endDate").value(LocalDate.now().plusDays(30).toString()));

        verify(userClient).getUserById(user);
        ArgumentCaptor<PaymentRequest> charged = ArgumentCaptor.forClass(PaymentRequest.class);
        verify(paymentClient).processPayment(charged.capture());
        assertEquals(user, charged.getValue().getUserId());
        assertEquals(0, new BigDecimal("12.50").compareTo(charged.getValue().getAmount()));
    }

    @Test
    @DisplayName("Subscribe with a declined payment: 402 and the subscription is stored as CANCELLED")
    void subscribePaymentDeclined() throws Exception {
        long user = USER_IDS.incrementAndGet();
        long planId = createPlan("10.00", 30, true);
        // doReturn/doThrow: re-stubbing with when() would invoke the default answer with a null argument
        doReturn(new PaymentResponse(1L, 1L, user, new BigDecimal("10.00"), "FAILED", "TXN-FAIL0001", LocalDateTime.now()))
                .when(paymentClient).processPayment(any());

        mvc.perform(as(post("/api/subscriptions/subscribe"), user, "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId))))
                .andExpect(status().isPaymentRequired());

        mvc.perform(as(get("/api/subscriptions/user/" + user), user, "USER"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].status").value("CANCELLED"));
        mvc.perform(as(get("/api/subscriptions/user/" + user + "/active"), user, "USER"))
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("Subscribe while payment-service is down: 402, nothing stays ACTIVE")
    void subscribePaymentServiceDown() throws Exception {
        long user = USER_IDS.incrementAndGet();
        long planId = createPlan("10.00", 30, true);
        doThrow(new RuntimeException("Connection refused")).when(paymentClient).processPayment(any());

        mvc.perform(as(post("/api/subscriptions/subscribe"), user, "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId))))
                .andExpect(status().isPaymentRequired());
        mvc.perform(as(get("/api/subscriptions/user/" + user + "/active"), user, "USER"))
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    @DisplayName("Subscribe for a user that user-service doesn't know: 404, no payment taken")
    void subscribeUnknownUser() throws Exception {
        long user = USER_IDS.incrementAndGet();
        long planId = createPlan("10.00", 30, true);
        Request request = Request.create(Request.HttpMethod.GET, "/api/users/" + user, Map.of(), null, StandardCharsets.UTF_8, null);
        when(userClient.getUserById(user)).thenThrow(new FeignException.NotFound("Not Found", request, null, null));

        mvc.perform(as(post("/api/subscriptions/subscribe"), user, "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId))))
                .andExpect(status().isNotFound());
        verify(paymentClient, never()).processPayment(any());
    }

    @Test
    @DisplayName("Subscribe to an inactive plan: 400")
    void subscribeInactivePlan() throws Exception {
        long planId = createPlan("10.00", 30, false);
        mvc.perform(as(post("/api/subscriptions/subscribe"), USER_IDS.incrementAndGet(), "USER")
                        .content(json.writeValueAsString(Map.of("planId", planId))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("not active")));
    }

    @Test
    @DisplayName("A USER cannot subscribe someone else (403); an ADMIN can")
    void subscribeOnBehalf() throws Exception {
        long planId = createPlan("10.00", 30, true);
        long victim = USER_IDS.incrementAndGet();
        Map<String, Object> body = Map.of("userId", victim, "planId", planId);

        mvc.perform(as(post("/api/subscriptions/subscribe"), USER_IDS.incrementAndGet(), "USER").content(json.writeValueAsString(body)))
                .andExpect(status().isForbidden());
        mvc.perform(as(post("/api/subscriptions/subscribe"), ADMIN_ID, "ADMIN").content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userId").value(victim));
    }

    // ---- subscription lifecycle and ownership ----

    @Test
    @DisplayName("Owner can read, cancel (once) and renew their subscription; others get 403")
    void lifecycleAndOwnership() throws Exception {
        long owner = USER_IDS.incrementAndGet();
        long other = USER_IDS.incrementAndGet();
        long subId = subscribe(owner, createPlan("10.00", 30, true));

        mvc.perform(as(get("/api/subscriptions/" + subId), owner, "USER")).andExpect(status().isOk());
        mvc.perform(as(get("/api/subscriptions/" + subId), other, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/subscriptions/user/" + owner), other, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(put("/api/subscriptions/" + subId + "/cancel"), other, "USER")).andExpect(status().isForbidden());

        mvc.perform(as(put("/api/subscriptions/" + subId + "/cancel"), owner, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.autoRenew").value(false));
        mvc.perform(as(put("/api/subscriptions/" + subId + "/cancel"), owner, "USER"))
                .andExpect(status().isBadRequest());

        mvc.perform(as(put("/api/subscriptions/" + subId + "/renew"), owner, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        verify(paymentClient, times(2)).processPayment(any());
    }

    @Test
    @DisplayName("Renewal with a declined payment: 402 and the end date is unchanged")
    void renewPaymentDeclined() throws Exception {
        long owner = USER_IDS.incrementAndGet();
        long subId = subscribe(owner, createPlan("10.00", 30, true));
        String endDate = LocalDate.now().plusDays(30).toString();
        doReturn(new PaymentResponse(2L, subId, owner, new BigDecimal("10.00"), "FAILED", "TXN-FAIL0002", LocalDateTime.now()))
                .when(paymentClient).processPayment(any());

        mvc.perform(as(put("/api/subscriptions/" + subId + "/renew"), owner, "USER"))
                .andExpect(status().isPaymentRequired());
        mvc.perform(as(get("/api/subscriptions/" + subId), owner, "USER"))
                .andExpect(jsonPath("$.endDate").value(endDate));
    }

    @Test
    @DisplayName("Only ADMIN can list all subscriptions and delete one")
    void adminOnlyOperations() throws Exception {
        long owner = USER_IDS.incrementAndGet();
        long subId = subscribe(owner, createPlan("10.00", 30, true));

        mvc.perform(as(get("/api/subscriptions"), owner, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/subscriptions/" + subId), owner, "USER")).andExpect(status().isForbidden());

        mvc.perform(as(get("/api/subscriptions"), ADMIN_ID, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) subId)));
        mvc.perform(as(delete("/api/subscriptions/" + subId), ADMIN_ID, "ADMIN")).andExpect(status().isOk());
        mvc.perform(as(get("/api/subscriptions/" + subId), ADMIN_ID, "ADMIN")).andExpect(status().isNotFound());
    }
}
