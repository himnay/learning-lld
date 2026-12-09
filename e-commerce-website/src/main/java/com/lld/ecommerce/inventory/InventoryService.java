package com.lld.ecommerce.inventory;

import com.lld.ecommerce.OutOfStockException;
import com.lld.ecommerce.OutOfStockException.Shortage;
import com.lld.ecommerce.model.Location;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Stock per product and warehouse, and the reservations that hold it. For every product and warehouse,
 * {@code 0 <= reserved <= onHand}, and {@code reserved} is exactly what the live reservations hold there.
 * <p>
 * Each product has one lock. An operation locks every product it touches, in sku order, so two checkouts that share
 * products can never deadlock, and a reservation of several products is taken whole or not at all. A reservation's
 * fields are guarded by the locks of all its products, a set fixed when it is made: changing its status takes them
 * all, while changing one product's units (a parcel ships) takes that product's lock alone.
 * <p>
 * Expiry is lazy: a hold past its time still holds its units until the sweeper reclaims them, so it can still be
 * committed; nobody else could have taken those units in the meantime.
 */
public final class InventoryService {

    private static final class Level {
        final Warehouse warehouse;
        int onHand;
        int reserved;

        Level(Warehouse warehouse) {
            this.warehouse = warehouse;
        }

        int available() {
            return onHand - reserved;
        }
    }

    private static final class SkuStock {
        final ReentrantLock lock = new ReentrantLock();
        final Map<String, Level> levels = new LinkedHashMap<>(); // by warehouse id; guarded by lock
    }

    private record Key(String sku, String warehouseId) {
    }

    private static final class Reservation {
        final String id;
        final List<LineRequest> lines;
        final Location shipTo;
        final PoolTake pending;
        final List<String> skus;
        final Map<Key, Integer> units = new LinkedHashMap<>();
        volatile ReservationStatus status;
        Instant expiresAt;

        Reservation(String id, List<LineRequest> lines, Location shipTo, PoolTake pending, Collection<String> skus,
                    ReservationStatus status) {
            this.id = id;
            this.lines = List.copyOf(lines);
            this.shipTo = shipTo;
            this.pending = pending;
            this.skus = List.copyOf(new TreeSet<>(skus));
            this.status = status;
        }
    }

    private final Clock clock;
    private final AllocationStrategy strategy;
    private final Map<String, Warehouse> warehouses = new ConcurrentHashMap<>();
    private final Map<String, SkuStock> stock = new ConcurrentHashMap<>();
    private final Map<String, Reservation> reservations = new ConcurrentHashMap<>();

    public InventoryService(Clock clock, AllocationStrategy strategy) {
        this.clock = clock;
        this.strategy = strategy;
    }

    public Warehouse addWarehouse(String id, String name, Location location) {
        Warehouse warehouse = new Warehouse(id, name, location);
        if (warehouses.putIfAbsent(id, warehouse) != null) {
            throw new IllegalArgumentException("Warehouse " + id + " already exists");
        }
        return warehouse;
    }

    public Warehouse warehouse(String id) {
        Warehouse warehouse = warehouses.get(id);
        if (warehouse == null) {
            throw new IllegalArgumentException("There is no warehouse " + id);
        }
        return warehouse;
    }

    public AllocationStrategy strategy() {
        return strategy;
    }

    /** Goods arrive at a warehouse: a delivery from a supplier, or a return fit to sell again. */
    public void receive(String sku, String warehouseId, int quantity) {
        positive(quantity);
        Warehouse warehouse = warehouse(warehouseId);
        locked(List.of(sku), () -> {
            level(sku, warehouse).onHand += quantity;
            return null;
        });
    }

    public StockView stock(String sku, String warehouseId) {
        Warehouse warehouse = warehouse(warehouseId);
        return locked(List.of(sku), () -> {
            Level level = stock(sku).levels.get(warehouse.id());
            return level == null ? new StockView(sku, warehouseId, 0, 0) : new StockView(sku, warehouseId, level.onHand, level.reserved);
        });
    }

    /** Units of a product that can still be promised, over all warehouses. */
    public int available(String sku) {
        return locked(List.of(sku), () -> stock(sku).levels.values().stream().mapToInt(Level::available).sum());
    }

