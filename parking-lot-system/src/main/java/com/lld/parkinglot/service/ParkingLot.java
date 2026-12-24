package com.lld.parkinglot.service;

import com.lld.parkinglot.exception.InvalidTicketException;
import com.lld.parkinglot.exception.ParkingFullException;
import com.lld.parkinglot.exception.PaymentFailedException;
import com.lld.parkinglot.exception.VehicleAlreadyParkedException;
import com.lld.parkinglot.model.ParkingFloor;
import com.lld.parkinglot.model.ParkingSpot;
import com.lld.parkinglot.model.Receipt;
import com.lld.parkinglot.model.Ticket;
import com.lld.parkinglot.model.TicketStatus;
import com.lld.parkinglot.model.Vehicle;
import com.lld.parkinglot.observer.ParkingEventListener;
import com.lld.parkinglot.payment.CashPaymentProcessor;
import com.lld.parkinglot.payment.Charge;
import com.lld.parkinglot.payment.PaymentMode;
import com.lld.parkinglot.payment.PaymentProcessor;
import com.lld.parkinglot.payment.PaymentResult;
import com.lld.parkinglot.strategy.allocation.BestFitStrategy;
import com.lld.parkinglot.strategy.allocation.SpotAllocationStrategy;
import com.lld.parkinglot.strategy.pricing.HourlyPricingStrategy;
import com.lld.parkinglot.strategy.pricing.PricingStrategy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Facade over floors, strategies and payments. Deliberately not a Singleton: it is built with a
 * Builder and injected, so tests can create isolated lots with a fake {@link Clock}.
 *
 * <p>Thread-safety: no method takes a global lock. Bays are claimed lock-free on each floor, the
 * "one active ticket per plate" rule uses {@code putIfAbsent}, and checkout uses a CAS on the
 * ticket status, so many gates can run in parallel.
 */
public final class ParkingLot {

    private static final System.Logger LOG = System.getLogger(ParkingLot.class.getName());

    private final String name;
    private final Map<Integer, ParkingFloor> floors;
    private final List<ParkingFloor> floorList;
    private final SpotAllocationStrategy allocationStrategy;
    // Tariff history: tickets keep the version that was live when they entered.
    private final Map<Integer, PricingStrategy> tariffs = new ConcurrentHashMap<>();
    private final AtomicInteger currentTariff = new AtomicInteger(1);
    private final Map<PaymentMode, PaymentProcessor> processors;
    private final BigDecimal lostTicketFee;
    private final Clock clock;

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, Ticket> activeByPlate = new ConcurrentHashMap<>();
    private final List<ParkingEventListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();

