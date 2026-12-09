package com.lld.bookstore.digital;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.model.Isbn;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * Each customer's e-book licences and reading devices. An e-book has no stock: what must not happen twice is one
 * customer buying the same e-book, so a checkout first <em>claims</em> the licence (pending), and the claim becomes
 * active when payment succeeds or is released when it fails. Everything about one customer changes under that
 * customer's account lock: claims, refunds, devices and downloads, so a refund and a download cannot both win.
 */
public final class Library {

    public static final int MAX_DEVICES = 5;
    /** Devices that can be removed per {@link #REMOVAL_WINDOW}, so one account cannot be rotated across many readers. */
    public static final int MAX_REMOVALS = 2;
    public static final Duration REMOVAL_WINDOW = Duration.ofDays(30);
    public static final Duration LINK_LIFETIME = Duration.ofMinutes(5);

    public enum LicenseStatus { PENDING, ACTIVE, REVOKED }

    /** A licence as callers see it. */
    public record License(Isbn isbn, String orderId, LicenseStatus status, Instant grantedAt, int downloads,
                          Set<String> devices) {
    }

    /** Guarded by its account. */
    private static final class Entry {
        final Isbn isbn;
        final String orderId;
        LicenseStatus status = LicenseStatus.PENDING;
        Instant grantedAt;
        int downloads;
        final Set<String> devices = new TreeSet<>();

        Entry(Isbn isbn, String orderId) {
            this.isbn = isbn;
            this.orderId = orderId;
        }

        License view() {
            return new License(isbn, orderId, status, grantedAt, downloads, Set.copyOf(devices));
        }
    }

    /** One customer's licences and devices; guarded by itself. */
    private static final class Account {
        final Map<Isbn, Entry> licenses = new HashMap<>();
        final Set<String> devices = new LinkedHashSet<>();
        final Deque<Instant> removals = new ArrayDeque<>();
    }

    private final CatalogService catalog;
    private final Clock clock;
    private final LinkSigner signer;
    private final RandomGenerator random;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();
    /** Ids of links already used, kept until the links expire. */
    private final Map<String, Instant> usedLinks = new ConcurrentHashMap<>();

    public Library(CatalogService catalog, Clock clock, LinkSigner signer, RandomGenerator random) {
        this.catalog = catalog;
        this.clock = clock;
        this.signer = signer;
        this.random = random;
    }

    public LinkSigner signer() {
        return signer;
    }

    /** Reserves the licence for a checkout; refuses an e-book the customer owns or is already buying. */
    public void claim(String customerId, Isbn isbn, String orderId) {
        Account account = account(customerId);
        synchronized (account) {
            Entry entry = account.licenses.get(isbn);
            if (entry != null && entry.status == LicenseStatus.ACTIVE) {
                throw new BookstoreException("You already own " + catalog.describe(isbn));
            }
            if (entry != null && entry.status == LicenseStatus.PENDING) {
                throw new BookstoreException(catalog.describe(isbn) + " is already being bought in order " + entry.orderId);
            }
            account.licenses.put(isbn, new Entry(isbn, orderId));
        }
    }

    /** Payment went through: the claim becomes the customer's licence. */
    public void grant(String customerId, Isbn isbn, String orderId) {
        Account account = account(customerId);
        synchronized (account) {
            Entry entry = account.licenses.get(isbn);
            if (entry == null || entry.status != LicenseStatus.PENDING || !entry.orderId.equals(orderId)) {
                throw new IllegalStateException("Order " + orderId + " has no pending claim on " + isbn);
            }
            entry.status = LicenseStatus.ACTIVE;
            entry.grantedAt = clock.instant();
        }
    }

    /** The checkout failed or the preorder was cancelled: the claim goes. A no-op when this order holds no claim. */
    public void release(String customerId, Isbn isbn, String orderId) {
        Account account = account(customerId);
        synchronized (account) {
            Entry entry = account.licenses.get(isbn);
            if (entry != null && entry.status == LicenseStatus.PENDING && entry.orderId.equals(orderId)) {
                account.licenses.remove(isbn);
            }
        }
    }

    /** Takes back a refunded e-book unless it has been downloaded; check and revocation are one step. */
    public void revokeUnlessDownloaded(String customerId, Isbn isbn, String orderId) {
        Account account = account(customerId);
        synchronized (account) {
            Entry entry = account.licenses.get(isbn);
            if (entry == null || entry.status != LicenseStatus.ACTIVE || !entry.orderId.equals(orderId)) {
                throw new IllegalStateException("Order " + orderId + " has no active licence for " + isbn);
            }
            if (entry.downloads > 0) {
                throw new BookstoreException(catalog.describe(isbn) + " has been downloaded, so it can no longer be returned");
            }
            entry.status = LicenseStatus.REVOKED;
        }
    }

    public boolean owns(String customerId, Isbn isbn) {
        return license(customerId, isbn).map(l -> l.status() == LicenseStatus.ACTIVE).orElse(false);
    }

