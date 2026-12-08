package com.lld.fooddelivery;

import com.lld.fooddelivery.catalog.RestaurantResult;
import com.lld.fooddelivery.dispatch.BalancedAssignmentStrategy;
import com.lld.fooddelivery.dispatch.DeliveryPartner;
import com.lld.fooddelivery.dispatch.Offer;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.model.MenuItem;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OpeningHours;
import com.lld.fooddelivery.model.Restaurant;
import com.lld.fooddelivery.order.Order;
import com.lld.fooddelivery.order.OrderTracking;
import com.lld.fooddelivery.order.Quote;
import com.lld.fooddelivery.payment.SimulatedPaymentGateway;
import com.lld.fooddelivery.pricing.Coupon;
import com.lld.fooddelivery.pricing.DiscountRule.PercentOff;
import com.lld.fooddelivery.pricing.PriceBreakdown;
import com.lld.fooddelivery.service.DeliverySettings;
import com.lld.fooddelivery.service.FoodDeliveryService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Walks through one evening of a food delivery platform in a fictional city. */
public final class FoodDeliveryDemo {

    private static final ZoneId CITY = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(CITY);

    /** Clock the demo moves by hand. */
    private static final class DemoClock extends Clock {
        private volatile Instant now = Instant.parse("2026-06-05T17:00:00Z"); // 19:00 in the city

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

