package com.recurringflex.paymentservice.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Full Spring context (GatewayAuthFilter, controller, service, JPA) against in-memory H2.
 * Requests carry the headers the API Gateway, or subscription-service's Feign client, would add.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentApiIntegrationTest {

    // Distinct ids per test, so tests don't see each other's rows
    private static final AtomicLong IDS = new AtomicLong(1000);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Value("${internal.secret}")
    private String internalSecret;

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long userId, String role) {
        return request.header("X-Internal-Secret", internalSecret)
                .header("X-User-Id", userId)
                .header("X-User-Role", role)
                .contentType(MediaType.APPLICATION_JSON);
    }

    // Charge as subscription-service does (SYSTEM role); returns the new payment id
    private long charge(long subscriptionId, long userId, String amount) throws Exception {
        String response = mvc.perform(as(post("/api/payments/process"), userId, "SYSTEM")
                        .content(json.writeValueAsString(Map.of("subscriptionId", subscriptionId, "userId", userId, "amount", amount))))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asLong();
    }

    @Test
    @DisplayName("Direct call without the internal secret: 401")
    void directAccessRejected() throws Exception {
        mvc.perform(get("/api/payments").header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("subscription-service (SYSTEM) charges a subscription: 201, SUCCESS, TXN reference, stored")
    void processPayment() throws Exception {
        long user = IDS.incrementAndGet();
        long sub = IDS.incrementAndGet();

        mvc.perform(as(post("/api/payments/process"), user, "SYSTEM")
                        .content(json.writeValueAsString(Map.of("subscriptionId", sub, "userId", user, "amount", "19.99"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.amount").value(19.99))
                .andExpect(jsonPath("$.transactionRef", matchesPattern("TXN-[A-Z0-9]{8}")))
                .andExpect(jsonPath("$.paymentDate").exists());

        mvc.perform(as(get("/api/payments/subscription/" + sub), user, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].userId").value(user));
    }

    @Test
    @DisplayName("A USER cannot create payments: 403")
    void userCannotCharge() throws Exception {
        mvc.perform(as(post("/api/payments/process"), 5, "USER")
                        .content(json.writeValueAsString(Map.of("subscriptionId", 1, "userId", 5, "amount", "1.00"))))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Validation: missing fields and negative amount give 400")
    void validation() throws Exception {
        mvc.perform(as(post("/api/payments/process"), 1, "SYSTEM")
                        .content(json.writeValueAsString(Map.of("amount", "-5"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.subscriptionId").exists())
                .andExpect(jsonPath("$.details.userId").exists())
                .andExpect(jsonPath("$.details.amount").exists());
    }

    @Test
    @DisplayName("Owners can read their payments; other users get 403 or only their own rows")
    void ownership() throws Exception {
        long owner = IDS.incrementAndGet();
        long other = IDS.incrementAndGet();
        long sub = IDS.incrementAndGet();
        long paymentId = charge(sub, owner, "9.99");

        mvc.perform(as(get("/api/payments/" + paymentId), owner, "USER")).andExpect(status().isOk());
        mvc.perform(as(get("/api/payments/user/" + owner), owner, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)));

        mvc.perform(as(get("/api/payments/" + paymentId), other, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/payments/user/" + owner), other, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(get("/api/payments/subscription/" + sub), other, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(as(get("/api/payments"), owner, "USER")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("ADMIN: list, refund (only once), and delete a payment")
    void adminRefundAndDelete() throws Exception {
        long user = IDS.incrementAndGet();
        long paymentId = charge(IDS.incrementAndGet(), user, "25.00");

        mvc.perform(as(get("/api/payments"), 1, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem((int) paymentId)));

        mvc.perform(as(put("/api/payments/" + paymentId + "/refund"), user, "USER")).andExpect(status().isForbidden());

        mvc.perform(as(put("/api/payments/" + paymentId + "/refund"), 1, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFUNDED"));
        mvc.perform(as(put("/api/payments/" + paymentId + "/refund"), 1, "ADMIN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("Only SUCCESS payments can be refunded")));

        mvc.perform(as(delete("/api/payments/" + paymentId), user, "USER")).andExpect(status().isForbidden());
        mvc.perform(as(delete("/api/payments/" + paymentId), 1, "ADMIN")).andExpect(status().isOk());
        mvc.perform(as(get("/api/payments/" + paymentId), 1, "ADMIN")).andExpect(status().isNotFound());
    }
}
