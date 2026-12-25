package com.vishal.livechat.config;

import java.security.Principal;

/** The authenticated user attached to a STOMP session (like ClaimsPrincipal.Identity.Name). */
public record StompPrincipal(String name) implements Principal {

    @Override
    public String getName() {
        return name;
    }
}
