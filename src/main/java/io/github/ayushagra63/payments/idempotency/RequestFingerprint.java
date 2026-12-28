package io.github.ayushagra63.payments.idempotency;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * SHA-256 fingerprint of a request: method, path and a <em>canonical</em> form of the JSON body.
 *
 * <p>Canonical means object keys sorted and whitespace removed, so {@code {"a":1, "b":2}} and
 * {@code {"b":2,"a":1}} are the same request — a client library re-serializing its retry differently
 * is not "reusing a key with different parameters". Values, including number formatting, must match.
 */
public final class RequestFingerprint {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private RequestFingerprint() {
    }

    public static String of(String method, String path, byte[] body) {
        String canonicalBody = canonicalBody(body);
        String material = method + " " + path + "\n" + canonicalBody;
        return sha256Hex(material.getBytes(StandardCharsets.UTF_8));
    }

    static String canonicalBody(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        try {
            StringBuilder out = new StringBuilder(body.length);
            writeCanonical(JSON.readTree(body), out);
            return out.toString();
        } catch (JacksonException notJson) {
            // Not JSON: fall back to the exact bytes. The endpoint will reject it anyway.
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private static void writeCanonical(JsonNode node, StringBuilder out) {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            node.properties().forEach(e -> sorted.put(e.getKey(), e.getValue()));
            out.append('{');
            boolean first = true;
            for (var e : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(JSON.writeValueAsString(e.getKey())).append(':');
                writeCanonical(e.getValue(), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            boolean first = true;
            for (JsonNode child : node) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                writeCanonical(child, out);
            }
            out.append(']');
        } else {
            out.append(JSON.writeValueAsString(node));
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available in the JDK", e);
        }
    }
}
