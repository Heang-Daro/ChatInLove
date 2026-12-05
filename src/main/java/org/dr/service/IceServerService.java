package org.dr.service;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

@Service
public class IceServerService {
    private static final Logger log = LoggerFactory.getLogger(IceServerService.class);
    private static final Duration CACHE_TTL = Duration.ofHours(6);

    private final String meteredDomain;
    private final String meteredApiKey;
    private final RestTemplate restTemplate;
    private volatile CachedIceServers cached;

    @Autowired
    public IceServerService(
            @Value("${metered.turn.domain:}") String meteredDomain,
            @Value("${metered.turn.api-key:}") String meteredApiKey,
            RestTemplateBuilder restTemplateBuilder) {
        this(meteredDomain, meteredApiKey, restTemplateBuilder
                .setConnectTimeout(Duration.ofSeconds(5))
                .setReadTimeout(Duration.ofSeconds(10))
                .build());
    }

    IceServerService(String meteredDomain, String meteredApiKey, RestTemplate restTemplate) {
        this.meteredDomain = meteredDomain;
        this.meteredApiKey = meteredApiKey;
        this.restTemplate = restTemplate;
    }

    public Map<String, Object> getIceServers() {
        CachedIceServers current = cached;
        if (isFresh(current)) return current.toResponse();

        synchronized (this) {
            current = cached;
            if (isFresh(current)) return current.toResponse();

            CachedIceServers loaded = loadIceServers();
            cached = new CachedIceServers(Instant.now().plus(CACHE_TTL), loaded.iceServers(),
                    loaded.relayAvailable());
            return cached.toResponse();
        }
    }

    private CachedIceServers loadIceServers() {
        if (meteredDomain == null || meteredDomain.isBlank()
                || meteredApiKey == null || meteredApiKey.isBlank()) {
            return stunFallback();
        }

        try {
            URI uri = UriComponentsBuilder.fromUriString("https://" + normalizeDomain(meteredDomain))
                    .path("/api/v1/turn/credentials")
                    .queryParam("apiKey", meteredApiKey)
                    .build()
                    .encode()
                    .toUri();
            ResponseEntity<Object> response = restTemplate.exchange(
                    uri, HttpMethod.GET, HttpEntity.EMPTY, Object.class);

            Object body = response.getBody();
            Object rawServers = body instanceof Map<?, ?> map ? map.get("iceServers") : body;
            List<Map<String, Object>> iceServers = body == null
                    ? null : readIceServers(rawServers);
            if (iceServers == null || iceServers.isEmpty()) return stunFallback();
            return new CachedIceServers(null, iceServers, containsTurnServer(iceServers));
        } catch (RestClientException | IllegalArgumentException exception) {
            // The API key is part of the upstream query URL; never log request details.
            log.warn("Metered Open Relay credentials are unavailable; using STUN fallback.");
            return stunFallback();
        }
    }

    private static String normalizeDomain(String domain) {
        String normalized = domain.trim();
        if (normalized.startsWith("https://")) normalized = normalized.substring("https://".length());
        if (normalized.isBlank() || normalized.contains("://") || normalized.contains("/")
                || normalized.contains("?") || normalized.contains("#")
                || normalized.contains("@")) {
            throw new IllegalArgumentException("METERED_TURN_DOMAIN must contain only a host name.");
        }
        return normalized;
    }

    private static List<Map<String, Object>> readIceServers(Object value) {
        if (!(value instanceof List<?> entries)) return null;

        List<Map<String, Object>> iceServers = new ArrayList<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> source) || source.get("urls") == null) continue;
            Map<String, Object> server = new LinkedHashMap<>();
            source.forEach((key, item) -> {
                if (key instanceof String stringKey) server.put(stringKey, item);
            });
            iceServers.add(server);
        }
        return iceServers;
    }

    private static boolean containsTurnServer(List<Map<String, Object>> iceServers) {
        return iceServers.stream().map(server -> server.get("urls")).anyMatch(urls -> {
            if (urls instanceof List<?> list) {
                return list.stream().anyMatch(IceServerService::isTurnUrl);
            }
            return isTurnUrl(urls);
        });
    }

    private static boolean isTurnUrl(Object url) {
        if (url == null) return false;
        String value = url.toString().toLowerCase(Locale.ROOT);
        return value.startsWith("turn:") || value.startsWith("turns:");
    }

    private static CachedIceServers stunFallback() {
        return new CachedIceServers(null, List.of(
                Map.of("urls", "stun:stun.l.google.com:19302"),
                Map.of("urls", "stun:stun1.l.google.com:19302"),
                Map.of("urls", "stun:stun2.l.google.com:19302")), false);
    }

    private static boolean isFresh(CachedIceServers value) {
        return value != null && value.expiresAt() != null
                && Instant.now().isBefore(value.expiresAt());
    }

    private record CachedIceServers(
            Instant expiresAt,
            List<Map<String, Object>> iceServers,
            boolean relayAvailable) {
        private Map<String, Object> toResponse() {
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("iceServers", iceServers);
            response.put("relayAvailable", relayAvailable);
            return response;
        }
    }
}