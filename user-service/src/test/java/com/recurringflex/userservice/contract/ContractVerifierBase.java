package com.recurringflex.userservice.contract;

import com.recurringflex.userservice.dto.UserResponse;
import com.recurringflex.userservice.exception.ResourceNotFoundException;
import com.recurringflex.userservice.service.UserService;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.Mockito.when;

/**
 * Base class for the contract tests that Spring Cloud Contract generates from
 * src/test/resources/contracts. The generated tests send each contract's request through the
 * real web layer (Spring Security, GatewayAuthFilter, controller, JSON mapping) and check that
 * the response matches the contract. The service layer is mocked so the data is fixed.
 *
 * The same contracts become WireMock stubs (user-service-*-stubs.jar) that subscription-service
 * uses to test its UserClient, so both sides are checked against one definition of the API.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class ContractVerifierBase {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private UserService userService;

    @BeforeEach
    void setUpContractState() {
        RestAssuredMockMvc.mockMvc(mockMvc);

        when(userService.getUserById(1L)).thenReturn(
                new UserResponse(1L, "alice", "alice@example.com", "USER", LocalDateTime.of(2026, 1, 15, 10, 30)));
        when(userService.getUserById(999L)).thenThrow(new ResourceNotFoundException("User not found with id: 999"));
    }
}
