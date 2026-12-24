package com.lld.fooddelivery;

import com.lld.fooddelivery.cart.CartSnapshot;
import com.lld.fooddelivery.catalog.RestaurantResult;
import com.lld.fooddelivery.dispatch.DeliveryPartner;
import com.lld.fooddelivery.dispatch.NearestPartnerStrategy;
import com.lld.fooddelivery.dispatch.Offer;
import com.lld.fooddelivery.dispatch.PartnerStatus;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.model.MenuItem;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OpeningHours;
import com.lld.fooddelivery.model.OrderLine;
import com.lld.fooddelivery.model.Restaurant;
import com.lld.fooddelivery.order.Order;
import com.lld.fooddelivery.order.OrderEvent;
import com.lld.fooddelivery.order.OrderStatus;
import com.lld.fooddelivery.order.OrderTracking;
import com.lld.fooddelivery.order.Quote;
import com.lld.fooddelivery.order.StatusChange;
import com.lld.fooddelivery.payment.SimulatedPaymentGateway;
import com.lld.fooddelivery.payment.SimulatedPaymentGateway.State;
import com.lld.fooddelivery.pricing.Coupon;
import com.lld.fooddelivery.pricing.DiscountRule.FlatOff;
import com.lld.fooddelivery.pricing.DiscountRule.PercentOff;
import com.lld.fooddelivery.pricing.PriceBreakdown;
import com.lld.fooddelivery.service.DeliverySettings;
import com.lld.fooddelivery.service.FoodDeliveryService;
import com.lld.fooddelivery.support.FlakyPayments;
import com.lld.fooddelivery.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.lld.fooddelivery.order.OrderStatus.ACCEPTED;
import static com.lld.fooddelivery.order.OrderStatus.DELIVERED;
import static com.lld.fooddelivery.order.OrderStatus.PICKED_UP;
import static com.lld.fooddelivery.order.OrderStatus.PLACED;
import static com.lld.fooddelivery.order.OrderStatus.READY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

class FoodDeliveryServiceTest {

    private static final GeoPoint CENTER = new GeoPoint(52.5200, 13.4050);
    private static final GeoPoint HOME = CENTER.offsetKm(2, 1.5); // 2.5 km from Spice Route
    private static final OpeningHours ALL_DAY = OpeningHours.daily("00:00", "00:00", "Europe/Berlin");

    private final MutableClock clock = new MutableClock(Instant.parse("2026-06-05T11:00:00Z")); // 13:00 in Berlin
    private final SimulatedPaymentGateway payments = new SimulatedPaymentGateway();
    private final FlakyPayments flaky = new FlakyPayments(payments);
    private final List<Offer> offers = new CopyOnWriteArrayList<>();
    private final List<OrderEvent> events = new CopyOnWriteArrayList<>();
    private volatile boolean pushIsDown;
    private FoodDeliveryService service;
    private Restaurant spice;
    private MenuItem curry;
    private MenuItem naan;
    private String alice;

    @BeforeEach
    void setUp() {
        service = new FoodDeliveryService(clock, flaky, DeliverySettings.defaults(), new NearestPartnerStrategy(), offer -> {
            offers.add(offer);
            if (pushIsDown) {
                throw new IllegalStateException("Push service is down");
            }
        });
        service.addListener(events::add);
        spice = service.catalog().addRestaurant("Spice Route", CENTER, Set.of("Indian"),
                OpeningHours.daily("10:00", "23:00", "Europe/Berlin"), Duration.ofMinutes(15), 6);
        curry = service.catalog().addItem(spice.id(), "Paneer Curry", Money.of("9.50"), null);
        naan = service.catalog().addItem(spice.id(), "Garlic Naan", Money.of("2.50"), null);
        alice = service.registerCustomer("Alice").id();
    }

    @Test
    @DisplayName("Search lists only open restaurants that deliver here, fastest first")
    void searchListsOnlyOpenRestaurantsThatDeliverHereFastestFirst() {
        // Given
        service.catalog().addRestaurant("Pasta Lab", CENTER.offsetKm(3, 0), Set.of("Italian"),
                OpeningHours.daily("11:00", "22:00", "Europe/Berlin"), Duration.ofMinutes(25), 3);
        service.catalog().addRestaurant("Night Owl Diner", CENTER.offsetKm(1, 1), Set.of("American"),
                OpeningHours.daily("18:00", "02:00", "Europe/Berlin"), Duration.ofMinutes(10), 5);
        service.catalog().addRestaurant("Far Grill", CENTER.offsetKm(12, 0), Set.of("Grill"), ALL_DAY,
                Duration.ofMinutes(10), 5);
        Restaurant busy = service.catalog().addRestaurant("Busy Bistro", CENTER.offsetKm(2, 2), Set.of("Italian"),
                ALL_DAY, Duration.ofMinutes(10), 5);
        busy.setPaused(true);

        // When
        List<RestaurantResult> all = service.search(HOME, null);
        List<RestaurantResult> italian = service.search(HOME, "italian");

        // Then
        assertThat(all).extracting(RestaurantResult::name).containsExactly("Spice Route", "Pasta Lab");
        assertThat(italian).extracting(RestaurantResult::name).containsExactly("Pasta Lab");
        assertThat(all.getFirst().estimatedDelivery()).isEqualTo(Duration.ofMinutes(15).plusSeconds(585));
    }

