package org.dr.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InstantJsonSerializationTest {
    @Test
    void serializesInstantAsIso8601UtcEndingInZulu() throws Exception {
        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        String json = mapper.writeValueAsString(
                Map.of("sentAt", Instant.parse("2026-12-05T17:07:00Z")));

        assertThat(json).isEqualTo("{\"sentAt\":\"2026-12-05T17:07:00Z\"}");
    }
}