    /**
     * Holds stock for the lines until {@code hold} has passed, splitting them over warehouses with the allocation
     * strategy: all lines or none, and a refusal names every short line. A repeated call for a live reservation
     * returns it unchanged. {@code pending}, if given, names pool units that join this reservation when it is
     * committed.
     */
    public ReservationView reserve(String id, List<LineRequest> lines, Location shipTo, Duration hold, PoolTake pending) {
        Set<String> skus = new TreeSet<>();
        for (LineRequest line : lines) {
            if (!skus.add(line.sku())) {
                throw new IllegalArgumentException("Product " + line.sku() + " appears twice");
            }
        }
        if (pending != null) {
            skus.add(pending.sku());
        }
        return locked(skus, () -> {
            Reservation known = reservations.get(id);
            if (known != null) {
                if (!known.skus.equals(List.copyOf(skus))) {
                    throw new IllegalStateException("Reservation " + id + " was made for other products");
                }
                if (known.status.holds()) {
                    return view(known);
                }
                throw new IllegalStateException("Reservation " + id + " has " + known.status.label() + "; renew it instead");
            }
            Reservation reservation = new Reservation(id, lines, shipTo, pending, skus, ReservationStatus.ACTIVE);
            holdUnits(reservation, allocate(lines, shipTo));
            reservation.expiresAt = clock.instant().plus(hold);
            reservations.put(id, reservation);
            return view(reservation);
        });
    }

    /**
     * The order is placed: the reservation stops expiring and takes its pending pool units. Throws
     * {@link ReservationExpiredException} if the sweeper reclaimed it first; {@link #renew} can hold the lines again.
     */
    public ReservationView commit(String id) {
        Reservation reservation = find(id);
        return locked(reservation.skus, () -> {
            switch (reservation.status) {
                case COMMITTED -> {
                    return view(reservation);
                }
                case EXPIRED -> throw new ReservationExpiredException(id);
                case RELEASED -> throw new IllegalStateException("Reservation " + id + " was released");
                case ACTIVE -> {
                }
            }
            if (reservation.pending != null) {
                takeFromPool(reservation, reservation.pending);
            }
            reservation.status = ReservationStatus.COMMITTED;
            reservation.expiresAt = null;
            return view(reservation);
        });
    }

    /** Keeps an active hold for another {@code hold}, or, if the sweeper reclaimed it, holds the same lines again. */
    public ReservationView renew(String id, Duration hold) {
        Reservation reservation = find(id);
        return locked(reservation.skus, () -> {
            Instant until = clock.instant().plus(hold);
            switch (reservation.status) {
                case ACTIVE -> {
                    if (until.isAfter(reservation.expiresAt)) {
                        reservation.expiresAt = until;
                    }
                }
                case EXPIRED -> {
                    holdUnits(reservation, allocate(reservation.lines, reservation.shipTo));
                    reservation.status = ReservationStatus.ACTIVE;
                    reservation.expiresAt = until;
                }
                case COMMITTED -> {
                }
                case RELEASED -> throw new IllegalStateException("Reservation " + id + " was released");
            }
            return view(reservation);
        });
    }

    /** Gives every unit back. True if this call ended the reservation; safe to repeat. */
    public boolean release(String id) {
        Reservation reservation = reservations.get(id);
        if (reservation == null) {
            return false;
        }
        return locked(reservation.skus, () -> {
            if (!reservation.status.holds()) {
                return false;
            }
            freeAll(reservation);
            reservation.status = ReservationStatus.RELEASED;
            return true;
        });
    }

    /** A parcel leaves the warehouse: its units stop being stock at all. */
    public void ship(String id, String sku, String warehouseId, int quantity) {
        change(id, sku, warehouseId, quantity, true);
    }

    /** Part of a placed order is cancelled: its units go back to general stock. */
    public void releaseUnits(String id, String sku, String warehouseId, int quantity) {
        change(id, sku, warehouseId, quantity, false);
    }

    /** Units a committed reservation held at a warehouse are not there after all (damaged, lost): they leave the books. */
    public void writeOff(String id, String sku, String warehouseId, int quantity) {
        change(id, sku, warehouseId, quantity, true);
    }