    public static void main(String[] args) throws InterruptedException {
        DemoClock clock = new DemoClock();
        SimulatedPaymentGateway payments = new SimulatedPaymentGateway();
        List<Offer> offers = new CopyOnWriteArrayList<>();
        FoodDeliveryService service = new FoodDeliveryService(clock, payments, DeliverySettings.defaults(),
                new BalancedAssignmentStrategy(0.2), offers::add);

        GeoPoint center = new GeoPoint(52.5200, 13.4050);
        OpeningHours evening = OpeningHours.daily("11:00", "23:00", "Europe/Berlin");
        Restaurant spice = service.catalog().addRestaurant("Spice Route", center, Set.of("Indian"), evening,
                Duration.ofMinutes(15), 6);
        MenuItem curry = service.catalog().addItem(spice.id(), "Paneer Curry", Money.of("9.50"), null);
        MenuItem naan = service.catalog().addItem(spice.id(), "Garlic Naan", Money.of("2.50"), null);
        Restaurant pasta = service.catalog().addRestaurant("Pasta Lab", center.offsetKm(1.5, -1), Set.of("Italian"),
                evening, Duration.ofMinutes(20), 4);
        MenuItem lasagne = service.catalog().addItem(pasta.id(), "Lasagne", Money.of("11.00"), null);
        service.catalog().addRestaurant("Night Owl Diner", center.offsetKm(-1, 1), Set.of("American"),
                OpeningHours.daily("22:00", "04:00", "Europe/Berlin"), Duration.ofMinutes(10), 5);
        service.coupons().define(Coupon.builder("WELCOME20", new PercentOff(20, Money.of("5.00")))
                .minSubtotal("15.00").firstOrderOnly().perCustomerLimit(1).build());

        String asha = service.registerCustomer("Asha").id();
        GeoPoint ashasHome = center.offsetKm(2, 1.5);
        partner(service, "Ravi", center.offsetKm(0.4, 0));
        partner(service, "Mei", center.offsetKm(2.5, 1));
        partner(service, "Tom", center.offsetKm(-3, 2));

        section("1. Asha opens the app at " + TIME.format(clock.instant()) + ": who delivers to her?");
        for (RestaurantResult r : service.search(ashasHome, null)) {
            System.out.printf("   %-12s %.1f km, about %d min, %s%n", r.name(), r.distanceKm(),
                    r.estimatedDelivery().toMinutes(), "open");
        }
        System.out.println("   (Night Owl Diner opens at 22:00, so it is not listed)");

        section("2. One restaurant per cart, then a price quote that is locked for 5 minutes");
        service.addToCart(asha, curry.id(), 2);
        service.addToCart(asha, naan.id(), 1);
        try {
            service.addToCart(asha, lasagne.id(), 1);
        } catch (FoodDeliveryException e) {
            System.out.println("   " + e.getMessage());
        }
        Quote quote = service.checkout(asha, ashasHome, "WELCOME20", Money.of("2.00"));
        PriceBreakdown price = quote.price();
        System.out.println("   food " + price.itemsSubtotal() + " - coupon " + price.itemDiscount() + " + tax " + price.tax()
                + " + delivery " + price.deliveryFee() + " + tip " + price.tip() + " = " + price.total());

        section("3. Double tap on 'Place order': one order, one card hold");
        Order order = service.placeOrder(asha, quote.id(), "tap-1");
        Order again = service.placeOrder(asha, quote.id(), "tap-1");
        System.out.println("   same order? " + (order == again) + ", card authorisations: " + payments.authorizeCalls()
                + ", status " + payments.state(order.authorizationId()));

        section("4. Kitchen accepts; the partner offer is declined once, then accepted");
        service.acceptOrder(spice.id(), order.id(), null);
        Offer first = offers.getLast();
        System.out.println("   offered to " + name(service, first) + ", who arrives shortly before the food is ready at "
                + TIME.format(order.readyAt()) + " (Ravi is closer but would wait at the counter)");
        service.declineOffer(first.partnerId(), order.id());
        Offer second = offers.getLast();
        System.out.println("   declined; now offered to " + name(service, second));
        service.acceptOffer(second.partnerId(), order.id());
        OrderTracking tracking = service.track(asha, order.id());
        System.out.println("   Asha sees: " + tracking.status() + ", arriving around " + TIME.format(tracking.estimatedDeliveryAt()));
        clock.advance(Duration.ofMinutes(15));
        service.markReady(spice.id(), order.id());
        service.dispatch().updateLocation(second.partnerId(), center);
        service.pickUp(second.partnerId(), order.id());
        clock.advance(Duration.ofMinutes(10));
        service.deliver(second.partnerId(), order.id());
        System.out.println("   delivered at " + TIME.format(order.deliveredAt()) + "; card charged "
                + payments.captured(order.authorizationId()) + " only now");

        section("5. Asha reports a missing naan and rates the order");
        Money refund = service.reportMissingItems(asha, order.id(), Map.of(naan.id(), 1));
        service.rate(asha, order.id(), 4, 5);
        System.out.println("   refund " + refund + " (what she paid for it after the coupon, plus tax)");
        System.out.println("   Spice Route rating " + spice.rating().average() + ", "
                + service.dispatch().partner(second.partnerId()).name() + " rating "
                + service.dispatch().partner(second.partnerId()).rating().average());

        section("6. Rush hour: 12 orders accepted at once, 3 partners");
        List<Order> rush = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String customer = service.registerCustomer("Guest " + i).id();
            service.addToCart(customer, lasagne.id(), 1);
            Quote q = service.checkout(customer, center.offsetKm(2, -1), null, Money.ZERO);
            rush.add(service.placeOrder(customer, q.id(), "rush-" + i));
        }
        int before = offers.size();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Order o : rush) {
                pool.submit(() -> {
                    start.await();
                    service.acceptOrder(pasta.id(), o.id(), null);
                    return null;
                });
            }
            start.countDown();
        }
        List<Offer> rushOffers = offers.subList(before, offers.size());
        long distinctPartners = rushOffers.stream().map(Offer::partnerId).distinct().count();
        long waiting = rush.stream().filter(o -> service.dispatch().isWaiting(o.id())).count();
        System.out.println("   offers made: " + rushOffers.size() + " to " + distinctPartners + " different partners; "
                + waiting + " orders waiting");
        String late = service.registerCustomer("Late diner").id();
        service.addToCart(late, lasagne.id(), 2);
        Quote surged = service.checkout(late, center.offsetKm(2, -1), null, Money.ZERO);
        System.out.println("   next customer's delivery fee: " + surged.price().deliveryFee() + " (surge "
                + surged.price().surgePercent() + "%)");

        section("7. Cancelling: the fee depends on how far the kitchen got");
        Order cooking = rush.getLast();
        try {
            service.cancel(cooking.customerId(), cooking.id(), Money.ZERO);
        } catch (FoodDeliveryException e) {
            System.out.println("   " + e.getMessage());
        }
        Money fee = service.cancel(cooking.customerId(), cooking.id(), Money.of("100.00"));
        System.out.println("   cancelled after confirming; charged " + fee + " of a " + cooking.price().total()
                + " order (no delivery fee, no tip)");
        System.out.println("   orders still waiting for a partner: "
                + rush.stream().filter(o -> service.dispatch().isWaiting(o.id())).count());
    }

    private static DeliveryPartner partner(FoodDeliveryService service, String name, GeoPoint at) {
        DeliveryPartner partner = service.registerPartner(name);
        service.dispatch().goOnline(partner.id(), at);
        return partner;
    }

    private static String name(FoodDeliveryService service, Offer offer) {
        return service.dispatch().partner(offer.partnerId()).name();
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }
}
