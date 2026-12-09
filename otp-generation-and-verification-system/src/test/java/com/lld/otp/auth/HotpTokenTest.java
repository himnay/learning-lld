package com.lld.otp.auth;

import com.lld.otp.Verification;
import com.lld.otp.Verification.Outcome;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.HmacAlgorithm;
import com.lld.otp.crypto.Hotp;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HotpTokenTest {

    private static final byte[] SEED = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("A token pressed a few times unseen is accepted, and the server's counter moves past the code used, so it and older codes stop working")
    void lookAheadAcceptsUnseenPresses() {
        // Given
        t.apps.enrollHotp("cara", Base32.encode(SEED, false), 0);

        // When
        Verification ahead = t.apps.verifyHotp("cara", press(3));
        Verification replay = t.apps.verifyHotp("cara", press(3));
        Verification skipped = t.apps.verifyHotp("cara", press(1));
        Verification next = t.apps.verifyHotp("cara", press(4));

        // Then
        assertThat(press(3)).isEqualTo("969429");
        assertThat(ahead.verified()).isTrue();
        assertThat(replay.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(skipped.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(next.verified()).isTrue();
        t.assertConsistent();
    }

    @Test
    @DisplayName("A token pressed ten or more times unseen is past the look-ahead and refused until two consecutive codes resynchronise it")
    void resyncWithTwoCodes() {
        // Given
        t.apps.enrollHotp("cara", Base32.encode(SEED, false), 0);

        // When
        Verification far = t.apps.verifyHotp("cara", press(10));
        Verification resynced = t.apps.resyncHotp("cara", press(50), press(51));
        Verification next = t.apps.verifyHotp("cara", press(52));
        Verification old = t.apps.verifyHotp("cara", press(51));

        // Then
        assertThat(far.outcome()).isEqualTo(Outcome.WRONG_CODE);
        assertThat(resynced.message()).isEqualTo("Token resynchronised.");
        assertThat(next.verified()).isTrue();
        assertThat(old.outcome()).isEqualTo(Outcome.WRONG_CODE);
    }

    @Test
    @DisplayName("Two codes that are not consecutive, or lie beyond the resync window of 100 presses, do not resynchronise a token")
    void resyncNeedsConsecutiveCodesNearby() {
        // Given
        t.apps.enrollHotp("cara", Base32.encode(SEED, false), 0);

        // When
        Verification gap = t.apps.resyncHotp("cara", press(50), press(52));
        Verification tooFar = t.apps.resyncHotp("cara", press(150), press(151));

        // Then
        assertThat(gap.message()).isEqualTo("That code is wrong. 4 tries left.");
        assertThat(tooFar.message()).isEqualTo("That code is wrong. 3 tries left.");
    }

    @Test
    @DisplayName("A token seed shorter than 128 bits is refused, and checking a token for an account without one says so")
    void tokenSeedsAreChecked() {
        // When / Then
        assertThatThrownBy(() -> t.apps.enrollHotp("cara", Base32.encode(new byte[10], false), 0))
                .hasMessage("A token seed is at least 128 bits");
        assertThatThrownBy(() -> t.apps.verifyHotp("dev", "123456"))
                .hasMessage("No security key is registered for this account");
    }

    private static String press(long counter) {
        return Hotp.generate(SEED, counter, 6, HmacAlgorithm.SHA1);
    }
}