    /**
     * Adds up to {@code quantity} units of a product to a committed reservation, from warehouses other than
     * {@code excluded}, split by the allocation strategy. Returns where they came from: fewer than asked, or none,
     * when the stock is short.
     */
    public List<Allocation> topUp(String id, String sku, int quantity, Location shipTo, String excluded) {
        positive(quantity);
        Reservation reservation = find(id);
        if (!reservation.skus.contains(sku)) {
            throw new IllegalStateException("Reservation " + id + " holds no " + sku);
        }
        return locked(List.of(sku), () -> {
            if (reservation.status != ReservationStatus.COMMITTED) {
                throw new IllegalStateException("Reservation " + id + " has " + reservation.status.label() + ", not committed");
            }
            Map<Warehouse, Integer> elsewhere = new LinkedHashMap<>();
            int total = 0;
            for (Level level : stock(sku).levels.values()) {
                if (!level.warehouse.id().equals(excluded) && level.available() > 0) {
                    elsewhere.put(level.warehouse, level.available());
                    total += level.available();
                }
            }
            int units = Math.min(quantity, total);
            if (units == 0) {
                return List.of();
            }
            List<Allocation> found = strategy.allocate(List.of(new LineRequest(sku, units)), Map.of(sku, elsewhere), shipTo)
                    .orElseThrow(() -> new IllegalStateException("The " + strategy + " strategy could not split units that fit"));
            holdUnits(reservation, found);
            return found;
        });
    }

    /** The sweeper: ends holds whose time has come and gives their units back. Returns how many ended. */
    public int expireReservations() {
        Instant now = clock.instant();
        int expired = 0;
        for (Reservation reservation : reservations.values()) {
            if (reservation.status != ReservationStatus.ACTIVE) {
                continue;
            }
            boolean ended = locked(reservation.skus, () -> {
                if (reservation.status != ReservationStatus.ACTIVE || now.isBefore(reservation.expiresAt)) {
                    return false;
                }
                freeAll(reservation);
                reservation.status = ReservationStatus.EXPIRED;
                return true;
            });
            if (ended) {
                expired++;
            }
        }
        return expired;
    }

    /**
     * Sets units aside for a flash sale, so that ordinary orders cannot take them and the sale cannot sell more than
     * exists: a committed reservation, taken from the warehouses with the most to spare.
     */
    public ReservationView reservePool(String id, String sku, int quantity) {
        positive(quantity);
        return locked(List.of(sku), () -> {
            if (reservations.containsKey(id)) {
                throw new IllegalArgumentException("Pool " + id + " already exists");
            }
            List<Level> levels = stock(sku).levels.values().stream()
                    .filter(level -> level.available() > 0)
                    .sorted(Comparator.comparingInt(Level::available).reversed().thenComparing(level -> level.warehouse.id()))
                    .toList();
            int total = levels.stream().mapToInt(Level::available).sum();
            if (total < quantity) {
                throw new OutOfStockException(List.of(new Shortage(sku, quantity, total)));
            }
            List<Allocation> allocations = new ArrayList<>();
            int needed = quantity;
            for (Level level : levels) {
                int take = Math.min(needed, level.available());
                allocations.add(new Allocation(sku, level.warehouse.id(), take));
                needed -= take;
                if (needed == 0) {
                    break;
                }
            }
            Reservation pool = new Reservation(id, List.of(new LineRequest(sku, quantity)), null, null, List.of(sku),
                    ReservationStatus.COMMITTED);
            holdUnits(pool, allocations);
            reservations.put(id, pool);
            return view(pool);
        });
    }

    /** Gives units of a pool back to general stock, from the warehouses where it holds the most. */
    public void releaseFromPool(String poolId, int quantity) {
        positive(quantity);
        Reservation pool = find(poolId);
        locked(pool.skus, () -> {
            int held = total(pool);
            if (held < quantity) {
                throw new IllegalStateException("Pool " + poolId + " holds " + held + ", not " + quantity);
            }
            int left = quantity;
            List<Key> largestFirst = pool.units.entrySet().stream()
                    .sorted(Map.Entry.<Key, Integer>comparingByValue().reversed())
                    .map(Map.Entry::getKey)
                    .toList();
            for (Key key : largestFirst) {
                int give = Math.min(left, pool.units.get(key));
                reduce(pool, key, give);
                level(key.sku(), warehouse(key.warehouseId())).reserved -= give;
                left -= give;
                if (left == 0) {
                    break;
                }
            }
            return null;
        });
    }

