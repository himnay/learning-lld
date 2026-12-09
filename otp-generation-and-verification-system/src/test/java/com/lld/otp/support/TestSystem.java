package com.lld.otp.support;

import com.lld.otp.OtpSystem;
import com.lld.otp.auth.AuthenticatorService;
import com.lld.otp.auth.AuthenticatorSettings;
import com.lld.otp.auth.Enrollment;
import com.lld.otp.code.CodeService;
import com.lld.otp.code.CodeSettings;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.CodeFormat;
import com.lld.otp.crypto.HmacAlgorithm;
import com.lld.otp.crypto.Totp;
import com.lld.otp.delivery.Channel;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;

/** A whole system on a test clock and a seeded generator, with recording gateways and helpers to read codes. */
public final class TestSystem {

    public static final Instant START = Instant.parse("2026-03-02T09:00:00Z");
    public static final Duration PERIOD = Duration.ofSeconds(30);
    public static final String IP = "203.0.113.7";
    public static final String ANA_PHONE = "+44 7700 900123";
    public static final String BEN_PHONE = "+44 7700 900456";
    public static final String STRANGER_PHONE = "+44 7700 900999";
    public static final String ANA_EMAIL = "ana@mail.example";
    private static final Set<String> ACCOUNTS = Set.of("+447700900123", "+447700900456", "ana@mail.example");

    /** An authenticator switched on: the secret the phone holds and the recovery codes shown at setup. */
    public record Enabled(byte[] secret, List<String> recoveryCodes) {
    }

    public final MutableClock clock = new MutableClock(START);
    private final List<RecordingProvider.Delivery> deliveries = new CopyOnWriteArrayList<>();
    public final RecordingProvider smsPrimary = new RecordingProvider("sms-primary", Channel.SMS, deliveries);
    public final RecordingProvider smsBackup = new RecordingProvider("sms-backup", Channel.SMS, deliveries);
    public final RecordingProvider mailer = new RecordingProvider("mailer", Channel.EMAIL, deliveries);
    public final OtpSystem system;
    public final CodeService codes;
    public final AuthenticatorService apps;

    public TestSystem() {
        this(CodeSettings.defaults(), AuthenticatorSettings.defaults(), Runnable::run);
    }

    public TestSystem(CodeSettings codeSettings) {
        this(codeSettings, AuthenticatorSettings.defaults(), Runnable::run);
    }

    public TestSystem(AuthenticatorSettings authenticatorSettings) {
        this(CodeSettings.defaults(), authenticatorSettings, Runnable::run);
    }

    public TestSystem(CodeSettings codeSettings, AuthenticatorSettings authenticatorSettings, Executor executor) {
        Random random = new Random(42);
        system = new OtpSystem(clock, random, executor, OtpSystem.Keys.generate(random, "k1"),
                List.of(smsPrimary, smsBackup, mailer), (channel, address) -> ACCOUNTS.contains(address),
                codeSettings, authenticatorSettings);
        codes = system.codes();
        apps = system.authenticators();
    }

    /** Every message delivered by any gateway, oldest first. */
    public List<RecordingProvider.Delivery> deliveries() {
        return List.copyOf(deliveries);
    }

    public RecordingProvider.Delivery lastDelivery() {
        assertThat(deliveries).as("messages delivered").isNotEmpty();
        return deliveries.get(deliveries.size() - 1);
    }

    /** Switches on an authenticator for {@code user} with the phone's current code. */
    public Enabled enable(String user) {
        byte[] secret = secretOf(apps.begin(user, user + "@mail.example"));
        return new Enabled(secret, apps.confirm(user, totp(secret, 0)));
    }

    /** What the phone stores after scanning the setup's QR code. */
    public byte[] secretOf(Enrollment setup) {
        return Base32.decode(setup.secret());
    }

    /** The code a phone holding {@code secret} shows {@code stepsFromNow} steps from now (SHA-1, 6 digits). */
    public String totp(byte[] secret, int stepsFromNow) {
        return Totp.at(secret, clock.instant().plus(PERIOD.multipliedBy(stepsFromNow)), PERIOD, 6, HmacAlgorithm.SHA1);
    }

    /** A code no step within two of now gives: a guess certain to be wrong for an account without drift. */
    public String wrongTotp(byte[] secret) {
        return otherThan(totp(secret, -2), totp(secret, -1), totp(secret, 0), totp(secret, 1), totp(secret, 2));
    }

    /** A 6-digit code that is none of {@code codes}. */
    public static String otherThan(String... codes) {
        Set<String> taken = new HashSet<>(List.of(codes));
        for (int i = 0; ; i++) {
            String guess = CodeFormat.pad(i, 6);
            if (!taken.contains(guess)) {
                return guess;
            }
        }
    }

    public void assertConsistent() {
        assertThat(system.check()).as("invariant problems").isEmpty();
    }
}
