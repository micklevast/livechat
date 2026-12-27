package com.vishal.livechat.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Works out the caller's IP address for rate limiting.
 *
 * Behind a hosting proxy (Render, nginx...) every request arrives from the proxy's address, and the
 * real client is in the X-Forwarded-For header. That header can be forged, but each proxy APPENDS the
 * address it saw, so the entry {@code hops} places from the right was written by infrastructure you
 * trust. With hops = 0 (local development) the header is ignored completely.
 *
 * Set PROXY_HOPS to the number of trusted proxies in front of the app. If it is too low the limits
 * may be shared by everyone behind the proxy; if it is too high the app falls back to the proxy address.
 */
@Component
public class ClientIpResolver {

    private final int hops;

    public ClientIpResolver(@Value("${livechat.proxy.hops:0}") int hops) {
        this.hops = hops;
    }

    public String resolve(HttpServletRequest request) {
        if (hops > 0) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] parts = forwarded.split(",");
                int index = parts.length - hops;
                if (index >= 0 && !parts[index].isBlank()) {
                    return parts[index].trim();
                }
            }
        }
        return request.getRemoteAddr();
    }
}
