package com.lld.otp.code;

import com.lld.otp.OtpException;
import com.lld.otp.Verification;
import com.lld.otp.Waits;
import com.lld.otp.crypto.Base32;
import com.lld.otp.crypto.CodeFormat;
import com.lld.otp.crypto.CodeHasher;
import com.lld.otp.crypto.Hotp;
import com.lld.otp.delivery.Channel;
import com.lld.otp.delivery.Courier;
import com.lld.otp.delivery.Message;
import com.lld.otp.limit.Lockout;
import com.lld.otp.limit.SlidingWindowLimiter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * One-time codes sent by text or email.
 *
 * <p><b>A challenge</b> is one request for a code: it has a random 128-bit id (so nobody can guess another person's
 * challenge and spend their tries), an address, a purpose, optional payment details, up to {@code maxSends} codes and
 * {@code maxAttempts} tries in total. Every unexpired code of the challenge works, because texts can arrive out of
 * order: a person who asked twice may type the first code after the second arrived.
 *
 * <p><b>Codes are never stored.</b> Each is drawn uniformly by the random generator and kept only as
 * HMAC(pepper, challenge, purpose, payment details, code). Binding the challenge and purpose means a code sent to sign
 * in cannot confirm a password reset; binding the payment details means a code shown for "120.00 EUR to Lake Bakery"
 * cannot approve "1200.00 EUR to someone else".
 *
 * <p><b>Abuse.</b> Before anything is sent the request must pass, all or nothing: a lock on the address (after too
 * many wrong codes), sends per address per hour and per day, sends per network per hour, and for texts a budget per
 * country calling code, which caps the cost of SMS pumping (fraudsters triggering texts to premium numbers they are
 * paid for). Resends wait 30 seconds, then twice as long each time, and never restore tries.
 *
 * <p><b>Enumeration.</b> For purposes that act on an account, a request for an address no account has gets a decoy:
 * the same response, the same limits and the same answers to wrong codes, but nothing is sent and no code can ever
 * verify. So the page cannot be used to learn who has an account.
 *
 * <p>Locks: one of 64 stripes chosen by the address (so sends to one address are serialised and memory stays
 * fixed), then a challenge's monitor. Verification takes only the challenge's monitor. Messages are dispatched after
 * every lock is released, so a slow gateway never holds one.
 */
public final class CodeService {

    private static final String EXPIRED = "This code has expired. Ask for a new one.";
    private static final int STRIPES = 64;

    private enum Status { PENDING, VERIFIED, FAILED, EXPIRED }

    private record Issued(byte[] hash, Instant expiresAt) {
    }

    private static final class Challenge {
        final String id;
        final Destination to;
        final Purpose purpose;
        final String context;
        final String contextHash;
        final boolean real;
        final Instant endsAt;
        final List<Issued> codes = new ArrayList<>();
        int attempts;
        Status status = Status.PENDING;
        Instant lastSentAt;

        Challenge(String id, Destination to, Purpose purpose, String context, boolean real, Instant endsAt) {
            this.id = id;
            this.to = to;
            this.purpose = purpose;
            this.context = context;
            this.contextHash = hashContext(context);
            this.real = real;
            this.endsAt = endsAt;
        }
    }

    private record Keyed(String fingerprint, String challengeId, Instant at) {
    }

    private final Clock clock;
    private final CodeSettings settings;
    private final RandomGenerator random;
    private final CodeHasher hasher;
    private final Courier courier;
    private final Directory directory;
    private final SlidingWindowLimiter perNumberHour;
    private final SlidingWindowLimiter perNumberDay;
    private final SlidingWindowLimiter perNetwork;
    private final SlidingWindowLimiter perCountry;
    private final SlidingWindowLimiter networkFailures;
    private final Lockout numberLock;
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, String> latest = new ConcurrentHashMap<>();
    private final Map<String, Keyed> keys = new ConcurrentHashMap<>();
    private final Object[] stripes = new Object[STRIPES];

