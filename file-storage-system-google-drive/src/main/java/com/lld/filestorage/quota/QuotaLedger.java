package com.lld.filestorage.quota;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Storage used by each person, against their limit. An upload reserves its size when it starts, so uploads
 * running at the same time can never add up to more than the limit; committing turns the reservation into use.
 * Each account is changed under its own monitor.
 */
public final class QuotaLedger {

    public record Usage(long limit, long used, long reserved) {

        public long free() {
            return limit - used - reserved;
        }
    }

    private static final class Account {

        private final long limit;
        private long used;
        private long reserved;

        private Account(long limit) {
            this.limit = limit;
        }
    }

    private final Map<String, Account> accounts = new ConcurrentHashMap<>();

    public void open(String userId, long limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("A storage limit cannot be negative");
        }
        if (accounts.putIfAbsent(userId, new Account(limit)) != null) {
            throw new IllegalStateException("Account " + userId + " already exists");
        }
    }

    /** Reserves bytes for an upload if they fit beside what is used and already reserved. */
    public boolean reserve(String userId, long bytes) {
        Account account = account(userId);
        synchronized (account) {
            if (account.used + account.reserved + bytes > account.limit) {
                return false;
            }
            account.reserved += bytes;
            return true;
        }
    }

    /** Ends a reservation of {@code reserved} bytes and adds {@code used} bytes of use. */
    public void settle(String userId, long reserved, long used) {
        Account account = account(userId);
        synchronized (account) {
            if (reserved > account.reserved) {
                throw new IllegalStateException("Only " + account.reserved + " bytes are reserved for " + userId);
            }
            account.reserved -= reserved;
            account.used += used;
        }
    }

    public void release(String userId, long reserved) {
        settle(userId, reserved, 0);
    }

    /** Adds use at once if it fits: copies, restored versions, ownership transfers. */
    public boolean charge(String userId, long bytes) {
        Account account = account(userId);
        synchronized (account) {
            if (account.used + account.reserved + bytes > account.limit) {
                return false;
            }
            account.used += bytes;
            return true;
        }
    }

    public void credit(String userId, long bytes) {
        Account account = account(userId);
        synchronized (account) {
            if (bytes > account.used) {
                throw new IllegalStateException(userId + " uses only " + account.used + " bytes");
            }
            account.used -= bytes;
        }
    }

    public Usage usage(String userId) {
        Account account = account(userId);
        synchronized (account) {
            return new Usage(account.limit, account.used, account.reserved);
        }
    }

    private Account account(String userId) {
        Account account = accounts.get(userId);
        if (account == null) {
            throw new IllegalStateException("No storage account for " + userId);
        }
        return account;
    }
}
