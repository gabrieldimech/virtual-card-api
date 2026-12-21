package com.virtualcard.idempotency.domain;

import com.virtualcard.common.domain.CurrencyCode;
import com.virtualcard.common.domain.Money;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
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

    /**
     * Returns the hash of the operation, the values, and then the amount. The currency is left out for EUR: every
     * request stored before cards had a currency was in euros, and must still match when it is replayed.
     */
    public static String of(IdempotentOperation operation, Money amount, String... values) {
        String[] all = Arrays.copyOf(values, values.length + (amount.isIn(CurrencyCode.EUR) ? 1 : 2));
        all[values.length] = amount.amount().toPlainString();
        if (!amount.isIn(CurrencyCode.EUR)) {
            all[values.length + 1] = amount.currency().name();
        }
        return of(operation, all);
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
