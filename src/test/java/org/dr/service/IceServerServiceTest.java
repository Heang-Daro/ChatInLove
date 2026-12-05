package org.dr.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class IceServerServiceTest {
    private static final String METERED_DOMAIN = "chatinlove.metered.test";
    private static final String API_KEY = "unit-test-api-key";
    private static final String METERED_URL = "https://" + METERED_DOMAIN
            + "/api/v1/turn/credentials?apiKey=" + API_KEY;

    @Test
    void missingCredentialsReturnsStunOnlyWithoutCallingMetered() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        IceServerService service = new IceServerService("", "", restTemplate);

        Map<String, Object> result = service.getIceServers();

        assertFalse((Boolean) result.get("relayAvailable"));
        assertTrue(((List<?>) result.get("iceServers")).stream()
                .map(Map.class::cast)
                .map(entry -> entry.get("urls").toString())
                .allMatch(url -> url.startsWith("stun:")));
        server.verify();
    }

    @Test
    void successfulMeteredResponseIsCachedAndReportsRelayAvailability() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo(METERED_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "[{\"urls\":[\"turn:relay.example.test:3478\"],"
                                + "\"username\":\"generated-user\","
                                + "\"credential\":\"generated-credential\"}]",
                        MediaType.APPLICATION_JSON));
        IceServerService service = new IceServerService(METERED_DOMAIN, API_KEY, restTemplate);

        Map<String, Object> first = service.getIceServers();
        Map<String, Object> second = service.getIceServers();

        assertTrue((Boolean) first.get("relayAvailable"));
        assertEquals(first, second);
        assertEquals(1, ((List<?>) first.get("iceServers")).size());
        Map<?, ?> serverEntry = (Map<?, ?>) ((List<?>) first.get("iceServers")).get(0);
        assertEquals("generated-user", serverEntry.get("username"));
        assertEquals("generated-credential", serverEntry.get("credential"));
        server.verify();
    }

    @Test
    void upstreamFailureFallsBackToStun() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo(METERED_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        IceServerService service = new IceServerService(METERED_DOMAIN, API_KEY, restTemplate);

        Map<String, Object> result = service.getIceServers();

        assertFalse((Boolean) result.get("relayAvailable"));
        assertTrue(((List<?>) result.get("iceServers")).stream()
                .map(Map.class::cast)
                .map(entry -> entry.get("urls").toString())
                .allMatch(url -> url.startsWith("stun:")));
        server.verify();
    }
}