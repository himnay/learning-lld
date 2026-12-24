package com.lld.otp;

import com.lld.otp.auth.AuthenticatorService;
import com.lld.otp.auth.AuthenticatorSettings;
import com.lld.otp.auth.Enrollment;
import com.lld.otp.code.ChallengeView;
import com.lld.otp.code.CodeService;
import com.lld.otp.code.CodeSettings;
import com.lld.otp.code.Purpose;
import com.lld.otp.code.SendRequest;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.HmacAlgorithm;
import com.lld.otp.crypto.Hotp;
import com.lld.otp.crypto.Sealed;
import com.lld.otp.crypto.Totp;
import com.lld.otp.delivery.Channel;
import com.lld.otp.delivery.DeliveryException;
import com.lld.otp.delivery.Provider;
import com.lld.otp.delivery.Receipt;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** Walks through the system: run with {@code mvn -q -pl otp-generation-and-verification-system compile exec:java}. */
public final class OtpDemo {

    private static final Instant START = Instant.parse("2026-03-02T09:00:00Z");
    private static final Duration PERIOD = Duration.ofSeconds(30);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);
    private static final String ANA_PHONE = "+44 7700 900123";
    private static final String BEN_PHONE = "+44 7700 900456";
    private static final String IP = "203.0.113.7";

    private final DemoClock clock = new DemoClock(START);
    private final Random random = new Random(2026);
    private final Gateway smsPrimary = new Gateway("sms-primary", Channel.SMS);
    private final Gateway smsBackup = new Gateway("sms-backup", Channel.SMS);
    private final Gateway mailer = new Gateway("mailer", Channel.EMAIL);
    private final Set<String> accounts = Set.of("+447700900123", "+447700900456", "ana@mail.example", "ben@mail.example");
    private final OtpSystem system;
    private final CodeService codes;
    private final AuthenticatorService apps;
    private byte[] anaPhone;
    private byte[] benPhone;
    private List<String> anaRecovery;

    private OtpDemo() {
        // Seeded so every run prints the same; production uses SecureRandom.
        system = new OtpSystem(clock, random, Runnable::run, OtpSystem.Keys.generate(random, "k1"),
                List.of(smsPrimary, smsBackup, mailer), (channel, address) -> accounts.contains(address),
                CodeSettings.defaults().withTextsPerCountryHour(10), AuthenticatorSettings.defaults());
        codes = system.codes();
        apps = system.authenticators();
    }

    public static void main(String[] args) {
        OtpDemo demo = new OtpDemo();
        demo.rfcVectors();
        demo.authenticatorSetup();
        demo.checkingCodes();
        demo.recoveryCodes();
        demo.hardwareToken();
        demo.textMessage();
        demo.resending();
        demo.payment();
        demo.enumeration();
        demo.abuse();
        demo.failover();
        demo.keyRotation();
        demo.consistency();
    }

    private void rfcVectors() {
        section("1. RFC test vectors: HOTP is HMAC plus dynamic truncation, TOTP is HOTP of the time step");
        byte[] seed = seed(20);
        List<String> hotp = new ArrayList<>();
        for (int counter = 0; counter < 10; counter++) {
            hotp.add(Hotp.generate(seed, counter, 6, HmacAlgorithm.SHA1));
        }
        System.out.println("HOTP, counters 0-9: " + String.join(" ", hotp) + matches(hotp, List.of("755224", "287082",
                "359152", "969429", "338314", "254676", "287922", "162583", "399871", "520489"), "RFC 4226"));
        Instant t59 = Instant.ofEpochSecond(59);
        List<String> totp = List.of(Totp.at(seed(20), t59, PERIOD, 8, HmacAlgorithm.SHA1),
                Totp.at(seed(32), t59, PERIOD, 8, HmacAlgorithm.SHA256),
                Totp.at(seed(64), t59, PERIOD, 8, HmacAlgorithm.SHA512));
        System.out.println("TOTP at 59 s, 8 digits: SHA1 " + totp.get(0) + ", SHA256 " + totp.get(1) + ", SHA512 "
                + totp.get(2) + matches(totp, List.of("94287082", "46119246", "90693936"), "RFC 6238"));
        Instant late = Instant.ofEpochSecond(20_000_000_000L);
        String code = Totp.at(seed(20), late, PERIOD, 8, HmacAlgorithm.SHA1);
        System.out.println("TOTP at 20000000000 s (the year " + late.atZone(ZoneOffset.UTC).getYear() + "), step "
                + Totp.step(late, PERIOD) + ": " + code + matches(List.of(code), List.of("65353130"), "RFC 6238"));
    }

    private void authenticatorSetup() {
        section("2. Setting up an authenticator app: a random secret, shown once, confirmed by a first code");
        Enrollment setup = apps.begin("ana", "ana@mail.example");
        anaPhone = Base32.decode(setup.secret());
        System.out.println("Secret, shown once: " + setup.secret());
        System.out.println("QR code carries: " + setup.uri());
        System.out.println("A mistyped first code: " + refusal(() -> apps.confirm("ana", wrong(code(anaPhone, 0)))));
        anaRecovery = apps.confirm("ana", code(anaPhone, 0));
        System.out.println("The app's code switches it on. Recovery codes, shown once: " + anaRecovery.get(0) + ", "
                + anaRecovery.get(1) + " ... (" + anaRecovery.size() + ")");
        benPhone = Base32.decode(apps.begin("ben", "ben@mail.example").secret());
        apps.confirm("ben", code(benPhone, 0));
    }

    private void checkingCodes() {
        section("3. Checking codes: a window of one step, replay refused, drift learned, lockout doubling");
        clock.advance(PERIOD);
        String code = code(anaPhone, 0);
        System.out.println("ana types " + code + ": " + apps.verify("ana", code).message());
        System.out.println("Someone replays it: " + apps.verify("ana", code).message());
        clock.advance(PERIOD.multipliedBy(2));
        System.out.println("ana's phone is 30 s slow (previous step's code): " + apps.verify("ana", code(anaPhone, -1)).message());
        clock.advance(Duration.ofMinutes(5));
        System.out.println("Later it is 60 s slow: " + apps.verify("ana", code(anaPhone, -2)).message());
        clock.advance(Duration.ofMinutes(5));
        System.out.println("Then 90 s slow, outside a plain one-step window: " + apps.verify("ana", code(anaPhone, -3)).message()
                + " (the window followed the learned drift)");
        System.out.println("ben's phone, 90 s slow with no history: " + apps.verify("ben", code(benPhone, -3)).message());
        for (int i = 0; i < 3; i++) {
            apps.verify("ben", wrong(code(benPhone, 0)));
        }
        System.out.println("ben's fifth wrong code in a row: " + apps.verify("ben", wrong(code(benPhone, 0))).message());
        System.out.println("The right code during the pause is not even checked: " + apps.verify("ben", code(benPhone, 0)).message());
        clock.advance(Duration.ofMinutes(1));
        for (int i = 0; i < 4; i++) {
            apps.verify("ben", wrong(code(benPhone, 0)));
        }
        System.out.println("Five more wrong codes after the pause: " + apps.verify("ben", wrong(code(benPhone, 0))).message());
    }

    private void recoveryCodes() {
        section("4. Recovery codes: hashed, single use, typed any way");
        String typed = anaRecovery.get(0).toUpperCase().replace('-', ' ');
        System.out.println("ana has lost the phone and types \"" + typed + "\": " + apps.useRecoveryCode("ana", typed).message());
        System.out.println("The same recovery code again: " + apps.useRecoveryCode("ana", anaRecovery.get(0)).message());
    }

    private void hardwareToken() {
        section("5. A hardware token (HOTP): look-ahead for unseen presses, resync with two codes");
        apps.enrollHotp("cara", Base32.encode(seed(20), false), 0);
        long token = 3;
        String code = Hotp.generate(seed(20), token, 6, HmacAlgorithm.SHA1);
        System.out.println("Pressed 3 times unseen, then " + code + ": " + apps.verifyHotp("cara", code).message());
        System.out.println("The same code again: " + apps.verifyHotp("cara", code).message());
        token += 41;
        String far = Hotp.generate(seed(20), token, 6, HmacAlgorithm.SHA1);
        System.out.println("Pressed 40 times unseen, past the look-ahead of 10: " + apps.verifyHotp("cara", far).message());
        String first = Hotp.generate(seed(20), token + 1, 6, HmacAlgorithm.SHA1);
        String second = Hotp.generate(seed(20), token + 2, 6, HmacAlgorithm.SHA1);
        System.out.println("Two presses in a row, " + first + " then " + second + ": "
                + apps.resyncHotp("cara", first, second).message());
        String next = Hotp.generate(seed(20), token + 3, 6, HmacAlgorithm.SHA1);
        System.out.println("The next press: " + apps.verifyHotp("cara", next).message());
    }

    private void textMessage() {
        section("6. A code by text: stored only as a peppered hash, bound to its challenge and purpose");
        ChallengeView sent = codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        System.out.println("ana asks to sign in by text: " + describe(sent));
        System.out.println("Delivered by " + system.courier().receipts(sent.id()).get(0).provider() + ":");
        print(smsPrimary.lastText());
        String code = codeIn(smsPrimary.lastText());
        System.out.println("Typed \"12a456\": " + refusal(() -> codes.verify(sent.id(), Purpose.LOGIN, "12a456", IP))
                + " (refused before a try is counted)");
        System.out.println("Typed " + wrong(code) + ": " + codes.verify(sent.id(), Purpose.LOGIN, wrong(code), IP).message());
        String spaced = code.substring(0, 3) + " " + code.substring(3);
        System.out.println("Typed \"" + spaced + "\": " + codes.verify(sent.id(), Purpose.LOGIN, spaced, IP).message());
        System.out.println("Typed again: " + codes.verify(sent.id(), Purpose.LOGIN, spaced, IP).message());
    }

    private void resending() {
        section("7. Resending: the wait doubles, earlier codes keep working, tries are not restored");
        ChallengeView first = codes.send(SendRequest.sms(BEN_PHONE, Purpose.LOGIN, IP));
        String firstCode = codeIn(smsPrimary.lastText());
        System.out.println("ben asks: " + describe(first));
        System.out.println("Resend at once: " + refusal(() -> codes.resend(first.id(), IP)));
        clock.advance(Duration.ofSeconds(30));
        System.out.println("After 30 s: " + describe(codes.resend(first.id(), IP)));
        clock.advance(Duration.ofSeconds(60));
        System.out.println("After 60 s more: " + describe(codes.resend(first.id(), IP)));
        System.out.println("A fourth: " + refusal(() -> codes.resend(first.id(), IP)));
        System.out.println("The first code, arriving last: " + codes.verify(first.id(), Purpose.LOGIN, firstCode, IP).message());
    }

    private void payment() {
        section("8. Confirming a payment: the code is bound to the amount and payee it names");
        String shown = "120.00 EUR to Lake Bakery";
        ChallengeView payment = codes.send(SendRequest.sms(ANA_PHONE, Purpose.TRANSACTION, IP).withContext(shown));
        print(smsPrimary.lastText());
        String code = codeIn(smsPrimary.lastText());
        System.out.println("Malware swaps in 1200.00 EUR to account 9911: "
                + codes.verify(payment.id(), Purpose.TRANSACTION, "1200.00 EUR to account 9911", code, IP).message());
        System.out.println("The payment ana saw: " + codes.verify(payment.id(), Purpose.TRANSACTION, shown, code, IP).message());
    }

    private void enumeration() {
        section("9. No account, no clue: an unknown address gets a decoy that looks the same and sends nothing");
        int before = mailer.count();
        ChallengeView real = codes.send(SendRequest.email("ana@mail.example", Purpose.PASSWORD_RESET, IP));
        ChallengeView decoy = codes.send(SendRequest.email("nobody@mail.example", Purpose.PASSWORD_RESET, IP));
        System.out.println("Reset for ana@mail.example: " + describe(real));
        System.out.println("Reset for nobody@mail.example: " + describe(decoy));
        System.out.println("Emails actually sent: " + (mailer.count() - before) + ", to " + mailer.lastTo());
        System.out.println("A code typed for the decoy: " + codes.verify(decoy.id(), Purpose.PASSWORD_RESET, "123456", IP).message());
    }

    private void abuse() {
        section("10. Abuse limits: per number, per network, per country, and a lock after ten wrong codes");
        String number = "+1 202 555 0101";
        for (int i = 0; i < 5; i++) {
            codes.send(SendRequest.sms(number, Purpose.CONTACT, "198.51.100." + (i + 1)));
        }
        System.out.println("A sixth code to " + number + " within the hour: "
                + refusal(() -> codes.send(SendRequest.sms(number, Purpose.CONTACT, "198.51.100.9"))));
        System.out.println("Written as 001 (202) 555-0101 it is the same number: "
                + refusal(() -> codes.send(SendRequest.sms("001 (202) 555-0101", Purpose.CONTACT, "198.51.100.9"))));
        for (int i = 1; i <= 20; i++) {
            codes.send(SendRequest.email("user" + i + "@mail.example", Purpose.CONTACT, "2001:db8:1:1::" + Integer.toHexString(i)));
        }
        System.out.println("A 21st request from 2001:db8:1:1::ff, same /64 as the other 20: " + refusal(() ->
                codes.send(SendRequest.email("user21@mail.example", Purpose.CONTACT, "2001:db8:1:1::ff"))));
        for (int i = 0; i < 10; i++) {
            codes.send(SendRequest.sms("+882 16 0000 " + (1000 + i), Purpose.CONTACT, "192.0.2." + (i + 1)));
        }
        System.out.println("SMS pumping: the 11th text to +882 numbers this hour: " + refusal(() ->
                codes.send(SendRequest.sms("+882 16 0000 2000", Purpose.CONTACT, "192.0.2.99"))));
        System.out.println("Other countries are unaffected: "
                + describe(codes.send(SendRequest.sms("+1 202 555 0177", Purpose.CONTACT, "192.0.2.99"))));
        String target = "+1 202 555 0143";
        String last = "";
        for (int round = 0; round < 2; round++) {
            ChallengeView challenge = codes.send(SendRequest.sms(target, Purpose.CONTACT, "198.51.100.50"));
            String code = codeIn(smsPrimary.lastText());
            for (int i = 0; i < 5; i++) {
                last = codes.verify(challenge.id(), Purpose.LOGIN, wrong(code), "198.51.100.50").message();
            }
        }
        System.out.println("Tenth wrong code in a row for " + target + ": " + last);
        System.out.println("Asking for another: "
                + refusal(() -> codes.send(SendRequest.sms(target, Purpose.CONTACT, "198.51.100.51"))));
    }

    private void failover() {
        section("11. Delivery: failover to the next gateway, and a circuit breaker that stops calling a dead one");
        smsPrimary.down("gateway timeout");
        for (int i = 0; i < 3; i++) {
            ChallengeView sent = codes.send(SendRequest.sms("+33 6 39 98 00 0" + i, Purpose.CONTACT, IP));
            if (i == 0) {
                System.out.println("sms-primary is down: " + receipt(sent));
            }
        }
        System.out.println("After three failures sms-primary's circuit is " + system.courier().state("sms-primary"));
        System.out.println("The next text: " + receipt(codes.send(SendRequest.sms("+33 6 39 98 00 10", Purpose.CONTACT, IP))));
        clock.advance(Duration.ofSeconds(30));
        smsPrimary.up();
        System.out.println("30 s later one trial text: " + receipt(codes.send(SendRequest.sms("+33 6 39 98 00 11",
                Purpose.CONTACT, IP))) + "; the circuit is " + system.courier().state("sms-primary"));
        smsPrimary.down("gateway timeout");
        smsBackup.down("connection refused");
        for (int i = 0; i < 3; i++) {
            codes.send(SendRequest.sms("+33 6 39 98 00 2" + i, Purpose.CONTACT, IP));
        }
        System.out.println("Both gateways down, both circuits open: "
                + refusal(() -> codes.send(SendRequest.sms("+33 6 39 98 00 30", Purpose.CONTACT, IP))));
        smsPrimary.up();
        smsBackup.up();
        clock.advance(Duration.ofSeconds(30));
    }

    private void keyRotation() {
        section("12. Secrets at rest: AES-GCM bound to the account, key rotation without downtime");
        byte[] key = new byte[32];
        random.nextBytes(key);
        system.vault().rotate("k2", key);
        int rewrapped = apps.rewrapSecrets();
        system.vault().retire("k1");
        System.out.println("Rotated to k2, resealed " + rewrapped + " secrets, retired k1. ana's next code: "
                + apps.verify("ana", code(anaPhone, -3)).message());
        Sealed anas = system.vault().seal(anaPhone, "totp:ana");
        try {
            system.vault().open(anas, "totp:ben");
        } catch (IllegalStateException e) {
            System.out.println("ana's sealed secret copied onto ben's account: " + e.getMessage());
        }
    }

    private void consistency() {
        section("13. Consistency and clean-up");
        apps.begin("dev", "dev@mail.example");
        List<String> problems = system.check();
        System.out.println("Invariant problems: " + (problems.isEmpty() ? "none" : problems));
        clock.advance(Duration.ofDays(1));
        int challenges = codes.sweep();
        int setups = apps.sweep();
        System.out.println("A day later the sweep forgets " + challenges + " ended challenges and " + setups
                + " unconfirmed setup; " + codes.size() + " challenges remain");
        List<String> after = system.check();
        System.out.println("Invariant problems after the sweep: " + (after.isEmpty() ? "none" : after));
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** The RFC test seeds: "1234567890" repeated to the length each HMAC wants. */
    private static byte[] seed(int length) {
        return "1234567890".repeat(7).substring(0, length).getBytes(StandardCharsets.US_ASCII);
    }

    private String code(byte[] secret, int stepsFromNow) {
        return Totp.at(secret, clock.instant().plus(PERIOD.multipliedBy(stepsFromNow)), PERIOD, 6, HmacAlgorithm.SHA1);
    }

    /** The code with its last digit changed. */
    private static String wrong(String code) {
        int last = code.length() - 1;
        return code.substring(0, last) + (char) ('0' + (code.charAt(last) - '0' + 1) % 10);
    }

    private static String codeIn(String text) {
        return text.substring(0, text.indexOf(' '));
    }

    private static String matches(List<String> got, List<String> expected, String rfc) {
        return got.equals(expected) ? " (all match " + rfc + ")" : " (MISMATCH with " + rfc + ": " + expected + ")";
    }

    private static String refusal(Runnable action) {
        try {
            action.run();
            return "(accepted)";
        } catch (OtpException e) {
            return e.getMessage();
        }
    }

    private static String describe(ChallengeView view) {
        return "sent to " + view.sentTo() + ", code expires " + TIME.format(view.expiresAt())
                + (view.resendAt() == null ? ", no more resends" : ", resend from " + TIME.format(view.resendAt()))
                + ", " + view.codesSent() + (view.codesSent() == 1 ? " code" : " codes") + " sent";
    }

    private String receipt(ChallengeView view) {
        List<Receipt> receipts = system.courier().receipts(view.id());
        Receipt receipt = receipts.get(receipts.size() - 1);
        return receipt.status() + (receipt.provider() == null ? "" : " by " + receipt.provider())
                + (receipt.failures().isEmpty() ? "" : " after " + String.join("; ", receipt.failures()));
    }

    private static void print(String text) {
        for (String line : text.split("\n", -1)) {
            System.out.println(line.isEmpty() ? "  |" : "  | " + line);
        }
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("== " + title + " ==");
    }

    /** A pretend gateway: keeps what it sent, and fails while it is down. */
    private static final class Gateway implements Provider {

        private record Sent(String to, String text) {
        }

        private final String name;
        private final Channel channel;
        private final List<Sent> sent = new ArrayList<>();
        private String failure;

        Gateway(String name, Channel channel) {
            this.name = name;
            this.channel = channel;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public Channel channel() {
            return channel;
        }

        @Override
        public void deliver(String to, String text) {
            if (failure != null) {
                throw new DeliveryException(failure);
            }
            sent.add(new Sent(to, text));
        }

        void down(String why) {
            failure = why;
        }

        void up() {
            failure = null;
        }

        int count() {
            return sent.size();
        }

        String lastText() {
            return sent.get(sent.size() - 1).text();
        }

        String lastTo() {
            return sent.get(sent.size() - 1).to();
        }
    }

    /** The demo's clock: it moves only when the demo says so. */
    private static final class DemoClock extends Clock {

        private Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
