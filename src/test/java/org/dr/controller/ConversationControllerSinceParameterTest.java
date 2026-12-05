package org.dr.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code since} parameter of the chat list is sent by the clients as an
 * ISO-8601 timestamp with a zone. It has to be understood in every shape the
 * clients may send, and an unparsable value must never break the request.
 */
class ConversationControllerSinceParameterTest {

    @Test
    @DisplayName("An instant with a Z suffix is accepted (what the clients send)")
    void parsesInstantWithZulu() {
        Instant parsed = ConversationController.parseSince("2026-11-16T07:00:00.000Z");
        assertThat(parsed).isEqualTo(Instant.parse("2026-11-16T07:00:00Z"));
    }

    @Test
    @DisplayName("An offset date time is converted to UTC")
    void parsesOffsetDateTime() {
        Instant parsed = ConversationController.parseSince("2026-11-16T09:30:00+02:00");
        assertThat(parsed).isEqualTo(Instant.parse("2026-11-16T07:30:00Z"));
    }

    @Test
    @DisplayName("Device offsets on both sides of UTC preserve the same instant")
    void parsesPositiveAndNegativeDeviceOffsets() {
        assertThat(ConversationController.parseSince("2026-11-16T14:00:00+07:00"))
                .isEqualTo(Instant.parse("2026-11-16T07:00:00Z"));
        assertThat(ConversationController.parseSince("2026-11-16T02:00:00-05:00"))
                .isEqualTo(Instant.parse("2026-11-16T07:00:00Z"));
    }

    @Test
    @DisplayName("A local date time is accepted as UTC")
    void parsesLocalDateTime() {
        Instant parsed = ConversationController.parseSince("2026-11-16T07:00:00");
        assertThat(parsed).isEqualTo(Instant.parse("2026-11-16T07:00:00Z"));
    }

    @Test
    @DisplayName("A missing or broken value disables the filter instead of failing")
    void ignoresBrokenValues() {
        assertThat(ConversationController.parseSince(null)).isNull();
        assertThat(ConversationController.parseSince("")).isNull();
        assertThat(ConversationController.parseSince("not-a-date")).isNull();
    }

    @Test
    @DisplayName("The parsed value is the UTC wall clock time")
    void isUtc() {
        Instant parsed = ConversationController.parseSince("2026-11-16T07:00:00.000Z");
        assertThat(parsed).isEqualTo(Instant.parse("2026-11-16T07:00:00.000Z"));
    }
}
