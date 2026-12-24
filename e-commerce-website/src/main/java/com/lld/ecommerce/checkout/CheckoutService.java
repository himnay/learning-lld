package com.lld.ecommerce.checkout;

import com.lld.ecommerce.CommerceException;
import com.lld.ecommerce.OutOfStockException;
import com.lld.ecommerce.PaymentDeclinedException;
import com.lld.ecommerce.PriceChangedException;
import com.lld.ecommerce.ShopSettings;
import com.lld.ecommerce.catalog.Catalog;
import com.lld.ecommerce.catalog.Product;
import com.lld.ecommerce.events.DomainEvent.CheckoutFailed;
import com.lld.ecommerce.events.Outbox;
import com.lld.ecommerce.flashsale.ClaimStatus;
import com.lld.ecommerce.flashsale.ClaimView;
import com.lld.ecommerce.flashsale.FlashSaleService;
import com.lld.ecommerce.inventory.InventoryService;
import com.lld.ecommerce.inventory.LineRequest;
import com.lld.ecommerce.inventory.PoolTake;
import com.lld.ecommerce.inventory.ReservationExpiredException;
import com.lld.ecommerce.inventory.ReservationView;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.NewOrder;
import com.lld.ecommerce.order.OrderService;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.PricedLine;
import com.lld.ecommerce.payment.Authorization;
import com.lld.ecommerce.payment.PaymentGateway;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Places orders with a saga: price the cart, hold the stock, authorize the card, place the order. Each step is
 * recorded before the next starts, and each can be repeated safely: the reservation is keyed by checkout id, the
 * card provider by idempotency key, the order by checkout id. So the request thread, a retry of the same request,
 * or the recovery job can each pick up a saga where it stopped, one at a time.
 * <p>
 * Before the card is authorized, a failure is undone (compensation): the stock and any flash-sale claim are given
 * back. Once the card is authorized the saga moves forward to the order; the only way back from there is stock that
 * vanished while the payment was in doubt, and then the authorization is voided. A payment whose outcome is unknown
 * (the provider timed out) is never guessed: the shopper is told it is pending, the stock stays held, and the same
 * key is retried until the provider answers or the saga gives up.
 */
public final class CheckoutService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    private static final class Saga {
        final CheckoutRequest request;
        final String fingerprint;
        final ReentrantLock driving = new ReentrantLock();
        final List<String> history = Collections.synchronizedList(new ArrayList<>());
        volatile SagaState state = SagaState.STARTED;
        volatile Instant updatedAt;
        volatile String orderId;
        volatile RuntimeException failure;
        volatile ClaimView claim;
        volatile int attempts;
        List<PricedLine> lines = List.of();
        Money shippingFee = Money.ZERO;
        Money total = Money.ZERO;
        String authorizationId;
        boolean paymentInDoubt; // asked for a hold, and no answer so far
        boolean answeredPending;

        Saga(CheckoutRequest request, String fingerprint, Instant now) {
            this.request = request;
            this.fingerprint = fingerprint;
            this.updatedAt = now;
        }

