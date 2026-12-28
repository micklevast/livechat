package com.vishal.livechat.web;

import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.dto.Dtos.LoginRequest;
import com.vishal.livechat.dto.Dtos.LoginResponse;
import com.vishal.livechat.dto.Dtos.PasswordConfirmRequest;
import com.vishal.livechat.dto.Dtos.RecoveryCodeResponse;
import com.vishal.livechat.dto.Dtos.RegisterRequest;
import com.vishal.livechat.dto.Dtos.ResetPasswordRequest;
import com.vishal.livechat.service.AccountService;
import com.vishal.livechat.service.AuthThrottle;
import com.vishal.livechat.service.ChatException;
import com.vishal.livechat.service.RoomService;
import com.vishal.livechat.service.TokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Account endpoints. They return a JWT whose subject is the username exactly as registered, so
 * "ALICE" typing at login still becomes "Alice" everywhere in the app. Registration and login are
 * limited per network address (see AuthThrottle) on top of the per-account failed-password lockout.
 */
@RestController
@RequestMapping("/api")
public class AuthController {

    private final AccountService accounts;
    private final TokenService tokens;
    private final RoomService rooms;
    private final AuthThrottle throttle;
    private final ClientIpResolver clientIp;

    public AuthController(AccountService accounts, TokenService tokens, RoomService rooms,
                          AuthThrottle throttle, ClientIpResolver clientIp) {
        this.accounts = accounts;
        this.tokens = tokens;
        this.rooms = rooms;
        this.throttle = throttle;
        this.clientIp = clientIp;
    }

    /** Creates the account and logs the person in. */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public LoginResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        throttle.checkRegister(clientIp.resolve(http));
        UserAccount account = accounts.register(request.username(), request.password());
        rooms.ensureStarterMembership(account.getUsername());   // first-time users start in the default channel
        String code = accounts.issueRecoveryCode(account.getUsername());   // shown to the person exactly once
        return new LoginResponse(tokens.issue(account.getUsername()), account.getUsername(), code);
    }

    /** Forgot password: username + recovery code + new password. Returns the NEW recovery code. */
    @PostMapping("/password/reset")
    public RecoveryCodeResponse resetPassword(@Valid @RequestBody ResetPasswordRequest request, HttpServletRequest http) {
        String ip = clientIp.resolve(http);
        throttle.checkLogin(ip);
        return new RecoveryCodeResponse(
                accounts.resetPassword(request.username(), request.recoveryCode(), request.newPassword(), ip));
    }

    /** Logged in: confirm your password to get a fresh recovery code (old accounts have none). */
    @PostMapping("/account/recovery-code")
    public RecoveryCodeResponse newRecoveryCode(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody PasswordConfirmRequest request, HttpServletRequest http) {
        String username = tokens.verify(TokenService.bearer(authorization))
                .orElseThrow(() -> ChatException.unauthorized("Please log in again"));
        String ip = clientIp.resolve(http);
        throttle.checkLogin(ip);
        return new RecoveryCodeResponse(accounts.reissueRecoveryCode(username, request.password(), ip));
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        String ip = clientIp.resolve(http);
        throttle.checkLogin(ip);
        UserAccount account = accounts.authenticate(request.username(), request.password(), ip);
        rooms.ensureStarterMembership(account.getUsername());
        return new LoginResponse(tokens.issue(account.getUsername()), account.getUsername());
    }

    /**
     * Swaps a still-valid token for a fresh one. The page calls this when it reloads (to restore the
     * session) and every half hour. It stops working once the original login is older than the
     * maximum session age, which forces a real login again.
     */
    @PostMapping("/session/refresh")
    public LoginResponse refresh(@RequestHeader(value = "Authorization", required = false) String authorization) {
        String token = TokenService.bearer(authorization);
        String username = tokens.verify(token).orElseThrow(() -> ChatException.unauthorized("Please log in again"));
        if (!accounts.exists(username)) {
            throw ChatException.unauthorized("Please log in again");
        }
        String fresh = tokens.refresh(token)
                .orElseThrow(() -> ChatException.unauthorized("Your session is too old. Please log in again."));
        return new LoginResponse(fresh, username);
    }
}
