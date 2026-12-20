package io.github.abiodundotdev.overdraft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = "spring.main.allow-bean-definition-overriding=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OverdraftApiTest {
    @TestConfiguration
    static class FixedClock {
        @Bean @Primary Clock clock() { return Clock.fixed(Instant.parse("2026-03-01T10:00:00Z"), ZoneOffset.UTC); }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean KafkaTemplate<String, String> kafka;

    private JsonNode call(MockHttpServletRequestBuilder req, String body, int status) throws Exception {
        if (body != null) req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        var res = mvc.perform(req).andExpect(status().is(status)).andReturn().getResponse().getContentAsString();
        return res.isEmpty() ? null : json.readTree(res);
    }

    private String openLine(String limit, String rate) throws Exception {
        return call(post("/lines"), "{\"customerId\":\"cus-1\",\"currency\":\"NGN\",\"limit\":%s,\"annualRate\":%s}".formatted(limit, rate), 201).at("/id").asText();
    }

    @Test
    void hold_capture_and_release_move_available_credit_correctly() throws Exception {
        var id = openLine("100000", "0.30");
        call(post("/lines/{id}/holds", id), "{\"reference\":\"auth-1\",\"amount\":30000}", 200);
        call(post("/lines/{id}/holds", id), "{\"reference\":\"auth-1\",\"amount\":30000}", 200); // retry: same hold
        assertThat(call(get("/lines/{id}", id), null, 200).at("/available").decimalValue()).isEqualByComparingTo("70000");

        var afterCapture = call(post("/lines/{id}/holds/auth-1/capture", id), "{\"amount\":25000}", 200);
        assertThat(afterCapture.at("/principal").decimalValue()).isEqualByComparingTo("25000");
        assertThat(afterCapture.at("/held").decimalValue()).isEqualByComparingTo("0");

        call(post("/lines/{id}/holds", id), "{\"reference\":\"auth-2\",\"amount\":80000}", 422); // above available
        call(post("/lines/{id}/holds", id), "{\"reference\":\"auth-3\",\"amount\":5000}", 200);
        assertThat(call(post("/lines/{id}/holds/auth-3/release", id), null, 200).at("/available").decimalValue()).isEqualByComparingTo("75000");
        call(post("/lines/{id}/holds/auth-3/release", id), null, 422); // already released
    }

    @Test
    void interest_accrues_daily_carries_fractions_and_is_idempotent() throws Exception {
        var id = openLine("500000", "0.25");
        call(post("/lines/{id}/holds", id), "{\"reference\":\"a\",\"amount\":100000}", 200);
        call(post("/lines/{id}/holds/a/capture", id), null, 200);

        // 100,000 x 25% / 365 = 68.493150... per day
        call(post("/jobs/interest-accrual").param("date", "2026-03-01"), null, 200);
        var second = call(post("/jobs/interest-accrual").param("date", "2026-03-01"), null, 200);
        assertThat(second.at("/skipped").asInt()).isGreaterThanOrEqualTo(1);
        call(post("/jobs/interest-accrual").param("date", "2026-03-02"), null, 200);
        assertThat(call(get("/lines/{id}", id), null, 200).at("/interest").decimalValue()).isEqualByComparingTo("136.98");
        assertThat(call(get("/lines/{id}/reconciliation", id), null, 200).at("/matchesLedger").asBoolean()).isTrue();
    }

    @Test
    void repayment_clears_interest_then_fees_then_principal_with_balanced_entries() throws Exception {
        var id = openLine("200000", "0.30");
        call(post("/lines/{id}/holds", id), "{\"reference\":\"a\",\"amount\":50000}", 200);
        call(post("/lines/{id}/holds/a/capture", id), null, 200);
        call(post("/jobs/interest-accrual").param("date", "2026-03-01"), null, 200);
        call(post("/lines/{id}/fees", id), "{\"reference\":\"fee-1\",\"amount\":500}", 200);

        var line = call(post("/lines/{id}/repayments", id), "{\"reference\":\"pay-1\",\"amount\":1000}", 200);
        assertThat(line.at("/interest").decimalValue()).isEqualByComparingTo("0");
        assertThat(line.at("/fees").decimalValue()).isEqualByComparingTo("0");
        assertThat(line.at("/principal").decimalValue()).isEqualByComparingTo("49541.09"); // 1000 - 41.09 interest (41.0958 rounded down, rest carried) - 500 fee
        call(post("/lines/{id}/repayments", id), "{\"reference\":\"pay-1\",\"amount\":1000}", 200); // duplicate ignored
        call(post("/lines/{id}/repayments", id), "{\"reference\":\"pay-2\",\"amount\":999999}", 422); // above owed

        var statement = call(get("/lines/{id}/statement", id), null, 200);
        assertThat(statement.size()).isEqualTo(4); // drawdown, interest, fee, repayment
        var tb = call(get("/ledger/trial-balance"), null, 200);
        assertThat(tb.at("/balanced").asBoolean()).isTrue();
        assertThat(call(get("/lines/{id}/reconciliation", id), null, 200).at("/matchesLedger").asBoolean()).isTrue();
    }
}
