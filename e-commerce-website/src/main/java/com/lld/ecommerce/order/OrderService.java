package com.lld.ecommerce.order;

import com.lld.ecommerce.CommerceException;
import com.lld.ecommerce.ShopSettings;
import com.lld.ecommerce.events.DomainEvent;
import com.lld.ecommerce.events.DomainEvent.ItemsRerouted;
import com.lld.ecommerce.events.DomainEvent.LinesCancelled;
import com.lld.ecommerce.events.DomainEvent.OrderPlaced;
import com.lld.ecommerce.events.DomainEvent.PaymentCaptured;
import com.lld.ecommerce.events.DomainEvent.PaymentFailed;
import com.lld.ecommerce.events.DomainEvent.PaymentHoldReleased;
import com.lld.ecommerce.events.DomainEvent.RefundIssued;
import com.lld.ecommerce.events.DomainEvent.ReturnReceived;
import com.lld.ecommerce.events.DomainEvent.ReturnRequested;
import com.lld.ecommerce.events.DomainEvent.ShipmentDelivered;
import com.lld.ecommerce.events.DomainEvent.ShipmentShipped;
import com.lld.ecommerce.events.Outbox;
import com.lld.ecommerce.inventory.Allocation;
import com.lld.ecommerce.inventory.InventoryService;
import com.lld.ecommerce.inventory.Warehouse;
import com.lld.ecommerce.model.Location;
import com.lld.ecommerce.model.Money;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Orders after checkout: one parcel per warehouse, picked, shipped and delivered; items cancelled while their parcel
 * waits; items returned within the window. Each order has its own lock, and every change appends its event to the
 * outbox under that lock, so the change and the event go together and an order's events come out in order.
 * <p>
 * Money is not moved here. A shipped parcel publishes its amount and the payment consumer captures it; when nothing
 * more will ship the rest of the card hold is released; a received return publishes its refund. Lock order: an
 * order's lock, then the inventory's product locks; the inventory never calls back.
 */
public final class OrderService {

    private static final class Line {
        final PricedLine priced;
        int cancelled;
        int returnRequested;
        int returned;

        Line(PricedLine priced) {
            this.priced = priced;
        }
    }

    private static final class Shipment {
        final String id;
        final Warehouse warehouse;
        final Map<String, Integer> items = new LinkedHashMap<>();
        final Map<String, Integer> returnRequested = new HashMap<>();
        ShipmentStatus status = ShipmentStatus.PENDING;
        Money amount = Money.ZERO;
        String tracking;
        Instant deliveredAt;
        String captureId;
        boolean captureFailed;

        Shipment(String id, Warehouse warehouse) {
            this.id = id;
            this.warehouse = warehouse;
        }

        boolean waiting() {
            return status == ShipmentStatus.PENDING || status == ShipmentStatus.PICKING;
        }

        boolean sent() {
            return status == ShipmentStatus.SHIPPED || status == ShipmentStatus.DELIVERED;
        }
    }

    private static final class Return {
        final String id;
        final String sku;
        final int quantity;
        final String reason;
        final Map<String, Integer> fromShipments;
        Money refund;
        Money forgiven = Money.ZERO;
        ReturnStatus status = ReturnStatus.REQUESTED;
        boolean restocked;

        Return(String id, String sku, int quantity, String reason, Money refund, Map<String, Integer> fromShipments) {
            this.id = id;
            this.sku = sku;
            this.quantity = quantity;
            this.reason = reason;
            this.refund = refund;
            this.fromShipments = fromShipments;
        }
    }

    private static final class Order {
        final String id;
        final String checkoutId;
        final String customerId;
        final Location shipTo;
        final Instant placedAt;
        final Money shippingFee;
        final String authorizationId;
        final Money authorized;
        final Map<String, Line> lines = new LinkedHashMap<>();
        final List<Shipment> shipments = new ArrayList<>();
        final List<Return> returns = new ArrayList<>();
        final ReentrantLock lock = new ReentrantLock();
        Money captured = Money.ZERO;
        Money refunded = Money.ZERO;
        Money unpaid = Money.ZERO;
        boolean feeCharged;
        boolean holdReleased;
        long version;

