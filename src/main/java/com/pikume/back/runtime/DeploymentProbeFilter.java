package com.pikume.back.runtime;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

final class DeploymentProbeFilter extends OncePerRequestFilter {
    private static final Pattern QUERY = Pattern.compile("deploymentProbe=([a-f0-9]{32})");
    private final UUID processId = UUID.randomUUID();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String query = request.getQueryString();
        if ("GET".equals(request.getMethod()) && "/api/characters/fixed".equals(request.getRequestURI())
                && query != null) {
            var match = QUERY.matcher(query);
            if (match.matches()) {
                response.setHeader("X-Deployment-Probe", digest(match.group(1)));
                response.setHeader("Cache-Control", "no-store");
            }
        }
        chain.doFilter(request, response);
    }

    private String digest(String nonce) {
        try {
            byte[] input = (processId.toString() + nonce).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
