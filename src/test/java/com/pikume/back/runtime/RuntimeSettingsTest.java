package com.pikume.back.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeSettingsTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void acceptsUtf8AndPreservesSpecialCharacters() throws Exception {
        Map<String, String> input = fixture();
        String value = "한글 " + (char) 36 + "{literal} " + (char) 92 + " end";
        input.put("GEMINI_API_KEY", value);

        RuntimeSettings settings = RuntimeSettings.parse(json.writeValueAsBytes(input));

        assertThat(settings.get("GEMINI_API_KEY")).isEqualTo(value);
        assertThat(settings.get("RUNTIME_REVISION")).hasSize(64);
    }

    @Test
    void springPreservesLiteralPlaceholdersAndBackslashes() throws Exception {
        Map<String, String> input = fixture();
        String dollar = Character.toString(36);
        String slash = Character.toString(92);
        for (String value : new String[]{"before" + dollar + "{after",
                dollar + "{missing}", dollar + "{a:{b}}", slash + dollar + "{missing}",
                slash + slash + dollar + "{missing}", dollar + "{a" + dollar + "{b}}",
                dollar + "{a" + dollar + "{b}", "plain " + slash + " text"}) {
            input.put("PROD_DB_PASSWORD", value);
            RuntimeSettings settings = RuntimeSettings.parse(json.writeValueAsBytes(input));
            var environment = new org.springframework.core.env.StandardEnvironment();
            environment.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "input", RuntimeApplication.properties(settings)));

            assertThat(environment.getProperty("spring.datasource.password")).isEqualTo(value);
            assertThat(org.springframework.boot.context.properties.bind.Binder.get(environment)
                    .bind("spring.datasource.password", String.class).get()).isEqualTo(value);
        }
    }

    @Test
    void rejectsMissingUnknownDuplicateAndNonStringKeys() throws Exception {
        Map<String, String> input = fixture();
        input.remove("JWT_KEY");
        assertThatThrownBy(() -> RuntimeSettings.parse(json.writeValueAsBytes(input))).isInstanceOf(Exception.class);

        input.put("JWT_KEY", "j".repeat(48));
        input.put("UNKNOWN", "value");
        assertThatThrownBy(() -> RuntimeSettings.parse(json.writeValueAsBytes(input))).isInstanceOf(Exception.class);
        input.remove("UNKNOWN");
        String valid = json.writeValueAsString(input);
        String duplicate = valid.substring(0, valid.length() - 1) + ",\"JWT_KEY\":\"other\"}";
        assertThatThrownBy(() -> RuntimeSettings.parse(duplicate.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Exception.class);
        String number = valid.replace("\"RUNTIME_REVISION\":\"" + "a".repeat(64) + "\"", "\"RUNTIME_REVISION\":123");
        assertThatThrownBy(() -> RuntimeSettings.parse(number.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> RuntimeSettings.parse((valid + "{}").getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(Exception.class);
    }

    @Test
    void rejectsInvalidSizeEncodingAndKeys() throws Exception {
        assertThatThrownBy(() -> RuntimeSettings.parse(new byte[RuntimeSettings.MAX_BYTES + 1]))
                .isInstanceOf(Exception.class);
        assertThatThrownBy(() -> RuntimeSettings.parse(new byte[]{(byte) 0xff}))
                .isInstanceOf(Exception.class);
        Map<String, String> input = fixture();
        input.put("ADMIN_OTP_ENCRYPTION_KEY", "invalid");
        assertThatThrownBy(() -> RuntimeSettings.parse(json.writeValueAsBytes(input))).isInstanceOf(Exception.class);
        input.put("ADMIN_OTP_ENCRYPTION_KEY", Base64.getEncoder().encodeToString(new byte[32]));
        input.put("JWT_KEY", "short");
        assertThatThrownBy(() -> RuntimeSettings.parse(json.writeValueAsBytes(input))).isInstanceOf(Exception.class);
        input.put("JWT_KEY", "j".repeat(48));
        input.put("FIREBASE_CREDENTIALS_JSON", "{}");
        assertThatThrownBy(() -> RuntimeSettings.parse(json.writeValueAsBytes(input))).isInstanceOf(Exception.class);
    }

    private Map<String, String> fixture() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String privateKey = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        String account = json.writeValueAsString(Map.of("type", "service_account", "project_id", "fixture",
                "private_key_id", "fixture", "private_key", privateKey, "client_email", "fixture@example.invalid",
                "client_id", "123456789", "token_uri", "https://oauth2.googleapis.com/token"));
        Map<String, String> values = new HashMap<>();
        for (String key : new String[]{"PROD_DB_USERNAME", "PROD_DB_PASSWORD", "STORAGE_ACCESS_KEY",
                "STORAGE_SECRET_KEY", "DISCORD_WEBHOOK_URL", "OUTBOUNDEMAIL_APIKEY"}) values.put(key, "fixture");
        values.put("RUNTIME_REVISION", "a".repeat(64));
        values.put("JWT_KEY", "j".repeat(48));
        values.put("ADMIN_OTP_ENCRYPTION_KEY", Base64.getEncoder().encodeToString(new byte[32]));
        values.put("FIREBASE_CREDENTIALS_JSON", account);
        return values;
    }
}