        Order(String id, NewOrder placed, Instant placedAt) {
            this.id = id;
            this.checkoutId = placed.checkoutId();
            this.customerId = placed.customerId();
            this.shipTo = placed.shipTo();
            this.placedAt = placedAt;
            this.shippingFee = placed.shippingFee();
            this.authorizationId = placed.authorizationId();
            this.authorized = placed.authorized();
        }
    }

    private final Clock clock;
    private final InventoryService inventory;
    private final Outbox outbox;
    private final ShopSettings settings;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Order> byCheckout = new ConcurrentHashMap<>();
    private final Map<String, Order> byShipment = new ConcurrentHashMap<>();
    private final Map<String, Order> byReturn = new ConcurrentHashMap<>();
    private final AtomicLong numbers = new AtomicLong(1000);

    public OrderService(Clock clock, InventoryService inventory, Outbox outbox, ShopSettings settings) {
        this.clock = clock;
        this.inventory = inventory;
        this.outbox = outbox;
        this.settings = settings;
    }

    /** Creates the order for a confirmed checkout, once: placing the same checkout again returns the same order. */
    public OrderView place(NewOrder placed) {
        Order order = byCheckout.computeIfAbsent(placed.checkoutId(), checkoutId -> create(placed));
        return locked(order, () -> view(order));
    }

    private Order create(NewOrder placed) {
        Order order = new Order("O-" + numbers.incrementAndGet(), placed, clock.instant());
        for (PricedLine line : placed.lines()) {
            order.lines.put(line.sku(), new Line(line));
        }
        Map<String, Shipment> byWarehouse = new LinkedHashMap<>();
        for (Allocation units : placed.reservation().units()) {
            Shipment shipment = byWarehouse.get(units.warehouseId());
            if (shipment == null) {
                shipment = new Shipment(order.id + "-S" + (byWarehouse.size() + 1), inventory.warehouse(units.warehouseId()));
                byWarehouse.put(units.warehouseId(), shipment);
            }
            shipment.items.merge(units.sku(), units.quantity(), Integer::sum);
        }
        for (Line line : order.lines.values()) {
            int held = placed.reservation().units(line.priced.sku());
            if (held != line.priced.quantity()) {
                throw new IllegalStateException("The reservation holds " + held + " " + line.priced.sku() + " for " + line.priced.quantity() + " ordered");
            }
        }
        order.shipments.addAll(byWarehouse.values());
        Map<String, Integer> units = new LinkedHashMap<>();
        order.lines.values().forEach(line -> units.put(line.priced.sku(), line.priced.quantity()));
        append(order, new OrderPlaced(order.id, order.customerId, units, total(order),
                order.shipments.stream().map(s -> s.id).toList()));
        orders.put(order.id, order);
        order.shipments.forEach(shipment -> byShipment.put(shipment.id, order));
        return order;
    }

    public OrderView order(String orderId) {
        Order order = find(orderId);
        return locked(order, () -> view(order));
    }

    public Optional<OrderView> forCheckout(String checkoutId) {
        Order order = byCheckout.get(checkoutId);
        return order == null ? Optional.empty() : Optional.of(locked(order, () -> view(order)));
    }

