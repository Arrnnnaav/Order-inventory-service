package com.arnav.orders.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.arnav.orders.domain.Order;
import com.arnav.orders.service.Errors;
import com.arnav.orders.service.OrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** HTTP contract only: status codes, headers, validation. The service is mocked. */
class OrderControllerTest {

    private OrderService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(OrderService.class);
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new OrderController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private static final String BODY = "{\"customerId\":\"c1\",\"lines\":[{\"productId\":1,\"quantity\":2}]}";

    private static Order order() {
        var o = new Order("k", "h", "c1");
        o.addItem(1L, 2, 500);
        return o;
    }

    @Test
    void newOrderIs201AndAnIdempotentRetryIs200() throws Exception {
        when(service.place(eq("k"), any())).thenReturn(new OrderService.PlacedOrder(order(), true));
        mvc.perform(post("/orders").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.totalCents").value(1000));

        when(service.place(eq("k"), any())).thenReturn(new OrderService.PlacedOrder(order(), false));
        mvc.perform(post("/orders").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk());
    }

    @Test
    void missingIdempotencyKeyIs400() throws Exception {
        mvc.perform(post("/orders").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("missing_header"));
        verifyNoInteractions(service);
    }

    @Test
    void invalidBodiesAre400WithFieldNames() throws Exception {
        String bad = "{\"customerId\":\"\",\"lines\":[{\"productId\":1,\"quantity\":0}]}";
        mvc.perform(post("/orders").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_failed"));
        verifyNoInteractions(service);
    }

    @Test
    void idempotencyKeyWithControlCharactersIs400() throws Exception {
        mvc.perform(post("/orders").header("Idempotency-Key", "k\r\nX-Injected: evil")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void idempotencyConflictMessageDoesNotEchoTheKey() throws Exception {
        when(service.place(eq("secret-value-123"), any())).thenThrow(new Errors.IdempotencyConflict());
        mvc.perform(post("/orders").header("Idempotency-Key", "secret-value-123")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("secret-value-123"))));
    }

    @Test
    void tooManyLinesIs400() throws Exception {
        StringBuilder lines = new StringBuilder();
        for (int i = 1; i <= Dtos.MAX_LINES_PER_ORDER + 1; i++) {
            if (i > 1) lines.append(',');
            lines.append("{\"productId\":").append(i).append(",\"quantity\":1}");
        }
        String tooMany = "{\"customerId\":\"c1\",\"lines\":[" + lines + "]}";
        mvc.perform(post("/orders").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content(tooMany))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_failed"));
        verifyNoInteractions(service);
    }

    @Test
    void blankIdempotencyKeyIs400() throws Exception {
        mvc.perform(post("/orders").header("Idempotency-Key", "  ").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void negativePageIs400() throws Exception {
        mvc.perform(get("/orders")
                        .param("status", "PLACED")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-02T00:00:00Z")
                        .param("page", "-1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void sizeOver100Is400() throws Exception {
        mvc.perform(get("/orders")
                        .param("status", "PLACED")
                        .param("from", "2026-01-01T00:00:00Z")
                        .param("to", "2026-01-02T00:00:00Z")
                        .param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void fromAfterToIs400() throws Exception {
        mvc.perform(get("/orders")
                        .param("status", "PLACED")
                        .param("from", "2026-01-02T00:00:00Z")
                        .param("to", "2026-01-01T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_range"));
    }

    @Test
    void domainErrorsMapToTheRightStatuses() throws Exception {
        when(service.place(eq("stock"), any())).thenThrow(new Errors.InsufficientStock(1L, 2));
        when(service.place(eq("reuse"), any())).thenThrow(new Errors.IdempotencyConflict());
        when(service.get(99L)).thenThrow(new Errors.NotFound("Order 99"));

        mvc.perform(post("/orders").header("Idempotency-Key", "stock").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("insufficient_stock"));
        mvc.perform(post("/orders").header("Idempotency-Key", "reuse").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/orders/99")).andExpect(status().isNotFound());
    }
}