    public CodeService(Clock clock, CodeSettings settings, RandomGenerator random, CodeHasher hasher, Courier courier,
                       Directory directory) {
        Hotp.checkDigits(settings.digits());
        this.clock = clock;
        this.settings = settings;
        this.random = random;
        this.hasher = hasher;
        this.courier = courier;
        this.directory = directory;
        this.perNumberHour = new SlidingWindowLimiter(clock, settings.perNumberHour(), Duration.ofHours(1));
        this.perNumberDay = new SlidingWindowLimiter(clock, settings.perNumberDay(), Duration.ofDays(1));
        this.perNetwork = new SlidingWindowLimiter(clock, settings.perNetworkHour(), Duration.ofHours(1));
        this.perCountry = new SlidingWindowLimiter(clock, settings.textsPerCountryHour(), Duration.ofHours(1));
        this.networkFailures = new SlidingWindowLimiter(clock, settings.networkFailuresHour(), Duration.ofHours(1));
        this.numberLock = new Lockout(clock, new Lockout.Policy(settings.failuresBeforeLock(), settings.lockFor(),
                settings.lockFor().multipliedBy(16), Integer.MAX_VALUE, Duration.ofDays(1)));
        for (int i = 0; i < STRIPES; i++) {
            stripes[i] = new Object();
        }
    }

    /**
     * Starts a challenge and sends its first code. A retry with the same idempotency key, for the same address,
     * returns the same challenge instead of sending again; the key reused for a different purpose or payment is refused.
     */
    public ChallengeView send(SendRequest request) {
        Destination to = Destination.parse(request.channel(), request.destination());
        String context = normalise(request.context());
        if (request.purpose() == Purpose.TRANSACTION && context.isEmpty()) {
            throw new OtpException("A payment code needs the payment details");
        }
        String fingerprint = String.join("\u0000", request.purpose().name(), context);
        String scopedKey = request.key() == null ? null : to.limitKey() + "|" + request.key();
        Challenge challenge;
        Message message;
        synchronized (lock(to)) {
            if (scopedKey != null) {
                Keyed seen = liveKey(scopedKey);
                if (seen != null) {
                    if (!seen.fingerprint().equals(fingerprint)) {
                        throw new OtpException("The key " + request.key() + " was already used for a different request");
                    }
                    Challenge existing = challenges.get(seen.challengeId());
                    if (existing != null) {
                        return view(existing);
                    }
                }
            }
            refuseIfUnsendable(to);
            reserve(to, request.clientIp());
            Instant now = clock.instant();
            boolean real = !request.purpose().needsAccount() || directory.knows(to.channel(), to.address());
            challenge = new Challenge(newId(), to, request.purpose(), context, real, now.plus(settings.lifetime()));
            synchronized (challenge) {
                message = issue(challenge, now);
            }
            challenges.put(challenge.id, challenge);
            supersede(challenge);
            if (scopedKey != null) {
                keys.put(scopedKey, new Keyed(fingerprint, challenge.id, now));
            }
        }
        if (message != null) {
            courier.dispatch(message);
        }
        return view(challenge);
    }

    /** Sends another code for the same challenge. Earlier codes keep working; tries are not restored. */
    public ChallengeView resend(String challengeId, String clientIp) {
        Challenge challenge = challengeId == null ? null : challenges.get(challengeId);
        if (challenge == null) {
            throw new OtpException("This code request has expired. Start again.");
        }
        Message message;
        synchronized (lock(challenge.to)) {
            synchronized (challenge) {
                Instant now = clock.instant();
                switch (challenge.status) {
                    case VERIFIED -> throw new OtpException("This code was already used.");
                    case FAILED -> throw new OtpException("Too many wrong codes. Start again.");
                    case EXPIRED -> throw new OtpException("This code request has expired. Start again.");
                    case PENDING -> {
                        if (!now.isBefore(challenge.endsAt)) {
                            challenge.status = Status.EXPIRED;
                            throw new OtpException("This code request has expired. Start again.");
                        }
                    }
                }
                if (challenge.codes.size() >= settings.maxSends()) {
                    throw new OtpException("We can't send more codes for this request. Start again.");
                }
                Instant allowed = challenge.lastSentAt.plus(cooldown(challenge));
                if (now.isBefore(allowed)) {
                    throw new OtpException("You can ask for another code in " + Waits.describe(Duration.between(now, allowed)));
                }
                refuseIfUnsendable(challenge.to);
                reserve(challenge.to, clientIp);
                message = issue(challenge, now);
            }
        }
        if (message != null) {
            courier.dispatch(message);
        }
        return view(challenge);
    }

    public Verification verify(String challengeId, String code, String clientIp) {
        return verify(challengeId, code, null, clientIp);
    }

