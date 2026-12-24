package com.lld.bookstore.order;

import com.lld.bookstore.BookstoreException;
import com.lld.bookstore.Notifier;
import com.lld.bookstore.catalog.CatalogService;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.digital.Library;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.OrderLine.Stage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Orders for printed books and e-books, which are fulfilled very differently.
 *
 * <ul>
 *   <li><b>E-books</b> have no stock. A checkout claims the licence first (so the same customer cannot buy one twice,
 *       even from two tabs at once), and the e-book is in the library the moment payment succeeds. It can be returned
 *       within 7 days if it has not been downloaded.</li>
 *   <li><b>Printed books</b> are held per edition. A checkout locks one shelf at a time and undoes what it took if a
 *       later line fails, so it needs no lock ordering. A paid line that cannot be served joins the edition's waiting
 *       queue (a backorder), which is served strictly in order: a new order never takes copies ahead of it.</li>
 *   <li><b>Preorders</b> are not charged at checkout. On release day the release job charges each one, in the order
 *       placed, at the lowest price since it was placed, then delivers the e-book or sets copies aside. Until the job
 *       has finished with an edition, new orders for it are preorders too, so nobody overtakes a preorder. When the
 *       processor cannot be reached, the preorder goes back to the head of the queue with its price kept, and the
 *       edition stays on preorder until a later run charges it with the same key and amount.</li>
 *   <li><b>Withdrawn editions</b> close their shelf: nothing may start waiting for them, so a checkout or a release
 *       charge that was in flight during the withdrawal cancels and refunds its line instead of waiting forever.</li>
 *   <li><b>Money going back</b> is noted before it is sent. If the processor cannot be reached, the cancellation
 *       stands and {@link #retryRefunds} sends the refund again.</li>
 * </ul>
 *
 * Lock order is order, then shelf, then library account; the payment processor is never called with a lock held.
 */
public final class OrderService {

    public static final Money FREE_SHIPPING_FROM = Money.of("35.00");
    public static final Money SHIPPING_FEE = Money.of("3.99");
    public static final Duration EBOOK_RETURN_WINDOW = Duration.ofDays(7);
    private static final String NO_LONGER_SOLD = "no longer sold";
    private static final System.Logger LOG = System.getLogger(OrderService.class.getName());

    private final CatalogService catalog;
    private final Library library;
    private final PaymentGateway payments;
    private final Notifier notifier;
    private final TaxPolicy tax;
    private final Clock clock;
    private final ZoneId zone;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Order> byKey = new ConcurrentHashMap<>();
    private final Map<String, List<Order>> byCustomer = new ConcurrentHashMap<>();
    private final Map<Isbn, Shelf> shelves = new ConcurrentHashMap<>();
    /** Refunds the processor has not confirmed yet, by key. In production: an outbox table. */
    private final Map<String, Runnable> openRefunds = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger(1000);
    private final Object releaseJob = new Object();
    private final List<PurchaseListener> purchaseListeners = new CopyOnWriteArrayList<>();
    private final List<StockListener> stockListeners = new CopyOnWriteArrayList<>();

    public OrderService(CatalogService catalog, Library library, PaymentGateway payments, Notifier notifier,
                        TaxPolicy tax, Clock clock, ZoneId zone) {
        this.catalog = catalog;
        this.library = library;
        this.payments = payments;
        this.notifier = notifier;
        this.tax = tax;
        this.clock = clock;
        this.zone = zone;
    }

    public void addPurchaseListener(PurchaseListener listener) {
        purchaseListeners.add(listener);
    }

    public void addStockListener(StockListener listener) {
        stockListeners.add(listener);
    }

    /**
     * Places an order. Retrying with the same key returns the same order; the same key with a different cart is
     * refused. A failed checkout keeps nothing (no copies, no licence claims) and frees its key for a retry.
     *
     * @param allowBackorder accept printed books that are out of stock, to be shipped when copies arrive
     */
    public Order checkout(String key, String customerId, List<CartItem> items, boolean allowBackorder) {
        if (items == null || items.isEmpty()) {
            throw new BookstoreException("The cart is empty");
        }
        Map<Isbn, Integer> wanted = new LinkedHashMap<>();
        items.forEach(item -> wanted.merge(item.isbn(), item.quantity(), Integer::sum));
        String fingerprint = customerId + "|" + wanted + "|" + allowBackorder;
        Order earlier = byKey.get(key);
        Order order = earlier != null ? null
                : new Order("O-" + sequence.incrementAndGet(), customerId, key, fingerprint, clock.instant());
        if (order != null) {
            earlier = byKey.putIfAbsent(key, order);
        }
        if (earlier != null) {
            if (!earlier.fingerprint().equals(fingerprint)) {
                throw new BookstoreException("Checkout key " + key + " was already used for a different order");
            }
            if (!earlier.isPlaced()) {
                throw new BookstoreException("Order " + earlier.id() + " is still being placed: try again in a moment");
            }
            return earlier;
        }
        try {
            place(order, wanted, allowBackorder);
            return order;
        } catch (RuntimeException failure) {
            if (!order.isPlaced()) {
                byKey.remove(key, order);
            }
            throw failure;
        }
    }

    private void place(Order order, Map<Isbn, Integer> wanted, boolean allowBackorder) {
        String customer = order.customerId();
        for (Map.Entry<Isbn, Integer> item : wanted.entrySet()) {
            Edition edition = catalog.edition(item.getKey());
            if (edition.withdrawn()) {
                throw new BookstoreException(catalog.describe(edition.isbn()) + " is no longer sold");
            }
            if (edition.format().digital() && item.getValue() != 1) {
                throw new BookstoreException("An e-book is bought once: " + catalog.describe(edition.isbn())
                        + " cannot have quantity " + item.getValue());
            }
            order.lines.add(new OrderLine(order, order.id() + "-" + (order.lines.size() + 1), edition,
                    catalog.work(edition.workId()).title(), item.getValue()));
        }
        List<OrderLine> claimed = new ArrayList<>();
        List<OrderLine> held = new ArrayList<>();
        try {
            for (OrderLine line : order.lines) {
                if (line.digital()) {
                    library.claim(customer, line.isbn(), order.id());
                    claimed.add(line);
                }
            }
            for (OrderLine line : order.lines) {
                Shelf shelf = shelf(line.isbn());
                synchronized (shelf) {
                    if (shelf.closed) {
                        throw new BookstoreException(catalog.describe(line.isbn()) + " is no longer sold");
                    }
                    if (!shelf.onSale) {
                        line.preorder = true;
                    } else if (!line.digital()) {
                        if (shelf.waiting.isEmpty() && shelf.available() >= line.quantity()) {
                            shelf.reserved += line.quantity();
                            line.held = true;
                            held.add(line);
                        } else if (!allowBackorder) {
                            throw new OutOfStockException(outOfStock(line, shelf));
                        }
                    }
                }
            }
            Money physical = Money.ZERO;
            Money due = Money.ZERO;
            for (OrderLine line : order.lines) {
                if (!line.preorder) {
                    Money price = catalog.edition(line.isbn()).price();
                    line.price(price, tax.taxOn(line.format(), price.times(line.quantity())));
                    line.paidAtCheckout = true;
                    due = due.plus(line.total());
                    if (!line.digital()) {
                        physical = physical.plus(price.times(line.quantity()));
                    }
                }
            }
            order.shipping = physical.isPositive() && physical.compareTo(FREE_SHIPPING_FROM) < 0 ? SHIPPING_FEE : Money.ZERO;
            due = due.plus(order.shipping);
            if (due.isPositive()) {
                Charge charge = chargeOrUndo("checkout-" + order.id(), customer, due);
                if (!charge.approved()) {
                    throw new PaymentDeclinedException("Your card was declined (" + charge.declineReason() + "): nothing was charged");
                }
                order.checkoutChargeId = charge.id();
                order.checkoutCharged = due;
            }
        } catch (RuntimeException failure) {
            List<OrderLine> served = new ArrayList<>();
            held.forEach(line -> served.addAll(releaseHeld(line)));
            claimed.forEach(line -> library.release(customer, line.isbn(), order.id()));
            announce(served);
            throw failure;
        }
        List<String> paidWorks = new ArrayList<>();
        List<OrderLine> served = new ArrayList<>();
        List<OrderLine> orphans = new ArrayList<>();
        synchronized (order) {
            orders.put(order.id(), order);
            byCustomer.computeIfAbsent(customer, c -> new CopyOnWriteArrayList<>()).add(order);
            for (OrderLine line : order.lines) {
                if (line.preorder) {
                    line.stage = Stage.PREORDERED;
                    continue;
                }
                line.chargeId = order.checkoutChargeId;
                paidWorks.add(line.workId());
                if (line.digital()) {
                    library.grant(customer, line.isbn(), order.id());
                    line.stage = Stage.DELIVERED;
                    line.deliveredAt = clock.instant();
                } else {
                    line.stage = Stage.OPEN;
                    if (!line.held && !enqueue(line, served)) {
                        orphans.add(line);
                    }
                }
            }
            order.placed = true;
        }
        notifier.notify(customer, placedMessage(order));
        announce(served);
        if (!paidWorks.isEmpty()) {
            purchased(customer, paidWorks);
        }
        order.lines.stream().filter(line -> line.preorder).forEach(this::registerPreorder);
        orphans.forEach(line -> cancelLine(line, NO_LONGER_SOLD, true));
    }

    /** Ships every line of the order whose copies are set aside. */
    public List<OrderLine> ship(String orderId) {
        Order order = order(orderId);
        List<OrderLine> shipped = new ArrayList<>();
        synchronized (order) {
            for (OrderLine line : order.lines) {
                if (!line.digital() && line.stage == Stage.OPEN) {
                    Shelf shelf = shelf(line.isbn());
                    synchronized (shelf) {
                        if (line.held) {
                            shelf.onHand -= line.quantity();
                            shelf.reserved -= line.quantity();
                            shelf.shipped += line.quantity();
                            line.held = false;
                            line.stage = Stage.SHIPPED;
                            shipped.add(line);
                        }
                    }
                }
            }
        }
        if (shipped.isEmpty()) {
            throw new BookstoreException("Order " + orderId + " has nothing ready to ship");
        }
        notifier.notify(order.customerId(), "Order " + orderId + " has shipped: "
                + String.join(", ", shipped.stream().map(OrderLine::describe).toList()));
        return shipped;
    }

    public void deliver(String orderId) {
        Order order = order(orderId);
        synchronized (order) {
            List<OrderLine> shipped = order.lines.stream().filter(l -> l.stage == Stage.SHIPPED).toList();
            if (shipped.isEmpty()) {
                throw new BookstoreException("Order " + orderId + " has nothing on its way");
            }
            for (OrderLine line : shipped) {
                line.stage = Stage.DELIVERED;
                line.deliveredAt = clock.instant();
            }
        }
    }

    /**
     * Cancels a line that has not shipped and refunds what it cost; when the last printed line paid at checkout goes,
     * the shipping fee goes back too. Shipped books are returned, not cancelled; e-books use {@link #returnEbook}.
     */
    public Money cancel(String orderId, Isbn isbn) {
        Order order = order(orderId);
        Money refund = cancelLine(order.line(isbn), "cancelled at your request", false);
        return refund == null ? Money.ZERO : refund;
    }

    /** Returns an e-book bought less than 7 days ago that has not been downloaded, and refunds it. */
    public Money returnEbook(String orderId, Isbn isbn) {
        Order order = order(orderId);
        OrderLine line = order.line(isbn);
        Money refund;
        synchronized (order) {
            if (!line.digital()) {
                throw new BookstoreException(line.describe() + " is a printed book: cancel it, or send it back once it arrives");
            }
            if (line.stage != Stage.DELIVERED) {
                throw new BookstoreException(line.describe() + (line.stage == Stage.REFUNDED ? " has already been returned"
                        : " is not in your library yet"));
            }
            if (clock.instant().isAfter(line.deliveredAt.plus(EBOOK_RETURN_WINDOW))) {
                throw new BookstoreException(line.describe() + " was delivered more than 7 days ago, so it can no longer be returned");
            }
            library.revokeUnlessDownloaded(order.customerId(), isbn, order.id());
            line.stage = Stage.REFUNDED;
            refund = line.total();
            line.refunded = refund;
        }
        refund("return-" + line.id(), line.chargeId, refund);
        notifier.notify(order.customerId(), "Returned " + line.describe() + ": refunded " + refund);
        return refund;
    }

    /**
     * The release job, run just after midnight in the store's time zone: for every edition released by today, charges
     * its preorders one by one in the order they were placed, then puts the edition on sale. Running it twice at once
     * is prevented, since two runs could serve preorders out of order. When the processor cannot be reached, the job
     * stops working on that edition (which stays on preorder) and goes on with the others; run it again later.
     *
     * @return preorders charged or declined
     */
    public int releaseDue() {
        synchronized (releaseJob) {
            LocalDate today = today();
            int processed = 0;
            List<Shelf> due = shelves.values().stream()
                    .filter(s -> !s.onSale && catalog.edition(s.isbn).releasedBy(today))
                    .sorted(Comparator.comparing(s -> s.isbn)).toList();
            for (Shelf shelf : due) {
                boolean finished = true;
                while (true) {
                    OrderLine next;
                    synchronized (shelf) {
                        next = shelf.preorders.pollFirst();
                        if (next == null) {
                            shelf.onSale = true;
                            break;
                        }
                    }
                    if (!fulfilReleased(next)) {
                        finished = false;
                        break;
                    }
                    processed++;
                }
                if (finished) {
                    List<OrderLine> served;
                    synchronized (shelf) {
                        served = serve(shelf);
                    }
                    announce(served);
                }
            }
            return processed;
        }
    }

    /** Copies arrive: the waiting queue is served first, and only then may anyone else buy (and be told). */
    public void receiveStock(Isbn isbn, int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Receive at least one copy");
        }
        if (catalog.edition(isbn).format().digital()) {
            throw new IllegalArgumentException(catalog.describe(isbn) + " is digital and has no stock");
        }
        Shelf shelf = shelf(isbn);
        List<OrderLine> served;
        int available;
        synchronized (shelf) {
            shelf.onHand += quantity;
            shelf.received += quantity;
            served = shelf.onSale ? serve(shelf) : List.of();
            available = shelf.onSale && !shelf.closed && shelf.waiting.isEmpty() ? shelf.available() : 0;
        }
        announce(served);
        if (available > 0) {
            stockListeners.forEach(listener -> listener.backInStock(isbn, available));
        }
    }

    /**
     * For an edition the catalog has withdrawn: closes its shelf, so no line can start waiting for it, then cancels
     * and refunds every preorder and backorder already waiting. Lines with copies set aside still ship. Called after
     * the catalog's change and outside its lock, because refunds talk to the processor.
     *
     * @return lines cancelled
     */
    public int cancelWaiting(Isbn isbn) {
        if (!catalog.edition(isbn).withdrawn()) {
            throw new IllegalStateException("Withdraw " + isbn + " from the catalog first");
        }
        Shelf shelf = shelf(isbn);
        List<OrderLine> waiting;
        synchronized (shelf) {
            shelf.closed = true;
            waiting = new ArrayList<>(shelf.preorders);
            waiting.addAll(shelf.waiting);
        }
        int cancelled = 0;
        for (OrderLine line : waiting) {
            if (cancelLine(line, NO_LONGER_SOLD, true) != null) {
                cancelled++;
            }
        }
        return cancelled;
    }

    /** Sends every refund that has not got through yet. Run it every few minutes. Returns how many are still open. */
    public int retryRefunds() {
        List.copyOf(openRefunds.keySet()).forEach(this::sendRefund);
        return openRefunds.size();
    }

    public Order order(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new BookstoreException("There is no order " + orderId);
        }
        return order;
    }

    public List<Order> orders() {
        return orders.values().stream().sorted(Comparator.comparing(Order::id)).toList();
    }

    public List<Order> ordersOf(String customerId) {
        return List.copyOf(byCustomer.getOrDefault(customerId, List.of()));
    }

    /** Has the customer paid for any edition of the work (and not had it cancelled or refunded)? */
    public boolean hasBought(String customerId, String workId) {
        return byCustomer.getOrDefault(customerId, List.of()).stream().flatMap(o -> o.lines.stream())
                .anyMatch(l -> l.workId().equals(workId)
                        && (l.stage == Stage.OPEN || l.stage == Stage.SHIPPED || l.stage == Stage.DELIVERED));
    }

    public StockLevel stock(Isbn isbn) {
        Shelf shelf = shelf(isbn);
        synchronized (shelf) {
            return new StockLevel(shelf.onHand, shelf.reserved, shelf.available(), shelf.waiting.size(), shelf.onSale);
        }
    }

    /** 1 for the head of the waiting queue; 0 when the line is not waiting. */
    public int queuePosition(String orderId, Isbn isbn) {
        OrderLine line = order(orderId).line(isbn);
        Shelf shelf = shelf(isbn);
        synchronized (shelf) {
            int position = 1;
            for (OrderLine waiting : shelf.waiting) {
                if (waiting == line) {
                    return position;
                }
                position++;
            }
            return 0;
        }
    }

    /** Money taken from customers net of refunds, by the orders' own records; must equal the processor's books. */
    public Money netTaken() {
        Money net = Money.ZERO;
        for (Order order : orders.values()) {
            synchronized (order) {
                net = net.plus(order.checkoutCharged);
                if (order.shippingRefunded) {
                    net = net.minus(order.shipping);
                }
                for (OrderLine line : order.lines) {
                    if (!line.paidAtCheckout && line.chargeId != null) {
                        net = net.plus(line.total());
                    }
                    net = net.minus(line.refunded);
                }
            }
        }
        return net;
    }

    /** Checks stock, queues, payments and licences against each other. Run with no orders in flight. */
    public List<String> check() {
        List<String> problems = new ArrayList<>();
        openRefunds.keySet().forEach(key -> problems.add("Refund " + key + " is not confirmed yet"));
        Map<Isbn, Integer> heldCopies = new HashMap<>();
        for (Order order : orders()) {
            synchronized (order) {
                Money paidAtCheckout = order.shipping;
                for (OrderLine line : order.lines) {
                    String name = "Line " + line.id() + " (" + line.describe() + ")";
                    if (line.paidAtCheckout) {
                        paidAtCheckout = paidAtCheckout.plus(line.total());
                    }
                    switch (line.stage) {
                        case PREORDERED -> {
                            if (line.chargeId != null) {
                                problems.add(name + " is a preorder but has been charged");
                            }
                        }
                        case CHARGING -> problems.add(name + " is stuck being charged");
                        case OPEN, SHIPPED, DELIVERED -> {
                            if (line.chargeId == null || !line.refunded.equals(Money.ZERO)) {
                                problems.add(name + " is " + line.stage + " but is not paid, or has been refunded");
                            }
                        }
                        case CANCELLED -> {
                            Money expected = line.chargeId == null ? Money.ZERO : line.total();
                            if (!line.refunded.equals(expected)) {
                                problems.add(name + " is cancelled with " + line.refunded + " refunded instead of " + expected);
                            }
                        }
                        case REFUNDED -> {
                            if (!line.digital() || !line.refunded.equals(line.total())) {
                                problems.add(name + " is refunded wrongly");
                            }
                        }
                    }
                    if (line.digital()) {
                        Library.LicenseStatus expected = switch (line.stage) {
                            case PREORDERED -> Library.LicenseStatus.PENDING;
                            case DELIVERED -> Library.LicenseStatus.ACTIVE;
                            default -> null;
                        };
                        Library.LicenseStatus actual = library.license(order.customerId(), line.isbn())
                                .filter(l -> l.orderId().equals(order.id())).map(Library.License::status).orElse(null);
                        if (expected != null && actual != expected) {
                            problems.add(name + " is " + line.stage + " but its licence is " + actual);
                        }
                        if (expected == null && (actual == Library.LicenseStatus.ACTIVE || actual == Library.LicenseStatus.PENDING)) {
                            problems.add(name + " is " + line.stage + " but its licence is still " + actual);
                        }
                    } else if (line.stage == Stage.OPEN && line.held == line.queued) {
                        problems.add(name + " is open but " + (line.held ? "both held and queued" : "neither held nor queued"));
                    } else if (line.stage != Stage.OPEN && (line.held || line.queued)) {
                        problems.add(name + " is " + line.stage + " but still holds or waits for copies");
                    }
                    if (line.held) {
                        heldCopies.merge(line.isbn(), line.quantity(), Integer::sum);
                    }
                }
                if (!paidAtCheckout.equals(order.checkoutCharged)) {
                    problems.add("Order " + order.id() + " charged " + order.checkoutCharged + " at checkout but its lines and shipping come to " + paidAtCheckout);
                }
                boolean physicalLeft = order.lines.stream().anyMatch(l -> l.paidAtCheckout && !l.digital() && l.stage != Stage.CANCELLED);
                if (order.shippingRefunded == physicalLeft && order.shipping.isPositive()) {
                    problems.add("Order " + order.id() + (physicalLeft ? " refunded shipping for books it still sends" : " kept shipping for books it no longer sends"));
                }
            }
        }
        for (Shelf shelf : shelves.values()) {
            synchronized (shelf) {
                String name = "Edition " + shelf.isbn;
                if (shelf.reserved < 0 || shelf.reserved > shelf.onHand) {
                    problems.add(name + " has " + shelf.reserved + " reserved of " + shelf.onHand + " on hand");
                }
                if (shelf.onHand != shelf.received - shelf.shipped) {
                    problems.add(name + " has " + shelf.onHand + " on hand but received " + shelf.received + " and shipped " + shelf.shipped);
                }
                if (shelf.reserved != heldCopies.getOrDefault(shelf.isbn, 0)) {
                    problems.add(name + " reserves " + shelf.reserved + " but lines hold " + heldCopies.getOrDefault(shelf.isbn, 0));
                }
                if (shelf.onSale && !shelf.waiting.isEmpty() && shelf.available() >= shelf.waiting.peekFirst().quantity()) {
                    problems.add(name + " has copies free while the head of its queue waits");
                }
                for (OrderLine line : shelf.waiting) {
                    if (line.stage != Stage.OPEN || line.held || !line.queued) {
                        problems.add(name + " queues line " + line.id() + ", which is not waiting");
                    }
                }
                for (OrderLine line : shelf.preorders) {
                    if (line.stage != Stage.PREORDERED) {
                        problems.add(name + " lists line " + line.id() + " as a preorder, but it is " + line.stage);
                    }
                }
                if (shelf.onSale && !shelf.preorders.isEmpty()) {
                    problems.add(name + " is on sale with preorders not yet charged");
                }
                if (shelf.closed && (!shelf.waiting.isEmpty() || !shelf.preorders.isEmpty())) {
                    problems.add(name + " is no longer sold but lines still wait for it");
                }
            }
        }
        return problems;
    }

    /**
     * Charges a preorder whose edition is out (from the release job, or straight after checkout when the job won the
     * race) at the lowest price since it was placed, and then delivers it or sets copies aside.
     *
     * @return false when the processor could not be reached: the line is back at the head of the edition's preorders
     *         with its price kept, because the attempt may have charged the card and the retry must repeat it exactly,
     *         and the edition is off sale until a later run of the release job (unless it was withdrawn meanwhile: then
     *         the line is cancelled and the charge undone)
     */
    private boolean fulfilReleased(OrderLine line) {
        Order order = line.order();
        Money due;
        Money current;
        synchronized (order) {
            if (line.stage != Stage.PREORDERED) {
                return true;
            }
            current = catalog.edition(line.isbn()).price();
            if (line.unitPrice == null) {
                Money price = catalog.lowestPriceSince(line.isbn(), order.placedAt());
                line.price(price, tax.taxOn(line.format(), price.times(line.quantity())));
            }
            line.stage = Stage.CHARGING;
            if (!line.digital()) {
                Shelf shelf = shelf(line.isbn());
                synchronized (shelf) {
                    if (shelf.waiting.isEmpty() && shelf.available() >= line.quantity()) {
                        shelf.reserved += line.quantity();
                        line.held = true;
                    }
                }
            }
            due = line.total();
        }
        Charge charge;
        try {
            charge = payments.charge("preorder-" + line.id(), order.customerId(), due);
        } catch (RuntimeException noAnswer) {
            LOG.log(System.Logger.Level.WARNING, "No answer to the charge for preorder " + line.id() + ": " + noAnswer);
            List<OrderLine> served;
            boolean withdrawn;
            synchronized (order) {
                line.stage = Stage.PREORDERED;
                served = releaseHeld(line);
                Shelf shelf = shelf(line.isbn());
                synchronized (shelf) {
                    withdrawn = shelf.closed;
                    if (!withdrawn) {
                        shelf.preorders.addFirst(line);
                        shelf.onSale = false;
                    }
                }
            }
            announce(served);
            if (withdrawn) {
                cancelLine(line, NO_LONGER_SOLD, true);
            }
            return withdrawn;
        }
        List<OrderLine> served = new ArrayList<>();
        boolean orphaned = false;
        synchronized (order) {
            if (charge.approved()) {
                line.chargeId = charge.id();
                if (line.digital()) {
                    library.grant(order.customerId(), line.isbn(), order.id());
                    line.stage = Stage.DELIVERED;
                    line.deliveredAt = clock.instant();
                } else {
                    line.stage = Stage.OPEN;
                    orphaned = !line.held && !enqueue(line, served);
                }
            } else {
                line.stage = Stage.CANCELLED;
                line.cancelReason = "card declined";
                if (line.digital()) {
                    library.release(order.customerId(), line.isbn(), order.id());
                } else {
                    served.addAll(releaseHeld(line));
                }
            }
        }
        announce(served);
        if (!charge.approved()) {
            notifier.notify(order.customerId(), "We could not charge your card for your preorder of " + line.describe()
                    + " (" + charge.declineReason() + "), so it was cancelled");
            return true;
        }
        purchased(order.customerId(), List.of(line.workId()));
        String guarantee = line.unitPrice().compareTo(current) < 0 ? " (the lowest price since you ordered)" : "";
        String next = line.digital() ? " and it is now in your library"
                : line.held ? " and it will ship soon" : ": copies are on their way to us and it ships as soon as they arrive";
        notifier.notify(order.customerId(), line.describe() + " is out today: charged " + due + guarantee + next);
        if (orphaned) {
            cancelLine(line, NO_LONGER_SOLD, true);
        }
        return true;
    }

    /**
     * Queues a new preorder behind the earlier ones. When the release job has already finished with the edition, the
     * preorder is charged now; when the edition was withdrawn meanwhile, it is cancelled.
     */
    private void registerPreorder(OrderLine line) {
        Shelf shelf = shelf(line.isbn());
        boolean late;
        boolean closed;
        synchronized (shelf) {
            late = shelf.onSale;
            closed = shelf.closed;
            if (!late && !closed && line.stage == Stage.PREORDERED) {
                shelf.preorders.addLast(line);
            }
        }
        if (closed) {
            cancelLine(line, NO_LONGER_SOLD, true);
        } else if (late) {
            fulfilReleased(line);
        }
    }

    /**
     * Cancels a line and refunds it. With {@code onlyIfWaiting}, only a preorder or a backorder without copies is
     * cancelled, and anything else (and any refusal) returns null.
     */
    private Money cancelLine(OrderLine line, String reason, boolean onlyIfWaiting) {
        Order order = line.order();
        Money lineRefund = Money.ZERO;
        Money shippingRefund = Money.ZERO;
        boolean maybeCharged = false;
        List<OrderLine> served = new ArrayList<>();
        synchronized (order) {
            boolean waiting = line.stage == Stage.PREORDERED || line.stage == Stage.OPEN && !line.held;
            if (onlyIfWaiting && !waiting) {
                return null;
            }
            switch (line.stage) {
                case PREORDERED -> {
                    maybeCharged = line.unitPrice != null; // priced for a charge that got no answer
                    line.stage = Stage.CANCELLED;
                    Shelf shelf = shelf(line.isbn());
                    synchronized (shelf) {
                        shelf.preorders.remove(line);
                    }
                    if (line.digital()) {
                        library.release(order.customerId(), line.isbn(), order.id());
                    }
                }
                case CHARGING -> throw new BookstoreException(line.describe() + " is being charged right now: try again in a moment");
                case OPEN -> {
                    Shelf shelf = shelf(line.isbn());
                    synchronized (shelf) {
                        if (line.held) {
                            shelf.reserved -= line.quantity();
                            line.held = false;
                            served.addAll(serve(shelf));
                        } else if (line.queued) {
                            shelf.waiting.remove(line);
                            line.queued = false;
                        }
                    }
                    line.stage = Stage.CANCELLED;
                    lineRefund = line.total();
                    line.refunded = lineRefund;
                    boolean physicalLeft = order.lines.stream()
                            .anyMatch(l -> l.paidAtCheckout && !l.digital() && l.stage != Stage.CANCELLED);
                    if (line.paidAtCheckout && order.shipping.isPositive() && !order.shippingRefunded && !physicalLeft) {
                        order.shippingRefunded = true;
                        shippingRefund = order.shipping;
                    }
                }
                case SHIPPED, DELIVERED -> throw new BookstoreException(line.digital()
                        ? line.describe() + " is already in your library: return it within 7 days instead"
                        : line.describe() + " has shipped, so it can be returned but no longer cancelled");
                case CANCELLED, REFUNDED -> throw new BookstoreException(line.describe() + " is already cancelled");
            }
            line.cancelReason = reason;
        }
        if (maybeCharged) {
            undo("preorder-" + line.id());
        }
        if (lineRefund.isPositive()) {
            refund("cancel-" + line.id(), line.chargeId, lineRefund);
        }
        if (shippingRefund.isPositive()) {
            refund("shipping-" + order.id(), order.checkoutChargeId, shippingRefund);
        }
        announce(served);
        Money refund = lineRefund.plus(shippingRefund);
        String why = reason.equals(NO_LONGER_SOLD) ? "Sorry: " + line.describe() + " is no longer sold, so it was cancelled from order "
                : "Cancelled " + line.describe() + " from order ";
        notifier.notify(order.customerId(), why + order.id() + (refund.isPositive() ? ": refunded " + refund : ""));
        return refund;
    }

    /** If no answer comes, the card may have been charged all the same, so the charge is undone. */
    private Charge chargeOrUndo(String key, String customerId, Money amount) {
        try {
            return payments.charge(key, customerId, amount);
        } catch (RuntimeException noAnswer) {
            undo(key);
            throw noAnswer;
        }
    }

    private void undo(String chargeKey) {
        openRefunds.put("undo-" + chargeKey, () -> payments.undo(chargeKey));
        sendRefund("undo-" + chargeKey);
    }

    private void refund(String key, String chargeId, Money amount) {
        openRefunds.put(key, () -> payments.refund(key, chargeId, amount));
        sendRefund(key);
    }

    private void sendRefund(String key) {
        Runnable refund = openRefunds.get(key);
        if (refund == null) {
            return; // another thread sent it
        }
        try {
            refund.run();
            openRefunds.remove(key);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Refund " + key + " not sent, will be retried: " + failure);
        }
    }

    /**
     * Adds a paid line to its edition's waiting queue, then serves the queue into {@code served}. Caller holds the
     * order's lock. Returns false, queueing nothing, when the edition has been withdrawn: the caller cancels the line.
     */
    private boolean enqueue(OrderLine line, List<OrderLine> served) {
        Shelf shelf = shelf(line.isbn());
        synchronized (shelf) {
            if (shelf.closed) {
                return false;
            }
            shelf.waiting.addLast(line);
            line.queued = true;
            served.addAll(serve(shelf));
            return true;
        }
    }

    private List<OrderLine> releaseHeld(OrderLine line) {
        Shelf shelf = shelf(line.isbn());
        synchronized (shelf) {
            if (!line.held) {
                return List.of();
            }
            shelf.reserved -= line.quantity();
            line.held = false;
            return serve(shelf);
        }
    }

    /**
     * Gives free copies to the waiting queue strictly in order. A line that does not fit blocks the lines behind it:
     * fair and starvation-free, at the price of leaving copies idle until the head can be served.
     */
    private static List<OrderLine> serve(Shelf shelf) {
        List<OrderLine> served = new ArrayList<>();
        while (shelf.onSale && !shelf.waiting.isEmpty() && shelf.available() >= shelf.waiting.peekFirst().quantity()) {
            OrderLine line = shelf.waiting.pollFirst();
            line.queued = false;
            line.held = true;
            shelf.reserved += line.quantity();
            served.add(line);
        }
        return served;
    }

    private void announce(List<OrderLine> served) {
        for (OrderLine line : served) {
            notifier.notify(line.order().customerId(), "Good news: " + line.describe() + " in order "
                    + line.order().id() + " is in stock and will ship soon");
        }
    }

    private void purchased(String customerId, List<String> workIds) {
        Instant now = clock.instant();
        purchaseListeners.forEach(listener -> listener.purchased(customerId, workIds, now));
    }

    private String placedMessage(Order order) {
        long preorders = order.lines.stream().filter(l -> l.preorder).count();
        long backordered = order.lines.stream().filter(l -> l.stage == Stage.OPEN && !l.held).count();
        long ebooks = order.lines.stream().filter(l -> l.digital() && l.stage == Stage.DELIVERED).count();
        StringBuilder message = new StringBuilder("Order " + order.id() + " is placed");
        message.append(order.checkoutCharged.isPositive() ? ": charged " + order.checkoutCharged : ": nothing charged yet");
        if (ebooks > 0) {
            message.append("; ").append(count(ebooks, "e-book")).append(" now in your library");
        }
        if (backordered > 0) {
            message.append("; ").append(count(backordered, "line")).append(" backordered");
        }
        if (preorders > 0) {
            message.append("; ").append(count(preorders, "preorder")).append(" charged on release");
        }
        return message.toString();
    }

    private static String count(long n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    private static String outOfStock(OrderLine line, Shelf shelf) {
        if (!shelf.waiting.isEmpty()) {
            return line.describe() + " is out of stock: the copies we have are promised to earlier orders";
        }
        return shelf.available() == 0 ? line.describe() + " is out of stock"
                : "Only " + shelf.available() + " copies of " + line.title() + " are left";
    }

    private Shelf shelf(Isbn isbn) {
        return shelves.computeIfAbsent(isbn, i -> new Shelf(i, catalog.edition(i).releasedBy(today())));
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), zone);
    }
}