    private ParkingLot(Builder builder) {
        this.name = builder.name;
        this.floors = new LinkedHashMap<>();
        builder.floors.forEach(f -> floors.put(f.number(), f));
        this.floorList = List.copyOf(builder.floors);
        this.allocationStrategy = builder.allocationStrategy;
        this.tariffs.put(1, builder.pricingStrategy);
        this.processors = new EnumMap<>(builder.processors);
        this.lostTicketFee = builder.lostTicketFee;
        this.clock = builder.clock;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    /** Entry flow: claim a bay, then register the plate. Throws if full or already inside. */
    public Ticket park(Vehicle vehicle) {
        Objects.requireNonNull(vehicle, "vehicle");
        if (activeByPlate.containsKey(vehicle.licensePlate())) {
            throw new VehicleAlreadyParkedException(vehicle.licensePlate()); // cheap fast path
        }
        ParkingSpot spot = allocationStrategy.allocate(floorList, vehicle)
                .orElseThrow(() -> new ParkingFullException(vehicle.type()));
        Ticket ticket = new Ticket(nextTicketId(), vehicle, spot, clock.instant(), currentTariff.get());
        // Authoritative duplicate check. The loser of a race compensates by freeing its bay.
        if (activeByPlate.putIfAbsent(vehicle.licensePlate(), ticket) != null) {
            ParkingFloor floor = floors.get(spot.floor());
            floor.release(spot, vehicle);
            notifyListeners(listener -> listener.onAvailabilityChanged(floor));
            throw new VehicleAlreadyParkedException(vehicle.licensePlate());
        }
        tickets.put(ticket.id(), ticket);
        notifyListeners(listener -> listener.onVehicleParked(ticket));
        return ticket;
    }

    /** Fee if the driver left now. For a paid ticket, the amount that was charged. */
    public BigDecimal quote(String ticketId) {
        Ticket ticket = findTicket(ticketId);
        Optional<Receipt> receipt = ticket.receipt();
        if (ticket.status() == TicketStatus.PAID && receipt.isPresent()) {
            return receipt.get().amount();
        }
        return tariffFor(ticket).calculateFee(ticket.vehicle().type(), ticket.entryTime(), clock.instant());
    }

    /** Exit flow. Idempotent: retrying a paid ticket returns the original receipt. */
    public Receipt checkout(String ticketId, PaymentMode mode) {
        Ticket ticket = findTicket(ticketId);
        return settle(ticket, mode,
                exit -> tariffFor(ticket).calculateFee(ticket.vehicle().type(), ticket.entryTime(), exit));
    }

    /** Lost ticket: look the car up by plate and charge at least the flat penalty. */
    public Receipt checkoutLostTicket(String licensePlate, PaymentMode mode) {
        String plate = Vehicle.normalizePlate(licensePlate);
        Ticket ticket = activeByPlate.get(plate);
        if (ticket == null) {
            throw new InvalidTicketException("No vehicle with plate " + plate + " is inside");
        }
        return settle(ticket, mode, exit -> tariffFor(ticket)
                .calculateFee(ticket.vehicle().type(), ticket.entryTime(), exit)
                .max(lostTicketFee));
    }

    private Receipt settle(Ticket ticket, PaymentMode mode, Function<Instant, BigDecimal> feeAt) {
        if (ticket.status() == TicketStatus.PAID) {
            return ticket.receipt().orElseThrow();
        }
        if (!processors.containsKey(mode)) {
            throw new IllegalArgumentException("Payment mode " + mode + " is not accepted here");
        }
        // CAS ACTIVE -> PROCESSING is a per-ticket lock: two exit gates cannot charge the same ticket.
        if (!ticket.compareAndSetStatus(TicketStatus.ACTIVE, TicketStatus.PROCESSING)) {
            if (ticket.status() == TicketStatus.PAID) {
                return ticket.receipt().orElseThrow();
            }
            throw new IllegalStateException("Ticket " + ticket.id() + " is being processed at another gate");
        }
        try {
            // If the last charge got no answer, it may have gone through. Send that one again, not a new one.
            Charge charge = ticket.unansweredCharge().orElseGet(() -> {
                Instant now = clock.instant();
                return new Charge(mode, feeAt.apply(now), now);
            });
            PaymentResult result = pay(ticket, charge);
            if (!result.success()) {
                throw new PaymentFailedException(ticket.id(), result.failureReason());
            }
            Receipt receipt = new Receipt(ticket.id(), ticket.vehicle().licensePlate(), ticket.spot().id(),
                    ticket.entryTime(), charge.exitTime(), charge.amount(), charge.mode(), result.reference());
            ticket.markPaid(receipt);
            floors.get(ticket.spot().floor()).release(ticket.spot(), ticket.vehicle());
            activeByPlate.remove(ticket.vehicle().licensePlate(), ticket);
            notifyListeners(listener -> listener.onVehicleExited(ticket, receipt));
            return receipt;
        } catch (RuntimeException e) {
            ticket.compareAndSetStatus(TicketStatus.PROCESSING, TicketStatus.ACTIVE);
            throw e;
        }
    }

    /** The ticket id doubles as the idempotency key. The charge stays on the ticket until there is an answer. */
    private PaymentResult pay(Ticket ticket, Charge charge) {
        if (charge.amount().signum() == 0) {
            return PaymentResult.success("FREE");
        }
        ticket.setUnansweredCharge(charge);
        PaymentResult result = processors.get(charge.mode()).pay(ticket.id(), charge.amount());
        ticket.setUnansweredCharge(null);
        return result;
    }

    /**
     * Publishes a new tariff for future entries only. Cars already inside keep the tariff that was
     * live when they entered (the version is stored on the ticket).
     *
     * @return the new tariff version
     */
    public synchronized int updatePricingStrategy(PricingStrategy next) {
        int version = currentTariff.get() + 1;
        tariffs.put(version, Objects.requireNonNull(next, "next")); // publish before switching
        currentTariff.set(version);
        return version;
    }

    /** Blocks a bay for maintenance. Safe to call while gates are allocating. */
    public void markSpotOutOfService(int floorNumber, String spotId) {
        ParkingFloor floor = floor(floorNumber);
        floor.markOutOfService(spotId);
        notifyListeners(listener -> listener.onAvailabilityChanged(floor));
    }

    public void returnSpotToService(int floorNumber, String spotId) {
        ParkingFloor floor = floor(floorNumber);
        floor.returnToService(spotId);
        notifyListeners(listener -> listener.onAvailabilityChanged(floor));
    }

    public Optional<Ticket> ticket(String ticketId) {
        return Optional.ofNullable(tickets.get(ticketId));
    }

    public void addListener(ParkingEventListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public List<ParkingFloor> floors() {
        return floorList;
    }

    public int activeTicketCount() {
        return activeByPlate.size();
    }

    public double occupancy() {
        return ParkingFloor.occupancyOf(floorList);
    }

    public String name() {
        return name;
    }

    private Ticket findTicket(String ticketId) {
        Ticket ticket = tickets.get(ticketId);
        if (ticket == null) {
            throw new InvalidTicketException("Unknown ticket " + ticketId);
        }
        return ticket;
    }

    private PricingStrategy tariffFor(Ticket ticket) {
        return tariffs.get(ticket.tariffVersion());
    }

    private ParkingFloor floor(int floorNumber) {
        ParkingFloor floor = floors.get(floorNumber);
        if (floor == null) {
            throw new IllegalArgumentException("No floor " + floorNumber);
        }
        return floor;
    }

    private String nextTicketId() {
        return "T-" + sequence.incrementAndGet();
    }

    /** A failing observer must never break parking, so each callback is isolated. */
    private void notifyListeners(Consumer<ParkingEventListener> event) {
        for (ParkingEventListener listener : listeners) {
            try {
                event.accept(listener);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Listener " + listener + " failed", e);
            }
        }
    }

    public static final class Builder {
        private final String name;
        private final List<ParkingFloor> floors = new ArrayList<>();
        private final Map<PaymentMode, PaymentProcessor> processors = new EnumMap<>(PaymentMode.class);
        private SpotAllocationStrategy allocationStrategy = new BestFitStrategy();
        private PricingStrategy pricingStrategy = HourlyPricingStrategy.standard();
        private BigDecimal lostTicketFee = new BigDecimal("500.00");
        private Clock clock = Clock.systemUTC();

        private Builder(String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public Builder addFloor(ParkingFloor floor) {
            floors.add(Objects.requireNonNull(floor, "floor"));
            return this;
        }

        public Builder allocationStrategy(SpotAllocationStrategy strategy) {
            this.allocationStrategy = Objects.requireNonNull(strategy, "strategy");
            return this;
        }

        public Builder pricingStrategy(PricingStrategy strategy) {
            this.pricingStrategy = Objects.requireNonNull(strategy, "strategy");
            return this;
        }

        public Builder paymentProcessor(PaymentProcessor processor) {
            processors.put(processor.mode(), processor);
            return this;
        }

        public Builder lostTicketFee(BigDecimal fee) {
            this.lostTicketFee = Objects.requireNonNull(fee, "fee");
            return this;
        }

        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        public ParkingLot build() {
            if (floors.isEmpty()) {
                throw new IllegalStateException("A parking lot needs at least one floor");
            }
            if (floors.stream().map(ParkingFloor::number).distinct().count() != floors.size()) {
                throw new IllegalStateException("Floor numbers must be unique");
            }
            processors.putIfAbsent(PaymentMode.CASH, new CashPaymentProcessor());
            return new ParkingLot(this);
        }
    }
}