    /**
     * Checks a code. {@code context} must repeat the payment details the code was sent for, if any. An unknown
     * challenge reads like an expired one, and a decoy like a real one with a wrong code.
     */
    public Verification verify(String challengeId, String code, String context, String clientIp) {
        String digits = CodeFormat.digits(code, settings.digits());
        String network = Networks.of(clientIp);
        Duration networkWait = networkFailures.waitFor(network);
        if (!networkWait.isZero()) {
            return Verification.locked("Too many wrong codes from this network. Try again in "
                    + Waits.describe(networkWait) + ".");
        }
        Challenge challenge = challengeId == null ? null : challenges.get(challengeId);
        if (challenge == null) {
            networkFailures.record(network);
            return Verification.expired(EXPIRED);
        }
        synchronized (challenge) {
            Instant now = clock.instant();
            switch (challenge.status) {
                case VERIFIED -> {
                    return Verification.used("This code was already used.");
                }
                case FAILED -> {
                    return Verification.locked("Too many wrong codes. Ask for a new one.");
                }
                case EXPIRED -> {
                    return Verification.expired(EXPIRED);
                }
                case PENDING -> {
                }
            }
            String key = challenge.to.limitKey();
            Duration locked = numberLock.lockedFor(key);
            if (!locked.isZero()) {
                return Verification.locked("Too many wrong codes for " + challenge.to.masked() + ". Try again in "
                        + Waits.describe(locked) + ".");
            }
            List<Issued> live = challenge.codes.stream().filter(issued -> now.isBefore(issued.expiresAt())).toList();
            if (live.isEmpty()) {
                challenge.status = Status.EXPIRED;
                return Verification.expired(EXPIRED);
            }
            byte[] candidate = hasher.hash(challenge.id, challenge.purpose.name(), hashContext(normalise(context)), digits);
            boolean match = false;
            for (Issued issued : live) {
                match |= CodeHasher.same(issued.hash(), candidate);
            }
            if (match && challenge.real) {
                challenge.status = Status.VERIFIED;
                numberLock.succeed(key);
                return Verification.verified("Code accepted.");
            }
            challenge.attempts++;
            networkFailures.record(network);
            int beforeLock = numberLock.fail(key);
            int left = settings.maxAttempts() - challenge.attempts;
            if (left == 0) {
                challenge.status = Status.FAILED;
                return Verification.locked("That code is wrong, and that was the last try. Ask for a new code.");
            }
            if (beforeLock == 0) {
                return Verification.locked("That code is wrong. Too many wrong codes for " + challenge.to.masked()
                        + ": try again in " + Waits.describe(numberLock.lockedFor(key)) + ".");
            }
            return Verification.wrong(left, "That code is wrong. " + left + (left == 1 ? " try" : " tries") + " left.");
        }
    }

    /**
     * Forgets challenges that have ended, idempotency keys past their time, limiter logs that aged out and locks that
     * expired a day ago. Returns the challenges forgotten.
     */
    public int sweep() {
        Instant now = clock.instant();
        int forgotten = 0;
        for (Challenge challenge : challenges.values()) {
            if (!now.isBefore(challenge.endsAt)) {
                challenges.remove(challenge.id);
                latest.remove(challenge.to.limitKey() + "|" + challenge.purpose, challenge.id);
                courier.forget(challenge.id);
                forgotten++;
            }
        }
        keys.values().removeIf(keyed -> !now.isBefore(keyed.at().plus(settings.keyTtl())));
        List.of(perNumberHour, perNumberDay, perNetwork, perCountry, networkFailures).forEach(SlidingWindowLimiter::sweep);
        numberLock.sweep();
        return forgotten;
    }

    public int size() {
        return challenges.size();
    }

    /** The challenges' invariants, checked at rest. Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        for (Challenge challenge : challenges.values()) {
            synchronized (challenge) {
                String me = "Challenge " + challenge.id;
                if (challenge.attempts > settings.maxAttempts()) {
                    problems.add(me + " allowed " + challenge.attempts + " tries");
                }
                if (challenge.codes.isEmpty() || challenge.codes.size() > settings.maxSends()) {
                    problems.add(me + " holds " + challenge.codes.size() + " codes");
                }
                if ((challenge.status == Status.FAILED) != (challenge.attempts == settings.maxAttempts())) {
                    problems.add(me + " is " + challenge.status + " after " + challenge.attempts + " tries");
                }
                if (!challenge.real && challenge.status == Status.VERIFIED) {
                    problems.add(me + " is a decoy but was verified");
                }
                int sent = courier.receipts(challenge.id).size();
                if (sent != (challenge.real ? challenge.codes.size() : 0)) {
                    problems.add(me + " issued " + challenge.codes.size() + " codes but sent " + sent + " messages");
                }
            }
        }
        return problems;
    }

    // ---- internals -------------------------------------------------------------------------------------------------

    /** Draws a code, stores its hash, and returns the message to send, or null for a decoy. Caller holds the monitor. */
    private Message issue(Challenge challenge, Instant now) {
        challenge.lastSentAt = now;
        Instant expires = now.plus(settings.ttl());
        if (expires.isAfter(challenge.endsAt)) {
            expires = challenge.endsAt;
        }
        if (!challenge.real) {
            byte[] noise = new byte[32];
            random.nextBytes(noise);
            challenge.codes.add(new Issued(noise, expires));
            return null;
        }
        String code = CodeFormat.pad(random.nextInt(Hotp.codes(settings.digits())), settings.digits());
        challenge.codes.add(new Issued(hasher.hash(challenge.id, challenge.purpose.name(), challenge.contextHash, code),
                expires));
        String text = Templates.text(challenge.to.channel(), challenge.purpose, code, challenge.context, settings);
        return new Message(newId(), challenge.id, challenge.to.channel(), challenge.to.address(), text);
    }