    public int poolUnits(String poolId) {
        Reservation pool = find(poolId);
        return locked(pool.skus, () -> total(pool));
    }

    public ReservationView reservation(String id) {
        Reservation reservation = find(id);
        return locked(reservation.skus, () -> view(reservation));
    }

    public Optional<ReservationView> findReservation(String id) {
        return reservations.containsKey(id) ? Optional.of(reservation(id)) : Optional.empty();
    }

    /**
     * The scrubber: every level within bounds, and holding exactly what the live reservations say. Locks every
     * product, so run it when the shop is quiet (it is exact, not cheap).
     */
    public List<String> check() {
        List<String> skus = new ArrayList<>(stock.keySet());
        return locked(skus, () -> {
            List<String> problems = new ArrayList<>();
            Map<Key, Integer> held = new HashMap<>();
            for (Reservation reservation : reservations.values()) {
                if (!reservation.status.holds()) {
                    if (!reservation.units.isEmpty()) {
                        problems.add("Reservation " + reservation.id + " has " + reservation.status.label() + " but still holds units");
                    }
                    continue;
                }
                reservation.units.forEach((key, units) -> {
                    if (units <= 0) {
                        problems.add("Reservation " + reservation.id + " holds " + units + " " + key.sku());
                    }
                    held.merge(key, units, Integer::sum);
                });
            }
            for (String sku : skus) {
                for (Level level : stock.get(sku).levels.values()) {
                    Key key = new Key(sku, level.warehouse.id());
                    int expected = held.getOrDefault(key, 0);
                    held.remove(key);
                    if (level.onHand < 0 || level.reserved < 0 || level.reserved > level.onHand) {
                        problems.add(sku + " at " + key.warehouseId() + ": " + level.reserved + " reserved of " + level.onHand + " on hand");
                    }
                    if (level.reserved != expected) {
                        problems.add(sku + " at " + key.warehouseId() + ": " + level.reserved + " reserved, but reservations hold " + expected);
                    }
                }
            }
            held.forEach((key, units) -> problems.add("Reservations hold " + units + " " + key.sku() + " at " + key.warehouseId() + ", which has no stock"));
            return problems;
        });
    }

    private List<Allocation> allocate(List<LineRequest> lines, Location shipTo) {
        if (lines.isEmpty()) {
            return List.of();
        }
        Map<String, Map<Warehouse, Integer>> available = new LinkedHashMap<>();
        List<Shortage> shortages = new ArrayList<>();
        for (LineRequest line : lines) {
            Map<Warehouse, Integer> byWarehouse = new LinkedHashMap<>();
            int total = 0;
            for (Level level : stock(line.sku()).levels.values()) {
                if (level.available() > 0) {
                    byWarehouse.put(level.warehouse, level.available());
                    total += level.available();
                }
            }
            if (total < line.quantity()) {
                shortages.add(new Shortage(line.sku(), line.quantity(), total));
            }
            available.put(line.sku(), byWarehouse);
        }
        if (!shortages.isEmpty()) {
            throw new OutOfStockException(shortages);
        }
        return strategy.allocate(lines, available, shipTo)
                .orElseThrow(() -> new IllegalStateException("The " + strategy + " strategy could not split lines that fit"));
    }

