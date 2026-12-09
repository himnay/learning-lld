package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.Verification;
import com.lld.otp.Verification.Outcome;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static com.lld.otp.support.TestSystem.START;
import static com.lld.otp.support.TestSystem.otherThan;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VerifyTest {

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("The right code verifies once, typed with a space or not; the same code again is refused as already used")
    void rightCodeVerifiesOnce() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String code = t.lastDelivery().code();

        // When
        Verification first = t.codes.verify(view.id(), code.substring(0, 3) + " " + code.substring(3), IP);
        Verification again = t.codes.verify(view.id(), code, IP);

        // Then
        assertThat(first).isEqualTo(Verification.verified("Code accepted."));
        assertThat(again.outcome()).isEqualTo(Outcome.USED);
        assertThat(again.message()).isEqualTo("This code was already used.");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Each wrong code says how many tries are left, and the fifth ends the challenge, so even the right code is refused afterwards")
    void wrongCodesCountDown() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String code = t.lastDelivery().code();

        // When
        List<Verification> wrong = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            wrong.add(t.codes.verify(view.id(), otherThan(code), IP));
        }
        Verification right = t.codes.verify(view.id(), code, IP);

        // Then
        assertThat(wrong).extracting(Verification::attemptsLeft).containsExactly(4, 3, 2, 1, 0);
        assertThat(wrong.get(0).message()).isEqualTo("That code is wrong. 4 tries left.");
        assertThat(wrong.get(3).message()).isEqualTo("That code is wrong. 1 try left.");
        assertThat(wrong.get(4).outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(wrong.get(4).message()).isEqualTo("That code is wrong, and that was the last try. Ask for a new code.");
        assertThat(right.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(right.message()).isEqualTo("Too many wrong codes. Ask for a new one.");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Malformed input such as '12a456', five digits or nothing is refused before a try is counted")
    void malformedInputIsNotATry() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String code = t.lastDelivery().code();

        // When / Then
        for (String typo : List.of("12a456", "12345", "")) {
            assertThatThrownBy(() -> t.codes.verify(view.id(), typo, IP)).as(typo).isInstanceOf(OtpException.class);
        }
        assertThat(t.codes.verify(view.id(), otherThan(code), IP).attemptsLeft()).isEqualTo(4);
    }

    @Test
    @DisplayName("A code stops working at its expiry, and an unknown challenge id reads exactly like an expired one")
    void codesExpire() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String code = t.lastDelivery().code();

        // When
        t.clock.advance(Duration.ofMinutes(5));
        Verification late = t.codes.verify(view.id(), code, IP);
        Verification unknown = t.codes.verify("no-such-challenge", code, IP);

        // Then
        assertThat(late.outcome()).isEqualTo(Outcome.EXPIRED);
        assertThat(late.message()).isEqualTo("This code has expired. Ask for a new one.");
        assertThat(unknown).isEqualTo(late);
        t.assertConsistent();
    }

    @Test
    @DisplayName("A code works only for its own challenge: a sign-in code cannot confirm a password reset sent to the same number")
    void codesAreBoundToTheirChallengeAndPurpose() {
        // Given
        ChallengeView login = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String loginCode = t.lastDelivery().code();
        ChallengeView reset = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.PASSWORD_RESET, IP));
        String resetCode = t.lastDelivery().code();

        // When
        Verification crossed = t.codes.verify(reset.id(), loginCode, IP);

        // Then
        assertThat(loginCode).isNotEqualTo(resetCode);
        assertThat(crossed.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(t.codes.verify(login.id(), loginCode, IP).verified()).isTrue();
        assertThat(t.codes.verify(reset.id(), resetCode, IP).verified()).isTrue();
    }

    @Test
    @DisplayName("A payment code verifies only with the payment it was sent for: a changed amount or payee, or none, reads as a wrong code")
    void paymentCodesAreBoundToThePayment() {
        // Given
        String shown = "120.00 EUR to Lake Bakery";
        ChallengeView payment = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.TRANSACTION, IP).withContext(shown));
        String code = t.lastDelivery().code();

        // When
        Verification amount = t.codes.verify(payment.id(), code, "1200.00 EUR to Lake Bakery", IP);
        Verification payee = t.codes.verify(payment.id(), code, "120.00 EUR to account 9911", IP);
        Verification none = t.codes.verify(payment.id(), code, IP);
        Verification right = t.codes.verify(payment.id(), code, "120.00 EUR  to Lake Bakery", IP);

        // Then
        assertThat(List.of(amount, payee, none)).extracting(Verification::outcome).containsOnly(Outcome.WRONG_CODE);
        assertThat(right.verified()).isTrue();
    }

    @Test
    @DisplayName("After a resend the earlier code still works, because texts can arrive out of order, and wrong codes before the resend still count")
    void resendKeepsEarlierCodesWorking() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String first = t.lastDelivery().code();
        t.codes.verify(view.id(), otherThan(first), IP);
        t.clock.advance(Duration.ofSeconds(30));
        t.codes.resend(view.id(), IP);
        String second = t.lastDelivery().code();

        // When
        Verification wrong = t.codes.verify(view.id(), otherThan(first, second), IP);
        Verification firstCode = t.codes.verify(view.id(), first, IP);

        // Then
        assertThat(second).isNotEqualTo(first);
        assertThat(wrong.attemptsLeft()).isEqualTo(3);
        assertThat(firstCode.verified()).isTrue();
        t.assertConsistent();
    }

    @Test
    @DisplayName("Resends wait 30 s, then 60 s, and stop after the third code; a refusal says how long is left")
    void resendWaitDoubles() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));

        // When / Then
        assertThatThrownBy(() -> t.codes.resend(view.id(), IP)).hasMessage("You can ask for another code in 30 s");
        t.clock.advance(Duration.ofSeconds(30));
        ChallengeView second = t.codes.resend(view.id(), IP);
        assertThat(second.resendAt()).isEqualTo(t.clock.instant().plusSeconds(60));
        t.clock.advance(Duration.ofSeconds(59));
        assertThatThrownBy(() -> t.codes.resend(view.id(), IP)).hasMessage("You can ask for another code in 1 s");
        t.clock.advance(Duration.ofSeconds(1));
        ChallengeView third = t.codes.resend(view.id(), IP);
        assertThat(third.codesSent()).isEqualTo(3);
        assertThat(third.resendAt()).isNull();
        assertThatThrownBy(() -> t.codes.resend(view.id(), IP))
                .hasMessage("We can't send more codes for this request. Start again.");
        assertThat(t.deliveries()).hasSize(3);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Asking again for the same purpose replaces the earlier challenge: its codes stop working and it cannot be resent")
    void newChallengeSupersedesTheOld() {
        // Given
        ChallengeView old = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String oldCode = t.lastDelivery().code();

        // When
        ChallengeView fresh = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String freshCode = t.lastDelivery().code();

        // Then
        assertThat(t.codes.verify(old.id(), oldCode, IP).outcome()).isEqualTo(Outcome.EXPIRED);
        t.clock.advance(Duration.ofSeconds(30));
        assertThatThrownBy(() -> t.codes.resend(old.id(), IP)).hasMessage("This code request has expired. Start again.");
        assertThat(t.codes.verify(fresh.id(), freshCode, IP).verified()).isTrue();
    }

    @Test
    @DisplayName("A challenge ends 15 minutes after it starts whatever resends happen, and no code outlives it")
    void challengeLifetimeCapsCodes() {
        // Given
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        t.clock.advance(Duration.ofMinutes(6));
        t.codes.resend(view.id(), IP);
        t.clock.advance(Duration.ofMinutes(6));

        // When
        ChallengeView last = t.codes.resend(view.id(), IP);
        String code = t.lastDelivery().code();
        t.clock.advance(Duration.ofMinutes(3));

        // Then
        assertThat(last.expiresAt()).isEqualTo(START.plus(Duration.ofMinutes(15)));
        assertThat(t.codes.verify(view.id(), code, IP).outcome()).isEqualTo(Outcome.EXPIRED);
    }
}
