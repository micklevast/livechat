package com.vishal.livechat.web;

import com.vishal.livechat.dto.Dtos.LoginRequest;
import com.vishal.livechat.dto.Dtos.LoginResponse;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.TokenService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Passwordless demo login: pick a username, get a JWT. Real apps would verify credentials here. */
@RestController
@RequestMapping("/api")
public class AuthController {

    private final TokenService tokens;
    private final PresenceService presence;

    public AuthController(TokenService tokens, PresenceService presence) {
        this.tokens = tokens;
        this.presence = presence;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        String username = request.username();
        if (presence.isOnline(username)) {
            throw ChatException.conflict("USERNAME_TAKEN", "'" + username + "' is already online. Pick another name.");
        }
        return new LoginResponse(tokens.issue(username), username);
    }
}
