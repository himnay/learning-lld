package com.lld.fooddelivery.service;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.cart.Cart;
import com.lld.fooddelivery.cart.CartSnapshot;
import com.lld.fooddelivery.catalog.RestaurantCatalog;
import com.lld.fooddelivery.catalog.RestaurantResult;
import com.lld.fooddelivery.dispatch.AssignmentStrategy;
import com.lld.fooddelivery.dispatch.DeliveryPartner;
import com.lld.fooddelivery.dispatch.DispatchRequest;
import com.lld.fooddelivery.dispatch.DispatchService;
import com.lld.fooddelivery.dispatch.OfferListener;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.geo.TravelEstimator;
import com.lld.fooddelivery.model.Customer;
import com.lld.fooddelivery.model.MenuItem;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OrderLine;
import com.lld.fooddelivery.model.Restaurant;
import com.lld.fooddelivery.order.Order;
import com.lld.fooddelivery.order.OrderEvent;
import com.lld.fooddelivery.order.OrderListener;
import com.lld.fooddelivery.order.OrderStatus;
import com.lld.fooddelivery.order.OrderTracking;
import com.lld.fooddelivery.order.Quote;
import com.lld.fooddelivery.payment.Authorization;
import com.lld.fooddelivery.payment.PaymentGateway;
import com.lld.fooddelivery.pricing.CouponService;
import com.lld.fooddelivery.pricing.Discount;
import com.lld.fooddelivery.pricing.PriceBreakdown;
import com.lld.fooddelivery.pricing.PriceCalculator;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Facade for customers, restaurants and delivery partners.
 * <p>
 * Flow: cart, then {@link #checkout} (a price quote locked for a few minutes), then {@link #placeOrder}
 * (idempotent; reserves stock and the coupon, authorises payment), restaurant accepts, a partner is found,
 * the food is picked up and delivered, and only then is the payment captured.
 * <p>
 * Concurrency: each order has its own lock and every status change runs under it, so the customer, the
 * restaurant, the partner and the timeout job can act on the same order at once and exactly one wins each
 * race. Events are published after the lock is released.
 * <p>
 * Money: an order's status is decided first and is final. What the customer owes for it (the total, a
 * cancellation fee or nothing) is noted in the same locked step and then sent to the payment provider. If the
 * provider does not answer, {@link #processTimeouts} sends the same request again until it does.
 */
public final class FoodDeliveryService {

    private static final System.Logger LOG = System.getLogger(FoodDeliveryService.class.getName());

    private record Placement(String quoteId, CompletableFuture<Order> result) { }

    /** Money promised to a customer. The key stays the same however often the refund is sent. */
    private record Refund(String key, Order order, Money amount) { }

    private final Clock clock;
    private final PaymentGateway payments;
    private final DeliverySettings settings;
    private final RestaurantCatalog catalog = new RestaurantCatalog();
    private final Map<String, Cart> carts = new ConcurrentHashMap<>();
    private final CouponService coupons = new CouponService();
    private final PriceCalculator calculator;
    private final DispatchService dispatch;
    private final Map<String, Customer> customers = new ConcurrentHashMap<>();
    private final Map<String, Quote> quotes = new ConcurrentHashMap<>();
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Placement> placements = new ConcurrentHashMap<>();
    private final Map<String, Money> unsettled = new ConcurrentHashMap<>(); // order id -> to take; zero releases the hold
    private final Set<Refund> unsentRefunds = ConcurrentHashMap.newKeySet();
    private final List<OrderListener> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong customerIds = new AtomicLong();
    private final AtomicLong quoteIds = new AtomicLong();
    private final AtomicLong orderIds = new AtomicLong();
    private final AtomicLong refundIds = new AtomicLong();

    public FoodDeliveryService(Clock clock, PaymentGateway payments, DeliverySettings settings,
                               AssignmentStrategy strategy, OfferListener offerListener) {
        this.clock = clock;
        this.payments = payments;
        this.settings = settings;
        this.calculator = new PriceCalculator(settings.fees(), settings.taxPercent());
        this.dispatch = new DispatchService(clock, settings.travel(), strategy, settings.searchRadiiKm(),
                settings.offerTimeout(), offerListener);
    }

    public RestaurantCatalog catalog() {
        return catalog;
    }

    public CouponService coupons() {
        return coupons;
    }

    public DispatchService dispatch() {
        return dispatch;
    }

    public void addListener(OrderListener listener) {
        listeners.add(listener);
    }

    // ---- customers, browsing and cart ------------------------------------------------------------------

    public Customer registerCustomer(String name) {
        Customer customer = new Customer("c" + customerIds.incrementAndGet(), name);
        customers.put(customer.id(), customer);
        return customer;
    }

    public List<RestaurantResult> search(GeoPoint at, String cuisine) {
        return catalog.search(at, cuisine, clock.instant(), settings.travel());
    }

    public CartSnapshot addToCart(String customerId, String itemId, int quantity) {
        return addToCart(customerId, itemId, quantity, false);
    }

    public CartSnapshot addToCart(String customerId, String itemId, int quantity, boolean startNewCart) {
        MenuItem item = catalog.item(itemId);
        if (!item.isAvailable()) {
            throw new FoodDeliveryException(item.name() + " is not available right now");
        }
        Restaurant restaurant = catalog.restaurant(item.restaurantId());
        return cartOf(customerId).add(restaurant, item, quantity, settings.maxQuantityPerItem(), startNewCart);
    }

    public CartSnapshot removeFromCart(String customerId, String itemId) {
        return cartOf(customerId).remove(itemId);
    }

    public CartSnapshot cart(String customerId) {
        return cartOf(customerId).snapshot();
    }

    // ---- checkout and placement ------------------------------------------------------------------------

    /** Prices the cart for delivery to {@code dropoff}. The quote is what {@link #placeOrder} will charge. */
    public Quote checkout(String customerId, GeoPoint dropoff, String couponCode, Money tip) {
        CartSnapshot cart = cartOf(customerId).snapshot();
        if (cart.isEmpty()) {
            throw new FoodDeliveryException("Your cart is empty");
        }
        Restaurant restaurant = catalog.restaurant(cart.restaurantId());
        Instant now = clock.instant();
        requireOpen(restaurant, now);
        if (!restaurant.deliversTo(dropoff)) {
            throw new FoodDeliveryException(restaurant.name() + " does not deliver to this address");
        }
        List<OrderLine> lines = new ArrayList<>();
        cart.quantities().forEach((itemId, quantity) -> {
            MenuItem item = catalog.item(itemId);
            if (!item.isAvailable()) {
                throw new FoodDeliveryException(item.name() + " is no longer available");
            }
            if (!item.hasStockFor(quantity)) {
                throw new FoodDeliveryException("Only " + item.stockLeft().orElse(0) + " left of " + item.name());
            }
            lines.add(new OrderLine(itemId, item.name(), item.price(), quantity));
        });
        Money subtotal = lines.stream().map(OrderLine::total).reduce(Money.ZERO, Money::plus);
        int surge = surgePercent(restaurant.location());
        Money deliveryFee = settings.fees().deliveryFee(settings.travel().roadKm(restaurant.location(), dropoff), surge);
        Discount discount = couponCode == null ? Discount.NONE : coupons.evaluate(couponCode, customerId,
                restaurant.id(), subtotal, deliveryFee, isFirstOrder(customerId), now);
        PriceBreakdown price = calculator.price(subtotal, deliveryFee, surge, discount, tip == null ? Money.ZERO : tip);
        Duration eta = restaurant.prepTime().plus(settings.travel().travelTime(restaurant.location(), dropoff))
                .plus(settings.assignmentBuffer());
        Quote quote = new Quote("q" + quoteIds.incrementAndGet(), customerId, restaurant.id(), lines, dropoff,
                couponCode, price, eta, now.plus(settings.quoteTtl()), cart.version());
        quotes.put(quote.id(), quote);
        return quote;
    }

    /**
     * Places the order for a quote. Retrying with the same idempotency key (a double tap, a timeout) returns
     * the same order and never authorises the card twice; concurrent retries wait for the first attempt.
     * A failed attempt can be retried with the same key.
     */
    public Order placeOrder(String customerId, String quoteId, String idempotencyKey) {
        String key = customerId + ":" + idempotencyKey;
        Placement mine = new Placement(quoteId, new CompletableFuture<>());
        Placement existing = placements.putIfAbsent(key, mine);
        if (existing != null) {
            if (!existing.quoteId().equals(quoteId)) {
                throw new FoodDeliveryException("Idempotency key " + idempotencyKey + " was already used for another checkout");
            }
            try {
                return existing.result().join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
        try {
            Order order = place(customerId, quoteId);
            mine.result().complete(order);
            return order;
        } catch (RuntimeException e) {
            placements.remove(key, mine);
            mine.result().completeExceptionally(e);
            throw e;
        }
    }

    private Order place(String customerId, String quoteId) {
        Instant now = clock.instant();
        Quote quote = quotes.get(quoteId);
        if (quote == null || !quote.customerId().equals(customerId)
                || !quotes.remove(quoteId, quote)) { // removing the quote makes it single-use
            throw new FoodDeliveryException("Quote " + quoteId + " was not found or has already been used");
        }
        if (!now.isBefore(quote.expiresAt())) {
            throw new FoodDeliveryException("Your quote has expired; check out again to see the current price");
        }
        String orderId = "o" + orderIds.incrementAndGet();
        List<OrderLine> reserved = new ArrayList<>();
        boolean couponRedeemed = false;
        boolean placed = false;
        try {
            Restaurant restaurant = catalog.restaurant(quote.restaurantId());
            requireOpen(restaurant, now);
            for (OrderLine line : quote.lines()) {
                MenuItem item = catalog.item(line.itemId());
                if (!item.isAvailable()) {
                    throw new FoodDeliveryException(item.name() + " is no longer available");
                }
                if (!item.tryReserve(line.quantity())) {
                    throw new FoodDeliveryException(item.name() + " has sold out");
                }
                reserved.add(line);
            }
            if (quote.couponCode() != null) {
                coupons.redeem(quote.couponCode(), customerId, orderId);
                couponRedeemed = true;
            }
            // The quote's id is the key: a repeated attempt finds the same hold, another checkout gets its own.
            Authorization authorization = payments.authorize(quoteId, customerId, quote.price().total());
            if (!authorization.approved()) {
                throw new FoodDeliveryException("Payment declined: " + authorization.declineReason());
            }
            Order order = new Order(orderId, quote, restaurant.location(), authorization.id(), now);
            OrderEvent event = order.event("order placed", now);
            orders.put(orderId, order);
            placed = true;
            cartOf(customerId).clearIfVersion(quote.cartVersion());
            publish(event);
            return order;
        } finally {
            if (!placed) {
                reserved.forEach(line -> catalog.item(line.itemId()).release(line.quantity()));
                if (couponRedeemed) {
                    coupons.release(quote.couponCode(), orderId);
                }
                quotes.putIfAbsent(quoteId, quote); // still valid until it expires: the customer may retry
            }
        }
    }

    // ---- restaurant ------------------------------------------------------------------------------------

    /** The kitchen starts cooking; finding a partner starts now, timed against when the food will be ready. */
    public void acceptOrder(String restaurantId, String orderId, Duration prepTime) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requireRestaurant(order, restaurantId);
            Duration prep = prepTime != null ? prepTime : catalog.restaurant(restaurantId).prepTime();
            order.moveTo(OrderStatus.ACCEPTED, now, restaurantId, "ready in about " + prep.toMinutes() + " min");
            order.setReadyAt(now.plus(prep));
            return order.event("accepted by the restaurant", now);
        });
        publish(event);
        findPartner(order, Set.of());
    }

    /** The restaurant cannot make the order (before or after accepting): the customer pays nothing. */
    public void rejectOrder(String restaurantId, String orderId, String reason) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requireRestaurant(order, restaurantId);
            return rejectLocked(order, restaurantId, reason, now);
        });
        settle(order);
        afterNoCharge(order, true);
        endDispatch(order, event.partnerId());
        publish(event);
    }

    public void markReady(String restaurantId, String orderId) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requireRestaurant(order, restaurantId);
            order.moveTo(OrderStatus.READY, now, restaurantId, "food is ready");
            return order.event("ready for pickup", now);
        });
        publish(event);
    }

    // ---- delivery partners -----------------------------------------------------------------------------

    public DeliveryPartner registerPartner(String name) {
        return dispatch.registerPartner(name);
    }

    public void acceptOffer(String partnerId, String orderId) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            if (order.status().isTerminal()) {
                throw new FoodDeliveryException("Order " + orderId + " is no longer active");
            }
            dispatch.accept(partnerId, orderId);
            order.assignPartner(partnerId);
            return order.event(dispatch.partner(partnerId).name() + " is heading to the restaurant", now);
        });
        publish(event);
    }

    public void declineOffer(String partnerId, String orderId) {
        dispatch.decline(partnerId, orderId);
    }

    /** The partner cannot make it (flat tyre): before pickup the order goes to someone else. */
    public void handBack(String partnerId, String orderId) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requirePartner(order, partnerId);
            if (order.status() != OrderStatus.ACCEPTED && order.status() != OrderStatus.READY) {
                throw new FoodDeliveryException("Only orders that have not been picked up can be handed back");
            }
            order.assignPartner(null);
            return order.event("partner handed the order back; finding another partner", now);
        });
        dispatch.release(partnerId, orderId, false);
        publish(event);
        findPartner(order, Set.of(partnerId));
    }

    public void pickUp(String partnerId, String orderId) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requirePartner(order, partnerId);
            if (order.status() == OrderStatus.ACCEPTED) {
                throw new FoodDeliveryException("Order " + orderId + " is not ready yet");
            }
            order.moveTo(OrderStatus.PICKED_UP, now, partnerId, "picked up");
            return order.event("on the way to you", now);
        });
        publish(event);
    }

    /**
     * Delivered: now, and only now, the full amount is taken. The food has been handed over, and a payment
     * provider that is down cannot undo that.
     */
    public void deliver(String partnerId, String orderId) {
        Order order = order(orderId);
        Instant now = clock.instant();
        OrderEvent event = locked(order, () -> {
            requirePartner(order, partnerId);
            if (order.status() != OrderStatus.PICKED_UP) {
                throw new FoodDeliveryException("Order " + orderId + " has not been picked up");
            }
            order.moveTo(OrderStatus.DELIVERED, now, partnerId, "delivered");
            order.setDeliveredAt(now);
            unsettled.put(orderId, order.price().total());
            return order.event("delivered", now);
        });
        dispatch.release(partnerId, orderId, true);
        publish(event);
        settle(order);
    }

    // ---- customer, after placing -----------------------------------------------------------------------

    /**
     * Cancels the order, charging the fee for how far the kitchen got. {@code acceptedFee} is the fee the
     * customer saw and confirmed: if the restaurant moved on meanwhile and the fee went up, nothing happens
     * and the customer is asked again.
     */
    public Money cancel(String customerId, String orderId, Money acceptedFee) {
        Order order = order(orderId);
        Instant now = clock.instant();
        record Outcome(Money fee, OrderStatus before, OrderEvent event) { }
        Outcome outcome = locked(order, () -> {
            requireCustomer(order, customerId);
            OrderStatus before = order.status();
            Money fee = settings.cancellation().fee(before, order.price());
            if (fee.isGreaterThan(acceptedFee)) {
                throw new FoodDeliveryException("Cancelling now costs " + fee + "; confirm the fee to cancel");
            }
            order.moveTo(OrderStatus.CANCELLED, now, customerId,
                    fee.isZero() ? "cancelled free of charge" : "cancelled with a fee of " + fee);
            unsettled.put(orderId, fee);
            return new Outcome(fee, before, order.event("cancelled by the customer", now));
        });
        settle(order);
        if (outcome.fee().isZero()) {
            afterNoCharge(order, outcome.before() == OrderStatus.PLACED);
        }
        endDispatch(order, outcome.event().partnerId());
        publish(outcome.event());
        return outcome.fee();
    }

    public OrderTracking track(String customerId, String orderId) {
        Order order = order(orderId);
        requireCustomer(order, customerId);
        Instant now = clock.instant();
        return locked(order, () -> {
            String partnerId = order.partnerId();
            // Only while they carry this order: afterwards their location is none of the customer's business.
            GeoPoint partnerAt = partnerId == null || order.status().isTerminal() ? null
                    : dispatch.location(partnerId).orElse(null);
            return new OrderTracking(order.id(), order.status(), partnerId, partnerAt, estimate(order, partnerAt, now));
        });
    }

    public void rate(String customerId, String orderId, int restaurantStars, int partnerStars) {
        if (restaurantStars < 1 || restaurantStars > 5 || partnerStars < 1 || partnerStars > 5) {
            throw new FoodDeliveryException("Ratings are 1 to 5 stars");
        }
        Order order = order(orderId);
        String partnerId = locked(order, () -> {
            requireCustomer(order, customerId);
            if (order.status() != OrderStatus.DELIVERED) {
                throw new FoodDeliveryException("You can rate an order once it is delivered");
            }
            if (order.isRated()) {
                throw new FoodDeliveryException("Order " + orderId + " has already been rated");
            }
            order.markRated();
            return order.partnerId();
        });
        catalog.restaurant(order.restaurantId()).rating().add(restaurantStars);
        dispatch.partner(partnerId).rating().add(partnerStars);
    }

    /**
     * Refunds dishes that did not arrive: what the customer paid for them (after the coupon) plus their tax.
     * A dish can be refunded at most as many times as it was ordered, and never more than was charged. The
     * claim is recorded first, so it counts once even if the provider does not answer the refund.
     */
    public Money reportMissingItems(String customerId, String orderId, Map<String, Integer> missing) {
        Order order = order(orderId);
        Instant now = clock.instant();
        Refund promised = locked(order, () -> {
            requireCustomer(order, customerId);
            if (order.status() != OrderStatus.DELIVERED) {
                throw new FoodDeliveryException("Missing items can be reported after delivery");
            }
            if (unsettled.containsKey(orderId)) {
                throw new FoodDeliveryException("Your payment is still being processed; please try again shortly");
            }
            if (now.isAfter(order.deliveredAt().plus(settings.missingItemWindow()))) {
                throw new FoodDeliveryException("Missing items must be reported within "
                        + settings.missingItemWindow().toHours() + " hours of delivery");
            }
            Money amount = Money.ZERO;
            Map<String, Integer> claimed = new HashMap<>();
            for (Map.Entry<String, Integer> entry : missing.entrySet()) {
                OrderLine line = order.line(entry.getKey());
                int already = order.refundedQuantity(line.itemId());
                if (entry.getValue() <= 0 || already + entry.getValue() > line.quantity()) {
                    throw new FoodDeliveryException("You ordered " + line.quantity() + " x " + line.name()
                            + (already > 0 ? " and " + already + " already refunded" : ""));
                }
                amount = amount.plus(refundFor(order.price(), line.unitPrice().times(entry.getValue())));
                claimed.put(line.itemId(), entry.getValue());
            }
            amount = amount.min(order.charged().minus(order.refunded()));
            order.recordRefund(amount, claimed);
            Refund refund = new Refund("refund-" + refundIds.incrementAndGet(), order, amount);
            if (amount.isPositive()) {
                unsentRefunds.add(refund);
            }
            return refund;
        });
        if (promised.amount().isPositive()) {
            send(promised);
        }
        return promised.amount();
    }

    // ---- background ------------------------------------------------------------------------------------

    /**
     * Run every few seconds by a scheduler: rejects orders of silent restaurants, expires offers and quotes, and
     * sends payments again that the provider has not confirmed.
     */
    public void processTimeouts() {
        Instant now = clock.instant();
        for (Order order : orders.values()) {
            if (order.status() == OrderStatus.PLACED && !now.isBefore(order.placedAt().plus(settings.acceptTimeout()))) {
                OrderEvent event = locked(order, () -> order.status() == OrderStatus.PLACED
                        ? rejectLocked(order, "system", "the restaurant did not respond in time", now) : null);
                if (event != null) {
                    settle(order);
                    afterNoCharge(order, true);
                    endDispatch(order, null);
                    publish(event);
                }
            }
        }
        dispatch.expireOffers();
        unsettled.keySet().forEach(orderId -> settle(order(orderId)));
        unsentRefunds.forEach(this::send);
        quotes.values().removeIf(quote -> !now.isBefore(quote.expiresAt()));
    }

    public Order order(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new FoodDeliveryException("Unknown order " + orderId);
        }
        return order;
    }

    // ---- internals -------------------------------------------------------------------------------------

    private void findPartner(Order order, Set<String> excludedPartners) {
        dispatch.request(new DispatchRequest(order.id(), order.pickup(), order.dropoff(), order.readyAt(),
                clock.instant()), excludedPartners);
        if (order.status().isTerminal()) { // cancelled or rejected while we were asking: withdraw again
            dispatch.cancel(order.id());
        }
    }

    /** Takes what a finished order costs, or releases the hold if that is nothing. Safe to repeat. */
    private void settle(Order order) {
        locked(order, () -> {
            Money amount = unsettled.get(order.id());
            if (amount == null) {
                return null; // the scheduler was faster
            }
            try {
                if (amount.isZero()) {
                    payments.voidAuthorization(order.authorizationId());
                } else {
                    payments.capture(order.authorizationId(), amount);
                }
                order.setCharged(amount);
                unsettled.remove(order.id());
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Payment of " + order.id() + " not confirmed, will retry: " + e);
            }
            return null;
        });
    }

    private void send(Refund refund) {
        try {
            payments.refund(refund.key(), refund.order().authorizationId(), refund.amount());
            unsentRefunds.remove(refund);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, refund.key() + " not confirmed, will retry: " + e);
        }
    }

    private OrderEvent rejectLocked(Order order, String by, String reason, Instant now) {
        if (!order.status().canMoveTo(OrderStatus.REJECTED)) {
            throw new FoodDeliveryException("Order " + order.id() + " is " + order.status().label() + " and cannot be rejected");
        }
        order.moveTo(OrderStatus.REJECTED, now, by, reason);
        unsettled.put(order.id(), Money.ZERO);
        return order.event("rejected: " + reason, now);
    }

    /** The customer pays nothing: the coupon use is given back and, if cooking had not started, the stock. */
    private void afterNoCharge(Order order, boolean releaseStock) {
        if (order.couponCode() != null) {
            coupons.release(order.couponCode(), order.id());
        }
        if (releaseStock) {
            order.lines().forEach(line -> catalog.item(line.itemId()).release(line.quantity()));
        }
    }

    private void endDispatch(Order order, String partnerId) {
        dispatch.cancel(order.id());
        if (partnerId != null) {
            dispatch.release(partnerId, order.id(), false);
        }
    }

    private Instant estimate(Order order, GeoPoint partnerAt, Instant now) {
        TravelEstimator travel = settings.travel();
        Duration ride = travel.travelTime(order.pickup(), order.dropoff());
        return switch (order.status()) {
            case PLACED -> now.plus(catalog.restaurant(order.restaurantId()).prepTime())
                    .plus(settings.assignmentBuffer()).plus(ride);
            case ACCEPTED, READY -> {
                Instant ready = later(order.readyAt(), now);
                Instant partnerArrives = partnerAt == null ? now.plus(settings.assignmentBuffer())
                        : now.plus(travel.travelTime(partnerAt, order.pickup()));
                yield later(ready, partnerArrives).plus(ride);
            }
            case PICKED_UP -> now.plus(travel.travelTime(partnerAt == null ? order.pickup() : partnerAt, order.dropoff()));
            case DELIVERED -> order.deliveredAt();
            case CANCELLED, REJECTED -> null;
        };
    }

    private Money refundFor(PriceBreakdown price, Money itemsValue) {
        Money subtotal = price.itemsSubtotal();
        Money net = itemsValue.scaled(subtotal.minus(price.itemDiscount()).cents(), subtotal.cents());
        return net.plus(net.percent(settings.taxPercent()));
    }

    private int surgePercent(GeoPoint around) {
        DispatchService.DemandSupply local = dispatch.demandSupply(around, settings.surgeRadiusKm());
        return settings.surge().percentFor(local.waitingOrders(), local.availablePartners());
    }

    private boolean isFirstOrder(String customerId) {
        return orders.values().stream().noneMatch(o -> o.customerId().equals(customerId)
                && o.status() != OrderStatus.CANCELLED && o.status() != OrderStatus.REJECTED);
    }

    private Cart cartOf(String customerId) {
        if (!customers.containsKey(customerId)) {
            throw new FoodDeliveryException("Unknown customer " + customerId);
        }
        return carts.computeIfAbsent(customerId, id -> new Cart());
    }

    private void publish(OrderEvent event) {
        for (OrderListener listener : listeners) {
            try {
                listener.onEvent(event);
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Order listener failed: " + e);
            }
        }
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static void requireOpen(Restaurant restaurant, Instant now) {
        if (!restaurant.acceptsOrdersAt(now)) {
            throw new FoodDeliveryException(restaurant.name() + " is not taking orders right now");
        }
    }

    private static void requireCustomer(Order order, String customerId) {
        if (!order.customerId().equals(customerId)) {
            throw new FoodDeliveryException("Order " + order.id() + " is not yours");
        }
    }

    private static void requireRestaurant(Order order, String restaurantId) {
        if (!order.restaurantId().equals(restaurantId)) {
            throw new FoodDeliveryException("Order " + order.id() + " belongs to another restaurant");
        }
    }

    private static void requirePartner(Order order, String partnerId) {
        if (!partnerId.equals(order.partnerId())) {
            throw new FoodDeliveryException("Order " + order.id() + " is not assigned to you");
        }
    }

    private static <T> T locked(Order order, Supplier<T> action) {
        order.lock().lock();
        try {
            return action.get();
        } finally {
            order.lock().unlock();
        }
    }
}
