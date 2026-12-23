package com.pikume.back.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.creative.adapter.out.ai.gemini.GeminiDiaryIllustrationAdapter;
import com.pikume.back.global.adapter.out.email.ResendEmailAdapter;
import com.pikume.back.global.notification.DiscordWebhookService;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeValueInjectionTest {
    @Test
    void springInjectsLiteralValuesAndIssuesValidTokens() throws Exception {
        String jwt = "a".repeat(27) + "#{42}";
        String email = "email-#{42}";
        String gemini = "gemini-#{42}";
        String discord = "https://example.invalid/webhook";

        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().setConversionService(
                    org.springframework.boot.convert.ApplicationConversionService.getSharedInstance());
            context.getEnvironment().setActiveProfiles("prod");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                    "jwt.secret", jwt, "discord.webhook.url", discord, "outbound-email.api-key", email,
                    "gemini.api.key", gemini, "gemini.api.base-url", "https://example.invalid",
                    "gemini.api.models.image-generation", "fixture")));
            context.registerBean(WebClient.Builder.class, WebClient::builder);
            context.registerBean(MeterRegistry.class, SimpleMeterRegistry::new);
            context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            context.register(JwtTokenProvider.class, DiscordWebhookService.class, GeminiDiaryIllustrationAdapter.class,
                    Class.forName("com.pikume.back.global.config.OutboundEmailConfiguration"));
            context.refresh();

            var provider = context.getBean(JwtTokenProvider.class);
            assertThat(ReflectionTestUtils.getField(provider, "secretKey")).isEqualTo(jwt);
            String token = provider.generateAccessToken("fixture-user");
            assertThat(Jwts.parserBuilder().setSigningKey(Keys.hmacShaKeyFor(jwt.getBytes(StandardCharsets.UTF_8)))
                    .build().parseClaimsJws(token).getBody().getSubject()).isEqualTo("fixture-user");
            assertThat(provider.validateToken(token)).isTrue();
            assertThat(ReflectionTestUtils.getField(context.getBean(DiscordWebhookService.class), "webhookUrl"))
                    .isEqualTo(discord);
            assertThat(ReflectionTestUtils.getField(context.getBean(GeminiDiaryIllustrationAdapter.class), "apiKey"))
                    .isEqualTo(gemini);

            WebClient client = (WebClient) ReflectionTestUtils.getField(context.getBean(ResendEmailAdapter.class), "webClient");
            client.mutate().exchangeFunction(request -> {
                assertThat(request.headers().getFirst("Authorization")).isEqualTo("Bearer " + email);
                return Mono.just(ClientResponse.create(HttpStatus.OK).build());
            }).build().get().uri("/").exchangeToMono(response -> response.releaseBody()).block();
        }
    }
}