    /** The warehouse starts packing a parcel. From now on its items can no longer be cancelled, only returned. */
    public ShipmentView startPicking(String shipmentId) {
        Order order = orderOfShipment(shipmentId);
        return locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            require(shipment, ShipmentStatus.PENDING, "be picked");
            shipment.status = ShipmentStatus.PICKING;
            return view(order, shipment);
        });
    }

    /**
     * The parcel leaves: its units leave the inventory, and its amount (its items, plus the shipping fee on the
     * order's first parcel) is published for the payment consumer to capture.
     */
    public ShipmentView ship(String shipmentId, String tracking) {
        Order order = orderOfShipment(shipmentId);
        return locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            require(shipment, ShipmentStatus.PICKING, "ship");
            Money amount = Money.ZERO;
            for (Map.Entry<String, Integer> item : shipment.items.entrySet()) {
                inventory.ship(order.checkoutId, item.getKey(), shipment.warehouse.id(), item.getValue());
                amount = amount.plus(order.lines.get(item.getKey()).priced.unitPrice().times(item.getValue()));
            }
            if (!order.feeCharged) {
                amount = amount.plus(order.shippingFee);
                order.feeCharged = true;
            }
            shipment.amount = amount;
            shipment.tracking = tracking;
            shipment.status = ShipmentStatus.SHIPPED;
            append(order, new ShipmentShipped(order.id, order.customerId, shipment.id, shipment.warehouse.name(), amount,
                    order.authorizationId, tracking));
            releaseHoldIfDone(order);
            return view(order, shipment);
        });
    }

    public ShipmentView deliver(String shipmentId) {
        Order order = orderOfShipment(shipmentId);
        return locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            require(shipment, ShipmentStatus.SHIPPED, "be delivered");
            shipment.status = ShipmentStatus.DELIVERED;
            shipment.deliveredAt = clock.instant();
            append(order, new ShipmentDelivered(order.id, order.customerId, shipment.id));
            return view(order, shipment);
        });
    }

    /**
     * The picker cannot find some units of a parcel being packed (damaged, misplaced). They are written off, the
     * same number is looked for in the other warehouses (added to a parcel there that has not been started, or to a
     * new one), and whatever cannot be found anywhere is cancelled, so the customer is never charged for it.
     */
    public OrderView reportMissing(String shipmentId, String sku, int missing) {
        Order order = orderOfShipment(shipmentId);
        return locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            require(shipment, ShipmentStatus.PICKING, "have items reported missing");
            int inParcel = shipment.items.getOrDefault(sku, 0);
            if (missing <= 0 || missing > inParcel) {
                throw new CommerceException("Parcel " + shipmentId + " has " + inParcel + " " + sku + ", so " + missing + " cannot be missing");
            }
            if (inParcel == missing) {
                shipment.items.remove(sku);
            } else {
                shipment.items.put(sku, inParcel - missing);
            }
            if (shipment.items.isEmpty()) {
                shipment.status = ShipmentStatus.CANCELLED;
            }
            inventory.writeOff(order.checkoutId, sku, shipment.warehouse.id(), missing);
            List<Allocation> found = inventory.topUp(order.checkoutId, sku, missing, order.shipTo, shipment.warehouse.id());
            List<String> parcels = new ArrayList<>();
            int foundUnits = 0;
            for (Allocation units : found) {
                Shipment into = order.shipments.stream()
                        .filter(s -> s.status == ShipmentStatus.PENDING && s.warehouse.id().equals(units.warehouseId()))
                        .findFirst().orElse(null);
                if (into == null) {
                    into = new Shipment(order.id + "-S" + (order.shipments.size() + 1), inventory.warehouse(units.warehouseId()));
                    order.shipments.add(into);
                    byShipment.put(into.id, order);
                }
                into.items.merge(sku, units.quantity(), Integer::sum);
                parcels.add(into.id);
                foundUnits += units.quantity();
            }
            if (foundUnits > 0) {
                append(order, new ItemsRerouted(order.id, order.customerId, sku, foundUnits, shipment.warehouse.name(), parcels));
            }
            int lost = missing - foundUnits;
            if (lost > 0) {
                Line line = order.lines.get(sku);
                line.cancelled += lost;
                boolean whole = order.lines.values().stream().allMatch(l -> l.cancelled == l.priced.quantity());
                append(order, new LinesCancelled(order.id, order.customerId, Map.of(sku, lost),
                        line.priced.unitPrice().times(lost), whole, true));
            }
            releaseHoldIfDone(order);
            return view(order);
        });
    }

    /** Cancels units of one line. Only units in parcels the warehouse has not started packing can be cancelled. */
    public OrderView cancel(String orderId, String sku, int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("A quantity must be positive: " + quantity);
        }
        Order order = find(orderId);
        return locked(order, () -> {
            line(order, sku);
            int cancellable = cancellable(order, sku);
            if (quantity > cancellable) {
                throw new CommerceException(cancellable == 0
                        ? "No " + sku + " in order " + orderId + " can be cancelled: it is being packed or has shipped, so return it after delivery instead"
                        : "Only " + cancellable + " " + sku + " in order " + orderId + " can still be cancelled; the rest is being packed or has shipped");
            }
            cancelUnits(order, Map.of(sku, quantity));
            return view(order);
        });
    }

    /** Cancels everything that can still be cancelled; refused if nothing can. */
    public OrderView cancelAll(String orderId) {
        Order order = find(orderId);
        return locked(order, () -> {
            Map<String, Integer> units = new LinkedHashMap<>();
            for (String sku : order.lines.keySet()) {
                int n = cancellable(order, sku);
                if (n > 0) {
                    units.put(sku, n);
                }
            }
            if (units.isEmpty()) {
                throw new CommerceException("Nothing in order " + orderId + " can be cancelled any more: it is being packed or has shipped");
            }
            cancelUnits(order, units);
            return view(order);
        });
    }

    /**
     * Opens a return. Only delivered units can be returned, within the return window of the parcel that brought
     * them; the newest parcels are used first.
     */
    public ReturnView requestReturn(String orderId, String sku, int quantity, String reason) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("A quantity must be positive: " + quantity);
        }
        Order order = find(orderId);
        return locked(order, () -> {
            Line line = line(order, sku);
            Instant now = clock.instant();
            int delivered = 0;
            List<Shipment> open = new ArrayList<>();
            for (Shipment shipment : order.shipments) {
                if (shipment.status != ShipmentStatus.DELIVERED || !shipment.items.containsKey(sku)) {
                    continue;
                }
                delivered += shipment.items.get(sku);
                if (now.isBefore(shipment.deliveredAt.plus(settings.returnWindow()))) {
                    open.add(shipment);
                }
            }
            open.sort(Comparator.comparing((Shipment s) -> s.deliveredAt).reversed());
            int returnable = open.stream().mapToInt(s -> returnable(s, sku)).sum();
            if (quantity > returnable) {
                String why;
                if (delivered == 0) {
                    why = "Only delivered items can be returned, and no " + sku + " has been delivered yet";
                } else if (open.isEmpty()) {
                    why = "The " + settings.returnWindow().toDays() + "-day return window for " + sku + " has closed";
                } else if (returnable == 0) {
                    why = "Every delivered " + sku + " is already being returned";
                } else {
                    why = "Only " + returnable + " " + sku + " can still be returned";
                }
                throw new CommerceException(why);
            }
            Map<String, Integer> from = new LinkedHashMap<>();
            int left = quantity;
            for (Shipment shipment : open) {
                int take = Math.min(left, returnable(shipment, sku));
                if (take <= 0) {
                    continue;
                }
                from.put(shipment.id, take);
                shipment.returnRequested.merge(sku, take, Integer::sum);
                left -= take;
                if (left == 0) {
                    break;
                }
            }
            Return request = new Return(order.id + "-R" + (order.returns.size() + 1), sku, quantity, reason,
                    line.priced.unitPrice().times(quantity), from);
            order.returns.add(request);
            line.returnRequested += quantity;
            byReturn.put(request.id, order);
            append(order, new ReturnRequested(order.id, order.customerId, request.id, sku, quantity));
            return view(order, request);
        });
    }

    /**
     * The returned items arrive. Resellable ones go back on the shelves of the warehouse that sent them; either way
     * the payment consumer is told, and settles the money (see {@link #refundDue}). Scanning the same return twice
     * changes nothing.
     */
    public ReturnView receiveReturn(String returnId, boolean resellable) {
        Order order = byReturn.get(returnId);
        if (order == null) {
            throw new CommerceException("There is no return " + returnId);
        }
        return locked(order, () -> {
            Return request = returnOf(order, returnId);
            if (request.status != ReturnStatus.REQUESTED) {
                return view(order, request);
            }
            if (resellable) {
                request.fromShipments.forEach((shipmentId, units) ->
                        inventory.receive(request.sku, shipment(order, shipmentId).warehouse.id(), units));
            }
            request.status = ReturnStatus.RECEIVED;
            request.restocked = resellable;
            order.lines.get(request.sku).returned += request.quantity;
            Money value = order.lines.get(request.sku).priced.unitPrice().times(request.quantity);
            append(order, new ReturnReceived(order.id, order.customerId, request.id, request.sku, request.quantity,
                    resellable, value, order.authorizationId));
            return view(order, request);
        });
    }

    /** The payment consumer captured a parcel's amount. Recording it again changes nothing. */
    public void recordCapture(String orderId, String shipmentId, String captureId) {
        Order order = find(orderId);
        locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            if (shipment.captureId != null || shipment.captureFailed) {
                return null;
            }
            shipment.captureId = captureId;
            order.captured = order.captured.plus(shipment.amount);
            append(order, new PaymentCaptured(order.id, order.customerId, shipment.id, shipment.amount));
            return null;
        });
    }

    /** The provider refused the capture (the hold expired, say): the amount is owed, and the customer is told. */
    public void recordCaptureFailure(String orderId, String shipmentId, String reason) {
        Order order = find(orderId);
        locked(order, () -> {
            Shipment shipment = shipment(order, shipmentId);
            if (shipment.captureId != null || shipment.captureFailed) {
                return null;
            }
            shipment.captureFailed = true;
            order.unpaid = order.unpaid.plus(shipment.amount);
            append(order, new PaymentFailed(order.id, order.customerId, shipment.id, shipment.amount, reason));
            return null;
        });
    }

    /**
     * How much of a received return goes back on the card: the units from parcels that were charged. Units from a
     * parcel whose charge failed were never paid for, so refunding them would be refused; they are forgiven instead
     * (taken off what the customer owes) when the refund is recorded. The payment consumer asks this when it handles
     * the return, after the parcel's capture event, so the capture's outcome is always known by then.
     */
    public Money refundDue(String orderId, String returnId) {
        Order order = find(orderId);
        return locked(order, () -> {
            Return request = returnOf(order, returnId);
            return request.status == ReturnStatus.REFUNDED ? request.refund : settlement(order, request).refund();
        });
    }

    /** The payment consumer settled a return: the refund went back on the card. Recording it again changes nothing. */
    public void recordRefund(String orderId, String returnId) {
        Order order = find(orderId);
        locked(order, () -> {
            Return request = returnOf(order, returnId);
            if (request.status == ReturnStatus.REFUNDED) {
                return null;
            }
            Settlement settlement = settlement(order, request);
            request.status = ReturnStatus.REFUNDED;
            request.refund = settlement.refund();
            request.forgiven = settlement.forgiven();
            order.refunded = order.refunded.plus(settlement.refund());
            order.unpaid = order.unpaid.minus(settlement.forgiven());
            append(order, new RefundIssued(order.id, order.customerId, request.id, settlement.refund(), settlement.forgiven()));
            return null;
        });
    }

    private record Settlement(Money refund, Money forgiven) {
    }

    private static Settlement settlement(Order order, Return request) {
        if (request.status != ReturnStatus.RECEIVED) {
            throw new IllegalStateException("Return " + request.id + " is " + request.status.label() + ", not received");
        }
        Money unitPrice = order.lines.get(request.sku).priced.unitPrice();
        Money refund = Money.ZERO;
        Money forgiven = Money.ZERO;
        for (Map.Entry<String, Integer> part : request.fromShipments.entrySet()) {
            Shipment from = shipment(order, part.getKey());
            Money value = unitPrice.times(part.getValue());
            if (from.captureFailed) {
                forgiven = forgiven.plus(value);
            } else if (from.captureId != null) {
                refund = refund.plus(value);
            } else {
                throw new IllegalStateException("Parcel " + from.id + " has been neither charged nor refused yet");
            }
        }
        return new Settlement(refund, forgiven);
    }

    /**
     * The scrubber: every unit of every line is in a parcel or cancelled; returns never exceed deliveries; money
     * captured matches the parcels and never exceeds the hold; and what each order still has to send is exactly what
     * its reservation holds in the inventory.
     */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        for (Order order : orders.values()) {
            locked(order, () -> {
                checkOrder(order, problems);
                return null;
            });
        }
        return problems;
    }

    private void checkOrder(Order order, List<String> problems) {
        for (Line line : order.lines.values()) {
            String sku = line.priced.sku();
            int inParcels = order.shipments.stream().filter(s -> s.status != ShipmentStatus.CANCELLED)
                    .mapToInt(s -> s.items.getOrDefault(sku, 0)).sum();
            if (inParcels + line.cancelled != line.priced.quantity()) {
                problems.add(order.id + " " + sku + ": " + inParcels + " in parcels and " + line.cancelled
                        + " cancelled, of " + line.priced.quantity() + " ordered");
            }
            int delivered = count(order, sku, ShipmentStatus.DELIVERED);
            if (line.returned > line.returnRequested || line.returnRequested > delivered) {
                problems.add(order.id + " " + sku + ": " + line.returned + " returned, " + line.returnRequested
                        + " asked back, " + delivered + " delivered");
            }
        }
        for (Shipment shipment : order.shipments) {
            if (shipment.items.isEmpty() != (shipment.status == ShipmentStatus.CANCELLED)) {
                problems.add(order.id + ": parcel " + shipment.id + " is " + shipment.status.label() + " with items " + shipment.items);
            }
        }
        Money byParcels = order.shipments.stream().filter(s -> s.captureId != null).map(s -> s.amount).reduce(Money.ZERO, Money::plus);
        if (!byParcels.equals(order.captured)) {
            problems.add(order.id + ": captured " + order.captured + ", but captured parcels add up to " + byParcels);
        }
        if (order.captured.compareTo(order.authorized) > 0 || order.refunded.compareTo(order.captured) > 0) {
            problems.add(order.id + ": authorized " + order.authorized + ", captured " + order.captured + ", refunded " + order.refunded);
        }
        List<Return> settled = order.returns.stream().filter(r -> r.status == ReturnStatus.REFUNDED).toList();
        Money refunds = settled.stream().map(r -> r.refund).reduce(Money.ZERO, Money::plus);
        Money owed = order.shipments.stream().filter(s -> s.captureFailed).map(s -> s.amount).reduce(Money.ZERO, Money::plus)
                .minus(settled.stream().map(r -> r.forgiven).reduce(Money.ZERO, Money::plus));
        if (!refunds.equals(order.refunded) || !owed.equals(order.unpaid) || order.unpaid.compareTo(Money.ZERO) < 0) {
            problems.add(order.id + ": refunded " + order.refunded + " (returns say " + refunds + "), unpaid " + order.unpaid
                    + " (failed charges less forgiven returns say " + owed + ")");
        }
        Map<String, Integer> toSend = new TreeMap<>();
        for (Shipment shipment : order.shipments) {
            if (shipment.waiting()) {
                shipment.items.forEach((sku, units) -> toSend.merge(sku + "@" + shipment.warehouse.id(), units, Integer::sum));
            }
        }
        Map<String, Integer> held = new TreeMap<>();
        inventory.reservation(order.checkoutId).units()
                .forEach(units -> held.merge(units.sku() + "@" + units.warehouseId(), units.quantity(), Integer::sum));
        if (!toSend.equals(held)) {
            problems.add(order.id + ": parcels still to send " + toSend + ", but its reservation holds " + held);
        }
    }

    private void cancelUnits(Order order, Map<String, Integer> units) {
        Money value = Money.ZERO;
        for (Map.Entry<String, Integer> entry : units.entrySet()) {
            String sku = entry.getKey();
            int left = entry.getValue();
            for (Shipment shipment : order.shipments.reversed()) {
                if (shipment.status != ShipmentStatus.PENDING) {
                    continue;
                }
                int take = Math.min(left, shipment.items.getOrDefault(sku, 0));
                if (take == 0) {
                    continue;
                }
                int keep = shipment.items.get(sku) - take;
                if (keep == 0) {
                    shipment.items.remove(sku);
                } else {
                    shipment.items.put(sku, keep);
                }
                inventory.releaseUnits(order.checkoutId, sku, shipment.warehouse.id(), take);
                if (shipment.items.isEmpty()) {
                    shipment.status = ShipmentStatus.CANCELLED;
                }
                left -= take;
                if (left == 0) {
                    break;
                }
            }
            Line line = order.lines.get(sku);
            line.cancelled += entry.getValue();
            value = value.plus(line.priced.unitPrice().times(entry.getValue()));
        }
        boolean whole = order.lines.values().stream().allMatch(line -> line.cancelled == line.priced.quantity());
        append(order, new LinesCancelled(order.id, order.customerId, units, value, whole, false));
        releaseHoldIfDone(order);
    }

    /** When no parcel is left to ship, what remains of the card hold is released (after the captures before it). */
    private void releaseHoldIfDone(Order order) {
        if (order.holdReleased || order.shipments.stream().anyMatch(Shipment::waiting)) {
            return;
        }
        order.holdReleased = true;
        append(order, new PaymentHoldReleased(order.id, order.customerId, order.authorizationId));
    }

    private static int cancellable(Order order, String sku) {
        return order.shipments.stream().filter(s -> s.status == ShipmentStatus.PENDING)
                .mapToInt(s -> s.items.getOrDefault(sku, 0)).sum();
    }

    private static int returnable(Shipment shipment, String sku) {
        return shipment.items.getOrDefault(sku, 0) - shipment.returnRequested.getOrDefault(sku, 0);
    }

    private static int count(Order order, String sku, ShipmentStatus... statuses) {
        int units = 0;
        for (Shipment shipment : order.shipments) {
            for (ShipmentStatus status : statuses) {
                if (shipment.status == status) {
                    units += shipment.items.getOrDefault(sku, 0);
                }
            }
        }
        return units;
    }

    private void append(Order order, DomainEvent event) {
        outbox.append(order.id, ++order.version, event);
    }

    private static void require(Shipment shipment, ShipmentStatus expected, String action) {
        if (shipment.status != expected) {
            throw new CommerceException("Parcel " + shipment.id + " is " + shipment.status.label() + " and cannot " + action);
        }
    }

    private static Money total(Order order) {
        Money subtotal = order.lines.values().stream().map(line -> line.priced.amount()).reduce(Money.ZERO, Money::plus);
        return subtotal.plus(order.shippingFee);
    }

    private Order find(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new CommerceException("There is no order " + orderId);
        }
        return order;
    }

    private Order orderOfShipment(String shipmentId) {
        Order order = byShipment.get(shipmentId);
        if (order == null) {
            throw new CommerceException("There is no parcel " + shipmentId);
        }
        return order;
    }

    private static Line line(Order order, String sku) {
        Line line = order.lines.get(sku);
        if (line == null) {
            throw new CommerceException("Order " + order.id + " has no " + sku);
        }
        return line;
    }

    private static Shipment shipment(Order order, String shipmentId) {
        return order.shipments.stream().filter(s -> s.id.equals(shipmentId)).findFirst()
                .orElseThrow(() -> new CommerceException("Order " + order.id + " has no parcel " + shipmentId));
    }

    private static Return returnOf(Order order, String returnId) {
        return order.returns.stream().filter(r -> r.id.equals(returnId)).findFirst()
                .orElseThrow(() -> new CommerceException("Order " + order.id + " has no return " + returnId));
    }

    private static <T> T locked(Order order, Supplier<T> action) {
        order.lock.lock();
        try {
            return action.get();
        } finally {
            order.lock.unlock();
        }
    }

    private static OrderStatus status(Order order) {
        List<Shipment> live = order.shipments.stream().filter(s -> s.status != ShipmentStatus.CANCELLED).toList();
        if (live.isEmpty()) {
            return OrderStatus.CANCELLED;
        }
        long sent = live.stream().filter(Shipment::sent).count();
        long delivered = live.stream().filter(s -> s.status == ShipmentStatus.DELIVERED).count();
        if (delivered == live.size()) {
            return OrderStatus.DELIVERED;
        }
        if (sent == live.size()) {
            return OrderStatus.SHIPPED;
        }
        return sent > 0 ? OrderStatus.PARTIALLY_SHIPPED : OrderStatus.CONFIRMED;
    }

    private static OrderView view(Order order) {
        List<LineView> lines = order.lines.values().stream().map(line -> new LineView(line.priced.sku(),
                line.priced.title(), line.priced.unitPrice(), line.priced.quantity(), line.cancelled,
                count(order, line.priced.sku(), ShipmentStatus.SHIPPED, ShipmentStatus.DELIVERED),
                count(order, line.priced.sku(), ShipmentStatus.DELIVERED), line.returned, line.priced.flashSale())).toList();
        Money total = total(order);
        return new OrderView(order.id, order.checkoutId, order.customerId, status(order), lines,
                order.shipments.stream().map(s -> view(order, s)).toList(),
                order.returns.stream().map(r -> view(order, r)).toList(),
                total.minus(order.shippingFee), order.shippingFee, total, order.authorizationId, order.captured,
                order.refunded, order.unpaid, order.placedAt);
    }

    private static ShipmentView view(Order order, Shipment shipment) {
        return new ShipmentView(shipment.id, order.id, shipment.warehouse.id(), shipment.status, shipment.items,
                shipment.amount, shipment.tracking, shipment.deliveredAt, shipment.captureId != null, shipment.captureFailed);
    }

    private static ReturnView view(Order order, Return request) {
        return new ReturnView(request.id, order.id, request.sku, request.quantity, request.status, request.refund,
                request.restocked, request.reason);
    }
}
