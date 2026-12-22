package com.virtualcard.idempotency.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Fingerprint of a request, used to detect an idempotency key being reused for a different one. */
public final class RequestHash {

    private RequestHash() {}

    /**
     * Returns the SHA-256 hash, in hex, of the operation and the request's values in order. Each value is hashed as
     * its {@code toString()}, so it must be stable: a {@code Money} gives {@code 10.00 EUR}, with its currency.
     */
    public static String of(IdempotentOperation operation, Object... values) {
        StringBuilder canonical = new StringBuilder(operation.name());
        for (Object value : values) {
            String text = String.valueOf(value);
            // The length keeps the boundaries, so ("ab", "c") and ("a", "bc") differ
            canonical.append('|').append(text.length()).append(':').append(text);
        }
        return HexFormat.of().formatHex(sha256().digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
