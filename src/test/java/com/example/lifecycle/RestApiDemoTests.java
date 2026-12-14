package com.example.lifecycle;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Coverage for the REST design & idempotency module (module 10), which
 * previously had no dedicated test class. MockMvc runs in memory, so these
 * tests do not need a live socket. The "bad" endpoints are intentional
 * teaching artefacts: the tests pin their broken behavior so the contrast
 * with the corrected "good" endpoints stays visible.
 */
@SpringBootTest
@AutoConfigureMockMvc
class RestApiDemoTests {

    private static final String ORDER_JSON = "{\"customerId\":7,\"items\":[1,2]}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void pathVsQueryContrastsActionRouteWithResourceRoute() throws Exception {
        mockMvc.perform(get("/playground/rest/path-vs-query"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.badRoute").value("/playground/rest/users/getUser?id=123"))
                .andExpect(jsonPath("$.goodRoute").value("/playground/rest/users/123"))
                .andExpect(jsonPath("$.filteredCollection")
                        .value("/playground/rest/users?role=admin&status=active"));
    }

    @Test
    void badUserLookupIsActionStyleAndGoodLookupUsesPathIdentity() throws Exception {
        mockMvc.perform(get("/playground/rest/users/getUser").param("id", "42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("bad"))
                .andExpect(jsonPath("$.resourceId").value("42"));

        mockMvc.perform(get("/playground/rest/users/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("good"))
                .andExpect(jsonPath("$.route").value("/playground/rest/users/42"));
    }

    @Test
    void filteredUsersKeepFiltersInQueryParams() throws Exception {
        mockMvc.perform(get("/playground/rest/users")
                        .param("role", "admin").param("status", "active").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users", hasSize(3)))
                .andExpect(jsonPath("$.role").value("admin"))
                .andExpect(jsonPath("$.status").value("active"));
    }

    @Test
    void badCreateMakesADuplicateOrderOnRetry() throws Exception {
        String first = createOrderId("/playground/rest/orders/bad-create", null);
        String second = createOrderId("/playground/rest/orders/bad-create", null);

        org.assertj.core.api.Assertions.assertThat(first).startsWith("BAD-ORDER-");
        org.assertj.core.api.Assertions.assertThat(second).startsWith("BAD-ORDER-");
        org.assertj.core.api.Assertions.assertThat(second).isNotEqualTo(first);
    }

    @Test
    void goodCreateRejectsMissingIdempotencyKey() throws Exception {
        mockMvc.perform(post("/playground/rest/orders/good-create")
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("rejected"))
                .andExpect(jsonPath("$.orderId").doesNotExist());
    }

    @Test
    void goodCreateSuppressesDuplicateRetryWithSameKey() throws Exception {
        String key = "rest-test-key-1";
        mockMvc.perform(post("/playground/rest/orders/good-create")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("created"))
                .andExpect(jsonPath("$.orderId").value(org.hamcrest.Matchers.startsWith("GOOD-ORDER-")));

        mockMvc.perform(post("/playground/rest/orders/good-create")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate-suppressed"))
                .andExpect(jsonPath("$.orderId").doesNotExist());
    }

    @Test
    void badPatchReappliesDeltaOnEveryRetry() throws Exception {
        JsonNode first = patchBalance("/playground/rest/balance/bad", "{\"delta\":50}");
        JsonNode second = patchBalance("/playground/rest/balance/bad", "{\"delta\":50}");

        org.assertj.core.api.Assertions.assertThat(second.get("before").asInt())
                .isEqualTo(first.get("after").asInt());
        org.assertj.core.api.Assertions.assertThat(second.get("after").asInt())
                .isEqualTo(first.get("after").asInt() + 50);
    }

    @Test
    void goodPatchSetsFinalStateSoRetryIsStable() throws Exception {
        JsonNode first = patchBalance("/playground/rest/balance/good", "{\"newBalance\":500}");
        JsonNode second = patchBalance("/playground/rest/balance/good", "{\"newBalance\":500}");

        org.assertj.core.api.Assertions.assertThat(first.get("after").asInt()).isEqualTo(500);
        org.assertj.core.api.Assertions.assertThat(second.get("before").asInt()).isEqualTo(500);
        org.assertj.core.api.Assertions.assertThat(second.get("after").asInt()).isEqualTo(500);
        org.assertj.core.api.Assertions.assertThat(second.get("status").asText())
                .isEqualTo("final-state-set");
    }

    @Test
    void badDeleteIsNotDeterministicOnRetry() throws Exception {
        mockMvc.perform(delete("/playground/rest/users/rest-bad-del-1/bad-delete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("deleted"));
        mockMvc.perform(delete("/playground/rest/users/rest-bad-del-1/bad-delete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("still-not-deterministic"));
    }

    @Test
    void goodDeleteIsStableOnRetry() throws Exception {
        mockMvc.perform(delete("/playground/rest/users/rest-good-del-1/good-delete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("deleted"));
        mockMvc.perform(delete("/playground/rest/users/rest-good-del-1/good-delete"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("already-deleted"));
    }

    @Test
    void oversizedPayloadIsRejectedWith413AndSmallPayloadAccepted() throws Exception {
        mockMvc.perform(post("/playground/rest/large-payload")
                        .contentType(MediaType.TEXT_PLAIN).content("x".repeat(20_001)))
                .andExpect(status().is(413))
                .andExpect(jsonPath("$.status").value("rejected"))
                .andExpect(jsonPath("$.maxAllowedBytes").value(20_000));

        mockMvc.perform(post("/playground/rest/large-payload")
                        .contentType(MediaType.TEXT_PLAIN).content("small"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("accepted"));
    }

    @Test
    void manyQueryParamsAreEchoedForTheLesson() throws Exception {
        mockMvc.perform(get("/playground/rest/many-query-params")
                        .param("role", "admin").param("department", "eng").param("include", "audit"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filters.role").value("admin"))
                .andExpect(jsonPath("$.filters.department").value("eng"));
    }

    private String createOrderId(String url, String idempotencyKey) throws Exception {
        var request = post(url).contentType(MediaType.APPLICATION_JSON).content(ORDER_JSON);
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        MvcResult result = mockMvc.perform(request).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .get("orderId").asText();
    }

    private JsonNode patchBalance(String url, String json) throws Exception {
        MvcResult result = mockMvc.perform(patch(url)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