    private void takeFromPool(Reservation into, PoolTake take) {
        Reservation pool = find(take.poolId());
        if (pool.status != ReservationStatus.COMMITTED) {
            throw new IllegalStateException("Pool " + take.poolId() + " has " + pool.status.label());
        }
        List<Key> nearestFirst = pool.units.keySet().stream()
                .filter(key -> key.sku().equals(take.sku()))
                .sorted(Comparator.comparingDouble((Key key) -> warehouse(key.warehouseId()).location().distanceKm(take.shipTo()))
                        .thenComparing(Key::warehouseId))
                .toList();
        int inPool = nearestFirst.stream().mapToInt(pool.units::get).sum();
        if (inPool < take.quantity()) {
            throw new IllegalStateException("Pool " + take.poolId() + " holds " + inPool + " " + take.sku() + ", not " + take.quantity());
        }
        int needed = take.quantity();
        for (Key key : nearestFirst) {
            int moved = Math.min(needed, pool.units.get(key));
            reduce(pool, key, moved);
            into.units.merge(key, moved, Integer::sum);
            needed -= moved;
            if (needed == 0) {
                return;
            }
        }
    }

    private void change(String id, String sku, String warehouseId, int quantity, boolean shipped) {
        positive(quantity);
        Reservation reservation = find(id);
        Warehouse warehouse = warehouse(warehouseId);
        if (!reservation.skus.contains(sku)) {
            throw new IllegalStateException("Reservation " + id + " holds no " + sku);
        }
        locked(List.of(sku), () -> {
            if (reservation.status != ReservationStatus.COMMITTED) {
                throw new IllegalStateException("Reservation " + id + " has " + reservation.status.label() + ", not committed");
            }
            Key key = new Key(sku, warehouseId);
            int held = reservation.units.getOrDefault(key, 0);
            if (held < quantity) {
                throw new IllegalStateException("Reservation " + id + " holds " + held + " " + sku + " at " + warehouseId + ", not " + quantity);
            }
            reduce(reservation, key, quantity);
            Level level = level(sku, warehouse);
            level.reserved -= quantity;
            if (shipped) {
                level.onHand -= quantity;
            }
            return null;
        });
    }

    private void holdUnits(Reservation reservation, List<Allocation> allocations) {
        for (Allocation allocation : allocations) {
            level(allocation.sku(), warehouse(allocation.warehouseId())).reserved += allocation.quantity();
            reservation.units.merge(new Key(allocation.sku(), allocation.warehouseId()), allocation.quantity(), Integer::sum);
        }
    }

    private void freeAll(Reservation reservation) {
        reservation.units.forEach((key, units) -> level(key.sku(), warehouse(key.warehouseId())).reserved -= units);
        reservation.units.clear();
    }

    private static void reduce(Reservation reservation, Key key, int quantity) {
        int left = reservation.units.get(key) - quantity;
        if (left == 0) {
            reservation.units.remove(key);
        } else {
            reservation.units.put(key, left);
        }
    }

    private static int total(Reservation reservation) {
        return reservation.units.values().stream().mapToInt(Integer::intValue).sum();
    }

    private static ReservationView view(Reservation reservation) {
        List<Allocation> units = reservation.units.entrySet().stream()
                .map(e -> new Allocation(e.getKey().sku(), e.getKey().warehouseId(), e.getValue()))
                .toList();
        return new ReservationView(reservation.id, reservation.status, units, reservation.expiresAt);
    }

    private Reservation find(String id) {
        Reservation reservation = reservations.get(id);
        if (reservation == null) {
            throw new IllegalArgumentException("There is no reservation " + id);
        }
        return reservation;
    }

    private SkuStock stock(String sku) {
        return stock.computeIfAbsent(sku, s -> new SkuStock());
    }

    /** Must hold the product's lock. */
    private Level level(String sku, Warehouse warehouse) {
        return stock(sku).levels.computeIfAbsent(warehouse.id(), id -> new Level(warehouse));
    }

    /** Runs {@code action} holding the locks of {@code skus}, taken in sku order so that no two callers deadlock. */
    private <T> T locked(Collection<String> skus, Supplier<T> action) {
        List<ReentrantLock> locks = new TreeSet<>(skus).stream().map(sku -> stock(sku).lock).toList();
        int taken = 0;
        try {
            for (ReentrantLock lock : locks) {
                lock.lock();
                taken++;
            }
            return action.get();
        } finally {
            for (int i = taken - 1; i >= 0; i--) {
                locks.get(i).unlock();
            }
        }
    }

    private static void positive(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("A quantity must be positive: " + quantity);
        }
    }
}
