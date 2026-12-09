package com.lld.otp.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TotpTest {

    private static final Duration PERIOD = Duration.ofSeconds(30);
    private static final long[] TIMES = {59L, 1_111_111_109L, 1_111_111_111L, 1_234_567_890L, 2_000_000_000L,
            20_000_000_000L};

    @Test
    @DisplayName("All six RFC 6238 test times give the RFC's 8-digit codes with HMAC-SHA1 and its 20-byte seed")
    void sha1Vectors() {
        // When
        List<String> codes = codesAt(seed(20), HmacAlgorithm.SHA1);

        // Then
        assertThat(codes).containsExactly("94287082", "07081804", "14050471", "89005924", "69279037", "65353130");
    }

    @Test
    @DisplayName("All six RFC 6238 test times give the RFC's codes with HMAC-SHA256 and its 32-byte seed")
    void sha256Vectors() {
        // When
        List<String> codes = codesAt(seed(32), HmacAlgorithm.SHA256);

        // Then
        assertThat(codes).containsExactly("46119246", "68084774", "67062674", "91819424", "90698825", "77737706");
    }

    @Test
    @DisplayName("All six RFC 6238 test times give the RFC's codes with HMAC-SHA512 and its 64-byte seed")
    void sha512Vectors() {
        // When
        List<String> codes = codesAt(seed(64), HmacAlgorithm.SHA512);

        // Then
        assertThat(codes).containsExactly("90693936", "25091201", "99943326", "93441116", "38618901", "47863826");
    }

    @Test
    @DisplayName("The time step counts whole 30-second periods since 1970, and keeps counting past 2038 because time is held in 64 bits")
    void stepIsWholePeriodsSinceTheEpoch() {
        // Given
        Instant y2038 = Instant.ofEpochSecond(1L << 31);

        // When / Then
        assertThat(Totp.step(Instant.ofEpochSecond(0), PERIOD)).isZero();
        assertThat(Totp.step(Instant.ofEpochSecond(29), PERIOD)).isZero();
        assertThat(Totp.step(Instant.ofEpochSecond(59), PERIOD)).isEqualTo(1);
        assertThat(Totp.step(Instant.ofEpochSecond(1_111_111_109L), PERIOD)).isEqualTo(0x23523ECL);
        assertThat(Totp.step(Instant.ofEpochSecond(20_000_000_000L), PERIOD)).isEqualTo(0x27BC86AAL);
        assertThat(y2038).isEqualTo(Instant.parse("2038-01-19T03:14:08Z"));
        assertThat(Totp.step(y2038, PERIOD)).isEqualTo(71_582_788L);
    }

    private static List<String> codesAt(byte[] seed, HmacAlgorithm algorithm) {
        List<String> codes = new ArrayList<>();
        for (long time : TIMES) {
            codes.add(Totp.at(seed, Instant.ofEpochSecond(time), PERIOD, 8, algorithm));
        }
        return codes;
    }

    /** The RFC's seeds: "1234567890" repeated to the length of each hash. */
    private static byte[] seed(int length) {
        return "1234567890".repeat(7).substring(0, length).getBytes(StandardCharsets.US_ASCII);
    }
}
