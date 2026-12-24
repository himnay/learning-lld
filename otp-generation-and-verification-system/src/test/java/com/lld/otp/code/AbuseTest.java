package com.lld.otp.code;

import com.lld.otp.Verification;
import com.lld.otp.Verification.Outcome;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.BEN_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static com.lld.otp.support.TestSystem.STRANGER_PHONE;
import static com.lld.otp.support.TestSystem.otherThan;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AbuseTest {

    @Test
    @DisplayName("The sixth code to one number within an hour is refused with the wait, however the number is written, and the eleventh in a day waits for the day")
    void perNumberLimits() {
        // Given
        TestSystem t = new TestSystem();
        sendFive(t, "198.51.100.");

        // When / Then
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms("0044 7700 900 123", Purpose.LOGIN, "198.51.100.99")))
                .hasMessage("We've sent several codes to +44 ••••••••23. Try again in 60 min.");
        t.clock.advance(Duration.ofMinutes(20));
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, "198.51.100.99")))
                .hasMessage("We've sent several codes to +44 ••••••••23. Try again in 40 min.");
        t.clock.advance(Duration.ofMinutes(40));
        sendFive(t, "192.0.2.");
        t.clock.advance(Duration.ofHours(1));
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, "198.51.100.99")))
                .hasMessage("We've sent several codes to +44 ••••••••23. Try again in 22 h.");
        assertThat(t.deliveries()).hasSize(10);
    }

    @Test
    @DisplayName("A network that has used its hourly allowance is refused whichever addresses it asks for, and every address in an IPv6 /64 is that network")
    void perNetworkLimit() {
        // Given
        TestSystem t = new TestSystem(CodeSettings.defaults().withPerNetworkHour(3));
        for (int i = 1; i <= 3; i++) {
            t.codes.send(SendRequest.email("user" + i + "@mail.example", Purpose.CONTACT, "2001:db8:1:1::" + i));
        }

        // When / Then
        assertThatThrownBy(() -> t.codes.send(SendRequest.email("user4@mail.example", Purpose.CONTACT, "2001:db8:1:1:ffff::4")))
                .hasMessage("Too many code requests from this network. Try again in 60 min.");
        assertThat(t.codes.send(SendRequest.email("user4@mail.example", Purpose.CONTACT, "2001:db8:1:2::4")).codesSent())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Texts to one country calling code stop at the hourly budget, capping SMS pumping, while other countries and email still work")
    void countryBudget() {
        // Given
        TestSystem t = new TestSystem(CodeSettings.defaults().withTextsPerCountryHour(2));
        t.codes.send(SendRequest.sms("+882 16 0000 1001", Purpose.CONTACT, "192.0.2.1"));
        t.codes.send(SendRequest.sms("+882 16 0000 1002", Purpose.CONTACT, "192.0.2.2"));

        // When / Then
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms("+882 16 0000 1003", Purpose.CONTACT, "192.0.2.3")))
                .hasMessage("We can't send texts to +882 numbers right now. Use email or your authenticator app.");
        assertThat(t.codes.send(SendRequest.sms("+44 7700 900777", Purpose.CONTACT, "192.0.2.3")).codesSent()).isEqualTo(1);
        assertThat(t.codes.send(SendRequest.email("x@mail.example", Purpose.CONTACT, "192.0.2.3")).codesSent()).isEqualTo(1);
        assertThat(t.deliveries()).hasSize(4);
    }

    @Test
    @DisplayName("A send refused by a later limit gives back the slots earlier limits granted, so refusals never use up a number's allowance")
    void refusalsGiveBackEarlierSlots() {
        // Given
        TestSystem t = new TestSystem(CodeSettings.defaults().withPerNetworkHour(1));
        t.codes.send(SendRequest.email("x@mail.example", Purpose.CONTACT, IP));
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP)))
                    .hasMessageStartingWith("Too many code requests from this network");
        }

        // When
        sendFive(t, "198.51.100.");

        // Then
        assertThat(t.deliveries()).hasSize(6);
    }

    @Test
    @DisplayName("Ten wrong codes in a row, across challenges, lock the number for 15 minutes and the next ten for 30, with no texts and no checks meanwhile")
    void numberLockEscalates() {
        // Given
        TestSystem t = new TestSystem();
        ChallengeView reset = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.PASSWORD_RESET, IP));
        String resetCode = t.lastDelivery().code();
        failTenTimes(t);

        // When
        Verification check = t.codes.verify(reset.id(), Purpose.PASSWORD_RESET, resetCode, IP);

        // Then
        assertThat(check.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(check.message()).isEqualTo("Too many wrong codes for +44 ••••••••23. Try again in 15 min.");
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP)))
                .hasMessage("Too many wrong codes for +44 ••••••••23. Try again in 15 min.");
        t.clock.advance(Duration.ofMinutes(15));
        failTenTimes(t);
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP)))
                .hasMessage("Too many wrong codes for +44 ••••••••23. Try again in 30 min.");
        t.assertConsistent();
    }

    @Test
    @DisplayName("A network with too many wrong codes in an hour is refused whichever challenge it tries, and probing unknown challenge ids counts too")
    void networkFailureLimit() {
        // Given
        TestSystem t = new TestSystem(CodeSettings.defaults().withNetworkFailuresHour(3));
        ChallengeView ana = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String anaCode = t.lastDelivery().code();
        ChallengeView ben = t.codes.send(SendRequest.sms(BEN_PHONE, Purpose.LOGIN, IP));
        String benCode = t.lastDelivery().code();
        String attacker = "198.51.100.66";
        t.codes.verify(ana.id(), Purpose.LOGIN, otherThan(anaCode), attacker);
        t.codes.verify(ben.id(), Purpose.LOGIN, otherThan(benCode), attacker);
        t.codes.verify("made-up-challenge", Purpose.LOGIN, "123456", attacker);

        // When
        Verification refused = t.codes.verify(ana.id(), Purpose.LOGIN, anaCode, attacker);
        Verification owner = t.codes.verify(ana.id(), Purpose.LOGIN, anaCode, IP);

        // Then
        assertThat(refused.outcome()).isEqualTo(Outcome.LOCKED);
        assertThat(refused.message()).isEqualTo("Too many wrong codes from this network. Try again in 60 min.");
        assertThat(owner.verified()).isTrue();
    }

    @Test
    @DisplayName("A password reset for an address with no account looks the same, sends nothing, answers every code as wrong, and uses the same limits")
    void decoysForUnknownAddresses() {
        // Given
        TestSystem t = new TestSystem();

        // When
        ChallengeView real = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.PASSWORD_RESET, IP));
        ChallengeView decoy = t.codes.send(SendRequest.sms(STRANGER_PHONE, Purpose.PASSWORD_RESET, IP));

        // Then
        assertThat(t.deliveries()).hasSize(1);
        assertThat(decoy.sentTo()).isEqualTo("+44 ••••••••99");
        assertThat(decoy.expiresAt()).isEqualTo(real.expiresAt());
        assertThat(decoy.resendAt()).isEqualTo(real.resendAt());
        assertThat(decoy.codesSent()).isEqualTo(real.codesSent());
        assertThat(t.codes.verify(decoy.id(), Purpose.PASSWORD_RESET, "123456", IP))
                .isEqualTo(Verification.wrong(4, "That code is wrong. 4 tries left."));
        for (int i = 0; i < 4; i++) {
            t.codes.send(SendRequest.sms(STRANGER_PHONE, Purpose.PASSWORD_RESET, "198.51.100." + i));
        }
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(STRANGER_PHONE, Purpose.PASSWORD_RESET, IP)))
                .hasMessage("We've sent several codes to +44 ••••••••99. Try again in 60 min.");
        assertThat(t.deliveries()).hasSize(1);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Codes confirming a new address are sent and work whether or not the address belongs to an account")
    void contactCodesAreAlwaysReal() {
        // Given
        TestSystem t = new TestSystem();

        // When
        ChallengeView view = t.codes.send(SendRequest.sms(STRANGER_PHONE, Purpose.CONTACT, IP));

        // Then
        assertThat(t.codes.verify(view.id(), Purpose.CONTACT, t.lastDelivery().code(), IP).verified()).isTrue();
    }

    private static void sendFive(TestSystem t, String network) {
        for (int i = 0; i < 5; i++) {
            t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, network + i));
        }
    }

    /** Two sign-in challenges, five wrong codes each. */
    private static void failTenTimes(TestSystem t) {
        for (int round = 0; round < 2; round++) {
            ChallengeView challenge = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
            String code = t.lastDelivery().code();
            for (int i = 0; i < 5; i++) {
                t.codes.verify(challenge.id(), Purpose.LOGIN, otherThan(code), IP);
            }
        }
    }
}
