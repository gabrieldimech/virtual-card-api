package com.virtualcard.idempotency.domain;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Fingerprint of a request, used to detect an idempotency key being reused for a different one. */
public final class RequestHash {

    private RequestHash() {}

    /** Returns the SHA-256 hash, in hex, of the operation and the request's values in order. */
    public static String of(IdempotentOperation operation, String... values) {
        MessageDigest digest = sha256();
        update(digest, operation.name());
        for (String value : values) {
            update(digest, value);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Prefixes each value with its length, so ("ab", "c") and ("a", "bc") hash differently. */
    private static void update(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", e);
        }
    }
}
