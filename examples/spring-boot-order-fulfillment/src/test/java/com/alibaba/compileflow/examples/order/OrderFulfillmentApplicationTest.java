/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.compileflow.examples.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.examples.order.api.OrderItem;
import com.alibaba.compileflow.examples.order.api.OrderRequest;
import com.alibaba.compileflow.examples.order.api.OrderResponse;
import com.alibaba.compileflow.examples.order.workflow.OrderFulfillmentWorkflow;
import com.alibaba.compileflow.examples.order.workflow.OrderOperations;
import java.net.ConnectException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
class OrderFulfillmentApplicationTest {
    private final OrderFulfillmentWorkflow workflow;
    private final OrderOperations operations;
    private final WebApplicationContext applicationContext;
    private MockMvc mockMvc;

    @Autowired
    OrderFulfillmentApplicationTest(OrderFulfillmentWorkflow workflow, OrderOperations operations,
            WebApplicationContext applicationContext) {
        this.workflow = workflow;
        this.operations = operations;
        this.applicationContext = applicationContext;
    }

    @BeforeEach
    void createHttpClient() {
        mockMvc = MockMvcBuilders.webAppContextSetup(applicationContext).build();
    }

    @Test
    void failsStartupWhenThePricingProcessIsMissing() throws Exception {
        try (var loader = new FilteredClassLoader(new ClassPathResource("flows/order-pricing.bpm"))) {
            new ApplicationContextRunner()
                .withUserConfiguration(OrderFulfillmentApplication.class)
                .withBean(ProcessEngineConfig.class, () -> ProcessEngineConfig.builder().classLoader(loader).build())
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                        .rootCause()
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("order fulfillment preflight failed")
                        .hasMessageContaining("example.order.pricing");
                });
        }
    }

    @Test
    void fulfillsInternationalGiftOrderAndRecoversTransientPaymentFailure() {
        OrderRequest request = request("order-1001", "PLATINUM", "US", 12_000, 2, false, true);

        OrderResponse response = workflow.fulfill(request, "fulfillment-test-1001");

        assertThat(response.status()).isEqualTo("FULFILLED");
        assertThat(response.riskScore()).isEqualTo(10);
        assertThat(response.discountCents()).isEqualTo(2_400);
        assertThat(response.payableCents()).isEqualTo(9_600);
        assertThat(response.inventoryReservation()).isEqualTo("RSV-order-1001");
        assertThat(response.paymentAuthorization()).isEqualTo("PAY-order-1001-9600");
        assertThat(response.shipmentPlan()).isEqualTo("SKU-PHYSICALx2");
        assertThat(response.customerNotification()).isEqualTo("ORDER_CONFIRMED:order-1001");
        assertThat(response.loyaltyEvent()).isEqualTo("LOYALTY:PLATINUM:order-1001");
        assertThat(response.customsDocument()).isEqualTo("CUSTOMS:US:order-1001");
        assertThat(response.giftPacking()).isEqualTo("GIFT_PACK:order-1001");
        assertThat(response.auditTrail()).contains("status=FULFILLED", "shipment=SKU-PHYSICALx2");
        assertThat(operations.paymentAttemptsFor("order-1001")).isEqualTo(2);
    }

    @Test
    void routesHighValueOrderToManualReviewWithoutExternalFulfillment() {
        OrderRequest request = request("order-2001", "BASIC", "CN", 100_000, 1, false, false);

        OrderResponse response = workflow.fulfill(request, "fulfillment-test-2001");

        assertThat(response.status()).isEqualTo("REVIEW_REQUIRED");
        assertThat(response.riskScore()).isEqualTo(60);
        assertThat(response.inventoryReservation()).isEqualTo("NOT_APPLICABLE");
        assertThat(response.paymentAuthorization()).isEqualTo("NOT_APPLICABLE");
        assertThat(response.auditTrail()).isEqualTo("order=order-2001;status=REVIEW_REQUIRED;risk=60");
        assertThat(operations.paymentAttemptsFor("order-2001")).isZero();
    }

    @Test
    void rejectsOrderWithFraudSignal() {
        OrderRequest request = request("order-3001", "GOLD", "CN", 20_000, 1, true, false);

        OrderResponse response = workflow.fulfill(request, "fulfillment-test-3001");

        assertThat(response.status()).isEqualTo("REJECTED");
        assertThat(response.riskScore()).isEqualTo(90);
        assertThat(response.auditTrail()).isEqualTo("order=order-3001;status=REJECTED;risk=90");
    }

    @Test
    void exposesTheWorkflowThroughHttp() throws Exception {
        String request =
                """
                {
                  "orderId": "order-http-1",
                  "customerTier": "BASIC",
                  "destinationCountry": "CN",
                  "items": [
                    {"sku": "SKU-PHYSICAL", "quantity": 2, "digital": false},
                    {"sku": "DIGITAL-LICENSE", "quantity": 1, "digital": true}
                  ],
                  "subtotalCents": 12000,
                  "paymentFailUntilAttempt": 1,
                  "fraudSignal": false,
                  "giftOrder": false
                }
                """;

        mockMvc
            .perform(post("/api/orders/fulfill")
                .header("X-Invocation-Id", "http-test-1")
                .contentType("application/json")
                .content(request))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("FULFILLED"))
            .andExpect(jsonPath("$.payableCents").value(12_000))
            .andExpect(jsonPath("$.shipmentPlan").value("SKU-PHYSICALx2"))
            .andExpect(jsonPath("$.loyaltyEvent").value("NOT_APPLICABLE"))
            .andExpect(jsonPath("$.customsDocument").value("NOT_APPLICABLE"));
    }

    @Test
    void returnsControlledHttpErrorAfterPaymentRetriesAreExhausted() throws Exception {
        String request =
                """
                {
                  "orderId": "order-payment-down",
                  "customerTier": "BASIC",
                  "destinationCountry": "CN",
                  "items": [{"sku": "SKU-PHYSICAL", "quantity": 1, "digital": false}],
                  "subtotalCents": 12000,
                  "paymentFailUntilAttempt": 4,
                  "fraudSignal": false,
                  "giftOrder": false
                }
                """;

        mockMvc
            .perform(post("/api/orders/fulfill")
                .header("X-Invocation-Id", "http-payment-down")
                .contentType("application/json")
                .content(request))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.errorCode").isNotEmpty())
            .andExpect(jsonPath("$.message").isNotEmpty());
        assertThat(operations.paymentAttemptsFor("order-payment-down")).isEqualTo(3);
    }

    @Test
    void rejectsMalformedInvocationHeadersBeforeRunningBusinessActions() throws Exception {
        String request =
                """
            {"orderId":"invalid-header-order","customerTier":"BASIC","destinationCountry":"CN",
             "items":[{"sku":"SKU","quantity":1,"digital":false}],"subtotalCents":12000,
             "paymentFailUntilAttempt":1,"fraudSignal":false,"giftOrder":false}
            """;
        for (String invocationId : List.of("invalid/id", "x".repeat(129), " padded ")) {
            mockMvc
                .perform(post("/api/orders/fulfill")
                    .header("X-Invocation-Id", invocationId)
                    .contentType("application/json")
                    .content(request))
                .andExpect(status().isBadRequest());
        }
        assertThat(operations.paymentAttemptsFor("invalid-header-order")).isZero();
    }

    @Test
    void paymentCapabilityUsesTheOrderAsAnIdempotencyKey() throws Exception {
        assertThat(operations.authorizePayment("order-idempotent", 9_600, 1)).isEqualTo("PAY-order-idempotent-9600");
        assertThat(operations.authorizePayment("order-idempotent", 9_600, 1)).isEqualTo("PAY-order-idempotent-9600");
        assertThat(operations.paymentAttemptsFor("order-idempotent")).isEqualTo(1);

        assertThatThrownBy(() -> operations.authorizePayment("order-idempotent", 9_700, 1))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("idempotency key");
    }

    @Test
    void rejectsMissingTierAsAnExplicitBusinessValidationFailure() {
        OrderRequest invalid = request("missing-tier", null, "CN", 12_000, 1, false, false);
        assertThatThrownBy(() -> operations.validate(invalid))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("customerTier must be BASIC, GOLD, or PLATINUM");
        assertThat(operations.paymentAttemptsFor("missing-tier")).isZero();
    }

    @Test
    void concurrentPaymentAttemptsRetainOneAtomicAuthorizationAndAttemptCount() throws Exception {
        String order = "order-concurrent-idempotent";
        int callers = 16;
        var executor = Executors.newFixedThreadPool(callers);
        var start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        try {
            for (int i = 0; i < callers; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    try {
                        assertThat(operations.authorizePayment(order, 9_600, 3)).isEqualTo("PAY-" + order + "-9600");
                        return true;
                    } catch (ConnectException failure) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int succeeded = 0;
            for (var result : results) {
                if (result.get(5, TimeUnit.SECONDS)) {
                    succeeded++;
                }
            }
            assertThat(succeeded).isEqualTo(callers - 2);
            assertThat(operations.paymentAttemptsFor(order)).isEqualTo(3);
            assertThatThrownBy(() -> operations.authorizePayment(order, 9_700, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idempotency key");
            assertThat(operations.paymentAttemptsFor(order)).isEqualTo(3);
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private static OrderRequest request(String orderId, String customerTier, String country, int subtotalCents,
            int paymentFailUntilAttempt, boolean fraudSignal, boolean giftOrder) {
        return new OrderRequest(orderId, customerTier, country,
                List.of(new OrderItem("SKU-PHYSICAL", 2, false), new OrderItem("DIGITAL-LICENSE", 1, true)),
                subtotalCents, paymentFailUntilAttempt, fraudSignal, giftOrder);
    }
}
