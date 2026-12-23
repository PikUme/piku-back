package com.pikume.back.runtime;

import com.google.auth.oauth2.ServiceAccountCredentials;
import com.pikume.back.PikuBackApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;

import java.sql.DriverManager;
import java.util.HashMap;
import java.util.Map;

public final class RuntimeApplication {
    private static volatile RuntimeSettings settings;
    private static volatile java.util.List<String> redactions = java.util.List.of();

    private RuntimeApplication() {}

    static void run(RuntimeSettings input) {
        redactions = redactions(input);
        settings = input;
        SpringApplication application = new SpringApplication(PikuBackApplication.class);
        application.addInitializers(context -> {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("runtimeInput", properties(input)));
            var probe = new FilterRegistrationBean<>(new DeploymentProbeFilter());
            probe.addUrlPatterns("/api/characters/fixed");
            probe.setOrder(Ordered.HIGHEST_PRECEDENCE);
            context.getBeanFactory().registerSingleton("deploymentProbeFilter", probe);
        });
        application.run();
    }

    static Map<String, Object> properties(RuntimeSettings input) {
        Map<String, Object> result = new HashMap<>();
        Map<String, String> mapping = Map.ofEntries(
                Map.entry("PROD_DB_USERNAME", "spring.datasource.username"),
                Map.entry("PROD_DB_PASSWORD", "spring.datasource.password"),
                Map.entry("STORAGE_ACCESS_KEY", "storage.access-key"),
                Map.entry("STORAGE_SECRET_KEY", "storage.secret-key"),
                Map.entry("JWT_KEY", "jwt.secret"),
                Map.entry("ADMIN_OTP_ENCRYPTION_KEY", "admin.otp.encryption-key"),
                Map.entry("DISCORD_WEBHOOK_URL", "discord.webhook.url"),
                Map.entry("OUTBOUNDEMAIL_APIKEY", "outbound-email.api-key"));
        mapping.forEach((key, property) -> result.put(property, escape(input.get(key))));
        result.put("gemini.api.key", escape(input.get("GEMINI_API_KEY") == null ? "" : input.get("GEMINI_API_KEY")));
        return result;
    }

    private static String escape(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            if (value.startsWith("${", i)) {
                int depth = 1;
                int end = i + 2;
                for (; end < value.length() && depth > 0; end++) {
                    if (value.charAt(end) == '{') depth++;
                    else if (value.charAt(end) == '}') depth--;
                }
                if (depth == 0) result.append('\\');
            }
            result.append(value.charAt(i));
        }
        return result.toString();
    }

    public static boolean hasRuntimeCredentials() {
        return settings != null;
    }

    public static ServiceAccountCredentials firebaseCredentials() throws Exception {
        if (settings == null) throw new IllegalStateException();
        return RuntimeSettings.credentials(settings.get("FIREBASE_CREDENTIALS_JSON"));
    }

    private static java.util.List<String> redactions(RuntimeSettings input) {
        var values = new java.util.HashSet<String>();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String key : java.util.List.of("PROD_DB_USERNAME", "PROD_DB_PASSWORD", "STORAGE_ACCESS_KEY",
                "STORAGE_SECRET_KEY", "JWT_KEY", "ADMIN_OTP_ENCRYPTION_KEY", "DISCORD_WEBHOOK_URL",
                "OUTBOUNDEMAIL_APIKEY", "FIREBASE_CREDENTIALS_JSON", "GEMINI_API_KEY")) {
            addRedaction(values, input.get(key), json);
        }
        try {
            var account = json.readTree(input.get("FIREBASE_CREDENTIALS_JSON"));
            for (String key : java.util.List.of("private_key", "private_key_id", "client_email", "client_id")) {
                addRedaction(values, account.path(key).asText(""), json);
            }
        } catch (Exception ignored) {
            throw new IllegalStateException();
        }
        return values.stream().sorted(java.util.Comparator.comparingInt(String::length).reversed()).toList();
    }

    private static void addRedaction(java.util.Set<String> values, String value,
            com.fasterxml.jackson.databind.ObjectMapper json) {
        if (value == null || value.isEmpty()) return;
        values.add(value);
        try {
            String encoded = json.writeValueAsString(value);
            values.add(encoded.substring(1, encoded.length() - 1));
        } catch (Exception ignored) {
            throw new IllegalStateException();
        }
    }

    static String redact(String message) {
        if (message == null) return null;
        for (String value : redactions) message = message.replace(value, "[REDACTED]");
        return message;
    }

    static void checkDatabase(RuntimeSettings input) throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        String url = System.getenv().getOrDefault("PROD_DB_URL", "jdbc:mysql://prod-db:3306/piku_prod");
        java.util.Properties credentials = new java.util.Properties();
        credentials.setProperty("user", input.get("PROD_DB_USERNAME"));
        credentials.setProperty("password", input.get("PROD_DB_PASSWORD"));
        credentials.setProperty("connectTimeout", "5000");
        credentials.setProperty("socketTimeout", "5000");
        try (var connection = DriverManager.getConnection(url, credentials);
             var statement = connection.prepareStatement("SELECT 1 FROM flyway_schema_history LIMIT 1");
             var rows = statement.executeQuery()) {
            if (!rows.next()) throw new IllegalStateException();
        }
    }
}
