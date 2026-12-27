package com.vishal.livechat.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpResolverTest {

    private static MockHttpServletRequest request(String remoteAddr, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddr);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        return request;
    }

    @Test
    void withNoTrustedProxiesTheHeaderIsIgnoredSoItCannotBeForged() {
        ClientIpResolver resolver = new ClientIpResolver(0);

        assertThat(resolver.resolve(request("10.0.0.1", "6.6.6.6"))).isEqualTo("10.0.0.1");
    }

    @Test
    void behindOneProxyTheLastEntryIsTheRealClient() {
        ClientIpResolver resolver = new ClientIpResolver(1);

        assertThat(resolver.resolve(request("10.0.0.1", "203.0.113.7"))).isEqualTo("203.0.113.7");
    }

    @Test
    void anAddressForgedByTheClientIsNotTrustedBecauseTheProxyAppendsTheRealOne() {
        ClientIpResolver resolver = new ClientIpResolver(1);

        // the caller sent "6.6.6.6"; the proxy appended the address it really saw
        assertThat(resolver.resolve(request("10.0.0.1", "6.6.6.6, 203.0.113.7"))).isEqualTo("203.0.113.7");
    }

    @Test
    void twoTrustedProxiesMeansTheSecondFromTheRight() {
        ClientIpResolver resolver = new ClientIpResolver(2);

        assertThat(resolver.resolve(request("10.0.0.1", "203.0.113.7, 172.16.0.5"))).isEqualTo("203.0.113.7");
    }

    @Test
    void ifTheHeaderIsMissingOrTooShortTheDirectAddressIsUsed() {
        ClientIpResolver resolver = new ClientIpResolver(2);

        assertThat(resolver.resolve(request("10.0.0.1", null))).isEqualTo("10.0.0.1");
        assertThat(resolver.resolve(request("10.0.0.1", "203.0.113.7"))).isEqualTo("10.0.0.1");   // only one hop present
        assertThat(resolver.resolve(request("10.0.0.1", " "))).isEqualTo("10.0.0.1");
    }
}
