package org.dr.service.billing;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Verifies Bakong KHQR transactions against NBC's Bakong Open API
 * ({@code POST /v1/check_transaction_by_md5}) when {@code BAKONG_API_TOKEN} is configured.
 */
@Component
@Slf4j
public class BakongVerificationClient {

    public record VerificationResult(boolean configured, boolean paid, String externalHash, String message) {}

    private final RestClient restClient = RestClient.create();

    @Value("${app.billing.bakong.api-base-url:https://api-bakong.nbc.gov.kh}")
    private String apiBaseUrl;

    @Value("${app.billing.bakong.token:}")
    private String apiToken;

    public boolean isConfigured() {
        return apiToken != null && !apiToken.isBlank();
    }

    public VerificationResult checkTransactionByMd5(String md5, BigDecimal expectedAmount, String expectedCurrency) {
        if (!isConfigured()) {
            return new VerificationResult(false, false, null,
                    "Bakong API token is not configured; awaiting admin approval or token setup.");
        }
        if (md5 == null || md5.isBlank()) {
            return new VerificationResult(true, false, null, "Missing KHQR MD5 reference");
        }

        String cleanBase = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
        String url = cleanBase + "/v1/check_transaction_by_md5";

        try {
            JsonNode body = restClient.post()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiToken.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("md5", md5.trim()))
                    .retrieve()
                    .body(JsonNode.class);

            if (body == null) {
                return new VerificationResult(true, false, null, "Empty response from Bakong API");
            }

            int responseCode = body.path("responseCode").asInt(-1);
            if (responseCode != 0) {
                String msg = body.path("responseMessage").asText("Transaction not found yet");
                return new VerificationResult(true, false, null, msg);
            }

            JsonNode data = body.path("data");
            BigDecimal paidAmount = new BigDecimal(data.path("amount").asText("0"));
            String paidCurrency = data.path("currency").asText("");
            String hash = data.path("hash").asText(null);

            if (paidAmount.compareTo(expectedAmount) < 0) {
                return new VerificationResult(true, false, hash,
                        "Paid amount (" + paidAmount + ") is less than required (" + expectedAmount + ")");
            }
            if (expectedCurrency != null && !expectedCurrency.isBlank()
                    && !expectedCurrency.equalsIgnoreCase(paidCurrency)) {
                return new VerificationResult(true, false, hash,
                        "Currency mismatch: expected " + expectedCurrency + ", got " + paidCurrency);
            }

            return new VerificationResult(true, true, hash, "Payment verified via Bakong");
        } catch (Exception e) {
            log.warn("[BakongBilling] Failed to check transaction md5={}: {}", md5, e.getMessage());
            return new VerificationResult(true, false, null, "Bakong verification error: " + e.getMessage());
        }
    }
}
