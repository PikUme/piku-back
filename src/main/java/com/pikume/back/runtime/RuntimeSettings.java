package com.pikume.back.runtime;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.pikume.back.admin.adapter.out.crypto.AdminOtpCryptoProperties;
import io.jsonwebtoken.security.Keys;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

final class RuntimeSettings {
    static final int MAX_BYTES = 65536;
    private static final Set<String> REQUIRED = Set.of("RUNTIME_REVISION", "PROD_DB_USERNAME",
            "PROD_DB_PASSWORD", "STORAGE_ACCESS_KEY", "STORAGE_SECRET_KEY", "JWT_KEY",
            "ADMIN_OTP_ENCRYPTION_KEY", "DISCORD_WEBHOOK_URL", "OUTBOUNDEMAIL_APIKEY",
            "FIREBASE_CREDENTIALS_JSON");
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final Map<String, String> values;

    private RuntimeSettings(Map<String, String> values) {
        this.values = Map.copyOf(values);
    }

    static RuntimeSettings parse(byte[] bytes) throws Exception {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new IllegalArgumentException();
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        JsonNode root = JSON.readTree(text);
        if (root == null || !root.isObject()) throw new IllegalArgumentException();
        Map<String, String> values = new HashMap<>();
        var fields = root.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            String key = field.getKey();
            if ((!REQUIRED.contains(key) && !key.equals("GEMINI_API_KEY")) || !field.getValue().isTextual())
                throw new IllegalArgumentException();
            String value = field.getValue().textValue();
            if (REQUIRED.contains(key) && value.isBlank()) throw new IllegalArgumentException();
            values.put(key, value);
        }
        if (!values.keySet().containsAll(REQUIRED) || !values.get("RUNTIME_REVISION").matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException();
        new AdminOtpCryptoProperties(values.get("ADMIN_OTP_ENCRYPTION_KEY"));
        Keys.hmacShaKeyFor(values.get("JWT_KEY").getBytes(StandardCharsets.UTF_8));
        credentials(values.get("FIREBASE_CREDENTIALS_JSON"));
        return new RuntimeSettings(values);
    }

    static ServiceAccountCredentials credentials(String json) throws Exception {
        return ServiceAccountCredentials.fromStream(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }

    String get(String key) {
        return values.get(key);
    }

}
