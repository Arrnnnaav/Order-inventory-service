package com.arnav.orders.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.arnav.orders.domain.Product;
import com.arnav.orders.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/** HTTP contract only: status codes and error classification. The repository is mocked. */
class ProductControllerTest {

    private ProductRepository products;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        products = mock(ProductRepository.class);
        var validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new ProductController(products))
                .setControllerAdvice(new ApiExceptionHandler())
                .setValidator(validator)
                .build();
    }

    private static final String BODY = "{\"sku\":\"WIDGET-1\",\"name\":\"Widget\",\"priceCents\":500,\"stock\":10}";

    @Test
    void createIs201() throws Exception {
        when(products.save(any(Product.class))).thenReturn(new Product("WIDGET-1", "Widget", 500, 10));
        mvc.perform(post("/products").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sku").value("WIDGET-1"));
    }

    @Test
    void duplicateSkuIs409WithASpecificError() throws Exception {
        when(products.save(any(Product.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new RuntimeException("ERROR: duplicate key value violates unique constraint \"products_sku_key\"; "
                        + "Detail: Key (sku)=(WIDGET-1) already exists.")));
        mvc.perform(post("/products").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("duplicate_sku"));
    }

    @Test
    void unrelatedIntegrityViolationIsGenericConflict() throws Exception {
        when(products.save(any(Product.class))).thenThrow(new DataIntegrityViolationException(
                "could not execute statement",
                new RuntimeException("ERROR: new row for relation \"products\" violates check constraint "
                        + "\"products_price_cents_check\"")));
        mvc.perform(post("/products").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("conflict"));
    }

    @Test
    void invalidBodyIs400() throws Exception {
        mvc.perform(post("/products").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"\",\"name\":\"x\",\"priceCents\":-1,\"stock\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_failed"));
    }

    @Test
    void getUnknownProductIs404() throws Exception {
        when(products.findById(99L)).thenReturn(java.util.Optional.empty());
        mvc.perform(get("/products/99")).andExpect(status().isNotFound());
    }
}
