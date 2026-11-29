package com.recurringflex.subscriptionservice.contract;

import com.recurringflex.subscriptionservice.client.PaymentClient;
import com.recurringflex.subscriptionservice.client.UserClient;
import com.recurringflex.subscriptionservice.dto.PaymentRequest;
import com.recurringflex.subscriptionservice.dto.PaymentResponse;
import com.recurringflex.subscriptionservice.dto.UserResponse;
import feign.FeignException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Consumer side of the contract tests.
 *
 * Stub Runner starts WireMock servers from the stubs that user-service and payment-service
 * generate from their contracts (src/test/resources/contracts in each producer). The real Feign
 * clients, including FeignConfig's internal-secret and SYSTEM-role headers, call those stubs
 * through Spring Cloud LoadBalancer. If a producer changes its API in a way this service
 * depends on, either the producer's generated tests or these tests fail.
 */
@SpringBootTest(properties = {
        "stubrunner.cloud.enabled=false",
        "spring.cloud.discovery.client.simple.instances.user-service[0].uri=http://localhost:18982",
        "spring.cloud.discovery.client.simple.instances.payment-service[0].uri=http://localhost:18983"
})
@AutoConfigureStubRunner(
        stubsMode = StubRunnerProperties.StubsMode.CLASSPATH,
        ids = {
                "com.recurringflex:user-service:+:stubs:18982",
                "com.recurringflex:payment-service:+:stubs:18983"
        })
@ActiveProfiles("test")
class ProviderContractTest {

    @Autowired
    private UserClient userClient;

    @Autowired
    private PaymentClient paymentClient;

    @Test
    @DisplayName("user-service contract: GET /api/users/{id} returns the user's profile")
    void getExistingUser() {
        UserResponse user = userClient.getUserById(1L);

        assertEquals(1L, user.getId());
        assertEquals("alice", user.getUsername());
        assertEquals("alice@example.com", user.getEmail());
        assertEquals("USER", user.getRole());
        assertEquals(LocalDateTime.of(2026, 1, 15, 10, 30), user.getCreatedAt());
    }

    @Test
    @DisplayName("user-service contract: unknown user is a 404, which SubscriptionService treats as 'not found'")
    void getMissingUser() {
        assertThrows(FeignException.NotFound.class, () -> userClient.getUserById(999L));
    }

    @Test
    @DisplayName("payment-service contract: POST /api/payments/process returns a SUCCESS payment")
    void processPayment() {
        PaymentResponse payment = paymentClient.processPayment(new PaymentRequest(10L, 1L, new BigDecimal("9.99")));

        assertEquals("SUCCESS", payment.getStatus());
        assertEquals(100L, payment.getId());
        assertEquals(10L, payment.getSubscriptionId());
        assertEquals(1L, payment.getUserId());
        assertEquals(0, new BigDecimal("9.99").compareTo(payment.getAmount()));
        assertTrue(payment.getTransactionRef().matches("TXN-[A-Z0-9]{8}"));
        assertNotNull(payment.getPaymentDate());
    }
}
