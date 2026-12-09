package com.lld.otp;

import com.lld.otp.crypto.CodeFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FormatTest {

    @Test
    @DisplayName("Typed codes are read as people type them: spaces, hyphens, a no-break space, full-width and Arabic-Indic digits all give 123456")
    void typedCodesAreNormalised() {
        // When / Then
        assertThat(CodeFormat.digits("123456", 6)).isEqualTo("123456");
        assertThat(CodeFormat.digits(" 123 456 ", 6)).isEqualTo("123456");
        assertThat(CodeFormat.digits("123-456", 6)).isEqualTo("123456");
        assertThat(CodeFormat.digits("123 456", 6)).isEqualTo("123456");
        assertThat(CodeFormat.digits("１２３４５６", 6)).isEqualTo("123456");
        assertThat(CodeFormat.digits("١٢٣٤٥٦", 6)).isEqualTo("123456");
    }

    @Test
    @DisplayName("Letters, the wrong length, or nothing at all are refused with a message saying what a code looks like")
    void malformedCodesAreRefused() {
        // When / Then
        assertThatThrownBy(() -> CodeFormat.digits("12a456", 6))
                .isInstanceOf(OtpException.class)
                .hasMessage("A code is 6 digits");
        assertThatThrownBy(() -> CodeFormat.digits("12345", 6)).hasMessage("A code is 6 digits");
        assertThatThrownBy(() -> CodeFormat.digits("1234567", 6)).hasMessage("A code is 6 digits");
        assertThatThrownBy(() -> CodeFormat.digits("  ", 6)).hasMessage("Enter the 6-digit code");
        assertThatThrownBy(() -> CodeFormat.digits(null, 8)).hasMessage("Enter the 8-digit code");
    }

    @Test
    @DisplayName("Waits read naturally and round up: seconds below a minute, minutes below two hours, then hours")
    void waitsReadNaturally() {
        // When / Then
        assertThat(Waits.describe(Duration.ofMillis(200))).isEqualTo("1 s");
        assertThat(Waits.describe(Duration.ofSeconds(45))).isEqualTo("45 s");
        assertThat(Waits.describe(Duration.ofSeconds(60))).isEqualTo("1 min");
        assertThat(Waits.describe(Duration.ofSeconds(61))).isEqualTo("2 min");
        assertThat(Waits.describe(Duration.ofHours(1))).isEqualTo("60 min");
        assertThat(Waits.describe(Duration.ofMinutes(121))).isEqualTo("3 h");
        assertThat(Waits.describe(Duration.ofHours(22))).isEqualTo("22 h");
    }
}
