package com.lld.otp.auth;

import com.lld.otp.OtpException;
import com.lld.otp.Verification;
import com.lld.otp.Waits;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.CodeFormat;
import com.lld.otp.crypto.CodeHasher;
import com.lld.otp.crypto.Hotp;
import com.lld.otp.crypto.Sealed;
import com.lld.otp.crypto.SecretVault;
import com.lld.otp.crypto.Totp;
import com.lld.otp.limit.Lockout;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * Authenticator apps (TOTP, RFC 6238), hardware tokens (HOTP, RFC 4226) and recovery codes.
 *
 * <p><b>Setup.</b> {@link #begin} draws a secret as long as the hash output, seals it, and returns it with an otpauth
 * URI for the QR code. Nothing is switched on until {@link #confirm} receives a correct code, which proves the person
 * scanned it; confirming returns the recovery codes, shown once.
 *
 * <p><b>Checking a TOTP code.</b> The expected step is now / 30 s. Phone clocks are not exact, so the steps
 * {@code window} either side are accepted too, both around the server's step and around the step shifted by the
 * drift learned from this user's last success (RFC 6238, section 6): a phone whose clock slowly falls behind is
 * followed rather than locked out. A code is accepted once: the step it matched is remembered, and no code from that
 * step or an earlier one works again, so a code seen over a shoulder or phished is useless after the owner used it.
 *
 * <p><b>Brute force.</b> Each guess matches one of at most six codes in a million. After {@code failuresBeforeLock}
 * wrong codes the account pauses for a minute, then 2, 4, 8... up to an hour, and during a pause the code is not even
 * checked. After {@code hardLimit} (100) wrong codes in a row the app is barred until a recovery code is used, so an
 * attacker who has the password gets at most 100 guesses. Recovery codes are counted on their own lockout: a pause
 * caused by guessing app codes never blocks the owner's recovery codes, and a recovery code lifts it. Every candidate
 * code is computed and compared in constant time before any decision, so timing reveals nothing about which step, if
 * any, matched.
 *
 * <p>Each account's state changes under its own monitor; the vault and the lockout lock only themselves.
 */
public final class AuthenticatorService {

    private static final String RECOVERY_FORMAT = "A recovery code is 10 letters and digits, like abcde-fghij";
    private static final String BARRED = "Too many wrong codes in a row. Use a recovery code or contact support.";
    private static final String BARRED_RECOVERY = "Too many wrong recovery codes in a row. Contact support.";

    private static final class Account {
        final String user;
        Sealed totp;
        long lastStep = Long.MIN_VALUE;
        int drift;
        final List<byte[]> recovery = new ArrayList<>();
        Sealed hotp;
        long counter;

        Account(String user) {
            this.user = user;
        }
    }

    private record Pending(Sealed secret, Instant expiresAt) {
    }

    private record Match(Long step, boolean replayed) {
    }

    private final Clock clock;
    private final AuthenticatorSettings settings;
    private final RandomGenerator random;
    private final SecretVault vault;
    private final CodeHasher hasher;
    private final Lockout lockout;
    private final Lockout recoveryLockout;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    public AuthenticatorService(Clock clock, AuthenticatorSettings settings, RandomGenerator random, SecretVault vault,
                                CodeHasher hasher) {
        this.clock = clock;
        this.settings = settings;
        this.random = random;
        this.vault = vault;
        this.hasher = hasher;
        Lockout.Policy policy = new Lockout.Policy(settings.failuresBeforeLock(), settings.lockBase(), settings.lockMax(),
                settings.hardLimit(), Duration.ofDays(30));
        this.lockout = new Lockout(clock, policy);
        this.recoveryLockout = new Lockout(clock, policy);
    }

    // ---- setup -----------------------------------------------------------------------------------------------------

    /** Starts setting up an authenticator app for {@code user}, shown in the app as {@code label}. */
    public Enrollment begin(String user, String label) {
        Account account = accounts.get(user);
        if (account != null) {
            synchronized (account) {
                if (account.totp != null) {
                    throw new OtpException("Two-step verification is already on. Turn it off before setting it up again.");
                }
            }
        }
        byte[] secret = new byte[settings.algorithm().length()];
        random.nextBytes(secret);
        try {
            Instant expires = clock.instant().plus(settings.enrollmentTtl());
            pending.put(user, new Pending(vault.seal(secret, context(user, "totp")), expires));
            String base32 = Base32.encode(secret, false);
            return new Enrollment(groups(base32), uri(label, base32), expires);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    /** Switches the app on once it shows a correct code, and returns the recovery codes. */
    public List<String> confirm(String user, String code) {
        String digits = CodeFormat.digits(code, settings.digits());
        Account account = accounts.computeIfAbsent(user, Account::new);
        synchronized (account) {
            Pending setup = pending.get(user);
            if (account.totp != null) {
                throw new OtpException("Two-step verification is already on.");
            }
            if (setup == null || !clock.instant().isBefore(setup.expiresAt())) {
                if (setup != null) {
                    pending.remove(user, setup);
                }
                throw new OtpException("This setup has expired. Start again.");
            }
            refuseIfLocked(user);
            long now = step();
            Match match = match(setup.secret(), digits, candidates(now, 0), Long.MIN_VALUE, user);
            if (match.step() == null) {
                lockout.fail(user);
                throw new OtpException("That code doesn't match. Check that your phone sets its clock automatically, "
                        + "then type the newest code.");
            }
            account.totp = setup.secret();
            account.lastStep = match.step();
            account.drift = 0;
            pending.remove(user, setup);
            lockout.succeed(user);
            return newRecoveryCodes(account);
        }
    }

    /** Turns everything off: the app, a token and the recovery codes. Needs a current code. */
    public void disable(String user, String code) {
        String digits = CodeFormat.digits(code, settings.digits());
        Account account = active(user);
        synchronized (account) {
            Verification result = verifyLocked(account, digits);
            if (!result.verified()) {
                throw new OtpException(result.message());
            }
            accounts.remove(user, account);
        }
    }

    // ---- checking codes --------------------------------------------------------------------------------------------

    public Verification verify(String user, String code) {
        String digits = CodeFormat.digits(code, settings.digits());
        Account account = active(user);
        synchronized (account) {
            return verifyLocked(account, digits);
        }
    }

    /** Checks a TOTP code. The caller holds the account's monitor. */
    private Verification verifyLocked(Account account, String digits) {
        String user = account.user;
        String pause = pause(lockout, user);
        if (pause != null) {
            return Verification.locked(pause);
        }
        long now = step();
        Match match = match(account.totp, digits, candidates(now, account.drift), account.lastStep, user);
        if (match.step() != null) {
            account.lastStep = match.step();
            account.drift = (int) Math.max(-settings.maxDrift(), Math.min(settings.maxDrift(), match.step() - now));
            lockout.succeed(user);
            return Verification.verified("Code accepted.");
        }
        if (match.replayed()) {
            return Verification.used("This code was already used. Wait for the next one.");
        }
        return failed(lockout, user);
    }

    /** Accepts a recovery code once, and lifts a pause on the app's codes. Typed in any case, with or without the hyphen. */
    public Verification useRecoveryCode(String user, String typed) {
        String code = recoveryCode(typed);
        Account account = active(user);
        synchronized (account) {
            String pause = pause(recoveryLockout, user);
            if (pause != null) {
                return Verification.locked(pause);
            }
            byte[] candidate = hasher.hash("recovery", user, code);
            int found = -1;
            for (int i = 0; i < account.recovery.size(); i++) {
                if (CodeHasher.same(account.recovery.get(i), candidate) && found < 0) {
                    found = i;
                }
            }
            if (found < 0) {
                return failed(recoveryLockout, user);
            }
            account.recovery.remove(found);
            recoveryLockout.succeed(user);
            lockout.succeed(user);
            int left = account.recovery.size();
            return Verification.verified("Recovery code accepted. " + left + " left"
                    + (left <= 2 ? ": make new ones soon." : "."));
        }
    }

    /** Replaces every recovery code. Needs a current code, so a stolen session alone cannot do it. */
    public List<String> regenerateRecoveryCodes(String user, String code) {
        String digits = CodeFormat.digits(code, settings.digits());
        Account account = active(user);
        synchronized (account) {
            Verification result = verifyLocked(account, digits);
            if (!result.verified()) {
                throw new OtpException(result.message());
            }
            return newRecoveryCodes(account);
        }
    }

    public int recoveryCodesLeft(String user) {
        Account account = active(user);
        synchronized (account) {
            return account.recovery.size();
        }
    }

    // ---- hardware tokens (HOTP) ------------------------------------------------------------------------------------

    /** Registers a counter-based token from its seed, as shipped by the token's maker in Base32. */
    public void enrollHotp(String user, String base32Seed, long counter) {
        byte[] seed = Base32.decode(base32Seed);
        if (seed.length < 16) {
            throw new OtpException("A token seed is at least 128 bits");
        }
        try {
            Account account = accounts.computeIfAbsent(user, Account::new);
            synchronized (account) {
                account.hotp = vault.seal(seed, context(user, "hotp"));
                account.counter = counter;
            }
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    /**
     * A token's counter moves each time its button is pressed, seen or not, so codes up to {@code hotpLookAhead}
     * presses ahead are accepted. The counter then moves past the code, which is what makes it single-use.
     */
    public Verification verifyHotp(String user, String code) {
        String digits = CodeFormat.digits(code, settings.digits());
        Account account = token(user);
        synchronized (account) {
            String pause = pause(lockout, user);
            if (pause != null) {
                return Verification.locked(pause);
            }
            Long matched = firstMatch(account, digits, account.counter, settings.hotpLookAhead());
            if (matched == null) {
                return failed(lockout, user);
            }
            account.counter = matched + 1;
            lockout.succeed(user);
            return Verification.verified("Code accepted.");
        }
    }

    /**
     * Resynchronises a token pressed too often (RFC 4226, section 7.4): two consecutive codes found within
     * {@code hotpResyncWindow} presses. Two codes in a row are far harder to guess than one.
     */
    public Verification resyncHotp(String user, String first, String second) {
        String one = CodeFormat.digits(first, settings.digits());
        String two = CodeFormat.digits(second, settings.digits());
        Account account = token(user);
        synchronized (account) {
            String pause = pause(lockout, user);
            if (pause != null) {
                return Verification.locked(pause);
            }
            byte[] seed = vault.open(account.hotp, context(user, "hotp"));
            try {
                Long found = null;
                for (long c = account.counter; c < account.counter + settings.hotpResyncWindow(); c++) {
                    boolean pair = CodeHasher.same(code(seed, c), one) & CodeHasher.same(code(seed, c + 1), two);
                    if (pair && found == null) {
                        found = c;
                    }
                }
                if (found == null) {
                    return failed(lockout, user);
                }
                account.counter = found + 2;
                lockout.succeed(user);
                return Verification.verified("Token resynchronised.");
            } finally {
                Arrays.fill(seed, (byte) 0);
            }
        }
    }

    // ---- keys and invariants ---------------------------------------------------------------------------------------

    /** Reseals every secret not sealed with the vault's current key. Returns how many were resealed. */
    public int rewrapSecrets() {
        String current = vault.currentKeyId();
        int rewrapped = 0;
        for (Account account : accounts.values()) {
            synchronized (account) {
                if (account.totp != null && !account.totp.keyId().equals(current)) {
                    account.totp = vault.rewrap(account.totp, context(account.user, "totp"));
                    rewrapped++;
                }
                if (account.hotp != null && !account.hotp.keyId().equals(current)) {
                    account.hotp = vault.rewrap(account.hotp, context(account.user, "hotp"));
                    rewrapped++;
                }
            }
        }
        for (String user : pending.keySet()) {
            Pending setup = pending.get(user);
            if (setup != null && !setup.secret().keyId().equals(current)) {
                pending.replace(user, setup, new Pending(vault.rewrap(setup.secret(), context(user, "totp")), setup.expiresAt()));
                rewrapped++;
            }
        }
        return rewrapped;
    }

    /** Forgets setups never confirmed and lockout states quiet for 30 days. Returns the setups forgotten. */
    public int sweep() {
        Instant now = clock.instant();
        int forgotten = 0;
        for (Map.Entry<String, Pending> entry : pending.entrySet()) {
            if (!now.isBefore(entry.getValue().expiresAt()) && pending.remove(entry.getKey(), entry.getValue())) {
                forgotten++;
            }
        }
        lockout.sweep();
        recoveryLockout.sweep();
        return forgotten;
    }

    /** The accounts' invariants, checked at rest. Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        for (Account account : accounts.values()) {
            synchronized (account) {
                String me = "@" + account.user;
                try {
                    if (account.totp != null) {
                        Arrays.fill(vault.open(account.totp, context(account.user, "totp")), (byte) 0);
                    }
                    if (account.hotp != null) {
                        Arrays.fill(vault.open(account.hotp, context(account.user, "hotp")), (byte) 0);
                    }
                } catch (IllegalStateException e) {
                    problems.add(me + "'s secret does not open: " + e.getMessage());
                }
                if (account.recovery.size() > settings.recoveryCodes()) {
                    problems.add(me + " holds " + account.recovery.size() + " recovery codes");
                }
                if (Math.abs(account.drift) > settings.maxDrift()) {
                    problems.add(me + " drifted " + account.drift + " steps");
                }
                if (account.totp == null && !account.recovery.isEmpty()) {
                    problems.add(me + " holds recovery codes without an authenticator");
                }
            }
        }
        return problems;
    }

    // ---- internals -------------------------------------------------------------------------------------------------

    private long step() {
        return Totp.step(clock.instant(), settings.period());
    }

    /** The steps a code may come from: the window around now, and around now shifted by the learned drift. */
    private NavigableSet<Long> candidates(long now, int drift) {
        NavigableSet<Long> steps = new TreeSet<>();
        for (int i = -settings.window(); i <= settings.window(); i++) {
            steps.add(now + i);
            steps.add(now + drift + i);
        }
        return steps;
    }

    /**
     * Computes every candidate before deciding. The match is the earliest step after {@code lastStep} whose code is the
     * input; {@code replayed} says the input matched only steps already used.
     */
    private Match match(Sealed sealed, String digits, NavigableSet<Long> steps, long lastStep, String user) {
        byte[] secret = vault.open(sealed, context(user, "totp"));
        try {
            Long matched = null;
            boolean replayed = false;
            for (long candidate : steps) {
                boolean same = CodeHasher.same(Hotp.generate(secret, candidate, settings.digits(), settings.algorithm()), digits);
                if (same && candidate > lastStep && matched == null) {
                    matched = candidate;
                } else if (same && candidate <= lastStep) {
                    replayed = true;
                }
            }
            return new Match(matched, replayed);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    private Long firstMatch(Account account, String digits, long from, int count) {
        byte[] seed = vault.open(account.hotp, context(account.user, "hotp"));
        try {
            Long matched = null;
            for (long c = from; c < from + count; c++) {
                if (CodeHasher.same(code(seed, c), digits) && matched == null) {
                    matched = c;
                }
            }
            return matched;
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    private String code(byte[] secret, long counter) {
        return Hotp.generate(secret, counter, settings.digits(), settings.algorithm());
    }

    private Verification failed(Lockout which, String user) {
        int left = which.fail(user);
        if (left == 0) {
            return Verification.locked(which.barred(user)
                    ? "That code is wrong. " + barredMessage(which)
                    : "That code is wrong. Too many wrong codes: try again in " + Waits.describe(which.lockedFor(user)) + ".");
        }
        return Verification.wrong(left, "That code is wrong. " + left + (left == 1 ? " try" : " tries") + " left.");
    }

    /** Why {@code user} may not try a code now, or null if they may. */
    private String pause(Lockout which, String user) {
        if (which.barred(user)) {
            return barredMessage(which);
        }
        Duration locked = which.lockedFor(user);
        return locked.isZero() ? null : "Too many wrong codes. Try again in " + Waits.describe(locked) + ".";
    }

    private String barredMessage(Lockout which) {
        return which == recoveryLockout ? BARRED_RECOVERY : BARRED;
    }

    private void refuseIfLocked(String user) {
        String pause = pause(lockout, user);
        if (pause != null) {
            throw new OtpException(pause);
        }
    }

    private List<String> newRecoveryCodes(Account account) {
        account.recovery.clear();
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < settings.recoveryCodes(); i++) {
            byte[] raw = new byte[7];
            random.nextBytes(raw);
            String code = Base32.encode(raw, false).substring(0, 10).toLowerCase(Locale.ROOT);
            account.recovery.add(hasher.hash("recovery", account.user, code));
            codes.add(code.substring(0, 5) + "-" + code.substring(5));
        }
        return codes;
    }

    private static String recoveryCode(String typed) {
        if (typed == null) {
            throw new OtpException(RECOVERY_FORMAT);
        }
        String code = typed.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s-]", "");
        if (!code.matches("[a-z2-7]{10}")) {
            throw new OtpException(RECOVERY_FORMAT);
        }
        return code;
    }

    private Account active(String user) {
        Account account = accounts.get(user);
        if (account == null || account.totp == null) {
            throw new OtpException("Two-step verification is not on for this account");
        }
        return account;
    }

    private Account token(String user) {
        Account account = accounts.get(user);
        if (account == null || account.hotp == null) {
            throw new OtpException("No security key is registered for this account");
        }
        return account;
    }

    private static String context(String user, String factor) {
        return factor + ":" + user;
    }

    private static String groups(String base32) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < base32.length(); i += 4) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(base32, i, Math.min(base32.length(), i + 4));
        }
        return out.toString();
    }

    private String uri(String label, String secret) {
        String issuer = encode(settings.issuer());
        return "otpauth://totp/" + issuer + ":" + encode(label) + "?secret=" + secret + "&issuer=" + issuer
                + "&algorithm=" + settings.algorithm().name() + "&digits=" + settings.digits()
                + "&period=" + settings.period().getSeconds();
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
