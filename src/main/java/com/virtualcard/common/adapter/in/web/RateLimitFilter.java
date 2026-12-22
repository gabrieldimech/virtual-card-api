package com.virtualcard.common.adapter.in.web;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import com.virtualcard.common.adapter.in.web.RateLimitProperties.Limit;
import io.github.bucket4j.Bucket;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refuses requests from a client that sends too many. The counts are kept in memory, so each application instance
 * has its own.
 *
 * <p>The IP address is the connection's, unless it comes from a proxy listed in
 * {@code server.tomcat.remoteip.internal-proxies}. Only then does Tomcat take it from {@code X-Forwarded-For}.
 *
 * <p>Runs after the request id and HTTP metrics filters, so refused requests have an id and are counted.
 */
@Component
@Order(FilterOrder.RATE_LIMIT)
class RateLimitFilter extends OncePerRequestFilter {

    static final String API_KEY_HEADER = "X-Api-Key";

    /** Anything else is ignored, so oversized keys cannot fill the memory. */
    private static final Pattern ACCEPTED_KEY = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    private final LoadingCache<String, Bucket> clients;
    private final LoadingCache<String, Bucket> addresses;
    private final JsonMapper jsonMapper;

    RateLimitFilter(RateLimitProperties properties, JsonMapper jsonMapper) {
        this.clients = buckets(properties.perClient(), properties.maxTracked());
        this.addresses = buckets(properties.perIp(), properties.maxTracked());
        this.jsonMapper = jsonMapper;
    }

    /** Health probes must not fail because of other traffic from the same address. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Normalised by Tomcat, unlike the request URI, so "/actuator/health/../../api" does not match
        String path = request.getServletPath();
        return path.equals("/actuator/health") || path.startsWith("/actuator/health/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String address = request.getRemoteAddr();
        String apiKey = request.getHeader(API_KEY_HEADER);
        boolean hasKey = apiKey != null && ACCEPTED_KEY.matcher(apiKey).matches();

        long wait = nanosToWait(addresses.get(address));
        if (wait == 0) {
            wait = nanosToWait(clients.get(hasKey ? "key:" + apiKey : "ip:" + address));
        }
        if (wait > 0) {
            refuse(request, response, wait);
            return;
        }
        chain.doFilter(request, response);
    }

    /** Takes one request from the bucket, and returns 0 if there was one left. */
    private static long nanosToWait(Bucket bucket) {
        return bucket.tryConsumeAndReturnRemaining(1).getNanosToWaitForRefill();
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, long nanosToWait)
            throws IOException {
        // Rounded up, so a client that waits this long is accepted
        long seconds = Duration.ofNanos(nanosToWait).plusSeconds(1).minusNanos(1).toSeconds();
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
        ProblemDetail problem = Problems.of(
                HttpStatus.TOO_MANY_REQUESTS,
                "too-many-requests",
                "Too many requests",
                "Try again in " + seconds + " s");
        Problems.write(problem, request, response, jsonMapper);
    }

    private static LoadingCache<String, Bucket> buckets(Limit limit, long maxTracked) {
        return Caffeine.newBuilder()
                .maximumSize(maxTracked)
                .expireAfterAccess(limit.timeToRefill())
                .build(key -> Bucket.builder()
                        .addLimit(bandwidth ->
                                bandwidth.capacity(limit.burst()).refillGreedy(limit.requests(), limit.period()))
                        .build());
    }
}
