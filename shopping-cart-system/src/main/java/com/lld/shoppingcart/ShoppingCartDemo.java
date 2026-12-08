package com.lld.shoppingcart;

import com.lld.shoppingcart.cart.Cart;
import com.lld.shoppingcart.cart.CartService;
import com.lld.shoppingcart.cart.CartSettings;
import com.lld.shoppingcart.cart.CartStore;
import com.lld.shoppingcart.cart.MergeResult;
import com.lld.shoppingcart.cart.StaleCartException;
import com.lld.shoppingcart.catalog.Catalog;
import com.lld.shoppingcart.checkout.CheckoutRequest;
import com.lld.shoppingcart.checkout.CheckoutService;
import com.lld.shoppingcart.checkout.Order;
import com.lld.shoppingcart.checkout.PriceChangedException;
import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;
import com.lld.shoppingcart.pricing.BundleAmountOff;
import com.lld.shoppingcart.pricing.BuyXGetYFree;
import com.lld.shoppingcart.pricing.CategoryPercentOff;
import com.lld.shoppingcart.pricing.FreeShipping;
import com.lld.shoppingcart.pricing.OrderAmountOff;
import com.lld.shoppingcart.pricing.OrderPercentOff;
import com.lld.shoppingcart.pricing.PricedCart;
import com.lld.shoppingcart.pricing.PricedLine;
import com.lld.shoppingcart.pricing.PricingEngine;
import com.lld.shoppingcart.pricing.Promotion;
import com.lld.shoppingcart.pricing.ShippingPolicy;
import com.lld.shoppingcart.pricing.SpendThresholdOff;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.lld.shoppingcart.model.TaxCategory.REDUCED;
import static com.lld.shoppingcart.model.TaxCategory.STANDARD;
import static com.lld.shoppingcart.model.TaxCategory.ZERO;

/** A day at a small online homeware shop: offers, codes, two devices, sign-in, price changes, checkout, a code rush. */
public final class ShoppingCartDemo {

    private static final Instant OPENING = Instant.parse("2026-11-27T09:00:00Z");

    private final DemoClock clock = new DemoClock(OPENING);
    private final Catalog catalog = new Catalog();
    private final CouponBook coupons = new CouponBook();
    private final CartStore store = new CartStore();
    private final CartService carts;
    private final CheckoutService checkout;
    private int taps;

    private ShoppingCartDemo() {
        stockTheShop();
        PricingEngine pricing = new PricingEngine(automaticOffers(), new ShippingPolicy(Money.of("4.99"), Money.of("60.00")),
                coupons);
        carts = new CartService(CartSettings.defaults(), clock, catalog, pricing, coupons, store);
        checkout = new CheckoutService(clock, catalog, carts, store, coupons);
    }

    public static void main(String[] args) throws Exception {
        new ShoppingCartDemo().run();
    }

