package com.lld.ecommerce;

import com.lld.ecommerce.catalog.Catalog;
import com.lld.ecommerce.checkout.CheckoutService;
import com.lld.ecommerce.checkout.SagaHooks;
import com.lld.ecommerce.events.InMemoryBus;
import com.lld.ecommerce.events.Inbox;
import com.lld.ecommerce.events.MessageBus;
import com.lld.ecommerce.events.NotificationHandler;
import com.lld.ecommerce.events.Notifier;
import com.lld.ecommerce.events.Outbox;
import com.lld.ecommerce.events.OutboxEvent;
import com.lld.ecommerce.events.OutboxRelay;
import com.lld.ecommerce.events.SalesLedger;
import com.lld.ecommerce.flashsale.FlashSaleService;
import com.lld.ecommerce.inventory.AllocationStrategy;
import com.lld.ecommerce.inventory.FewestShipments;
import com.lld.ecommerce.inventory.InventoryService;
import com.lld.ecommerce.order.OrderService;
import com.lld.ecommerce.payment.PaymentGateway;
import com.lld.ecommerce.payment.PaymentHandler;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * The shop wired together: catalog, inventory, flash sales, checkout, orders, and the outbox, whose relay feeds three
 * consumers (payments, notifications, the sales ledger), each behind its own inbox.
 */
public final class Shop {

    public final ShopSettings settings;
    public final Catalog catalog = new Catalog();
    public final InventoryService inventory;
    public final FlashSaleService flashSales;
    public final Outbox outbox;
    public final OrderService orders;
    public final CheckoutService checkout;
    public final SalesLedger ledger = new SalesLedger();
    public final OutboxRelay relay;
    private final List<Inbox> inboxes;

    private Shop(Builder builder) {
        settings = builder.settings;
        inventory = new InventoryService(builder.clock, builder.strategy);
        flashSales = new FlashSaleService(builder.clock, inventory, settings);
        outbox = new Outbox(builder.clock);
        orders = new OrderService(builder.clock, inventory, outbox, settings);
        checkout = new CheckoutService(builder.clock, catalog, inventory, flashSales, builder.payments, orders, outbox,
                settings, builder.sagaHooks);
        inboxes = List.of(
                new Inbox("payments", new PaymentHandler(builder.payments, orders)),
                new Inbox("notifications", new NotificationHandler(builder.notifier)),
                new Inbox("sales ledger", ledger));
        InMemoryBus bus = new InMemoryBus();
        inboxes.forEach(bus::subscribe);
        relay = new OutboxRelay(outbox, builder.bus.apply(bus), builder.afterPublish);
    }

    public static Builder builder(Clock clock, PaymentGateway payments, Notifier notifier) {
        return new Builder(clock, payments, notifier);
    }

    /** The background jobs, run every few seconds in production: the sweepers, saga recovery, and the outbox relay. */
    public void tick() {
        inventory.expireReservations();
        flashSales.expireClaims();
        flashSales.closeEndedSales();
        checkout.recover();
        relay.publishPending();
    }

    /** The scrubber: every invariant of every part; empty when the books balance. Run it when the shop is quiet. */
    public List<String> check() {
        List<String> problems = new ArrayList<>(inventory.check());
        problems.addAll(flashSales.check());
        problems.addAll(orders.check());
        problems.addAll(checkout.check());
        return problems;
    }

    /** Events that a consumer received a second time and ignored, over all consumers. */
    public int duplicatesIgnored() {
        return inboxes.stream().mapToInt(Inbox::duplicatesIgnored).sum();
    }

    /** Builds a shop; the defaults suit production, and tests swap in faults through the seams. */
    public static final class Builder {

        private final Clock clock;
        private final PaymentGateway payments;
        private final Notifier notifier;
        private ShopSettings settings = ShopSettings.defaults();
        private AllocationStrategy strategy = new FewestShipments();
        private SagaHooks sagaHooks = SagaHooks.NONE;
        private UnaryOperator<MessageBus> bus = UnaryOperator.identity();
        private Consumer<OutboxEvent> afterPublish = event -> {
        };

        private Builder(Clock clock, PaymentGateway payments, Notifier notifier) {
            this.clock = clock;
            this.payments = payments;
            this.notifier = notifier;
        }

        public Builder settings(ShopSettings settings) {
            this.settings = settings;
            return this;
        }

        public Builder strategy(AllocationStrategy strategy) {
            this.strategy = strategy;
            return this;
        }

        public Builder sagaHooks(SagaHooks sagaHooks) {
            this.sagaHooks = sagaHooks;
            return this;
        }

        /** Wraps the message bus, for example in one that fails on demand. */
        public Builder bus(UnaryOperator<MessageBus> bus) {
            this.bus = bus;
            return this;
        }

        /** Runs after each publish and before the relay marks the event: throw here to crash the relay. */
        public Builder afterPublish(Consumer<OutboxEvent> afterPublish) {
            this.afterPublish = afterPublish;
            return this;
        }

        public Shop build() {
            return new Shop(this);
        }
    }
}
