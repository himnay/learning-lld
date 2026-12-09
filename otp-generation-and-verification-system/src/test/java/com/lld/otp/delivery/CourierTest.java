package com.lld.otp.delivery;

import com.lld.otp.auth.AuthenticatorSettings;
import com.lld.otp.code.ChallengeView;
import com.lld.otp.code.CodeSettings;
import com.lld.otp.code.Purpose;
import com.lld.otp.code.SendRequest;
import com.lld.otp.support.ManualExecutor;
import com.lld.otp.support.MutableClock;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.lld.otp.support.TestSystem.ANA_EMAIL;
import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CourierTest {

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("When the first gateway fails, the next takes the text, and the receipt names the gateway that sent it and why the first failed")
    void failsOverToTheNextGateway() {
        // Given
        t.smsPrimary.failWith(new DeliveryException("gateway timeout"));

        // When
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));

        // Then
        Receipt receipt = t.system.courier().receipts(view.id()).get(0);
        assertThat(receipt.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(receipt.provider()).isEqualTo("sms-backup");
        assertThat(receipt.failures()).containsExactly("sms-primary: gateway timeout");
        assertThat(t.lastDelivery().provider()).isEqualTo("sms-backup");
        t.assertConsistent();
    }

    @Test
    @DisplayName("A gateway throwing an unexpected error counts as failing, and the text still goes through the next one")
    void unexpectedErrorsFailOver() {
        // Given
        t.smsPrimary.failWith(new IllegalStateException("socket closed"));

        // When
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));

        // Then
        Receipt receipt = t.system.courier().receipts(view.id()).get(0);
        assertThat(receipt.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(receipt.failures()).containsExactly("sms-primary: socket closed");
    }

    @Test
    @DisplayName("After three failures in a row a gateway's circuit opens and later texts skip it without calling it")
    void circuitOpensAfterThreeFailures() {
        // Given
        t.smsPrimary.failWith(new DeliveryException("gateway timeout"));
        for (int i = 0; i < 3; i++) {
            t.codes.send(SendRequest.sms("+44 7700 90010" + i, Purpose.CONTACT, IP));
        }

        // When
        ChallengeView next = t.codes.send(SendRequest.sms("+44 7700 900109", Purpose.CONTACT, IP));

        // Then
        assertThat(t.system.courier().state("sms-primary")).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(t.smsPrimary.calls()).isEqualTo(3);
        assertThat(t.system.courier().receipts(next.id()).get(0).failures())
                .containsExactly("sms-primary: skipped while its circuit is open");
    }

    @Test
    @DisplayName("Thirty seconds after opening, one trial text goes to the failed gateway: failure opens the circuit again, success closes it")
    void halfOpenTrial() {
        // Given
        t.smsPrimary.failWith(new DeliveryException("gateway timeout"));
        for (int i = 0; i < 3; i++) {
            t.codes.send(SendRequest.sms("+44 7700 90010" + i, Purpose.CONTACT, IP));
        }
        t.clock.advance(Duration.ofSeconds(30));

        // When
        t.codes.send(SendRequest.sms("+44 7700 900111", Purpose.CONTACT, IP));
        CircuitBreaker.State afterFailedTrial = t.system.courier().state("sms-primary");
        t.clock.advance(Duration.ofSeconds(30));
        t.smsPrimary.recover();
        t.codes.send(SendRequest.sms("+44 7700 900112", Purpose.CONTACT, IP));

        // Then
        assertThat(afterFailedTrial).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(t.system.courier().state("sms-primary")).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(t.smsPrimary.calls()).isEqualTo(5);
        assertThat(t.lastDelivery().provider()).isEqualTo("sms-primary");
    }

    @Test
    @DisplayName("A trial call that never reports back is given up after another 30 s, so a breaker cannot stay half-open for ever")
    void hungTrialIsGivenUp() {
        // Given
        MutableClock clock = new MutableClock(TestSystem.START);
        CircuitBreaker breaker = new CircuitBreaker(clock, 1, Duration.ofSeconds(30));
        breaker.failure();
        clock.advance(Duration.ofSeconds(30));

        // When
        boolean trial = breaker.allow();
        boolean whileTrialRuns = breaker.allow();
        clock.advance(Duration.ofSeconds(30));
        boolean afterGivingUp = breaker.allow();

        // Then
        assertThat(trial).isTrue();
        assertThat(whileTrialRuns).isFalse();
        assertThat(afterGivingUp).isTrue();
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
    }

    @Test
    @DisplayName("When every gateway for texts is down, asking for a text is refused with a pointer to other methods before any limit is used, and email still works")
    void noGatewayNoText() {
        // Given
        t.smsPrimary.failWith(new DeliveryException("gateway timeout"));
        t.smsBackup.failWith(new DeliveryException("connection refused"));
        ChallengeView lost = t.codes.send(SendRequest.sms("+44 7700 900200", Purpose.CONTACT, IP));
        for (int i = 1; i < 3; i++) {
            t.codes.send(SendRequest.sms("+44 7700 90020" + i, Purpose.CONTACT, IP));
        }

        // When / Then
        assertThat(t.system.courier().receipts(lost.id()).get(0).status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(t.system.courier().receipts(lost.id()).get(0).failures())
                .containsExactly("sms-primary: gateway timeout", "sms-backup: connection refused");
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP)))
                    .hasMessage("We can't send texts right now. Use email or your authenticator app.");
        }
        assertThat(t.codes.send(SendRequest.email(ANA_EMAIL, Purpose.LOGIN, IP)).codesSent()).isEqualTo(1);
        t.clock.advance(Duration.ofSeconds(30));
        t.smsPrimary.recover();
        t.smsBackup.recover();
        for (int i = 0; i < 5; i++) {
            t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        }
        assertThat(t.lastDelivery().provider()).isEqualTo("sms-primary");
        t.assertConsistent();
    }

    @Test
    @DisplayName("Sending happens off the request: the response returns with the receipt queued, and the code never appears in a receipt or a logged message")
    void deliveryIsQueuedAndNeverLogsTheCode() {
        // Given
        ManualExecutor executor = new ManualExecutor();
        TestSystem queued = new TestSystem(CodeSettings.defaults(), AuthenticatorSettings.defaults(), executor);

        // When
        ChallengeView view = queued.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        Receipt before = queued.system.courier().receipts(view.id()).get(0);
        int ran = executor.runAll();
        Receipt after = queued.system.courier().receipts(view.id()).get(0);

        // Then
        String code = queued.lastDelivery().code();
        assertThat(before.status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(ran).isEqualTo(1);
        assertThat(after.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(after.toString()).doesNotContain(code);
        Message message = new Message("m1", view.id(), Channel.SMS, "+447700900123", code + " is your code");
        assertThat(message.toString()).isEqualTo("Message[m1 for challenge " + view.id() + " by SMS]");
        queued.assertConsistent();
    }
}
