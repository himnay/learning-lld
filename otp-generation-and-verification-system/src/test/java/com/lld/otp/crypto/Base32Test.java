package com.lld.otp.crypto;

import com.lld.otp.OtpException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Base32Test {

    @Test
    @DisplayName("Base32 encodes the RFC 4648 test strings exactly, padded to whole 8-character blocks or unpadded, and decodes them back")
    void rfc4648Vectors() {
        // Given
        Map<String, String> vectors = new LinkedHashMap<>();
        vectors.put("", "");
        vectors.put("f", "MY======");
        vectors.put("fo", "MZXQ====");
        vectors.put("foo", "MZXW6===");
        vectors.put("foob", "MZXW6YQ=");
        vectors.put("fooba", "MZXW6YTB");
        vectors.put("foobar", "MZXW6YTBOI======");

        // When / Then
        vectors.forEach((plain, encoded) -> {
            byte[] bytes = plain.getBytes(StandardCharsets.US_ASCII);
            assertThat(Base32.encode(bytes, true)).as(plain).isEqualTo(encoded);
            assertThat(Base32.encode(bytes, false)).as(plain).isEqualTo(encoded.replace("=", ""));
            assertThat(Base32.decode(encoded)).as(plain).isEqualTo(bytes);
        });
    }

    @Test
    @DisplayName("Decoding forgives how people type a secret: lower case, spaces, hyphens and missing padding")
    void decodingForgivesHowPeopleType() {
        // Given
        byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

        // When
        byte[] typed = Base32.decode("gezd gnbv-gy3t qojq gezd gnbv gy3t qojq");

        // Then
        assertThat(Base32.encode(secret, false)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(typed).isEqualTo(secret);
    }

    @Test
    @DisplayName("A secret containing 0, 1, 8 or 9, the look-alikes Base32 leaves out, is refused with the character named")
    void lookAlikesAreRefused() {
        // When / Then
        assertThatThrownBy(() -> Base32.decode("GEZDGNBV0Y3TQOJQ"))
                .isInstanceOf(OtpException.class)
                .hasMessage("A secret uses only the letters A to Z and the digits 2 to 7, not \"0\"");
        assertThatThrownBy(() -> Base32.decode("GEZD1NBV")).hasMessageEndingWith("not \"1\"");
        assertThatThrownBy(() -> Base32.decode("GEZD8NBV")).hasMessageEndingWith("not \"8\"");
    }

    @Test
    @DisplayName("Any bytes survive encoding and decoding unchanged, whatever their length")
    void anyBytesRoundTrip() {
        // Given
        Random random = new Random(1);

        // When / Then
        for (int length = 0; length <= 70; length++) {
            byte[] bytes = new byte[length];
            random.nextBytes(bytes);
            assertThat(Base32.decode(Base32.encode(bytes, false))).as("length %d", length).isEqualTo(bytes);
            assertThat(Base32.decode(Base32.encode(bytes, true))).as("length %d padded", length).isEqualTo(bytes);
        }
    }
}
