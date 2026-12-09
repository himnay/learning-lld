package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.support.RecordingProvider.Delivery;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.lld.otp.support.TestSystem.ANA_EMAIL;
import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.BEN_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static com.lld.otp.support.TestSystem.START;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SendTest {

    private final TestSystem t = new TestSystem();

    @Test
    @DisplayName("A sign-in code goes out as one text naming its purpose and expiry and ending with the origin-bound line, while the response shows only the masked number")
    void sendingATextCode() {
        // When
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));

        // Then
        assertThat(t.deliveries()).hasSize(1);
        Delivery text = t.lastDelivery();
        String code = text.code();
        assertThat(code).matches("[0-9]{6}");
        assertThat(text.to()).isEqualTo("+447700900123");
        assertThat(text.text()).isEqualTo(code + " is your Example App code to sign in. It expires in 5 minutes."
                + " Never share it with anyone.\n\n@app.example #" + code);
        assertThat(view.sentTo()).isEqualTo("+44 ••••••••23");
        assertThat(view.expiresAt()).isEqualTo(START.plus(Duration.ofMinutes(5)));
        assertThat(view.resendAt()).isEqualTo(START.plusSeconds(30));
        assertThat(view.codesSent()).isEqualTo(1);
        assertThat(view.id()).matches("[a-z2-7]{26}");
        assertThat(view.toString()).doesNotContain(code);
        t.assertConsistent();
    }

    @Test
    @DisplayName("An email code says the reader may ignore it and carries no origin-bound line, and a contact code names what it confirms")
    void emailWording() {
        // When
        t.codes.send(SendRequest.email(ANA_EMAIL, Purpose.PASSWORD_RESET, IP));
        Delivery reset = t.lastDelivery();
        t.codes.send(SendRequest.email("new@mail.example", Purpose.CONTACT, IP));
        Delivery contact = t.lastDelivery();

        // Then
        assertThat(reset.text()).isEqualTo(reset.code() + " is your Example App code to reset your password."
                + " It expires in 5 minutes. Never share it with anyone.\n\n"
                + "If you didn't ask for this code, you can ignore this email.");
        assertThat(reset.text()).doesNotContain("@app.example");
        assertThat(contact.text()).startsWith(contact.code()
                + " is your Example App code to confirm this address. It expires in 5 minutes.");
    }

    @Test
    @DisplayName("A payment code needs the payment details and names them in the text, with runs of spaces in them closed up")
    void paymentCodesNameThePayment() {
        // When / Then
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.TRANSACTION, IP)))
                .isInstanceOf(OtpException.class)
                .hasMessage("A payment code needs the payment details");
        t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.TRANSACTION, IP).withContext("  120.00 EUR   to Lake Bakery "));
        assertThat(t.lastDelivery().text()).contains("code to confirm paying 120.00 EUR to Lake Bakery."
                + " Only use it if you are making this payment.");
    }

    @Test
    @DisplayName("A retry with the same idempotency key returns the same challenge without another text; the key reused for another purpose is refused, and for another number it is unrelated")
    void idempotentRetries() {
        // Given
        SendRequest request = SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP).withKey("req-1");
        ChallengeView first = t.codes.send(request);

        // When
        ChallengeView retry = t.codes.send(request);
        ChallengeView otherNumber = t.codes.send(SendRequest.sms(BEN_PHONE, Purpose.LOGIN, IP).withKey("req-1"));

        // Then
        assertThat(retry).isEqualTo(first);
        assertThat(otherNumber.id()).isNotEqualTo(first.id());
        assertThat(t.deliveries()).hasSize(2);
        assertThatThrownBy(() -> t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.PASSWORD_RESET, IP).withKey("req-1")))
                .isInstanceOf(OtpException.class)
                .hasMessage("The key req-1 was already used for a different request");
        t.assertConsistent();
    }

    @Test
    @DisplayName("An idempotency key is remembered for ten minutes; after that the same key starts a new challenge")
    void idempotencyKeysExpire() {
        // Given
        SendRequest request = SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP).withKey("req-1");
        ChallengeView first = t.codes.send(request);

        // When
        t.clock.advance(Duration.ofMinutes(10));
        ChallengeView later = t.codes.send(request);

        // Then
        assertThat(later.id()).isNotEqualTo(first.id());
        assertThat(t.deliveries()).hasSize(2);
    }

    @Test
    @DisplayName("A request without the client's network address, with a blank idempotency key, or without an address is refused")
    void malformedRequestsAreRefused() {
        // When / Then
        assertThatThrownBy(() -> SendRequest.sms(ANA_PHONE, Purpose.LOGIN, " "))
                .hasMessage("A request needs the client's network address");
        assertThatThrownBy(() -> SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP).withKey(" "))
                .hasMessage("An idempotency key cannot be blank");
        assertThatThrownBy(() -> t.codes.send(SendRequest.email(null, Purpose.LOGIN, IP)))
                .hasMessage("Enter an email address");
        assertThat(t.deliveries()).isEmpty();
    }
}
