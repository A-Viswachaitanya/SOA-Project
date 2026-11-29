package com.recurringflex.paymentservice.contract;

import com.recurringflex.paymentservice.dto.PaymentRequest;
import com.recurringflex.paymentservice.entity.Payment;
import com.recurringflex.paymentservice.service.PaymentService;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Base class for the contract tests that Spring Cloud Contract generates from
 * src/test/resources/contracts. They run each contract through the real web layer
 * (GatewayAuthFilter, controller, validation, JSON mapping) with the service layer mocked.
 * The same contracts become the WireMock stubs that subscription-service tests its PaymentClient against.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class ContractVerifierBase {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PaymentService paymentService;

    @BeforeEach
    void setUpContractState() {
        RestAssuredMockMvc.mockMvc(mockMvc);

        when(paymentService.processPayment(any(PaymentRequest.class))).thenAnswer(invocation -> {
            PaymentRequest request = invocation.getArgument(0);
            return new Payment(100L, request.getSubscriptionId(), request.getUserId(), request.getAmount(),
                    "SUCCESS", "TXN-1A2B3C4D", LocalDateTime.of(2026, 1, 15, 10, 30));
        });
    }
}
