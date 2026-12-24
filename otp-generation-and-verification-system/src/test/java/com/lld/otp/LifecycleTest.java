package com.lld.otp;

import com.lld.otp.Verification.Outcome;
import com.lld.otp.code.ChallengeView;
import com.lld.otp.code.Purpose;
import com.lld.otp.code.SendRequest;
import com.lld.otp.crypto.Base32;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LifecycleTest {

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("Sweeping after a challenge's 15 minutes forgets it with its receipts and idempotency key, so a retry with that key starts afresh")
    void sweepForgetsEndedChallenges() {
        // Given
        SendRequest request = SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP).withKey("req-1");
        ChallengeView first = t.codes.send(request);
        t.clock.advance(Duration.ofMinutes(14));
        int early = t.codes.sweep();

        // When
        t.clock.advance(Duration.ofMinutes(1));
        int swept = t.codes.sweep();

        // Then
        assertThat(early).isZero();
        assertThat(swept).isEqualTo(1);
        assertThat(t.codes.size()).isZero();
        assertThat(t.system.courier().receipts(first.id())).isEmpty();
        assertThat(t.codes.verify(first.id(), Purpose.LOGIN, "123456", IP).outcome()).isEqualTo(Outcome.EXPIRED);
        assertThat(t.codes.send(request).id()).isNotEqualTo(first.id());
        t.assertConsistent();
    }

    @Test
    @DisplayName("Setups never confirmed are forgotten by the sweep once expired, and confirming one afterwards says it expired")
    void sweepForgetsUnconfirmedSetups() {
        // Given
        byte[] phone = t.secretOf(t.apps.begin("ana", "ana@mail.example"));
        t.enable("ben");

        // When
        t.clock.advance(Duration.ofMinutes(10));
        int swept = t.apps.sweep();

        // Then
        assertThat(swept).isEqualTo(1);
        assertThatThrownBy(() -> t.apps.confirm("ana", t.totp(phone, 0))).hasMessage("This setup has expired. Start again.");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Rotating the vault key and rewrapping reseals every secret, including setups still waiting, and every factor keeps working")
    void rotationKeepsEveryFactorWorking() {
        // Given
        TestSystem.Enabled ana = t.enable("ana");
        byte[] pending = t.secretOf(t.apps.begin("ben", "ben@mail.example"));
        byte[] seed = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        t.apps.enrollHotp("cara", Base32.encode(seed, false), 0);

        // When
        t.system.vault().rotate("k2", new byte[32]);
        int rewrapped = t.apps.rewrapSecrets();
        t.system.vault().retire("k1");
        t.clock.advance(Duration.ofMinutes(1));

        // Then
        assertThat(rewrapped).isEqualTo(3);
        assertThat(t.apps.rewrapSecrets()).isZero();
        assertThat(t.apps.verify("ana", t.totp(ana.secret(), 0)).verified()).isTrue();
        assertThat(t.apps.confirm("ben", t.totp(pending, 0))).hasSize(10);
        assertThat(t.apps.verifyHotp("cara", "755224").verified()).isTrue();
        t.assertConsistent();
    }

    @Test
    @DisplayName("The invariant check reports a secret that no longer opens, such as after retiring a key before rewrapping")
    void checkCatchesSecretsThatNoLongerOpen() {
        // Given
        t.enable("ana");
        t.system.vault().rotate("k2", new byte[32]);

        // When
        t.system.vault().retire("k1");

        // Then
        assertThat(t.system.check()).containsExactly("@ana's secret does not open: The key k1 was retired");
    }
}