    private void run() throws Exception {
        section("1. The shop");
        System.out.println("  Automatic offers, in the merchant's order: groceries 3 for 2, kettle with 2 mugs 8.00 off,");
        System.out.println("  books 15% off, spend 100 save 5 / spend 150 save 12. Delivery 4.99, free from 60.00.");
        System.out.println("  Codes: SAVE10 (10%, at most 15.00), TAKE6, FREEDEL, FLASH25 (exclusive), LAUNCH (5 uses in all)");

        section("2. A guest fills a cart; a flaky connection sends one tap twice");
        Cart guest = carts.newGuestCart();
        add(guest, "KETTLE", 1);
        carts.addItem(guest.id(), "MUG", 2, "guest-tap-mugs");
        Cart afterRetry = carts.addItem(guest.id(), "MUG", 2, "guest-tap-mugs");
        add(guest, "BEANS", 2);
        add(guest, "BISCUITS", 1);
        add(guest, "NOVEL", 1);
        System.out.printf("  The mug tap arrived twice; the cart has %d mugs (version %d)%n", afterRetry.quantityOf("MUG"),
                afterRetry.version());
        System.out.println(carts.price(guest.id()).describe());

        section("3. Codes: the shop tries every allowed mix and keeps the cheapest");
        refused(() -> carts.applyCoupon(guest.id(), "AUTUMN"));
        refused(() -> carts.applyCoupon(guest.id(), "BOGUS"));
        for (String code : List.of("take6", "SAVE10", "FREEDEL")) {
            carts.applyCoupon(guest.id(), code);
        }
        summarise(carts.price(guest.id()));
        carts.applyCoupon(guest.id(), "FLASH25");
        System.out.println("  Adding the exclusive FLASH25 (25% off everything, no other offers):");
        summarise(carts.price(guest.id()));

        section("4. Phone and laptop edit the same cart at once");
        Cart seenOnPhone = carts.cart(guest.id());
        Cart afterLaptop = add(guest, "TEA", 2);
        System.out.printf("  The laptop adds tea: version %d -> %d (an add is retried on the server, so it never fails)%n",
                seenOnPhone.version(), afterLaptop.version());
        try {
            carts.updateQuantity(guest.id(), seenOnPhone.version(), "NOVEL", 3);
        } catch (StaleCartException stale) {
            System.out.println("  Phone sets 3 novels from version " + seenOnPhone.version() + ": " + stale.getMessage());
            Cart redone = carts.updateQuantity(guest.id(), stale.current().version(), "NOVEL", 2);
            System.out.printf("  The phone shows the current cart, the shopper picks 2 novels again: version %d%n",
                    redone.version());
        }

        section("5. Mira signs in: her guest cart folds into her account cart");
        Customer mira = carts.registerCustomer("Mira");
        Cart account = carts.cartOf(mira.id());
        add(account, "LAMP", 1);
        add(account, "MUG", 7);
        MergeResult merged = carts.mergeGuestCart(guest.id(), mira.id());
        MergeResult again = carts.mergeGuestCart(guest.id(), mira.id());
        System.out.println("  Lines now: " + merged.cart().lines().values().stream()
                .map(line -> line.quantity() + " x " + catalog.product(line.sku()).name()).toList());
        merged.notices().forEach(notice -> System.out.println("  ! " + notice));
        System.out.printf("  Signing in again changes nothing (version %d both times); the guest cart is %s%n",
                again.cart().version(), carts.cart(guest.id()).status());

        section("6. Prices and stock change while the cart waits");
        PricedCart reviewed = carts.price(account.id());
        System.out.println("  Mira reviews her cart: total " + reviewed.total() + " (version " + reviewed.cartVersion() + ")");
        catalog.changePrice("NOVEL", Money.of("14.00"));
        catalog.changePrice("BEANS", Money.of("16.50"));
        PricedCart changed = carts.price(account.id());
        changed.notices().forEach(notice -> System.out.println("  ! " + notice));

        section("7. Checkout");
        try {
            checkout.checkout(new CheckoutRequest(account.id(), reviewed.cartVersion(), reviewed.total(), "mira-order-1"));
        } catch (PriceChangedException priceChanged) {
            System.out.println("  Refused: " + priceChanged.getMessage());
        }
        PricedCart confirmed = carts.price(account.id());
        CheckoutRequest request = new CheckoutRequest(account.id(), confirmed.cartVersion(), confirmed.total(), "mira-order-2");
        Order order = checkout.checkout(request);
        Order retried = checkout.checkout(request);
        System.out.printf("  Mira confirms %s: order %s; the app's retry returns %s again%n", confirmed.total(), order.id(),
                retried.id());
        System.out.println(confirmed.describe());
        System.out.println("  What each line really cost (a return refunds this, not the shelf price):");
        for (PricedLine line : order.lines()) {
            System.out.printf("    %-22s %2d x %6s = %7s, offers -%6s, net %7s, tax %6s%n", line.name(), line.quantity(),
                    line.unitPrice(), line.subtotal(), line.discount(), line.net(), line.tax());
        }
        System.out.printf("  Mira's next visit gets a fresh cart: %s (the old one is %s)%n", carts.cartOf(mira.id()).id(),
                carts.cart(account.id()).status());

        section("8. The stock count shows one desk lamp left; two shoppers press Buy at the same moment");
        catalog.setStock("LAMP", 1);
        List<String> buyers = List.of("Noor", "Ravi");
        List<CheckoutRequest> lampOrders = new ArrayList<>();
        for (String buyer : buyers) {
            Cart cart = carts.cartOf(carts.registerCustomer(buyer).id());
            add(cart, "LAMP", 1);
            PricedCart priced = carts.price(cart.id());
            lampOrders.add(new CheckoutRequest(cart.id(), priced.cartVersion(), priced.total(), "lamp-" + buyer));
        }
        List<Future<Order>> lampResults = race(lampOrders);
        for (int i = 0; i < buyers.size(); i++) {
            Future<Order> result = lampResults.get(i);
            System.out.printf("  %s: %s%n", buyers.get(i), result.state() == Future.State.SUCCESS
                    ? "order " + result.resultNow().id() : result.exceptionNow().getMessage());
        }
        System.out.println("  Lamps left: " + catalog.inStock("LAMP") + " (checkout takes stock in one atomic step per product)");

        section("9. A launch code with 5 uses, 12 shoppers at the same moment");
        List<CheckoutRequest> rush = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            Cart cart = carts.cartOf(carts.registerCustomer("Shopper" + i).id());
            add(cart, "MUG", 4);
            carts.applyCoupon(cart.id(), "LAUNCH");
            PricedCart priced = carts.price(cart.id());
            rush.add(new CheckoutRequest(cart.id(), priced.cartVersion(), priced.total(), "rush-" + i));
        }
        List<Future<Order>> results = race(rush);
        long won = results.stream().filter(f -> f.state() == Future.State.SUCCESS).count();
        System.out.printf("  Everyone was quoted %s; %d orders got LAUNCH; %d shoppers were shown %s instead%n",
                rush.getFirst().expectedTotal(), won, results.size() - won,
                results.stream().filter(f -> f.state() == Future.State.FAILED)
                        .map(f -> ((PriceChangedException) f.exceptionNow()).current().total()).findFirst().orElse(Money.ZERO));
        System.out.println("  LAUNCH uses counted: " + coupons.used("LAUNCH") + " of 5");

