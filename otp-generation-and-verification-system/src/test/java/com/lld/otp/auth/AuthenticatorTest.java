package com.lld.otp.auth;

import com.lld.otp.OtpException;
import com.lld.otp.Verification;
import com.lld.otp.Verification.Outcome;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.HmacAlgorithm;
import com.lld.otp.crypto.Totp;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.lld.otp.support.TestSystem.PERIOD;
import static com.lld.otp.support.TestSystem.START;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class AuthenticatorTest {

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("Setup shows a 20-byte secret in Base32 groups of four and an otpauth URI naming issuer, account, algorithm, digits and period")
    void setupShowsSecretAndUri() {
        // When
        Enrollment setup = t.apps.begin("ana", "ana@mail.example");

        // Then
        String compact = setup.secret().replace(" ", "");
        assertThat(setup.secret()).matches("([A-Z2-7]{4} ){7}[A-Z2-7]{4}");
        assertThat(Base32.decode(compact)).hasSize(20);
        assertThat(setup.uri()).isEqualTo("otpauth://totp/Example%20App:ana%40mail.example?secret=" + compact
                + "&issuer=Example%20App&algorithm=SHA1&digits=6&period=30");
        assertThat(setup.expiresAt()).isEqualTo(START.plus(Duration.ofMinutes(10)));
    }

    @Test
    @DisplayName("The first correct code switches the app on and returns ten recovery codes; a wrong one is refused and leaves it off")
    void confirmSwitchesOn() {
        // Given
        byte[] phone = t.secretOf(t.apps.begin("ana", "ana@mail.example"));

        // When
        Throwable wrong = catchThrowable(() -> t.apps.confirm("ana", t.wrongTotp(phone)));
        Throwable notOnYet = catchThrowable(() -> t.apps.verify("ana", t.totp(phone, 0)));
        List<String> recovery = t.apps.confirm("ana", t.totp(phone, 0));

        // Then
        assertThat(wrong).isInstanceOf(OtpException.class).hasMessage("That code doesn't match. Check that your phone"
                + " sets its clock automatically, then type the newest code.");
        assertThat(notOnYet).hasMessage("Two-step verification is not on for this account");
        assertThat(recovery).hasSize(10).doesNotHaveDuplicates().allMatch(code -> code.matches("[a-z2-7]{5}-[a-z2-7]{5}"));
        assertThat(t.apps.recoveryCodesLeft("ana")).isEqualTo(10);
        t.assertConsistent();
    }

    @Test
    @DisplayName("A setup left unconfirmed for 10 minutes expires, and an account already on refuses a second setup and a second confirmation")
    void setupExpiresAndCannotRepeat() {
        // Given
        byte[] stale = t.secretOf(t.apps.begin("ana", "ana@mail.example"));
        t.clock.advance(Duration.ofMinutes(10));

        // When / Then
        assertThatThrownBy(() -> t.apps.confirm("ana", t.totp(stale, 0))).hasMessage("This setup has expired. Start again.");
        TestSystem.Enabled ana = t.enable("ana");
        assertThatThrownBy(() -> t.apps.begin("ana", "ana@mail.example"))
                .hasMessage("Two-step verification is already on. Turn it off before setting it up again.");
        assertThatThrownBy(() -> t.apps.confirm("ana", t.totp(ana.secret(), 0)))
                .hasMessage("Two-step verification is already on.");
    }

    @Test
    @DisplayName("Codes from one step before or after now are accepted; two steps away they are refused")
    void windowOfOneStep() {
        // Given
        byte[] ana = t.enable("ana").secret();
        byte[] ben = t.enable("ben").secret();
        byte[] cara = t.enable("cara").secret();
        byte[] dev = t.enable("dev").secret();
        t.clock.advance(Duration.ofMinutes(2));

        // When
        Verification behind = t.apps.verify("ana", t.totp(ana, -1));
        Verification ahead = t.apps.verify("ben", t.totp(ben, 1));
        Verification twoBehind = t.apps.verify("cara", t.totp(cara, -2));
        Verification twoAhead = t.apps.verify("dev", t.totp(dev, 2));

        // Then
        assertThat(behind.verified()).isTrue();
        assertThat(ahead.verified()).isTrue();
        assertThat(twoBehind.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(twoAhead.outcome()).isEqualTo(Outcome.WRONG_CODE);
    }

    @Test
    @DisplayName("A code is accepted once: the same code, or an older one still inside the window, is refused as used without counting a failure")
    void replayIsRefused() {
        // Given
        byte[] phone = t.enable("ana").secret();
        t.clock.advance(Duration.ofMinutes(1));
        String now = t.totp(phone, 0);
        String previous = t.totp(phone, -1);
        t.apps.verify("ana", now);

        // When
        Verification replay = t.apps.verify("ana", now);
        Verification older = t.apps.verify("ana", previous);
        Verification wrong = t.apps.verify("ana", t.wrongTotp(phone));

        // Then
        assertThat(replay.outcome()).isEqualTo(Outcome.USED);
        assertThat(replay.message()).isEqualTo("This code was already used. Wait for the next one.");
        assertThat(older.outcome()).isEqualTo(Outcome.USED);
        assertThat(wrong.attemptsLeft()).isEqualTo(4);
    }

    @Test
    @DisplayName("A phone whose clock slowly falls behind is followed one step per success until it is more than 11 steps behind; a phone with no history is held to one step")
    void driftIsLearned() {
        // Given
        byte[] phone = t.enable("ana").secret();
        byte[] fresh = t.enable("ben").secret();

        // When
        List<Verification> followed = new ArrayList<>();
        for (int behind = 1; behind <= 11; behind++) {
            t.clock.advance(Duration.ofMinutes(10));
            followed.add(t.apps.verify("ana", t.totp(phone, -behind)));
        }
        t.clock.advance(Duration.ofMinutes(10));
        Verification tooFar = t.apps.verify("ana", t.totp(phone, -12));
        Verification noHistory = t.apps.verify("ben", t.totp(fresh, -4));

        // Then
        assertThat(followed).allMatch(Verification::verified);
        assertThat(tooFar.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(noHistory.outcome()).isEqualTo(Outcome.WRONG_CODE);
        t.assertConsistent();
    }

    @Test
    @DisplayName("A phone that was ahead and is then corrected waits until its codes pass the last step used, because accepted steps never go back")
    void correctedPhoneWaits() {
        // Given
        byte[] phone = t.enable("ana").secret();
        t.clock.advance(Duration.ofMinutes(1));
        t.apps.verify("ana", t.totp(phone, 1));

        // When
        Verification corrected = t.apps.verify("ana", t.totp(phone, 0));
        t.clock.advance(PERIOD);
        Verification stillOld = t.apps.verify("ana", t.totp(phone, 0));
        t.clock.advance(PERIOD);
        Verification caughtUp = t.apps.verify("ana", t.totp(phone, 0));

        // Then
        assertThat(corrected.outcome()).isEqualTo(Outcome.USED);
        assertThat(stillOld.outcome()).isEqualTo(Outcome.USED);
        assertThat(caughtUp.verified()).isTrue();
    }

    @Test
    @DisplayName("Five wrong codes pause the account for a minute and the next five for two; during a pause even the right code is not checked")
    void lockoutEscalates() {
        // Given
        byte[] phone = t.enable("ana").secret();
        t.clock.advance(Duration.ofMinutes(1));

        // When
        List<Verification> first = fiveWrong(phone);
        Verification paused = t.apps.verify("ana", t.totp(phone, 0));
        t.clock.advance(Duration.ofMinutes(1));
        List<Verification> second = fiveWrong(phone);

        // Then
        assertThat(first).extracting(Verification::attemptsLeft).containsExactly(4, 3, 2, 1, 0);
        assertThat(first.get(4).message()).isEqualTo("That code is wrong. Too many wrong codes: try again in 1 min.");
        assertThat(paused.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(paused.message()).isEqualTo("Too many wrong codes. Try again in 1 min.");
        assertThat(second.get(4).message()).isEqualTo("That code is wrong. Too many wrong codes: try again in 2 min.");
    }

    @Test
    @DisplayName("After 100 wrong codes in a row the app stays locked however long one waits, until a recovery code is used, which clears it")
    void hundredWrongCodesBarTheApp() {
        // Given
        TestSystem.Enabled ana = t.enable("ana");
        Verification last = null;
        for (int i = 0; i < 100; i++) {
            t.clock.advance(Duration.ofHours(1));
            last = t.apps.verify("ana", t.wrongTotp(ana.secret()));
        }

        // When
        t.clock.advance(Duration.ofDays(7));
        Verification later = t.apps.verify("ana", t.totp(ana.secret(), 0));
        Verification recovery = t.apps.useRecoveryCode("ana", ana.recoveryCodes().get(0));
        Verification afterRecovery = t.apps.verify("ana", t.totp(ana.secret(), 0));

        // Then
        assertThat(last.message()).isEqualTo("That code is wrong. Too many wrong codes in a row. Use a recovery code"
                + " or contact support.");
        assertThat(later.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(later.message()).isEqualTo("Too many wrong codes in a row. Use a recovery code or contact support.");
        assertThat(recovery.verified()).isTrue();
        assertThat(afterRecovery.verified()).isTrue();
        t.assertConsistent();
    }

    @Test
    @DisplayName("While the app is paused after five wrong codes a recovery code still works and lifts the pause, because recovery codes are counted separately")
    void recoveryCodesWorkDuringAPause() {
        // Given
        TestSystem.Enabled ana = t.enable("ana");
        t.clock.advance(Duration.ofMinutes(1));
        fiveWrong(ana.secret());

        // When
        Verification paused = t.apps.verify("ana", t.totp(ana.secret(), 0));
        Verification recovery = t.apps.useRecoveryCode("ana", ana.recoveryCodes().get(0));
        Verification app = t.apps.verify("ana", t.totp(ana.secret(), 0));

        // Then
        assertThat(paused.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(recovery.verified()).isTrue();
        assertThat(app.verified()).isTrue();
    }

    @Test
    @DisplayName("A recovery code works once, typed in any case with or without its hyphen; regenerating needs a current code and replaces them all")
    void recoveryCodes() {
        // Given
        TestSystem.Enabled ana = t.enable("ana");
        String code = ana.recoveryCodes().get(0);

        // When
        Verification used = t.apps.useRecoveryCode("ana", code.toUpperCase().replace("-", " "));
        Verification again = t.apps.useRecoveryCode("ana", code);
        t.clock.advance(Duration.ofMinutes(1));
        List<String> fresh = t.apps.regenerateRecoveryCodes("ana", t.totp(ana.secret(), 0));

        // Then
        assertThat(used.message()).isEqualTo("Recovery code accepted. 9 left.");
        assertThat(again.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(fresh).hasSize(10).doesNotContainAnyElementsOf(ana.recoveryCodes());
        assertThat(t.apps.useRecoveryCode("ana", ana.recoveryCodes().get(1)).outcome()).isEqualTo(Outcome.WRONG_CODE);
        for (int i = 0; i < 7; i++) {
            assertThat(t.apps.useRecoveryCode("ana", fresh.get(i)).verified()).isTrue();
        }
        assertThat(t.apps.useRecoveryCode("ana", fresh.get(7)).message())
                .isEqualTo("Recovery code accepted. 2 left: make new ones soon.");
        assertThatThrownBy(() -> t.apps.useRecoveryCode("ana", "abc"))
                .hasMessage("A recovery code is 10 letters and digits, like abcde-fghij");
        assertThatThrownBy(() -> t.apps.regenerateRecoveryCodes("ana", t.wrongTotp(ana.secret())))
                .hasMessage("That code is wrong. 4 tries left.");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Turning two-step verification off needs a current code; afterwards no code or recovery code works and setup can start again")
    void disableNeedsACurrentCode() {
        // Given
        TestSystem.Enabled ana = t.enable("ana");
        t.clock.advance(Duration.ofMinutes(1));

        // When
        Throwable wrong = catchThrowable(() -> t.apps.disable("ana", t.wrongTotp(ana.secret())));
        t.apps.disable("ana", t.totp(ana.secret(), 0));

        // Then
        assertThat(wrong).hasMessage("That code is wrong. 4 tries left.");
        assertThatThrownBy(() -> t.apps.verify("ana", t.totp(ana.secret(), 1)))
                .hasMessage("Two-step verification is not on for this account");
        assertThatThrownBy(() -> t.apps.useRecoveryCode("ana", ana.recoveryCodes().get(0)))
                .hasMessage("Two-step verification is not on for this account");
        assertThat(t.apps.begin("ana", "ana@mail.example").secret()).isNotBlank();
        t.assertConsistent();
    }

    @Test
    @DisplayName("An authenticator set up with SHA-256 draws a 32-byte secret, says so in its URI, and checks codes with SHA-256")
    void sha256Authenticators() {
        // Given
        TestSystem s = new TestSystem(AuthenticatorSettings.defaults().withAlgorithm(HmacAlgorithm.SHA256));
        Enrollment setup = s.apps.begin("ana", "ana@mail.example");
        byte[] secret = s.secretOf(setup);

        // When
        List<String> recovery = s.apps.confirm("ana", Totp.at(secret, s.clock.instant(), PERIOD, 6, HmacAlgorithm.SHA256));

        // Then
        assertThat(secret).hasSize(32);
        assertThat(setup.uri()).contains("&algorithm=SHA256&");
        assertThat(recovery).hasSize(10);
    }

    private List<Verification> fiveWrong(byte[] phone) {
        List<Verification> results = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            results.add(t.apps.verify("ana", t.wrongTotp(phone)));
        }
        return results;
    }
}
