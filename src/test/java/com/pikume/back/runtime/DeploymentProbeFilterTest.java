package com.pikume.back.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class DeploymentProbeFilterTest {
    private static final String PATH = "/api/characters/fixed";
    private static final String NONCE = "0123456789abcdef".repeat(2);

    @Test
    void identifiesTheProcessAndNonceWithoutChangingTheResponseBody() throws Exception {
        var first = new DeploymentProbeFilter();
        var second = new DeploymentProbeFilter();
        var response = request(first, "GET", PATH, "deploymentProbe=" + NONCE);
        String probe = response.getHeader("X-Deployment-Probe");

        assertThat(probe).matches("[a-f0-9]{64}");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(request(first, "GET", PATH, "deploymentProbe=" + NONCE)
                .getHeader("X-Deployment-Probe")).isEqualTo(probe);
        assertThat(request(second, "GET", PATH, "deploymentProbe=" + NONCE)
                .getHeader("X-Deployment-Probe")).isNotEqualTo(probe);
        assertThat(request(first, "GET", PATH, "deploymentProbe=" + "f".repeat(32))
                .getHeader("X-Deployment-Probe")).isNotEqualTo(probe);
    }

    @Test
    void ignoresOrdinaryAndMalformedRequests() throws Exception {
        var filter = new DeploymentProbeFilter();
        for (var response : new MockHttpServletResponse[]{
                request(filter, "GET", PATH, null),
                request(filter, "POST", PATH, "deploymentProbe=" + NONCE),
                request(filter, "GET", "/other", "deploymentProbe=" + NONCE),
                request(filter, "GET", PATH, "deploymentProbe=" + NONCE.toUpperCase()),
                request(filter, "GET", PATH, "deploymentProbe=" + NONCE + "&other=1")}) {
            assertThat(response.getHeader("X-Deployment-Probe")).isNull();
            assertThat(response.getHeader("Cache-Control")).isNull();
        }
    }

    private MockHttpServletResponse request(DeploymentProbeFilter filter, String method, String path, String query)
            throws Exception {
        var request = new MockHttpServletRequest(method, path);
        request.setQueryString(query);
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }
}