    @Test
    @DisplayName("Cart holds dishes from one restaurant and enforces quantity rules")
    void cartHoldsDishesFromOneRestaurantAndEnforcesQuantityRules() {
        // Given
        Restaurant pasta = service.catalog().addRestaurant("Pasta Lab", CENTER.offsetKm(1, 0), Set.of("Italian"),
                ALL_DAY, Duration.ofMinutes(20), 5);
        MenuItem lasagne = service.catalog().addItem(pasta.id(), "Lasagne", Money.of("11.00"), null);
        naan.setAvailable(false);
        service.addToCart(alice, curry.id(), 2);

        // When / Then
        assertThatThrownBy(() -> service.addToCart(alice, lasagne.id(), 1))
                .hasMessage("Your cart has items from Spice Route. Start a new cart to order from Pasta Lab");
        assertThatThrownBy(() -> service.addToCart(alice, curry.id(), 19))
                .hasMessage("You can order at most 20 of Paneer Curry");
        assertThatThrownBy(() -> service.addToCart(alice, curry.id(), 0)).hasMessage("Quantity must be at least 1");
        assertThatThrownBy(() -> service.addToCart(alice, naan.id(), 1))
                .hasMessage("Garlic Naan is not available right now");

        // When
        CartSnapshot fresh = service.addToCart(alice, lasagne.id(), 1, true);

        // Then
        assertThat(fresh.restaurantId()).isEqualTo(pasta.id());
        assertThat(fresh.quantities()).containsExactly(entry(lasagne.id(), 1));
        assertThat(service.removeFromCart(alice, lasagne.id()).isEmpty()).isTrue();
    }

    @Test
    @DisplayName("Checkout quote itemises the price and locks it until it expires")
    void checkoutQuoteItemisesThePriceAndLocksItUntilItExpires() {
        // Given
        service.addToCart(alice, curry.id(), 2);
        service.addToCart(alice, naan.id(), 1);

        // When
        Quote quote = service.checkout(alice, HOME, null, Money.of("2.00"));

        // Then
        PriceBreakdown price = quote.price();
        assertThat(price.itemsSubtotal()).isEqualTo(Money.of("21.50"));
        assertThat(price.tax()).isEqualTo(Money.of("1.08"));
        assertThat(price.deliveryFee()).isEqualTo(Money.of("3.00")); // 3.25 road km: base + 2 started extra km
        assertThat(price.total()).isEqualTo(Money.of("27.58"));
        assertThat(quote.estimatedDelivery()).isEqualTo(Duration.ofMinutes(20).plusSeconds(585));

        // When
        curry.changePrice(Money.of("12.00"));
        Order order = service.placeOrder(alice, quote.id(), "tap-1");

        // Then
        assertThat(order.price().total()).isEqualTo(Money.of("27.58"));
        assertThat(service.cart(alice).isEmpty()).isTrue();

        // When
        service.addToCart(alice, curry.id(), 1);
        Quote second = service.checkout(alice, HOME, null, Money.ZERO);
        clock.advance(Duration.ofMinutes(5));

        // Then
        assertThat(second.price().itemsSubtotal()).isEqualTo(Money.of("12.00"));
        assertThatThrownBy(() -> service.placeOrder(alice, second.id(), "tap-2"))
                .hasMessage("Your quote has expired; check out again to see the current price");
    }

    @Test
    @DisplayName("Checkout refuses an empty cart, a far address, an unknown coupon, a disabled dish and a closed kitchen")
    void checkoutRefusesAnEmptyCartAFarAddressAnUnknownCouponADisabledDishAndAClosedKitchen() {
        // Given
        String bob = service.registerCustomer("Bob").id();
        service.addToCart(alice, curry.id(), 2);
        Quote quote = service.checkout(alice, HOME, null, Money.ZERO);

        // When / Then
        assertThatThrownBy(() -> service.checkout(bob, HOME, null, Money.ZERO)).hasMessage("Your cart is empty");
        assertThatThrownBy(() -> service.checkout(alice, CENTER.offsetKm(10, 0), null, Money.ZERO))
                .hasMessage("Spice Route does not deliver to this address");
        assertThatThrownBy(() -> service.checkout(alice, HOME, "nope", Money.ZERO)).hasMessage("Coupon NOPE does not exist");
        assertThatThrownBy(() -> service.placeOrder(bob, quote.id(), "k"))
                .hasMessage("Quote " + quote.id() + " was not found or has already been used");

        // When
        curry.setAvailable(false);

        // Then
        assertThatThrownBy(() -> service.placeOrder(alice, quote.id(), "k")).hasMessage("Paneer Curry is no longer available");

        // When
        curry.setAvailable(true);
        clock.advance(Duration.ofHours(10).plusMinutes(30)); // 23:30 in Berlin

        // Then
        assertThatThrownBy(() -> service.checkout(alice, HOME, null, Money.ZERO))
                .hasMessage("Spice Route is not taking orders right now");
    }

    @Test
    @DisplayName("Order goes from placement to delivery and the card is charged only on delivery")
    void orderGoesFromPlacementToDeliveryAndTheCardIsChargedOnlyOnDelivery() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        partnerAt("Mei", 2, 0);
        Order order = standardOrder();