        String id() {
            return request.checkoutId();
        }
    }

    private final Clock clock;
    private final Catalog catalog;
    private final InventoryService inventory;
    private final FlashSaleService flashSales;
    private final PaymentGateway payments;
    private final OrderService orders;
    private final Outbox outbox;
    private final ShopSettings settings;
    private final SagaHooks hooks;
    private final Map<String, Saga> sagas = new ConcurrentHashMap<>();

    public CheckoutService(Clock clock, Catalog catalog, InventoryService inventory, FlashSaleService flashSales,
                           PaymentGateway payments, OrderService orders, Outbox outbox, ShopSettings settings,
                           SagaHooks hooks) {
        this.clock = clock;
        this.catalog = catalog;
        this.inventory = inventory;
        this.flashSales = flashSales;
        this.payments = payments;
        this.orders = orders;
        this.outbox = outbox;
        this.settings = settings;
        this.hooks = hooks;
    }

    /**
     * Places the order, or says the payment is pending, or throws why not ({@link OutOfStockException},
     * {@link PriceChangedException}, {@link PaymentDeclinedException}, ...). The same request again (same key, same
     * cart) gets the same outcome and never a second order; it resumes the saga if it had stopped.
     */
    public CheckoutResult checkout(CheckoutRequest request) {
        validate(request);
        Saga fresh = new Saga(request, fingerprint(request), clock.instant());
        Saga saga = sagas.putIfAbsent(request.checkoutId(), fresh);
        if (saga == null) {
            saga = fresh;
        } else if (!saga.fingerprint.equals(fresh.fingerprint)) {
            throw new CommerceException("Checkout " + request.checkoutId() + " was already used for a different order");
        }
        saga.driving.lock();
        try {
            return advance(saga, false);
        } finally {
            saga.driving.unlock();
        }
    }

    /**
     * The recovery job, run every few seconds. Takes over sagas nobody has moved for {@code recoverAfter}: one that
     * stopped before the payment is undone (the shopper already saw an error, so they are not charged later); one
     * waiting for the provider asks it again with the same key; one already authorized is finished. Sagas a request
     * thread is driving are left alone. Returns how many sagas it took over.
     */
    public int recover() {
        Instant now = clock.instant();
        int handled = 0;
        for (Saga saga : sagas.values()) {
            SagaState state = saga.state;
            if (state == SagaState.CONFIRMED || state == SagaState.FAILED
                    || now.isBefore(saga.updatedAt.plus(settings.recoverAfter())) || !saga.driving.tryLock()) {
                continue;
            }
            try {
                if (saga.state == SagaState.STARTED || saga.state == SagaState.RESERVED) {
                    compensate(saga, new CommerceException("Checkout " + saga.id() + " did not finish; nothing was charged"), true);
                } else {
                    advance(saga, true);
                }
            } catch (CommerceException outcomeRecorded) {
                // the saga failed, and its log says why
            } finally {
                saga.driving.unlock();
            }
            handled++;
        }
        return handled;
    }

    public SagaView saga(String checkoutId) {
        Saga saga = sagas.get(checkoutId);
        if (saga == null) {
            throw new CommerceException("There is no checkout " + checkoutId);
        }
        RuntimeException failure = saga.failure;
        List<String> history;
        synchronized (saga.history) {
            history = List.copyOf(saga.history);
        }
        return new SagaView(checkoutId, saga.state, history, saga.orderId, failure == null ? null : failure.getMessage(), saga.attempts);
    }

    /** The scrubber: confirmed sagas have orders; failed ones hold no stock, no claim and no order. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        for (Saga saga : sagas.values()) {
            String id = saga.id();
            Optional<OrderView> order = orders.forCheckout(id);
            if (saga.state == SagaState.CONFIRMED && order.isEmpty()) {
                problems.add("Checkout " + id + " is confirmed but has no order");
            }
            if (saga.state != SagaState.FAILED) {
                continue;
            }
            if (order.isPresent()) {
                problems.add("Checkout " + id + " failed but placed order " + order.get().id());
            }
            inventory.findReservation(id).filter(r -> r.status().holds())
                    .ifPresent(r -> problems.add("Checkout " + id + " failed but still holds " + r.units()));
            ClaimView claim = saga.claim;
            if (claim != null) {
                ClaimView now = flashSales.claim(claim.id());
                if (id.equals(now.checkoutId()) && now.status() != ClaimStatus.EXPIRED && now.status() != ClaimStatus.ACTIVE) {
                    problems.add("Checkout " + id + " failed but its claim " + claim.id() + " is " + now.status().label());
                }
            }
        }
        return problems;
    }

    private CheckoutResult advance(Saga saga, boolean recovering) {
        while (true) {
            switch (saga.state) {
                case STARTED -> start(saga, recovering);
                case RESERVED -> move(saga, SagaState.AUTHORIZING, "asking the card provider for " + saga.total);
                case AUTHORIZING -> {
                    if (!authorize(saga, recovering)) {
                        saga.answeredPending = true;
                        return new CheckoutResult(saga.id(), CheckoutStatus.PENDING, null, saga.total,
                                "We are confirming your payment and will email you when the order is placed");
                    }
                }
                case AUTHORIZED -> confirm(saga, recovering);
                case CONFIRMED -> {
                    return new CheckoutResult(saga.id(), CheckoutStatus.CONFIRMED, saga.orderId, saga.total,
                            "Order " + saga.orderId + " is placed");
                }
                case COMPENSATING -> {
                    compensate(saga, saga.failure, recovering);
                    throw saga.failure;
                }
                case FAILED -> throw saga.failure;
            }
        }
    }

    /** Prices the cart, takes the flash-sale claim, and holds the stock: all or nothing. */
    private void start(Saga saga, boolean recovering) {
        CheckoutRequest request = saga.request;
        try {
            List<PricedLine> lines = new ArrayList<>();
            Map<String, Money> seen = new LinkedHashMap<>();
            Map<String, Money> rises = new LinkedHashMap<>();
            for (CartLine line : request.lines()) {
                Product product = catalog.product(line.sku());
                if (product.price().compareTo(line.seenPrice()) > 0) {
                    seen.put(line.sku(), line.seenPrice());
                    rises.put(line.sku(), product.price());
                }
                lines.add(new PricedLine(line.sku(), product.title(), Money.min(product.price(), line.seenPrice()), line.quantity(), false));
            }
            if (!rises.isEmpty()) {
                throw new PriceChangedException(seen, rises);
            }
            PoolTake take = null;
            if (request.claimId() != null) {
                ClaimView claim = flashSales.beginCheckout(request.claimId(), request.customerId(), saga.id());
                saga.claim = claim;
                if (request.lines().stream().anyMatch(line -> line.sku().equals(claim.sku()))) {
                    throw new CommerceException(claim.sku() + " is on flash sale: buy it with the claim alone, one per claim");
                }
                lines.add(new PricedLine(claim.sku(), catalog.product(claim.sku()).title(), claim.price(), 1, true));
                take = new PoolTake(claim.poolId(), claim.sku(), 1, request.shipTo());
            }
            Money subtotal = lines.stream().map(PricedLine::amount).reduce(Money.ZERO, Money::plus);
            saga.lines = List.copyOf(lines);
            saga.shippingFee = subtotal.compareTo(settings.freeShippingFrom()) >= 0 ? Money.ZERO : settings.shippingFee();
            saga.total = subtotal.plus(saga.shippingFee);
            List<LineRequest> fromStock = request.lines().stream().map(line -> new LineRequest(line.sku(), line.quantity())).toList();
            ReservationView held = inventory.reserve(saga.id(), fromStock, request.shipTo(), settings.reservationHold(), take);
            move(saga, SagaState.RESERVED, held.units().isEmpty() ? "the flash-sale claim" : "holding " + held.units());
        } catch (CommerceException refused) {
            throw fail(saga, refused, recovering);
        }
    }

    /** Asks the provider for the hold on the card. False while its answer is unknown. */
    private boolean authorize(Saga saga, boolean recovering) {
        if (saga.attempts >= settings.maxAuthorizationAttempts()) {
            throw fail(saga, new CommerceException("We could not confirm your payment, so checkout " + saga.id()
                    + " was cancelled; any hold on your card will be released"), recovering);
        }
        try {
            inventory.renew(saga.id(), settings.reservationHold());
        } catch (OutOfStockException gone) {
            throw fail(saga, soldOutWhilePaying(gone), recovering);
        }
        saga.attempts++;
        saga.paymentInDoubt = true;
        Authorization answer;
        try {
            answer = payments.authorize("auth-" + saga.id(), saga.request.customerId(), saga.total);
        } catch (RuntimeException noAnswer) {
            note(saga, "no answer from the card provider (attempt " + saga.attempts + ")");
            return false;
        }
        saga.paymentInDoubt = false;
        if (!answer.approved()) {
            throw fail(saga, new PaymentDeclinedException(answer.reason()), recovering);
        }
        saga.authorizationId = answer.id();
        move(saga, SagaState.AUTHORIZED, saga.total + " held on the card as " + answer.id());
        return true;
    }

    /** The pivot: commit the stock (with the flash-sale unit), spend the claim, and place the order. */
    private void confirm(Saga saga, boolean recovering) {
        ReservationView reservation;
        try {
            reservation = inventory.commit(saga.id());
        } catch (ReservationExpiredException expired) {
            try {
                inventory.renew(saga.id(), settings.reservationHold());
                reservation = inventory.commit(saga.id());
            } catch (OutOfStockException gone) {
                throw fail(saga, soldOutWhilePaying(gone), recovering);
            }
        }
        ClaimView claim = saga.claim;
        if (claim != null) {
            flashSales.completeCheckout(claim.id(), saga.id());
        }
        CheckoutRequest request = saga.request;
        OrderView order = orders.place(new NewOrder(saga.id(), request.customerId(), request.shipTo(), saga.lines,
                saga.shippingFee, saga.authorizationId, saga.total, reservation));
        saga.orderId = order.id();
        move(saga, SagaState.CONFIRMED, "order " + order.id() + " placed");
    }

    private RuntimeException fail(Saga saga, RuntimeException reason, boolean recovering) {
        compensate(saga, reason, recovering);
        return reason;
    }

    /**
     * Undoes what the saga did: gives the stock and the claim back, and voids the authorization if there is or
     * might be one. If the provider cannot say yet whether it authorized, the saga stays compensating (with its
     * stock already given back) and the recovery job asks again later.
     */
    private void compensate(Saga saga, RuntimeException reason, boolean recovering) {
        if (saga.state != SagaState.COMPENSATING) {
            saga.failure = reason;
            move(saga, SagaState.COMPENSATING, reason.getMessage());
        }
        inventory.release(saga.id());
        ClaimView claim = saga.claim;
        if (claim != null) {
            flashSales.abortCheckout(claim.id(), saga.id());
        }
        if (!releasePayment(saga)) {
            note(saga, "the card provider has not answered; the hold will be voided once it does");
            return;
        }
        move(saga, SagaState.FAILED, "nothing charged");
        if (recovering || saga.answeredPending) {
            outbox.append("checkout-" + saga.id(), 1, new CheckoutFailed(saga.id(), saga.request.customerId(), reason.getMessage()));
        }
    }

    /**
     * Voids the authorization, if there is or might be one. To void a hold whose answer was lost, the same request
     * is sent again: the provider returns its first answer (and the hold's id) or, if it never saw the request,
     * makes the hold now, which is voided at once. False if the provider still does not answer.
     */
    private boolean releasePayment(Saga saga) {
        try {
            if (saga.paymentInDoubt) {
                Authorization answer = payments.authorize("auth-" + saga.id(), saga.request.customerId(), saga.total);
                saga.paymentInDoubt = false;
                saga.authorizationId = answer.id(); // null if the provider declined
            }
            if (saga.authorizationId != null) {
                payments.voidAuthorization("void-" + saga.id(), saga.authorizationId);
            }
            return true;
        } catch (RuntimeException noAnswer) {
            return false;
        }
    }

    private static CommerceException soldOutWhilePaying(OutOfStockException gone) {
        return new CommerceException("Sold out while your payment was being confirmed (" + gone.getMessage()
                + "); any hold on your card will be released");
    }

    private void move(Saga saga, SagaState state, String detail) {
        saga.state = state;
        note(saga, state + ": " + detail);
        hooks.reached(state, saga.id());
    }

    private void note(Saga saga, String entry) {
        saga.updatedAt = clock.instant();
        saga.history.add(TIME.format(saga.updatedAt) + " " + entry);
    }

    private void validate(CheckoutRequest request) {
        if (request.checkoutId() == null || request.checkoutId().isBlank()) {
            throw new CommerceException("A checkout needs a key, so that a retry is never a second order");
        }
        if (request.lines().isEmpty() && request.claimId() == null) {
            throw new CommerceException("The cart is empty");
        }
        Set<String> skus = new HashSet<>();
        for (CartLine line : request.lines()) {
            if (line.quantity() < 1 || line.quantity() > settings.maxPerLine()) {
                throw new CommerceException("Between 1 and " + settings.maxPerLine() + " of " + line.sku()
                        + " per order, not " + line.quantity());
            }
            if (!skus.add(line.sku())) {
                throw new CommerceException(line.sku() + " appears twice; change its quantity instead");
            }
        }
    }

    /** What makes two requests "the same": everything but the key. Prices are included: they are what was agreed. */
    private static String fingerprint(CheckoutRequest request) {
        return request.customerId() + "|" + request.shipTo().latitude() + "," + request.shipTo().longitude() + "|"
                + request.lines().stream().sorted(Comparator.comparing(CartLine::sku)).map(CartLine::toString)
                .collect(Collectors.joining(",")) + "|" + request.claimId();
    }
}
