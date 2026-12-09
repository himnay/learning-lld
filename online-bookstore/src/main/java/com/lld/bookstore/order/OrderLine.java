package com.lld.bookstore.order;

import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;

import java.time.Instant;

/**
 * One edition in an order. Its business fields change under the order's lock; {@code held} and {@code queued}
 * describe its copies and change under its edition's shelf lock (lock order: order, then shelf).
 */
public final class OrderLine {

    /** The line's own stage; {@link #status()} adds whether copies are set aside. */
    enum Stage { PREORDERED, CHARGING, OPEN, SHIPPED, DELIVERED, CANCELLED, REFUNDED }

    private final Order order;
    private final String id;
    private final Isbn isbn;
    private final String workId;
    private final String title;
    private final Format format;
    private final int quantity;

    volatile Stage stage;
    /** The edition was not on sale at checkout, so the line is charged on release. */
    boolean preorder;
    /** Paid by the checkout charge (rather than on release). */
    boolean paidAtCheckout;
    Money unitPrice;
    Money tax = Money.ZERO;
    String chargeId;
    Money refunded = Money.ZERO;
    Instant deliveredAt;
    String cancelReason;
    /** Copies are set aside for this line. Guarded by the shelf lock; volatile for lock-free status reads. */
    volatile boolean held;
    /** The line is in its shelf's waiting queue. Guarded by the shelf lock. */
    boolean queued;

    OrderLine(Order order, String id, Edition edition, String title, int quantity) {
        this.order = order;
        this.id = id;
        this.isbn = edition.isbn();
        this.workId = edition.workId();
        this.title = title;
        this.format = edition.format();
        this.quantity = quantity;
    }

    public Order order() {
        return order;
    }

    public String id() {
        return id;
    }

    public Isbn isbn() {
        return isbn;
    }

    public String workId() {
        return workId;
    }

    public String title() {
        return title;
    }

    public Format format() {
        return format;
    }

    public int quantity() {
        return quantity;
    }

    public boolean digital() {
        return format.digital();
    }

    public Money unitPrice() {
        return unitPrice;
    }

    public Money tax() {
        return tax;
    }

    public Money refunded() {
        return refunded;
    }

    public String cancelReason() {
        return cancelReason;
    }

    /** Price times quantity plus tax; zero until the line is priced (a preorder is priced on release). */
    public Money total() {
        return unitPrice == null ? Money.ZERO : unitPrice.times(quantity).plus(tax);
    }

    public LineStatus status() {
        return switch (stage) {
            case PREORDERED -> LineStatus.PREORDERED;
            case CHARGING -> LineStatus.CHARGING;
            case OPEN -> held ? LineStatus.READY_TO_SHIP : LineStatus.BACKORDERED;
            case SHIPPED -> LineStatus.SHIPPED;
            case DELIVERED -> LineStatus.DELIVERED;
            case CANCELLED -> LineStatus.CANCELLED;
            case REFUNDED -> LineStatus.REFUNDED;
        };
    }

    /** "2 x The Glass Tide (paperback)". */
    public String describe() {
        return (quantity > 1 ? quantity + " x " : "") + title + " (" + format.label().toLowerCase() + ")";
    }

    void price(Money unit, Money lineTax) {
        unitPrice = unit;
        tax = lineTax;
    }
}
