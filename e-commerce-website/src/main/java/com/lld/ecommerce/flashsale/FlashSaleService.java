package com.lld.ecommerce.flashsale;

import com.lld.ecommerce.CommerceException;
import com.lld.ecommerce.ShopSettings;
import com.lld.ecommerce.inventory.InventoryService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Flash sales: many buyers, few units, one instant. A sale's units are set aside in the inventory as a pool when it
 * is scheduled, so ordinary orders cannot take them and the sale cannot sell more than exists. Buyers first
 * <em>claim</em> a unit (cheap and lock-free: a rate limit, a per-customer limit, then one compare-and-set on a
 * sharded counter), and only then check out, with the claim, through the normal checkout. A claim nobody checks out
 * in time expires and its unit goes back to the sale.
 * <p>
 * Invariant, for every sale: the units in its pool = units nobody has claimed + units held by claims that are
 * active or checking out. A claim is marked as checking out when its checkout reserves stock, not when the card is
 * charged, so a slow payment can never lose its unit to the sweeper.
 */
public final class FlashSaleService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private static final class Sale {
        final FlashSale config;
        final String poolId;
        final ShardedCounter unclaimed;
        boolean ended; // guarded by this

        Sale(FlashSale config, String poolId, ShardedCounter unclaimed) {
            this.config = config;
            this.poolId = poolId;
            this.unclaimed = unclaimed;
        }
    }

    /** A claim's status and the checkout using it, swapped as one value by compare-and-set. */
    private record Holding(ClaimStatus status, String checkoutId) {
    }

    private static final class Claim {
        final String id;
        final Sale sale;
        final String customerId;
        final int shard;
        final Instant expiresAt;
        final AtomicReference<Holding> holding = new AtomicReference<>(new Holding(ClaimStatus.ACTIVE, null));

        Claim(String id, Sale sale, String customerId, int shard, Instant expiresAt) {
            this.id = id;
            this.sale = sale;
            this.customerId = customerId;
            this.shard = shard;
            this.expiresAt = expiresAt;
        }
    }

    private final Clock clock;
    private final InventoryService inventory;
    private final ShopSettings settings;
    private final Map<String, Sale> sales = new ConcurrentHashMap<>();
    private final Map<String, Claim> claims = new ConcurrentHashMap<>();
    private final Map<String, Integer> perCustomer = new ConcurrentHashMap<>();
    private final Map<String, TokenBucket> attempts = new ConcurrentHashMap<>();
    private final AtomicLong claimNumbers = new AtomicLong();

    public FlashSaleService(Clock clock, InventoryService inventory, ShopSettings settings) {
        this.clock = clock;
        this.inventory = inventory;
        this.settings = settings;
    }

    /** Sets the sale's units aside now; refused if the warehouses do not have them free. */
    public SaleView schedule(FlashSale sale) {
        if (sales.containsKey(sale.id())) {
            throw new IllegalArgumentException("Sale " + sale.id() + " already exists");
        }
        String poolId = "sale-" + sale.id();
        inventory.reservePool(poolId, sale.sku(), sale.units());
        Sale state = new Sale(sale, poolId, new ShardedCounter(sale.units(), settings.saleShards()));
        sales.put(sale.id(), state);
        return view(state);
    }

    /**
     * Claims one unit for the customer. Checked in order of cost: the rate limit, the sale's hours, a sold-out
     * check that needs no bookkeeping, the per-customer limit, and finally the compare-and-set that takes the unit.
     */
    public ClaimView claim(String saleId, String customerId) {
        Sale sale = saleState(saleId);
        Instant now = clock.instant();
        TokenBucket bucket = attempts.computeIfAbsent(customerId, c -> new TokenBucket(settings.claimBurst(), settings.claimRefill(), now));
        if (!bucket.tryTake(now)) {
            throw new CommerceException("Too many attempts; please wait a moment and try again");
        }
        if (now.isBefore(sale.config.start())) {
            throw new CommerceException("The sale starts at " + TIME.format(sale.config.start()));
        }
        if (!now.isBefore(sale.config.end())) {
            throw new CommerceException("The sale has ended");
        }
        if (sale.unclaimed.isEmpty()) {
            throw soldOut();
        }
        String key = key(sale, customerId);
        int limit = sale.config.perCustomerLimit();
        perCustomer.compute(key, (k, held) -> {
            int count = held == null ? 0 : held;
            if (count >= limit) {
                throw new CommerceException("The limit is " + limit + " per customer, and you already have " + count);
            }
            return count + 1;
        });
        int shard = sale.unclaimed.tryTake(ThreadLocalRandom.current().nextInt(sale.unclaimed.shardCount()));
        if (shard < 0) {
            perCustomer.computeIfPresent(key, (k, count) -> count <= 1 ? null : count - 1);
            throw soldOut();
        }
        Claim claim = new Claim("C" + claimNumbers.incrementAndGet(), sale, customerId, shard, now.plus(settings.claimHold()));
        claims.put(claim.id, claim);
        return view(claim);
    }

    /**
     * Called by checkout when it reserves stock: the claim must be the customer's, active and unexpired, and from
     * now on it cannot expire. Repeating the call for the same checkout is safe.
     */
    public ClaimView beginCheckout(String claimId, String customerId, String checkoutId) {
        Claim claim = claims.get(claimId);
        if (claim == null || !claim.customerId.equals(customerId)) {
            throw new CommerceException("You have no flash-sale claim " + claimId);
        }
        while (true) {
            Holding held = claim.holding.get();
            if (held.status() == ClaimStatus.CHECKING_OUT && checkoutId.equals(held.checkoutId())) {
                return view(claim);
            }
            if (held.status() != ClaimStatus.ACTIVE) {
                throw new CommerceException("Flash-sale claim " + claimId + " is " + held.status().label());
            }
            if (!clock.instant().isBefore(claim.expiresAt)) {
                throw new CommerceException("Flash-sale claim " + claimId + " has expired");
            }
            if (claim.holding.compareAndSet(held, new Holding(ClaimStatus.CHECKING_OUT, checkoutId))) {
                return view(claim);
            }
        }
    }

    /** The checkout failed: the claim is the customer's again until it expires. Only the checkout using it can do this. */
    public void abortCheckout(String claimId, String checkoutId) {
        Claim claim = find(claimId);
        Holding held = claim.holding.get();
        if (held.status() == ClaimStatus.CHECKING_OUT && checkoutId.equals(held.checkoutId())) {
            claim.holding.compareAndSet(held, new Holding(ClaimStatus.ACTIVE, null));
        }
    }

    /** The order is placed, and the unit has moved from the sale's pool into the order. Safe to repeat. */
    public void completeCheckout(String claimId, String checkoutId) {
        Claim claim = find(claimId);
        Holding held = claim.holding.get();
        if (held.status() == ClaimStatus.SPENT && checkoutId.equals(held.checkoutId())) {
            return;
        }
        if (held.status() != ClaimStatus.CHECKING_OUT || !checkoutId.equals(held.checkoutId())
                || !claim.holding.compareAndSet(held, new Holding(ClaimStatus.SPENT, checkoutId))) {
            throw new IllegalStateException("Claim " + claimId + " is not being checked out by " + checkoutId);
        }
    }

    /** The sweeper: active claims past their time expire, and their units go back. Returns how many expired. */
    public int expireClaims() {
        Instant now = clock.instant();
        int expired = 0;
        for (Claim claim : claims.values()) {
            Holding held = claim.holding.get();
            if (held.status() != ClaimStatus.ACTIVE || now.isBefore(claim.expiresAt)) {
                continue;
            }
            if (!claim.holding.compareAndSet(held, new Holding(ClaimStatus.EXPIRED, null))) {
                continue;
            }
            perCustomer.computeIfPresent(key(claim.sale, claim.customerId), (k, count) -> count <= 1 ? null : count - 1);
            giveBack(claim.sale, claim.shard);
            expired++;
        }
        return expired;
    }

    /**
     * Closes sales whose time is up: their unclaimed units go back to general stock at once. Claims still open keep
     * their units until they are checked out or expire.
     */
    public int closeEndedSales() {
        Instant now = clock.instant();
        int closed = 0;
        for (Sale sale : sales.values()) {
            if (now.isBefore(sale.config.end())) {
                continue;
            }
            int left;
            synchronized (sale) {
                if (sale.ended) {
                    continue;
                }
                sale.ended = true;
                left = sale.unclaimed.drain();
            }
            if (left > 0) {
                inventory.releaseFromPool(sale.poolId, left);
            }
            closed++;
        }
        return closed;
    }

    public SaleView sale(String saleId) {
        return view(saleState(saleId));
    }

    public ClaimView claim(String claimId) {
        return view(find(claimId));
    }

    /** The scrubber: each pool holds exactly the unclaimed units plus the open claims, and the limits count right. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        Map<String, Integer> open = new HashMap<>();
        Map<String, Integer> counted = new HashMap<>();
        for (Claim claim : claims.values()) {
            ClaimStatus status = claim.holding.get().status();
            if (status == ClaimStatus.ACTIVE || status == ClaimStatus.CHECKING_OUT) {
                open.merge(claim.sale.config.id(), 1, Integer::sum);
            }
            if (status != ClaimStatus.EXPIRED) {
                counted.merge(key(claim.sale, claim.customerId), 1, Integer::sum);
            }
        }
        for (Sale sale : sales.values()) {
            synchronized (sale) {
                int pool = inventory.poolUnits(sale.poolId);
                int unclaimed = sale.unclaimed.total();
                int claimed = open.getOrDefault(sale.config.id(), 0);
                if (pool != unclaimed + claimed) {
                    problems.add("Flash sale " + sale.config.id() + ": the pool holds " + pool + ", but " + unclaimed
                            + " are unclaimed and " + claimed + " are held by open claims");
                }
                if (sale.ended && unclaimed != 0) {
                    problems.add("Flash sale " + sale.config.id() + " has ended but still offers " + unclaimed);
                }
            }
        }
        if (!counted.equals(perCustomer)) {
            problems.add("Claims counted per customer " + perCustomer + " do not match the claims " + counted);
        }
        return problems;
    }

    private void giveBack(Sale sale, int shard) {
        synchronized (sale) {
            if (!sale.ended) {
                sale.unclaimed.giveBack(shard);
                return;
            }
        }
        inventory.releaseFromPool(sale.poolId, 1);
    }

    private static CommerceException soldOut() {
        return new CommerceException("Sold out for now: unpaid claims expire after a few minutes, so units may come back");
    }

    private static String key(Sale sale, String customerId) {
        return sale.config.id() + "/" + customerId;
    }

    private Sale saleState(String saleId) {
        Sale sale = sales.get(saleId);
        if (sale == null) {
            throw new CommerceException("There is no sale " + saleId);
        }
        return sale;
    }

    private Claim find(String claimId) {
        Claim claim = claims.get(claimId);
        if (claim == null) {
            throw new IllegalArgumentException("There is no claim " + claimId);
        }
        return claim;
    }

    private static SaleView view(Sale sale) {
        boolean ended;
        synchronized (sale) {
            ended = sale.ended;
        }
        FlashSale config = sale.config;
        return new SaleView(config.id(), config.sku(), config.price(), config.units(), sale.unclaimed.total(), ended);
    }

    private static ClaimView view(Claim claim) {
        Holding held = claim.holding.get();
        FlashSale config = claim.sale.config;
        return new ClaimView(claim.id, config.id(), claim.customerId, config.sku(), config.price(), claim.sale.poolId,
                claim.expiresAt, held.status(), held.checkoutId());
    }
}
