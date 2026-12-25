package com.vishal.livechat.web;

import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.dto.Dtos.LoginRequest;
import com.vishal.livechat.dto.Dtos.LoginResponse;
import com.vishal.livechat.dto.Dtos.RegisterRequest;
import com.vishal.livechat.service.AccountService;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.PresenceService;
import com.vishal.livechat.service.RoomService;
import com.vishal.livechat.service.TokenService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Account endpoints. Both return a JWT whose subject is the username exactly as registered,
 * so "ALICE" typing at login still becomes "Alice" everywhere in the app.
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    private final AccountService accounts;
    private final TokenService tokens;
    private final PresenceService presence;
    private final RoomService rooms;

    public AuthController(AccountService accounts, TokenService tokens, PresenceService presence, RoomService rooms) {
        this.accounts = accounts;
        this.tokens = tokens;
        this.presence = presence;
        this.rooms = rooms;
    }

    /** Creates the account and logs the person in. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public LoginResponse register(@Valid @RequestBody RegisterRequest request) {
        UserAccount account = accounts.register(request.username(), request.password());
        rooms.ensureStarterMembership(account.getUsername());   // first-time users start in the default channel
        return new LoginResponse(tokens.issue(account.getUsername()), account.getUsername());
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        UserAccount account = accounts.authenticate(request.username(), request.password());
        // Only after the password is proven do we say whether the name is in use, so strangers learn nothing.
        if (presence.isOnline(account.getUsername())) {
            throw ChatException.conflict("USERNAME_TAKEN",
                    "This account is already connected in another tab or device.");
        }
        rooms.ensureStarterMembership(account.getUsername());
        return new LoginResponse(tokens.issue(account.getUsername()), account.getUsername());
    }
}
