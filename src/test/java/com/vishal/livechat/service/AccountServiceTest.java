package com.vishal.livechat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vishal.livechat.domain.UserAccount;
import com.vishal.livechat.repo.AccountRepository;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    private static final String PASSWORD = "correct-horse-1";

    @Mock
    private AccountRepository accounts;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);   // minimum cost keeps tests fast
    private AccountService service;

    @BeforeEach
    void setUp() {
        // reserved: admin and system; lock after 3 failures
        service = new AccountService(accounts, encoder, "admin, SYSTEM", 3, 15);
    }

    private static void assertCode(Throwable thrown, String code) {
        assertThat(thrown).isInstanceOfSatisfying(ChatException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    private UserAccount storedAccount(String username) {
        return new UserAccount(username, username.toLowerCase(), encoder.encode(PASSWORD));
    }

    // ---- registration ----

    @Test
    void registrationStoresAHashNeverThePassword() {
        when(accounts.existsByUsernameLower("alice")).thenReturn(false);
        when(accounts.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));

        UserAccount created = service.register("Alice", PASSWORD);

        ArgumentCaptor<UserAccount> saved = ArgumentCaptor.forClass(UserAccount.class);
        verify(accounts).saveAndFlush(saved.capture());
        assertThat(created.getUsername()).isEqualTo("Alice");               // casing is kept for display
        assertThat(saved.getValue().getUsernameLower()).isEqualTo("alice"); // lower-case is the unique key
        assertThat(saved.getValue().getPasswordHash())
                .isNotEqualTo(PASSWORD)
                .startsWith("$2")                                            // BCrypt format
                .hasSize(60);
        assertThat(encoder.matches(PASSWORD, saved.getValue().getPasswordHash())).isTrue();
    }

    @Test
    void sameUserRegisteredTwiceGetsDifferentHashesBecauseOfTheSalt() {
        when(accounts.existsByUsernameLower(any())).thenReturn(false);
        when(accounts.saveAndFlush(any(UserAccount.class))).thenAnswer(inv -> inv.getArgument(0));

        String first = service.register("anna", PASSWORD).getPasswordHash();
        String second = service.register("bella", PASSWORD).getPasswordHash();

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void reservedNamesAreRefusedWhateverTheCasing() {
        assertThatThrownBy(() -> service.register("Admin", PASSWORD)).satisfies(e -> assertCode(e, "USERNAME_RESERVED"));
        assertThatThrownBy(() -> service.register("system", PASSWORD)).satisfies(e -> assertCode(e, "USERNAME_RESERVED"));
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void takenNamesAreRefusedIgnoringCase() {
        when(accounts.existsByUsernameLower("alice")).thenReturn(true);

        assertThatThrownBy(() -> service.register("ALICE", PASSWORD)).satisfies(e -> assertCode(e, "ACCOUNT_EXISTS"));
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void aRaceOnTheUniqueKeyIsReportedAsATakenName() {
        when(accounts.existsByUsernameLower("carl")).thenReturn(false);
        when(accounts.saveAndFlush(any(UserAccount.class))).thenThrow(new DataIntegrityViolationException("duplicate"));

        assertThatThrownBy(() -> service.register("carl", PASSWORD)).satisfies(e -> assertCode(e, "ACCOUNT_EXISTS"));
    }

    @Test
    void passwordsLongerThan72BytesAreRefused() {
        String tooLong = "a".repeat(73);

        assertThatThrownBy(() -> service.register("dina", tooLong)).satisfies(e -> assertCode(e, "PASSWORD_TOO_LONG"));
        // multi-byte characters count as bytes: 37 two-byte characters = 74 bytes
        assertThatThrownBy(() -> service.register("dina", "\u00e9".repeat(37))).satisfies(e -> assertCode(e, "PASSWORD_TOO_LONG"));
    }

    // ---- login ----

    @Test
    void correctPasswordReturnsTheAccountWithItsRegisteredCasing() {
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(storedAccount("Alice")));

        UserAccount account = service.authenticate("ALICE", PASSWORD);

        assertThat(account.getUsername()).isEqualTo("Alice");
    }

    @Test
    void wrongPasswordAndUnknownUserGiveTheSameError() {
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(storedAccount("Alice")));
        when(accounts.findByUsernameLower("nobody")).thenReturn(Optional.empty());

        Throwable wrongPassword = org.assertj.core.api.Assertions.catchThrowable(() -> service.authenticate("alice", "wrong-password"));
        Throwable unknownUser = org.assertj.core.api.Assertions.catchThrowable(() -> service.authenticate("nobody", PASSWORD));

        assertCode(wrongPassword, "INVALID_CREDENTIALS");
        assertCode(unknownUser, "INVALID_CREDENTIALS");
        assertThat(wrongPassword.getMessage()).isEqualTo(unknownUser.getMessage());
    }

    @Test
    void tooManyFailuresLockTheNameEvenForTheRightPassword() {
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(storedAccount("Alice")));

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.authenticate("alice", "wrong-password")).satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
        }

        assertThatThrownBy(() -> service.authenticate("alice", PASSWORD)).satisfies(e -> assertCode(e, "RATE_LIMITED"));
    }

    @Test
    void lockoutAlsoAppliesToNamesThatDoNotExistSoNothingLeaks() {
        when(accounts.findByUsernameLower("ghost")).thenReturn(Optional.empty());

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.authenticate("ghost", "whatever-1")).satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
        }

        assertThatThrownBy(() -> service.authenticate("ghost", "whatever-1")).satisfies(e -> assertCode(e, "RATE_LIMITED"));
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() {
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(storedAccount("Alice")));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.authenticate("alice", "wrong-password")).satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
        }
        service.authenticate("alice", PASSWORD);   // success clears the two failures

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.authenticate("alice", "wrong-password")).satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
        }
        assertThat(service.authenticate("alice", PASSWORD).getUsername()).isEqualTo("Alice");   // still not locked
    }

    @Test
    void anOverlongPasswordIsJustInvalidCredentials() {
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(storedAccount("Alice")));

        assertThatThrownBy(() -> service.authenticate("alice", "a".repeat(100))).satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
    }

    // ---- recovery codes and password reset ----

    private String issueFor(UserAccount account) {
        when(accounts.findByUsernameLower(account.getUsernameLower())).thenReturn(Optional.of(account));
        return service.issueRecoveryCode(account.getUsername());
    }

    @Test
    void aRecoveryCodeHasTheExpectedShapeAndOnlyItsHashIsStored() {
        UserAccount alice = storedAccount("Alice");
        String code = issueFor(alice);

        assertThat(code).matches("[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}");
        assertThat(alice.getRecoveryHash()).startsWith("$2").doesNotContain(code.replace("-", ""));
    }

    @Test
    void resetWithTheRightCodeChangesThePasswordAndIssuesANewCode() {
        UserAccount alice = storedAccount("Alice");
        String code = issueFor(alice);

        String fresh = service.resetPassword("alice", code.toLowerCase().replace("-", " "), "brand-new-pass-9", "1.1.1.1");

        assertThat(encoder.matches("brand-new-pass-9", alice.getPasswordHash())).isTrue();
        assertThat(encoder.matches(PASSWORD, alice.getPasswordHash())).isFalse();
        assertThat(fresh).isNotEqualTo(code);
        assertThatThrownBy(() -> service.resetPassword("alice", code, "another-pass-99", "1.1.1.1"))
                .satisfies(e -> assertCode(e, "RESET_FAILED"));   // the old code is used up
    }

    @Test
    void aWrongCodeAnUnknownUserAndAMissingCodeAllGiveTheSameError() {
        UserAccount alice = storedAccount("Alice");
        issueFor(alice);
        UserAccount noCode = storedAccount("Bob");
        when(accounts.findByUsernameLower("bob")).thenReturn(Optional.of(noCode));
        when(accounts.findByUsernameLower("nobody")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resetPassword("alice", "AAAA-AAAA-AAAA", "brand-new-pass-9", "ip"))
                .satisfies(e -> assertCode(e, "RESET_FAILED"));
        assertThatThrownBy(() -> service.resetPassword("bob", "AAAA-AAAA-AAAA", "brand-new-pass-9", "ip"))
                .satisfies(e -> assertCode(e, "RESET_FAILED"));
        assertThatThrownBy(() -> service.resetPassword("nobody", "AAAA-AAAA-AAAA", "brand-new-pass-9", "ip"))
                .satisfies(e -> assertCode(e, "RESET_FAILED"));
        assertThat(encoder.matches(PASSWORD, alice.getPasswordHash())).isTrue();   // untouched
    }

    @Test
    void guessingRecoveryCodesIsLockedOutEvenForTheRightCode() {
        UserAccount alice = storedAccount("Alice");
        String code = issueFor(alice);
        for (int i = 0; i < 3; i++) {   // the test service allows 3 failures
            assertThatThrownBy(() -> service.resetPassword("alice", "AAAA-AAAA-AAAA", "brand-new-pass-9", "ip"))
                    .satisfies(e -> assertCode(e, "RESET_FAILED"));
        }
        assertThatThrownBy(() -> service.resetPassword("alice", code, "brand-new-pass-9", "ip"))
                .satisfies(e -> assertCode(e, "RATE_LIMITED"));
    }

    @Test
    void aNewRecoveryCodeNeedsTheCurrentPassword() {
        UserAccount alice = storedAccount("Alice");
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(alice));

        assertThat(service.reissueRecoveryCode("Alice", PASSWORD, "ip")).isNotBlank();
        assertThatThrownBy(() -> service.reissueRecoveryCode("Alice", "wrong-password", "ip"))
                .satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
    }

    // ---- change password and admin reset ----

    @Test
    void changingYourPasswordNeedsTheCurrentOne() {
        UserAccount alice = storedAccount("Alice");
        when(accounts.findByUsernameLower("alice")).thenReturn(Optional.of(alice));

        service.changePassword("Alice", PASSWORD, "a-brand-new-pass-1", "ip");

        assertThat(encoder.matches("a-brand-new-pass-1", alice.getPasswordHash())).isTrue();
        assertThatThrownBy(() -> service.changePassword("Alice", "wrong-current-1", "another-new-pass-1", "ip"))
                .satisfies(e -> assertCode(e, "INVALID_CREDENTIALS"));
    }

    @Test
    void anAdminResetGivesARandomTemporaryPasswordThatWorks() {
        UserAccount bob = storedAccount("Bob");
        when(accounts.findByUsernameLower("bob")).thenReturn(Optional.of(bob));

        String temp = service.adminResetPassword("Bob", name -> false);

        assertThat(temp).hasSize(12);
        assertThat(encoder.matches(temp, bob.getPasswordHash())).isTrue();
        assertThat(encoder.matches(PASSWORD, bob.getPasswordHash())).isFalse();
    }

    @Test
    void anAdminCannotResetAnotherSiteAdminOrAnUnknownUser() {
        UserAccount boss = storedAccount("Boss");
        when(accounts.findByUsernameLower("boss")).thenReturn(Optional.of(boss));
        when(accounts.findByUsernameLower("nobody")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.adminResetPassword("Boss", name -> true)).satisfies(e -> assertCode(e, "ADMIN_PROTECTED"));
        assertThatThrownBy(() -> service.adminResetPassword("nobody", name -> false)).satisfies(e -> assertCode(e, "USER_NOT_FOUND"));
        assertThat(encoder.matches(PASSWORD, boss.getPasswordHash())).isTrue();   // untouched
    }
}