    public Optional<License> license(String customerId, Isbn isbn) {
        Account account = account(customerId);
        synchronized (account) {
            return Optional.ofNullable(account.licenses.get(isbn)).map(Entry::view);
        }
    }

    public List<License> licenses(String customerId) {
        Account account = account(customerId);
        synchronized (account) {
            return account.licenses.values().stream().map(Entry::view).sorted(Comparator.comparing(License::isbn)).toList();
        }
    }

    public List<String> customers() {
        return accounts.keySet().stream().sorted().toList();
    }

    public List<String> devices(String customerId) {
        Account account = account(customerId);
        synchronized (account) {
            return List.copyOf(account.devices);
        }
    }

    public void registerDevice(String customerId, String deviceId) {
        if (deviceId == null || deviceId.isBlank() || deviceId.contains("\n")) {
            throw new IllegalArgumentException("A device needs a one-line id");
        }
        Account account = account(customerId);
        synchronized (account) {
            if (account.devices.contains(deviceId)) {
                return;
            }
            if (account.devices.size() >= MAX_DEVICES) {
                throw new BookstoreException("You have " + MAX_DEVICES + " devices already: remove one to add " + deviceId);
            }
            account.devices.add(deviceId);
        }
    }

    /** Removes a device; at most {@link #MAX_REMOVALS} in any {@link #REMOVAL_WINDOW} (a sliding window). */
    public void removeDevice(String customerId, String deviceId) {
        Account account = account(customerId);
        synchronized (account) {
            if (!account.devices.contains(deviceId)) {
                throw new BookstoreException("Device " + deviceId + " is not registered");
            }
            Instant now = clock.instant();
            while (!account.removals.isEmpty() && !account.removals.peekFirst().isAfter(now.minus(REMOVAL_WINDOW))) {
                account.removals.pollFirst();
            }
            if (account.removals.size() >= MAX_REMOVALS) {
                LocalDate next = LocalDate.ofInstant(account.removals.peekFirst().plus(REMOVAL_WINDOW), ZoneOffset.UTC);
                throw new BookstoreException("You can remove " + MAX_REMOVALS + " devices every 30 days; the next removal is possible on " + next);
            }
            account.devices.remove(deviceId);
            account.removals.addLast(now);
        }
    }

    /** A signed link, valid for {@link #LINK_LIFETIME} and usable once, to download an owned e-book to a device. */
    public String downloadLink(String customerId, Isbn isbn, String deviceId) {
        Account account = account(customerId);
        synchronized (account) {
            Entry entry = account.licenses.get(isbn);
            if (entry == null || entry.status != LicenseStatus.ACTIVE) {
                throw new BookstoreException(catalog.describe(isbn) + " is not in your library");
            }
            if (!account.devices.contains(deviceId)) {
                throw new BookstoreException("Register device " + deviceId + " before downloading to it");
            }
        }
        byte[] id = new byte[12];
        random.nextBytes(id);
        return signer.sign(new LinkClaims(customerId, isbn, deviceId,
                clock.instant().plus(LINK_LIFETIME).getEpochSecond(), Base64.getUrlEncoder().withoutPadding().encodeToString(id)));
    }

    /**
     * What the download server does with a link: verify the signature, refuse it once expired, check that the licence
     * and device are still good (a stateless link cannot be revoked, so this check is what makes a refund stick), mark
     * the link used, and record the download.
     */
    public Download redeem(String link) {
        LinkClaims claims = signer.verify(link);
        if (clock.instant().getEpochSecond() >= claims.expiresAt()) {
            throw new BookstoreException("This download link has expired: ask for a new one");
        }
        Account account = account(claims.customerId());
        String orderId;
        synchronized (account) {
            Entry entry = account.licenses.get(claims.isbn());
            if (entry == null || entry.status != LicenseStatus.ACTIVE) {
                throw new BookstoreException(catalog.describe(claims.isbn()) + " is no longer in your library");
            }
            if (!account.devices.contains(claims.deviceId())) {
                throw new BookstoreException("Device " + claims.deviceId() + " is no longer registered");
            }
            if (usedLinks.putIfAbsent(claims.nonce(), Instant.ofEpochSecond(claims.expiresAt())) != null) {
                throw new BookstoreException("This download link has already been used");
            }
            entry.downloads++;
            entry.devices.add(claims.deviceId());
            orderId = entry.orderId;
        }
        return new Download(claims.isbn(), claims.deviceId(), "Licensed to " + claims.customerId() + " (order " + orderId + ")");
    }

    /** Forgets used links once they have expired (they are refused as expired anyway), so memory stays bounded. */
    public int sweepUsedLinks() {
        Instant now = clock.instant();
        int before = usedLinks.size();
        usedLinks.values().removeIf(expiry -> !expiry.isAfter(now));
        return before - usedLinks.size();
    }

    private Account account(String customerId) {
        return accounts.computeIfAbsent(customerId, c -> new Account());
    }
}
