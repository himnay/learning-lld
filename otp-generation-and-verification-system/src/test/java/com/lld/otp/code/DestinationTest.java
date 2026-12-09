package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.delivery.Channel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DestinationTest {

    @Test
    @DisplayName("A phone number written with spaces, brackets, dots or a 00 prefix is one number, masked to its country code and last two digits")
    void phoneNumbersAreNormalised() {
        // When
        Destination plain = Destination.parse(Channel.SMS, "+44 7700 900123");
        Destination international = Destination.parse(Channel.SMS, "0044-7700-900123");
        Destination dotted = Destination.parse(Channel.SMS, "+44 (7700) 900.123");

        // Then
        assertThat(plain.address()).isEqualTo("+447700900123");
        assertThat(international.limitKey()).isEqualTo(plain.limitKey()).isEqualTo("SMS:+447700900123");
        assertThat(dotted.address()).isEqualTo(plain.address());
        assertThat(plain.masked()).isEqualTo("+44 ••••••••23");
        assertThat(plain.callingCode()).isEqualTo("44");
    }

    @Test
    @DisplayName("A number without its country code, too short, too long, with letters or starting +0 is refused with an example of the right form")
    void badPhoneNumbersAreRefused() {
        // When / Then
        for (String bad : List.of("07700 900123", "+44 77", "+44 7700 900123 4567 8", "+44 7700 9OO123", "+0 1234 5678")) {
            assertThatThrownBy(() -> Destination.parse(Channel.SMS, bad))
                    .as(bad)
                    .isInstanceOf(OtpException.class)
                    .hasMessage("A phone number needs its country code, like +44 7700 900123");
        }
        assertThatThrownBy(() -> Destination.parse(Channel.SMS, " ")).hasMessage("Enter a phone number");
    }

    @Test
    @DisplayName("Email addresses are trimmed, lower-cased and masked; ones without a dotted domain, with two @ or with spaces are refused")
    void emailAddresses() {
        // When
        Destination email = Destination.parse(Channel.EMAIL, "  Ana@Mail.Example ");

        // Then
        assertThat(email.address()).isEqualTo("ana@mail.example");
        assertThat(email.masked()).isEqualTo("a••@mail.example");
        assertThat(email.callingCode()).isNull();
        for (String bad : List.of("ana", "ana@", "@mail.example", "ana@mail", "ana@@mail.example", "ana@.example",
                "ana@mail.example.", "a na@mail.example")) {
            assertThatThrownBy(() -> Destination.parse(Channel.EMAIL, bad))
                    .as(bad)
                    .hasMessage("That doesn't look like an email address");
        }
    }

    @Test
    @DisplayName("Country calling codes are read prefix-free: +1 and +7 are one digit, +44 two, +353 and +882 three")
    void callingCodesArePrefixFree() {
        // When / Then
        assertThat(CallingCodes.of("12025550101")).isEqualTo("1");
        assertThat(CallingCodes.of("79161234567")).isEqualTo("7");
        assertThat(CallingCodes.of("447700900123")).isEqualTo("44");
        assertThat(CallingCodes.of("353851234567")).isEqualTo("353");
        assertThat(CallingCodes.of("882160000100")).isEqualTo("882");
        assertThat(Destination.parse(Channel.SMS, "+353 85 123 4567").masked()).isEqualTo("+353 •••••••67");
    }

    @Test
    @DisplayName("Limits count networks: an IPv4 address is its own, IPv6 addresses in one /64 are one, an IPv4-mapped address is its IPv4 address")
    void networks() {
        // When / Then
        assertThat(Networks.of("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(Networks.of("2001:db8:1:1::a")).isEqualTo("2001:db8:1:1::/64");
        assertThat(Networks.of("2001:0DB8:0001:0001:ffff:0:0:1")).isEqualTo("2001:db8:1:1::/64");
        assertThat(Networks.of("2001:db8:1:2::a")).isEqualTo("2001:db8:1:2::/64");
        assertThat(Networks.of("::ffff:192.0.2.1")).isEqualTo("192.0.2.1");
        assertThat(Networks.of("fe80::1%eth0")).isEqualTo("fe80:0:0:0::/64");
        assertThat(Networks.of("::1")).isEqualTo("0:0:0:0::/64");
    }
}
