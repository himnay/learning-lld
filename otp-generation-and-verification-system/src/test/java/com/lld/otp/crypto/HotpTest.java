package com.lld.otp.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HotpTest {

    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("The ten RFC 4226 test values come out for counters 0 to 9 with the RFC's 20-byte secret")
    void rfc4226Vectors() {
        // When
        List<String> codes = new ArrayList<>();
        for (int counter = 0; counter < 10; counter++) {
            codes.add(Hotp.generate(SECRET, counter, 6, HmacAlgorithm.SHA1));
        }

        // Then
        assertThat(codes).containsExactly("755224", "287082", "359152", "969429", "338314", "254676", "287922",
                "162583", "399871", "520489");
    }

    @Test
    @DisplayName("Dynamic truncation takes four bytes at the offset named by the last byte's low four bits, as the RFC's worked examples show")
    void truncationMatchesTheRfcWorkedExamples() {
        // Given
        byte[] counter0 = HmacAlgorithm.SHA1.mac(SECRET, new byte[8]);
        byte[] counter1 = HmacAlgorithm.SHA1.mac(SECRET, new byte[] {0, 0, 0, 0, 0, 0, 0, 1});

        // When
        int first = Hotp.truncate(counter0);
        int second = Hotp.truncate(counter1);

        // Then
        assertThat(HexFormat.of().formatHex(counter0)).isEqualTo("cc93cf18508d94934c64b65d8ba7667fb7cde4b0");
        assertThat(HexFormat.of().formatHex(counter1)).isEqualTo("75a48a19d4cbe100644e8ac1397eea747a2d33ab");
        assertThat(first).isEqualTo(0x4c93cf18).isEqualTo(1_284_755_224);
        assertThat(second).isEqualTo(0x41397eea).isEqualTo(1_094_287_082);
    }

    @Test
    @DisplayName("The top bit of the truncated number is cleared, so a hash full of 0xff bytes still gives a non-negative number")
    void truncationClearsTheTopBit() {
        // Given
        byte[] mac = new byte[20];
        Arrays.fill(mac, (byte) 0xff);
        mac[19] = 0x00;

        // When
        int value = Hotp.truncate(mac);

        // Then
        assertThat(value).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    @DisplayName("A code that starts with zero keeps its zero, because codes are strings of digits, not numbers")
    void leadingZerosAreKept() {
        // When
        String code = Totp.at(SECRET, Instant.ofEpochSecond(1_111_111_109L), Duration.ofSeconds(30), 8, HmacAlgorithm.SHA1);

        // Then
        assertThat(code).isEqualTo("07081804");
        assertThat(CodeFormat.pad(42, 6)).isEqualTo("000042");
    }

    @Test
    @DisplayName("Codes are 6 to 8 digits: 8 keeps two more digits of the same number, 5 and 9 are refused")
    void lengthsOutsideSixToEightAreRefused() {
        // When / Then
        assertThat(Hotp.generate(SECRET, 0, 8, HmacAlgorithm.SHA1)).isEqualTo("84755224");
        assertThatThrownBy(() -> Hotp.generate(SECRET, 0, 5, HmacAlgorithm.SHA1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A code is 6 to 8 digits, not 5");
        assertThatThrownBy(() -> Hotp.generate(SECRET, 0, 9, HmacAlgorithm.SHA1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A code is 6 to 8 digits, not 9");
    }
}