    private Duration cooldown(Challenge challenge) {
        return settings.resendCooldown().multipliedBy(1L << (challenge.codes.size() - 1));
    }

    /** A new challenge replaces the address's earlier one for the same purpose: its codes stop working. */
    private void supersede(Challenge challenge) {
        String previous = latest.put(challenge.to.limitKey() + "|" + challenge.purpose, challenge.id);
        Challenge old = previous == null ? null : challenges.get(previous);
        if (old != null) {
            synchronized (old) {
                if (old.status == Status.PENDING) {
                    old.status = Status.EXPIRED;
                }
            }
        }
    }

    private void refuseIfUnsendable(Destination to) {
        Duration locked = numberLock.lockedFor(to.limitKey());
        if (!locked.isZero()) {
            throw new OtpException("Too many wrong codes for " + to.masked() + ". Try again in " + Waits.describe(locked) + ".");
        }
        if (!courier.available(to.channel())) {
            throw new OtpException(to.channel() == Channel.SMS
                    ? "We can't send texts right now. Use email or your authenticator app."
                    : "We can't send emails right now. Use your authenticator app, or try again soon.");
        }
    }

    /** Takes a slot from every limit, or none: a refusal gives back what the earlier limits granted. */
    private void reserve(Destination to, String clientIp) {
        List<SlidingWindowLimiter.Reservation> granted = new ArrayList<>();
        try {
            take(granted, perNumberHour, to.limitKey(), "We've sent several codes to " + to.masked() + ". Try again in ");
            take(granted, perNumberDay, to.limitKey(), "We've sent several codes to " + to.masked() + ". Try again in ");
            take(granted, perNetwork, Networks.of(clientIp), "Too many code requests from this network. Try again in ");
            if (to.channel() == Channel.SMS) {
                SlidingWindowLimiter.Reservation country = perCountry.reserve(to.callingCode());
                if (!country.granted()) {
                    throw new OtpException("We can't send texts to +" + to.callingCode()
                            + " numbers right now. Use email or your authenticator app.");
                }
                granted.add(country);
            }
        } catch (OtpException refused) {
            granted.forEach(SlidingWindowLimiter.Reservation::cancelIfGranted);
            throw refused;
        }
    }

    private static void take(List<SlidingWindowLimiter.Reservation> granted, SlidingWindowLimiter limiter, String key,
                             String refusal) {
        SlidingWindowLimiter.Reservation reservation = limiter.reserve(key);
        if (!reservation.granted()) {
            throw new OtpException(refusal + Waits.describe(reservation.retryAfter()) + ".");
        }
        granted.add(reservation);
    }

    private Keyed liveKey(String key) {
        Keyed keyed = keys.get(key);
        if (keyed != null && !clock.instant().isBefore(keyed.at().plus(settings.keyTtl()))) {
            keys.remove(key, keyed);
            return null;
        }
        return keyed;
    }

    private Object lock(Destination to) {
        return stripes[Math.floorMod(to.limitKey().hashCode(), STRIPES)];
    }

    private String newId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base32.encode(bytes, false).toLowerCase(Locale.ROOT);
    }

    private static String normalise(String context) {
        return context == null ? "" : context.strip().replaceAll("\\s+", " ");
    }

    private static String hashContext(String context) {
        if (context.isEmpty()) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(context.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private ChallengeView view(Challenge challenge) {
        synchronized (challenge) {
            Instant expires = challenge.codes.get(challenge.codes.size() - 1).expiresAt();
            Instant resendAt = challenge.codes.size() >= settings.maxSends()
                    ? null : challenge.lastSentAt.plus(cooldown(challenge));
            return new ChallengeView(challenge.id, challenge.to.channel(), challenge.purpose, challenge.to.masked(),
                    expires, resendAt, challenge.codes.size());
        }
    }
}