        // When
        service.acceptOrder(spice.id(), order.id(), null);
        Offer offer = lastOffer();
        service.acceptOffer(ravi.id(), order.id());
        clock.advance(Duration.ofMinutes(15));
        service.markReady(spice.id(), order.id());
        service.pickUp(ravi.id(), order.id());

        // Then
        assertThat(offer.partnerId()).isEqualTo(ravi.id());
        assertThat(payments.state(order.authorizationId())).isEqualTo(State.AUTHORIZED);

        // When
        clock.advance(Duration.ofMinutes(10));
        service.deliver(ravi.id(), order.id());

        // Then
        assertThat(order.status()).isEqualTo(DELIVERED);
        assertThat(payments.captured(order.authorizationId())).isEqualTo(Money.of("25.58"));
        assertThat(ravi.status()).isEqualTo(PartnerStatus.AVAILABLE);
        assertThat(ravi.deliveries()).isEqualTo(1);
        assertThat(order.history()).extracting(StatusChange::status)
                .containsExactly(PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED);
        assertThat(events).extracting(OrderEvent::note).containsExactly("order placed", "accepted by the restaurant",
                "Ravi is heading to the restaurant", "ready for pickup", "on the way to you", "delivered");
    }

    @Test
    @DisplayName("Retried placement creates one order and one card authorisation")
    void retriedPlacementCreatesOneOrderAndOneCardAuthorisation() {
        // Given
        MenuItem thali = service.catalog().addItem(spice.id(), "Chef's Thali", Money.of("14.00"), 5);
        service.addToCart(alice, thali.id(), 1);
        Quote quote = service.checkout(alice, HOME, null, Money.ZERO);
        Set<Order> results = ConcurrentHashMap.newKeySet();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                pool.submit(() -> {
                    start.await();
                    results.add(service.placeOrder(alice, quote.id(), "checkout-77"));
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(results).hasSize(1);
        assertThat(payments.authorizeCalls()).isEqualTo(1);
        assertThat(thali.stockLeft()).hasValue(4);
        assertThatThrownBy(() -> service.placeOrder(alice, "q99", "checkout-77"))
                .hasMessage("Idempotency key checkout-77 was already used for another checkout");
        assertThatThrownBy(() -> service.placeOrder(alice, quote.id(), "checkout-78"))
                .hasMessage("Quote " + quote.id() + " was not found or has already been used");
    }

    @Test
    @DisplayName("Declined payment gives back the coupon and the stock, and the same checkout can be retried")
    void declinedPaymentGivesBackTheCouponAndTheStockAndTheSameCheckoutCanBeRetried() {
        // Given
        service.coupons().define(Coupon.builder("LAST1", new FlatOff(Money.of("3.00"))).totalLimit(1).build());
        MenuItem thali = service.catalog().addItem(spice.id(), "Chef's Thali", Money.of("14.00"), 5);
        service.addToCart(alice, thali.id(), 2);
        Quote quote = service.checkout(alice, HOME, "LAST1", Money.ZERO);
        payments.setDeclineAll(true);

        // When / Then
        assertThatThrownBy(() -> service.placeOrder(alice, quote.id(), "k1")).hasMessage("Payment declined: card declined");
        assertThat(service.coupons().timesUsed("LAST1")).isZero();
        assertThat(thali.stockLeft()).hasValue(5);
        assertThat(service.cart(alice).isEmpty()).isFalse();

        // When
        payments.setDeclineAll(false);
        Order order = service.placeOrder(alice, quote.id(), "k1");

        // Then
        assertThat(order.price().itemDiscount()).isEqualTo(Money.of("3.00"));
        assertThat(service.coupons().timesUsed("LAST1")).isEqualTo(1);
        assertThat(thali.stockLeft()).hasValue(3);
    }

    @Test
    @DisplayName("The last portion goes to the first order placed and comes back if that order is rejected")
    void theLastPortionGoesToTheFirstOrderPlacedAndComesBackIfThatOrderIsRejected() {
        // Given
        MenuItem thali = service.catalog().addItem(spice.id(), "Chef's Thali", Money.of("14.00"), 1);
        String bob = service.registerCustomer("Bob").id();
        service.addToCart(alice, thali.id(), 1);
        service.addToCart(bob, thali.id(), 1);
        Quote alicesQuote = service.checkout(alice, HOME, null, Money.ZERO);
        Quote bobsQuote = service.checkout(bob, HOME, null, Money.ZERO);

        // When
        Order first = service.placeOrder(alice, alicesQuote.id(), "a1");

        // Then
        assertThatThrownBy(() -> service.placeOrder(bob, bobsQuote.id(), "b1")).hasMessage("Chef's Thali has sold out");

        // When
        service.rejectOrder(spice.id(), first.id(), "kitchen closed early");

        // Then
        assertThat(thali.stockLeft()).hasValue(1);
        assertThat(payments.state(first.authorizationId())).isEqualTo(State.VOIDED);
        assertThat(service.placeOrder(bob, bobsQuote.id(), "b1").status()).isEqualTo(PLACED);
    }

    @Test
    @DisplayName("A restaurant that does not respond in time is auto-rejected and the customer pays nothing")
    void aRestaurantThatDoesNotRespondInTimeIsAutoRejectedAndTheCustomerPaysNothing() {
        // Given
        service.coupons().define(Coupon.builder("WELCOME", new PercentOff(20, Money.of("5.00")))
                .firstOrderOnly().perCustomerLimit(1).build());
        service.addToCart(alice, curry.id(), 2);
        Order order = service.placeOrder(alice, service.checkout(alice, HOME, "WELCOME", Money.ZERO).id(), "k1");

        // When
        clock.advance(Duration.ofMinutes(4));
        service.processTimeouts();

        // Then
        assertThat(order.status()).isEqualTo(PLACED);
        assertThat(service.coupons().timesUsed("WELCOME")).isEqualTo(1);

        // When
        clock.advance(Duration.ofMinutes(1));
        service.processTimeouts();

        // Then
        assertThat(order.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(order.history().getLast().note()).isEqualTo("the restaurant did not respond in time");
        assertThat(payments.state(order.authorizationId())).isEqualTo(State.VOIDED);
        assertThat(service.coupons().timesUsed("WELCOME")).isZero();
        assertThatThrownBy(() -> service.acceptOrder(spice.id(), order.id(), null))
                .hasMessage("Order " + order.id() + " is rejected and cannot become accepted");
    }

    @Test
    @DisplayName("Cancelling is free before the restaurant accepts, then costs half and finally all of the food")
    void cancellingIsFreeBeforeTheRestaurantAcceptsThenCostsHalfAndFinallyAllOfTheFood() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        Order placed = standardOrder();
        Order cooking = standardOrder();
        Order ready = standardOrder();
        Order pickedUp = standardOrder();
        service.acceptOrder(spice.id(), pickedUp.id(), null);
        service.acceptOffer(ravi.id(), pickedUp.id());
        service.markReady(spice.id(), pickedUp.id());
        service.pickUp(ravi.id(), pickedUp.id());
        service.acceptOrder(spice.id(), cooking.id(), null);
        service.acceptOrder(spice.id(), ready.id(), null);
        service.markReady(spice.id(), ready.id());

        // When / Then
        assertThat(service.cancel(alice, placed.id(), Money.ZERO)).isEqualTo(Money.ZERO);
        assertThatThrownBy(() -> service.cancel(alice, cooking.id(), Money.ZERO))
                .hasMessage("Cancelling now costs 11.29; confirm the fee to cancel");
        assertThat(service.cancel(alice, cooking.id(), Money.of("11.29"))).isEqualTo(Money.of("11.29"));
        assertThat(service.cancel(alice, ready.id(), Money.of("22.58"))).isEqualTo(Money.of("22.58"));
        assertThatThrownBy(() -> service.cancel(alice, pickedUp.id(), Money.of("100.00")))
                .hasMessage("An order that is picked up can no longer be cancelled");

        // Then
        assertThat(payments.state(placed.authorizationId())).isEqualTo(State.VOIDED);
        assertThat(payments.captured(cooking.authorizationId())).isEqualTo(Money.of("11.29"));
        assertThat(payments.captured(ready.authorizationId())).isEqualTo(Money.of("22.58"));
        assertThat(pickedUp.status()).isEqualTo(PICKED_UP);
    }

    @Test
    @DisplayName("Declined and unanswered offers move to the next partner and never come back to the same one")
    void declinedAndUnansweredOffersMoveToTheNextPartnerAndNeverComeBackToTheSameOne() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        DeliveryPartner tom = partnerAt("Tom", 4, 0);
        Order order = standardOrder();
        service.acceptOrder(spice.id(), order.id(), null);

        // When
        service.declineOffer(ravi.id(), order.id());
        clock.advance(Duration.ofSeconds(30)); // Mei does not answer
        service.processTimeouts();
        service.declineOffer(tom.id(), order.id());

        // Then
        assertThat(offers).extracting(Offer::partnerId).containsExactly(ravi.id(), mei.id(), tom.id());
        assertThat(service.dispatch().isWaiting(order.id())).isTrue();
        assertThat(List.of(ravi, mei, tom)).allSatisfy(p -> assertThat(p.status()).isEqualTo(PartnerStatus.AVAILABLE));

        // When
        DeliveryPartner ana = partnerAt("Ana", 0, 1);

        // Then
        assertThat(lastOffer().partnerId()).isEqualTo(ana.id());
        assertThatThrownBy(() -> service.acceptOffer(mei.id(), order.id()))
                .hasMessage("You have no open offer for order " + order.id());
    }

    @Test
    @DisplayName("Orders wait when no partner is near, surge rises, and the oldest order goes to the first partner online")
    void ordersWaitWhenNoPartnerIsNearSurgeRisesAndTheOldestOrderGoesToTheFirstPartnerOnline() {
        // Given
        Order first = standardOrder();
        Order second = standardOrder();
        Order third = standardOrder();
        service.acceptOrder(spice.id(), first.id(), null);
        clock.advance(Duration.ofSeconds(1));
        service.acceptOrder(spice.id(), second.id(), null);
        clock.advance(Duration.ofSeconds(1));
        service.acceptOrder(spice.id(), third.id(), null);

        // When
        service.addToCart(alice, curry.id(), 2);
        service.addToCart(alice, naan.id(), 1);
        Quote surged = service.checkout(alice, HOME, null, Money.ZERO);

        // Then
        assertThat(offers).isEmpty();
        assertThat(surged.price().surgePercent()).isEqualTo(200);
        assertThat(surged.price().deliveryFee()).isEqualTo(Money.of("6.00"));

        // When
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);

        // Then
        assertThat(offers).extracting(Offer::orderId).containsExactly(first.id());
        assertThat(lastOffer().partnerId()).isEqualTo(ravi.id());
    }

    @Test
    @DisplayName("Orders accepted at the same moment never get the same partner")
    void ordersAcceptedAtTheSameMomentNeverGetTheSamePartner() {
        // Given
        List<DeliveryPartner> partners = IntStream.range(0, 10).mapToObj(i -> partnerAt("P" + i, 0.2 * i, 0.3)).toList();
        List<Order> orders = IntStream.range(0, 20).mapToObj(i -> standardOrder()).toList();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Order order : orders) {
                pool.submit(() -> {
                    start.await();
                    service.acceptOrder(spice.id(), order.id(), null);
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(offers).hasSize(10);
        assertThat(offers.stream().map(Offer::partnerId).distinct()).hasSize(10);
        assertThat(offers.stream().map(Offer::orderId).distinct()).hasSize(10);
        assertThat(orders.stream().filter(o -> service.dispatch().isWaiting(o.id()))).hasSize(10);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Offer offer : List.copyOf(offers)) {
                pool.submit(() -> service.acceptOffer(offer.partnerId(), offer.orderId()));
            }
        }

        // Then
        assertThat(partners).allSatisfy(p -> assertThat(p.status()).isEqualTo(PartnerStatus.BUSY));
        assertThat(orders.stream().map(Order::partnerId).filter(Objects::nonNull).distinct()).hasSize(10);
    }

    @Test
    @DisplayName("A partner who cannot make it hands the order back before pickup and someone else gets it")
    void aPartnerWhoCannotMakeItHandsTheOrderBackBeforePickupAndSomeoneElseGetsIt() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        Order order = standardOrder();
        service.acceptOrder(spice.id(), order.id(), null);
        service.acceptOffer(ravi.id(), order.id());

        // When
        service.handBack(ravi.id(), order.id());

        // Then
        assertThat(order.partnerId()).isNull();
        assertThat(ravi.status()).isEqualTo(PartnerStatus.AVAILABLE);
        assertThat(lastOffer().partnerId()).isEqualTo(mei.id());

        // When
        service.acceptOffer(mei.id(), order.id());
        service.markReady(spice.id(), order.id());
        service.pickUp(mei.id(), order.id());

        // Then
        assertThatThrownBy(() -> service.handBack(mei.id(), order.id()))
                .hasMessage("Only orders that have not been picked up can be handed back");
        assertThatThrownBy(() -> service.dispatch().goOffline(mei.id()))
                .hasMessage("Deliver or hand back order " + order.id() + " before going offline");
    }

    @Test
    @DisplayName("A partner going offline with an open offer passes it to the next partner")
    void aPartnerGoingOfflineWithAnOpenOfferPassesItToTheNextPartner() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        Order order = standardOrder();
        service.acceptOrder(spice.id(), order.id(), null);

        // When
        service.dispatch().goOffline(ravi.id());

        // Then
        assertThat(ravi.status()).isEqualTo(PartnerStatus.OFFLINE);
        assertThat(lastOffer().partnerId()).isEqualTo(mei.id());
        assertThatThrownBy(() -> service.dispatch().updateLocation(ravi.id(), CENTER))
                .hasMessage("Go online to share your location");
    }

    @Test
    @DisplayName("Only the assigned partner can pick up, only once the food is ready, and only the right restaurant updates it")
    void onlyTheAssignedPartnerCanPickUpOnlyOnceTheFoodIsReadyAndOnlyTheRightRestaurantUpdatesIt() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        Order order = standardOrder();
        service.acceptOrder(spice.id(), order.id(), null);
        service.acceptOffer(ravi.id(), order.id());

        // When / Then
        assertThatThrownBy(() -> service.pickUp(mei.id(), order.id()))
                .hasMessage("Order " + order.id() + " is not assigned to you");
        assertThatThrownBy(() -> service.pickUp(ravi.id(), order.id()))
                .hasMessage("Order " + order.id() + " is not ready yet");
        assertThatThrownBy(() -> service.deliver(ravi.id(), order.id()))
                .hasMessage("Order " + order.id() + " has not been picked up");
        assertThatThrownBy(() -> service.markReady("r9", order.id()))
                .hasMessage("Order " + order.id() + " belongs to another restaurant");
    }

    @Test
    @DisplayName("Cancelling or rejecting an order withdraws its offer and frees its partner")
    void cancellingOrRejectingAnOrderWithdrawsItsOfferAndFreesItsPartner() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        Order assigned = standardOrder();
        Order offered = standardOrder();
        service.acceptOrder(spice.id(), assigned.id(), null);
        service.acceptOffer(ravi.id(), assigned.id());
        service.acceptOrder(spice.id(), offered.id(), null);

        // When
        service.cancel(alice, offered.id(), Money.of("11.29"));
        service.rejectOrder(spice.id(), assigned.id(), "out of paneer");

        // Then
        assertThat(mei.status()).isEqualTo(PartnerStatus.AVAILABLE);
        assertThat(ravi.status()).isEqualTo(PartnerStatus.AVAILABLE);
        assertThat(service.dispatch().openOffer(offered.id())).isEmpty();
        assertThat(payments.state(assigned.authorizationId())).isEqualTo(State.VOIDED);
        assertThatThrownBy(() -> service.acceptOffer(mei.id(), offered.id()))
                .hasMessage("Order " + offered.id() + " is no longer active");
    }

    @Test
    @DisplayName("Tracking shows where the partner is and an arrival time that improves as they ride")
    void trackingShowsWhereThePartnerIsAndAnArrivalTimeThatImprovesAsTheyRide() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 3, 0);
        String bob = service.registerCustomer("Bob").id();
        Order order = standardOrder();
        Instant placedAt = clock.instant();
        OrderTracking placed = service.track(alice, order.id());
        service.acceptOrder(spice.id(), order.id(), Duration.ofMinutes(10));
        service.acceptOffer(ravi.id(), order.id());

        // When
        OrderTracking cooking = service.track(alice, order.id());

        // Then
        assertThat(placed.estimatedDeliveryAt()).isEqualTo(placedAt.plus(Duration.ofMinutes(20)).plusSeconds(585));
        assertThat(cooking.partnerLocation()).isEqualTo(CENTER.offsetKm(3, 0));
        assertThat(cooking.estimatedDeliveryAt()).isEqualTo(placedAt.plusSeconds(702 + 585)); // partner is the bottleneck

        // When
        clock.advance(Duration.ofMinutes(12));
        service.dispatch().updateLocation(ravi.id(), CENTER);
        service.markReady(spice.id(), order.id());
        service.pickUp(ravi.id(), order.id());
        clock.advance(Duration.ofMinutes(8));
        service.dispatch().updateLocation(ravi.id(), HOME.offsetKm(0.5, 0));
        OrderTracking riding = service.track(alice, order.id());

        // Then
        assertThat(riding.status()).isEqualTo(PICKED_UP);
        assertThat(riding.estimatedDeliveryAt()).isEqualTo(clock.instant().plusSeconds(117));
        assertThatThrownBy(() -> service.track(bob, order.id())).hasMessage("Order " + order.id() + " is not yours");
    }

    @Test
    @DisplayName("Ratings are accepted once per delivered order and update both averages")
    void ratingsAreAcceptedOncePerDeliveredOrderAndUpdateBothAverages() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        Order delivered = standardOrder();
        deliver(delivered, ravi);
        Order pending = standardOrder();

        // When / Then
        assertThatThrownBy(() -> service.rate(alice, pending.id(), 5, 5))
                .hasMessage("You can rate an order once it is delivered");
        assertThatThrownBy(() -> service.rate(alice, delivered.id(), 6, 5)).hasMessage("Ratings are 1 to 5 stars");

        // When
        service.rate(alice, delivered.id(), 4, 5);

        // Then
        assertThat(spice.rating().average()).isEqualTo(4.0);
        assertThat(ravi.rating().average()).isEqualTo(5.0);
        assertThatThrownBy(() -> service.rate(alice, delivered.id(), 1, 1))
                .hasMessage("Order " + delivered.id() + " has already been rated");
    }

    @Test
    @DisplayName("Missing dishes are refunded at what was paid for them, once, and only soon after delivery")
    void missingDishesAreRefundedAtWhatWasPaidForThemOnceAndOnlySoonAfterDelivery() {
        // Given
        service.coupons().define(Coupon.builder("FLAT5", new FlatOff(Money.of("5.00"))).minSubtotal("15.00").build());
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        service.addToCart(alice, curry.id(), 2);
        service.addToCart(alice, naan.id(), 1);
        Order order = service.placeOrder(alice, service.checkout(alice, HOME, "FLAT5", Money.ZERO).id(), "k1");
        deliver(order, ravi);

        // When
        Money refund = service.reportMissingItems(alice, order.id(), Map.of(curry.id(), 1));

        // Then
        assertThat(refund).isEqualTo(Money.of("7.65")); // 9.50 x 16.50/21.50 = 7.29, plus 5% tax 0.36
        assertThat(payments.refunded(order.authorizationId())).isEqualTo(Money.of("7.65"));
        assertThatThrownBy(() -> service.reportMissingItems(alice, order.id(), Map.of(curry.id(), 2)))
                .hasMessage("You ordered 2 x Paneer Curry and 1 already refunded");

        // When
        clock.advance(Duration.ofHours(2).plusSeconds(1));

        // Then
        assertThatThrownBy(() -> service.reportMissingItems(alice, order.id(), Map.of(naan.id(), 1)))
                .hasMessage("Missing items must be reported within 2 hours of delivery");
    }

    @Test
    @DisplayName("Dishes added after checkout are not ordered and stay in the cart")
    void dishesAddedAfterCheckoutAreNotOrderedAndStayInTheCart() {
        // Given
        service.addToCart(alice, curry.id(), 1);
        Quote quote = service.checkout(alice, HOME, null, Money.ZERO);
        service.addToCart(alice, naan.id(), 1);

        // When
        Order order = service.placeOrder(alice, quote.id(), "k1");

        // Then
        assertThat(order.lines()).extracting(OrderLine::name).containsExactly("Paneer Curry");
        assertThat(service.cart(alice).quantities()).containsOnlyKeys(curry.id(), naan.id());
    }

    @Test
    @DisplayName("When the customer cancels as the restaurant accepts, exactly one wins and the money matches")
    void whenTheCustomerCancelsAsTheRestaurantAcceptsExactlyOneWinsAndTheMoneyMatches() {
        // Given
        List<Order> orders = IntStream.range(0, 30).mapToObj(i -> standardOrder()).toList();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Order order : orders) {
                CountDownLatch start = new CountDownLatch(1);
                pool.submit(() -> {
                    start.await();
                    service.acceptOrder(spice.id(), order.id(), null);
                    return null;
                });
                pool.submit(() -> {
                    start.await();
                    service.cancel(alice, order.id(), Money.ZERO); // the customer saw a free cancellation
                    return null;
                });
                start.countDown();
            }
        }

        // Then
        assertThat(orders).allSatisfy(order -> {
            if (order.status() == OrderStatus.CANCELLED) {
                assertThat(payments.state(order.authorizationId())).isEqualTo(State.VOIDED);
                assertThat(service.dispatch().isWaiting(order.id())).isFalse();
            } else {
                assertThat(order.status()).isEqualTo(ACCEPTED);
                assertThat(payments.state(order.authorizationId())).isEqualTo(State.AUTHORIZED);
                assertThat(service.dispatch().isWaiting(order.id())).isTrue();
            }
        });
    }

    @Test
    @DisplayName("A payment outage never blocks a delivery: the capture is retried until it succeeds")
    void aPaymentOutageNeverBlocksADeliveryTheCaptureIsRetriedUntilItSucceeds() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        Order order = standardOrder();
        payments.failNextCaptures(2);

        // When
        deliver(order, ravi);

        // Then
        assertThat(order.status()).isEqualTo(DELIVERED);
        assertThat(ravi.status()).isEqualTo(PartnerStatus.AVAILABLE);
        assertThat(payments.state(order.authorizationId())).isEqualTo(State.AUTHORIZED);
        assertThatThrownBy(() -> service.reportMissingItems(alice, order.id(), Map.of(naan.id(), 1)))
                .hasMessage("Your payment is still being processed; please try again shortly");

        // When
        service.processTimeouts(); // second failure
        service.processTimeouts(); // gateway is back

        // Then
        assertThat(payments.captured(order.authorizationId())).isEqualTo(Money.of("25.58"));
        assertThat(order.charged()).isEqualTo(Money.of("25.58"));
        assertThat(events).extracting(OrderEvent::version).isSorted();
    }

    @Test
    @DisplayName("A missing-item claim racing the delivery is either refused or refunded in full, never swallowed")
    void aMissingItemClaimRacingTheDeliveryIsEitherRefusedOrRefundedInFullNeverSwallowed() {
        // Given
        List<Order> orders = new ArrayList<>();
        List<DeliveryPartner> partners = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            DeliveryPartner partner = partnerAt("P" + i, 0.1 * i, 0.2); // the only free partner: gets the next order
            Order order = standardOrder();
            service.acceptOrder(spice.id(), order.id(), null);
            service.acceptOffer(partner.id(), order.id());
            service.markReady(spice.id(), order.id());
            service.pickUp(partner.id(), order.id());
            orders.add(order);
            partners.add(partner);
        }
        Map<String, Money> refunds = new ConcurrentHashMap<>();

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < orders.size(); i++) {
                Order order = orders.get(i);
                DeliveryPartner partner = partners.get(i);
                CountDownLatch start = new CountDownLatch(1);
                pool.submit(() -> {
                    start.await();
                    service.deliver(partner.id(), order.id());
                    return null;
                });
                pool.submit(() -> {
                    start.await();
                    try {
                        refunds.put(order.id(), service.reportMissingItems(alice, order.id(), Map.of(naan.id(), 1)));
                    } catch (FoodDeliveryException tooEarly) { // not delivered or not charged yet: the app asks again
                    }
                    return null;
                });
                start.countDown();
            }
        }

        // Then
        assertThat(refunds.values()).allSatisfy(refund -> assertThat(refund).isEqualTo(Money.of("2.63")));
        assertThat(orders).allSatisfy(order -> {
            assertThat(order.status()).isEqualTo(DELIVERED);
            assertThat(payments.captured(order.authorizationId())).isEqualTo(Money.of("25.58"));
            assertThat(order.refunded()).isEqualTo(refunds.getOrDefault(order.id(), Money.ZERO));
        });
    }

    @Test
    @DisplayName("A refund whose answer was lost is sent again, and the customer gets the money once")
    void aRefundWhoseAnswerWasLostIsPaidOnce() {
        // Given
        Order order = standardOrder();
        deliver(order, partnerAt("Ravi", 1, 0));
        flaky.loseNextAnswer();

        // When
        Money refund = service.reportMissingItems(alice, order.id(), Map.of(naan.id(), 1));
        service.processTimeouts();

        // Then
        assertThat(refund).isEqualTo(Money.of("2.63"));
        assertThat(payments.refunded(order.authorizationId())).isEqualTo(Money.of("2.63"));
        assertThatThrownBy(() -> service.reportMissingItems(alice, order.id(), Map.of(naan.id(), 1)))
                .hasMessage("You ordered 1 x Garlic Naan and 1 already refunded");
    }

    @Test
    @DisplayName("A cancellation stands even if the payment provider does not answer, and the money follows later")
    void aCancellationStandsWhenTheProviderDoesNotAnswer() {
        // Given
        Order free = standardOrder();
        Order cooking = standardOrder();
        service.acceptOrder(spice.id(), cooking.id(), null);

        // When
        flaky.loseNextAnswer();
        service.cancel(alice, free.id(), Money.ZERO);
        flaky.loseNextAnswer();
        service.cancel(alice, cooking.id(), Money.of("11.29"));
        service.processTimeouts();

        // Then
        assertThat(List.of(free, cooking)).allSatisfy(o -> assertThat(o.status()).isEqualTo(OrderStatus.CANCELLED));
        assertThat(payments.state(free.authorizationId())).isEqualTo(State.VOIDED);
        assertThat(payments.captured(cooking.authorizationId())).isEqualTo(Money.of("11.29"));
        assertThat(cooking.charged()).isEqualTo(Money.of("11.29"));
    }

    @Test
    @DisplayName("One failing payment or push message does not stop the timer for the other orders")
    void oneFailureDoesNotStopTheTimer() {
        // Given
        partnerAt("Ravi", 1, 0);
        partnerAt("Mei", 2, 0);
        Order offered = standardOrder();
        service.acceptOrder(spice.id(), offered.id(), null);
        Order silent = standardOrder();
        Order alsoSilent = standardOrder();
        clock.advance(Duration.ofMinutes(5));
        flaky.loseNextAnswer();
        pushIsDown = true;

        // When
        service.processTimeouts();

        // Then
        assertThat(silent.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(alsoSilent.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(service.dispatch().openOffer(offered.id()).orElseThrow().offeredAt()).isEqualTo(clock.instant());
    }

    @Test
    @DisplayName("A new checkout never reuses the card hold of an earlier one, even with the same key")
    void aNewCheckoutGetsItsOwnCardHold() {
        // Given
        service.addToCart(alice, naan.id(), 1);
        Quote small = service.checkout(alice, HOME, null, Money.ZERO);
        flaky.loseNextAnswer();
        assertThatThrownBy(() -> service.placeOrder(alice, small.id(), "tap-1")).hasMessage("Payment gateway timed out");
        service.addToCart(alice, curry.id(), 2);
        Quote large = service.checkout(alice, HOME, null, Money.ZERO);

        // When
        Order order = service.placeOrder(alice, large.id(), "tap-1");
        deliver(order, partnerAt("Ravi", 1, 0));

        // Then
        assertThat(payments.captured(order.authorizationId())).isEqualTo(large.price().total());
    }

    @Test
    @DisplayName("A first-order coupon works once, even with two checkouts open at the same time")
    void aFirstOrderCouponWorksOnce() {
        // Given
        service.coupons().define(Coupon.builder("WELCOME", new FlatOff(Money.of("5.00"))).firstOrderOnly().build());
        service.addToCart(alice, curry.id(), 2);
        Quote one = service.checkout(alice, HOME, "WELCOME", Money.ZERO);
        Quote two = service.checkout(alice, HOME, "WELCOME", Money.ZERO);

        // When
        service.placeOrder(alice, one.id(), "k1");

        // Then
        assertThatThrownBy(() -> service.placeOrder(alice, two.id(), "k2")).hasMessage("You have already used coupon WELCOME");
    }

    @Test
    @DisplayName("A partner who declined is not asked again when the next partner hands the order back")
    void aDeclineIsRememberedAfterAHandBack() {
        // Given
        DeliveryPartner ravi = partnerAt("Ravi", 1, 0);
        DeliveryPartner mei = partnerAt("Mei", 2, 0);
        DeliveryPartner tom = partnerAt("Tom", 4, 0);
        Order order = standardOrder();
        service.acceptOrder(spice.id(), order.id(), null);
        service.declineOffer(ravi.id(), order.id());
        service.acceptOffer(mei.id(), order.id());

        // When
        service.handBack(mei.id(), order.id());

        // Then
        assertThat(lastOffer().partnerId()).isEqualTo(tom.id());
    }

    @Test
    @DisplayName("Once an order is over, the customer can no longer follow the partner")
    void trackingHidesThePartnerOnceTheOrderIsOver() {
        // Given
        Order order = standardOrder();
        deliver(order, partnerAt("Ravi", 1, 0));

        // When / Then
        assertThat(service.track(alice, order.id()).partnerLocation()).isNull();
    }

    private Order standardOrder() { // 2 curries and a naan to HOME: 21.50 food, 25.58 in total
        service.addToCart(alice, curry.id(), 2);
        service.addToCart(alice, naan.id(), 1);
        Quote quote = service.checkout(alice, HOME, null, Money.ZERO);
        return service.placeOrder(alice, quote.id(), "key-" + quote.id());
    }

    private void deliver(Order order, DeliveryPartner partner) {
        service.acceptOrder(spice.id(), order.id(), null);
        service.acceptOffer(partner.id(), order.id());
        service.markReady(spice.id(), order.id());
        service.pickUp(partner.id(), order.id());
        service.deliver(partner.id(), order.id());
    }

    private DeliveryPartner partnerAt(String name, double northKm, double eastKm) {
        DeliveryPartner partner = service.registerPartner(name);
        service.dispatch().goOnline(partner.id(), CENTER.offsetKm(northKm, eastKm));
        return partner;
    }

    private Offer lastOffer() {
        return offers.getLast();
    }
}
