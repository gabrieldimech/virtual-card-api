package com.virtualcard.common.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.virtualcard.PostgresTestConfiguration;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/** What MockMvc cannot show, because Tomcat does it: forwarded addresses, path normalisation and chunked bodies. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "virtual-card.rate-limit.per-client.burst=3",
            "virtual-card.rate-limit.per-client.requests=1",
            "virtual-card.rate-limit.per-client.period=1h"
        })
@Import(PostgresTestConfiguration.class)
class RequestLimitsIT {

    private static final String UNKNOWN_CARD = "/api/v1/cards/" + UUID.randomUUID();

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Test
    void trustedProxyTellsClientsApart() throws Exception {
        // The test connects from the local machine, which is a trusted proxy by default
        for (int i = 0; i < 3; i++) {
            assertThat(getFrom("203.0.113.1", UNKNOWN_CARD)).isEqualTo(404);
        }
        assertThat(getFrom("203.0.113.1", UNKNOWN_CARD)).isEqualTo(429);
        // A proxy appends the address it sees, so an entry the client added itself is ignored
        assertThat(getFrom("192.0.2.77, 203.0.113.1", UNKNOWN_CARD)).isEqualTo(429);

        assertThat(getFrom("203.0.113.2", UNKNOWN_CARD)).isEqualTo(404);
    }

    @Test
    void healthIsNotLimitedButCannotBeUsedAsADetour() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(getFrom("203.0.113.3", "/actuator/health/readiness")).isEqualTo(200);
        }

        String detour = "/actuator/health/../.." + UNKNOWN_CARD;
        for (int i = 0; i < 3; i++) {
            assertThat(getFrom("203.0.113.3", detour)).isEqualTo(404);
        }
        assertThat(getFrom("203.0.113.3", detour)).isEqualTo(429);
    }

    @Test
    void chunkedBodyIsLimitedWhileItIsRead() throws Exception {
        String body = "{\"cardholderName\":\"" + "a".repeat(17 * 1024) + "\",\"initialBalance\":1}";
        HttpRequest request = HttpRequest.newBuilder(uri("/api/v1/cards"))
                .header("X-Api-Key", "chunked")
                .header("Idempotency-Key", "key-1")
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))))
                .build();

        HttpResponse<String> response = http.send(request, BodyHandlers.ofString());

        assertThat(response.statusCode()).as(response.body()).isEqualTo(413);
        assertThat(response.body()).contains("urn:virtual-card:problem:request-too-large");
    }

    @Nested
    @TestPropertySource(properties = "server.tomcat.remoteip.internal-proxies=192.0.2.1/32")
    class FromAnUntrustedAddress {

        @Test
        void forwardedAddressIsIgnored() throws Exception {
            for (int i = 0; i < 3; i++) {
                assertThat(getFrom("203.0.113." + i, UNKNOWN_CARD)).isEqualTo(404);
            }

            assertThat(getFrom("203.0.113.99", UNKNOWN_CARD)).isEqualTo(429);
        }
    }

    private int getFrom(String forwardedFor, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("X-Forwarded-For", forwardedFor)
                .build();
        return http.send(request, BodyHandlers.discarding()).statusCode();
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