        section("10. Thirty days later");
        Cart forgotten = carts.newGuestCart();
        add(forgotten, "TEA", 1);
        clock.advance(Duration.ofDays(30));
        System.out.printf("  Idle guest carts and old checked-out carts deleted: %d; account carts and orders stay%n",
                carts.purgeIdleCarts());
    }

    // ------------------------------------------------------------------ helpers

    private void stockTheShop() {
        catalog.add(Product.of("KETTLE", "Electric kettle", "kitchen", "35.00", STANDARD, 2), 20);
        catalog.add(Product.of("MUG", "Stoneware mug", "kitchen", "9.00", STANDARD, 8), 200);
        catalog.add(Product.of("BEANS", "Coffee beans 1 kg", "grocery", "18.00", REDUCED, 5), 40);
        catalog.add(Product.of("TEA", "Green tea", "grocery", "6.00", REDUCED, 10), 60);
        catalog.add(Product.of("BISCUITS", "Oat biscuits", "grocery", "3.00", REDUCED, 10), 80);
        catalog.add(Product.of("NOVEL", "Paperback novel", "books", "12.00", ZERO, 3), 15);
        catalog.add(Product.of("LAMP", "Desk lamp", "home", "42.00", STANDARD, 2), 4);
        Instant seasonStart = OPENING.minus(Duration.ofDays(60));
        coupons.add(Coupon.builder("SAVE10", new OrderPercentOff("10% off your order", 10, Money.of("15.00")))
                .minimumSpend("40.00").build());
        coupons.add(Coupon.builder("TAKE6", new OrderAmountOff("6.00 off your order", Money.of("6.00"))).minimumSpend("30.00").build());
        coupons.add(Coupon.builder("FREEDEL", new FreeShipping("Free delivery")).minimumSpend("20.00").build());
        coupons.add(Coupon.builder("FLASH25", new OrderPercentOff("Flash sale: 25% off everything", 25, null)).exclusive().build());
        coupons.add(Coupon.builder("LAUNCH", new OrderAmountOff("Launch offer: 7.00 off", Money.of("7.00"))).totalUses(5).build());
        coupons.add(Coupon.builder("AUTUMN", new OrderAmountOff("Autumn: 5.00 off", Money.of("5.00")))
                .validBetween(seasonStart, OPENING.minus(Duration.ofDays(1))).build());
    }

    private static List<Promotion> automaticOffers() {
        return List.of(
                new BuyXGetYFree("Groceries: 3 for the price of 2", "grocery", 2, 1),
                new BundleAmountOff("Kettle with 2 mugs: 8.00 off", List.of("KETTLE", "MUG", "MUG"), Money.of("8.00")),
                new CategoryPercentOff("Books: 15% off", "books", 15),
                new SpendThresholdOff("Spend more, save more", List.of(
                        new SpendThresholdOff.Tier(Money.of("100.00"), Money.of("5.00")),
                        new SpendThresholdOff.Tier(Money.of("150.00"), Money.of("12.00")))));
    }

    private static void summarise(PricedCart priced) {
        priced.offers().forEach(offer -> System.out.printf("    applied  %-40s -%s%n",
                offer.isCoupon() ? offer.label() + " (" + offer.couponCode() + ")" : offer.label(), offer.amount()));
        priced.rejectedCoupons().forEach((code, reason) -> System.out.printf("    skipped  %-8s %s%n", code, reason));
        System.out.println("    total " + priced.total());
    }

    private Cart add(Cart cart, String sku, int quantity) {
        return carts.addItem(cart.id(), sku, quantity, "demo-tap-" + (++taps));
    }

    private List<Future<Order>> race(List<CheckoutRequest> requests) {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Order>> results;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            results = requests.stream().map(request -> pool.submit(() -> {
                start.await();
                return checkout.checkout(request);
            })).toList();
            start.countDown();
        }
        return results;
    }

    private static void refused(Runnable action) {
        try {
            action.run();
            System.out.println("  (unexpectedly allowed)");
        } catch (CartException e) {
            System.out.println("  Refused: " + e.getMessage());
        }
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    /** A clock the story moves forward. */
    private static final class DemoClock extends Clock {

        private volatile Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
