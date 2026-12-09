package com.lld.socialmedia.user;

import com.lld.socialmedia.SocialException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Registration and activity. Handles are case-insensitive: "Ann" and "ann" are the same user. */
public final class UserService {

    private static final Pattern HANDLE = Pattern.compile("[a-z0-9_]{3,15}");

    private static final class Account {
        final User user;
        volatile Instant lastActive;

        Account(User user) {
            this.user = user;
            this.lastActive = user.joinedAt();
        }
    }

    private final Clock clock;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();

    public UserService(Clock clock) {
        this.clock = clock;
    }

    public User register(String handle, String displayName) {
        String key = canonical(handle);
        if (!HANDLE.matcher(key).matches()) {
            throw new SocialException("A handle is 3 to 15 letters, digits or underscores, not \"" + handle + "\"");
        }
        if (displayName == null || displayName.isBlank() || displayName.strip().length() > 50) {
            throw new SocialException("A display name is 1 to 50 characters");
        }
        User user = new User(key, displayName.strip(), clock.instant());
        if (accounts.putIfAbsent(key, new Account(user)) != null) {
            throw new SocialException("The handle @" + key + " is taken");
        }
        return user;
    }

    /** "@Ann" and "ann" both become "ann". */
    public String canonical(String handle) {
        if (handle == null) {
            throw new SocialException("A handle is needed");
        }
        String stripped = handle.strip();
        return (stripped.startsWith("@") ? stripped.substring(1) : stripped).toLowerCase(Locale.ROOT);
    }

    public User user(String handle) {
        return account(handle).user;
    }

    public boolean exists(String handle) {
        return handle != null && accounts.containsKey(canonical(handle));
    }

    /** Records that the user is using the app now. */
    public void touch(String handle) {
        account(handle).lastActive = clock.instant();
    }

    /** True when the user has not used the app for {@code after}: such users get no pushed posts. */
    public boolean inactive(String handle, Duration after) {
        return account(handle).lastActive.isBefore(clock.instant().minus(after));
    }

    private Account account(String handle) {
        Account account = accounts.get(canonical(handle));
        if (account == null) {
            throw new SocialException("There is no user @" + canonical(handle));
        }
        return account;
    }
}
