package com.lld.ecommerce;

import com.lld.ecommerce.checkout.CartLine;
import com.lld.ecommerce.checkout.CheckoutRequest;
import com.lld.ecommerce.checkout.CheckoutResult;
import com.lld.ecommerce.checkout.CheckoutStatus;
import com.lld.ecommerce.checkout.SagaState;
import com.lld.ecommerce.checkout.SagaView;
import com.lld.ecommerce.inventory.NearestFirst;
import com.lld.ecommerce.inventory.StockView;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.OrderStatus;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ShipmentView;
import com.lld.ecommerce.support.TestShop;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static com.lld.ecommerce.support.TestShop.AUSTIN;
import static com.lld.ecommerce.support.TestShop.BOSTON;
import static com.lld.ecommerce.support.TestShop.DENVER;
import static com.lld.ecommerce.support.TestShop.SEATTLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

class CheckoutTest {

    private final TestShop t = new TestShop();

    @Test
    @DisplayName("Checkout holds the stock, authorizes the card, and places the order, recording each step")
    void aCheckoutPlacesTheOrder() {
        // Given
        CheckoutRequest request = t.request("ann", BOSTON, t.line("LAMP", 2), t.line("MUG", 1));

        // When
        CheckoutResult result = t.shop.checkout.checkout(request);

        // Then
        OrderView order = t.order(result);
        assertThat(result.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(result.total()).isEqualTo(Money.of("59.97"));
        assertThat(order.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.shipments()).extracting(ShipmentView::warehouseId, ShipmentView::items)
                .containsExactly(tuple("EAST", Map.of("LAMP", 2, "MUG", 1)));
        assertThat(t.shop.inventory.stock("LAMP", "EAST")).isEqualTo(new StockView("LAMP", "EAST", 5, 2));
        assertThat(t.payments.held(order.authorizationId())).isEqualTo(Money.of("59.97"));
        assertThat(t.shop.checkout.saga(request.checkoutId()).history())
                .extracting(entry -> entry.substring(9).split(":")[0])
                .containsExactly("RESERVED", "AUTHORIZING", "AUTHORIZED", "CONFIRMED");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Shipping costs 5.99 below 35.00 and nothing from 35.00")
    void shippingIsFreeFromTheThreshold() {
        // Given
        t.shop.catalog.changePrice("CABLE", Money.of("17.50"));

        // When
        CheckoutResult below = t.buy("ann", BOSTON, t.line("LAMP", 1), t.line("MUG", 1));
        CheckoutResult exactly = t.buy("bob", BOSTON, t.line("CABLE", 2));

        // Then
        assertThat(below.total()).isEqualTo(Money.of("40.97"));
        assertThat(t.order(below).shippingFee()).isEqualTo(Money.of("5.99"));
        assertThat(exactly.total()).isEqualTo(Money.of("35.00"));
        assertThat(t.order(exactly).shippingFee()).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("An order goes in as few parcels as possible and splits only when no warehouse has everything")
    void ordersShipFromTheFewestWarehouses() {
        // Given
        TestShop nearest = new TestShop(builder -> builder.strategy(new NearestFirst()));

        // When
        OrderView seattle = t.placeOrder("ann", SEATTLE, t.line("LAMP", 1), t.line("CABLE", 1));
        OrderView austin = t.placeOrder("bob", AUSTIN, t.line("CHAIR", 3));
        OrderView seattleNearest = nearest.placeOrder("ann", SEATTLE, nearest.line("LAMP", 1), nearest.line("CABLE", 1));

        // Then
        assertThat(seattle.shipments()).extracting(ShipmentView::warehouseId).containsExactly("EAST");
        assertThat(austin.shipments()).extracting(ShipmentView::warehouseId, ShipmentView::items)
                .containsExactly(tuple("CENTRAL", Map.of("CHAIR", 2)), tuple("EAST", Map.of("CHAIR", 1)));
        assertThat(seattleNearest.shipments()).extracting(ShipmentView::warehouseId).containsExactly("WEST", "EAST");
    }

    @Test
    @DisplayName("When stock is short, checkout names every short line and holds nothing at all")
    void outOfStockHoldsNothing() {
        // Given
        CheckoutRequest request = t.request("ann", BOSTON, t.line("MUG", 1), t.line("HEADSET", 2), t.line("CHAIR", 4));

        // When
        Throwable refused = catchThrowable(() -> t.shop.checkout.checkout(request));

        // Then
        assertThat(refused).isInstanceOf(OutOfStockException.class)
                .hasMessage("Not enough stock: HEADSET (2 wanted, 1 left), CHAIR (4 wanted, 3 left)");
        assertThat(t.available("MUG")).isEqualTo(30);
        assertThat(t.payments.holdsPlaced()).isZero();
        assertThat(t.shop.checkout.saga(request.checkoutId()).state()).isEqualTo(SagaState.FAILED);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A price that rose since the shopper looked stops the checkout, a price that fell is honoured, and placed orders keep theirs")
    void pricesAreCheckedAgain() {
        // Given
        OrderView before = t.placeOrder("cy", BOSTON, t.line("LAMP", 1));
        CartLine lampSeen = t.line("LAMP", 1);
        CartLine mugSeen = t.line("MUG", 1);
        t.shop.catalog.changePrice("LAMP", Money.of("27.99"));
        t.shop.catalog.changePrice("MUG", Money.of("8.99"));

        // When
        Throwable rose = catchThrowable(() -> t.shop.checkout.checkout(t.request("ann", BOSTON, lampSeen, mugSeen)));
        CheckoutResult fell = t.buy("bob", BOSTON, t.line("LAMP", 1), mugSeen);

        // Then
        assertThat(rose).isInstanceOf(PriceChangedException.class)
                .hasMessage("Prices went up since you looked: LAMP 24.99 -> 27.99; please review your cart");
        assertThat(t.order(fell).line("MUG").unitPrice()).isEqualTo(Money.of("8.99"));
        assertThat(fell.total()).isEqualTo(Money.of("36.98"));
        assertThat(t.shop.orders.order(before.id()).line("LAMP").unitPrice()).isEqualTo(Money.of("24.99"));
        assertThat(t.available("LAMP")).isEqualTo(8);
    }

    @Test
    @DisplayName("Retrying a checkout, even eight times at once, returns the same order and authorizes the card once")
    void aRetryReturnsTheSameOrder() throws Exception {
        // Given
        CheckoutRequest request = t.request("ann", BOSTON, t.line("LAMP", 1));

        // When
        List<Object> outcomes = TestShop.race(8, i -> t.shop.checkout.checkout(request));
        CheckoutResult later = t.shop.checkout.checkout(request);

        // Then
        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome).isEqualTo(later));
        assertThat(t.payments.holdsPlaced()).isEqualTo(1);
        assertThat(t.available("LAMP")).isEqualTo(9);
    }

    @Test
    @DisplayName("A checkout key cannot be reused for a different cart")
    void aKeyCannotBeReused() {
        // Given
        t.shop.checkout.checkout(new CheckoutRequest("k-same", "ann", List.of(t.line("LAMP", 1)), BOSTON));

        // When
        Throwable reused = catchThrowable(() -> t.shop.checkout.checkout(
                new CheckoutRequest("k-same", "ann", List.of(t.line("LAMP", 2)), BOSTON)));

        // Then
        assertThat(reused).isInstanceOf(CommerceException.class).hasMessage("Checkout k-same was already used for a different order");
        assertThat(t.available("LAMP")).isEqualTo(9);
    }

    @Test
    @DisplayName("Sixteen shoppers race for the last headset: exactly one gets it, and the rest are told it is gone")
    void oneShopperGetsTheLastUnit() throws Exception {
        // When
        List<Object> outcomes = TestShop.race(16, i -> t.buy("shopper" + i, DENVER, t.line("HEADSET", 1)));

        // Then
        assertThat(outcomes).filteredOn(CheckoutResult.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(OutOfStockException.class::isInstance).hasSize(15);
        assertThat(t.shop.inventory.stock("HEADSET", "WEST")).isEqualTo(new StockView("HEADSET", "WEST", 1, 1));
        assertThat(t.payments.holdsPlaced()).isEqualTo(1);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A declined card gives the stock back at once, charges nothing, and a retry gets the same answer")
    void aDeclinedCardReleasesTheStock() {
        // Given
        t.payments.declineNext(1);
        CheckoutRequest request = t.request("ann", BOSTON, t.line("CHAIR", 1));

        // When
        Throwable declined = catchThrowable(() -> t.shop.checkout.checkout(request));
        Throwable retried = catchThrowable(() -> t.shop.checkout.checkout(request));

        // Then
        assertThat(declined).isInstanceOf(PaymentDeclinedException.class)
                .hasMessage("The card was declined (insufficient funds); nothing was charged and the items were released");
        assertThat(retried).isSameAs(declined);
        assertThat(t.payments.authorizeCalls()).as("a clear no is not asked again").isEqualTo(1);
        assertThat(t.available("CHAIR")).isEqualTo(3);
        assertThat(t.shop.checkout.saga(request.checkoutId()).state()).isEqualTo(SagaState.FAILED);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A payment in doubt is pending: recovery waits a minute, takes the stock back if the hold ran out, asks again with the same key, and places the order")
    void aPaymentInDoubtIsAskedAgainWithTheSameKey() {
        // Given
        t.payments.timeOutNext(1, true);
        CheckoutRequest request = t.request("ann", BOSTON, t.line("CHAIR", 1));
        CheckoutResult pending = t.shop.checkout.checkout(request);
        t.tick();
        SagaState tooSoon = t.shop.checkout.saga(request.checkoutId()).state();
        t.clock.advance(Duration.ofMinutes(16));

        // When
        t.tick();

        // Then
        SagaView saga = t.shop.checkout.saga(request.checkoutId());
        assertThat(pending.status()).isEqualTo(CheckoutStatus.PENDING);
        assertThat(tooSoon).isEqualTo(SagaState.AUTHORIZING);
        assertThat(saga.state()).isEqualTo(SagaState.CONFIRMED);
        assertThat(saga.authorizationAttempts()).isEqualTo(2);
        assertThat(t.payments.holdsPlaced()).isEqualTo(1);
        assertThat(t.notifier.messages("ann")).containsExactly("Order " + saga.orderId() + " is placed: 1 item, 149.00, in 1 parcel");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("When the card provider never answers, checkout gives up, frees the stock at once, and voids the hold once the provider is back")
    void aSilentProviderIsGivenUp() {
        // Given
        t.payments.timeOutNext(100, false);
        CheckoutRequest request = t.request("ann", BOSTON, t.line("CHAIR", 1));
        t.shop.checkout.checkout(request);
        for (int i = 0; i < 3; i++) {
            t.clock.advance(Duration.ofMinutes(2));
            t.tick();
        }
        int chairsWhileDown = t.available("CHAIR");
        SagaState stateWhileDown = t.shop.checkout.saga(request.checkoutId()).state();
        t.payments.timeOutNext(0, false);
        t.clock.advance(Duration.ofMinutes(2));

        // When
        t.tick();

        // Then
        assertThat(chairsWhileDown).isEqualTo(3);
        assertThat(stateWhileDown).isEqualTo(SagaState.COMPENSATING);
        assertThat(t.shop.checkout.saga(request.checkoutId()).state()).isEqualTo(SagaState.FAILED);
        assertThat(t.payments.holdsPlaced()).isEqualTo(1);
        assertThat(t.payments.openHolds()).isEqualTo(Money.ZERO);
        assertThat(t.notifier.messages("ann")).containsExactly("Your checkout " + request.checkoutId()
                + " did not go through: We could not confirm your payment, so checkout " + request.checkoutId()
                + " was cancelled; any hold on your card will be released");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("If the stock sells out while a payment is in doubt, that checkout fails and its card hold is voided")
    void stockThatSoldOutWhilePayingFailsTheCheckout() {
        // Given
        t.payments.timeOutNext(1, true);
        CheckoutRequest slow = t.request("ann", DENVER, t.line("HEADSET", 1));
        t.shop.checkout.checkout(slow);
        t.clock.advance(Duration.ofMinutes(16));
        t.shop.inventory.expireReservations();
        CheckoutResult fast = t.buy("bob", DENVER, t.line("HEADSET", 1));

        // When
        t.tick();

        // Then
        SagaView saga = t.shop.checkout.saga(slow.checkoutId());
        assertThat(fast.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(saga.state()).isEqualTo(SagaState.FAILED);
        assertThat(saga.failure()).startsWith("Sold out while your payment was being confirmed");
        assertThat(t.payments.openHoldIds()).containsExactly(t.order(fast).authorizationId());
        assertThat(t.notifier.messages("ann")).singleElement().asString().contains("did not go through: Sold out");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A crash right after the stock is held is undone by recovery: the stock comes back and the shopper is told")
    void aCrashAfterReservingIsUndone() {
        // Given
        TestShop crashy = new TestShop(builder -> builder.sagaHooks(TestShop.crashOnce(SagaState.RESERVED)));
        CheckoutRequest request = crashy.request("ann", BOSTON, crashy.line("CHAIR", 1));
        Throwable crash = catchThrowable(() -> crashy.shop.checkout.checkout(request));
        int heldAfterCrash = 3 - crashy.available("CHAIR");
        crashy.clock.advance(Duration.ofMinutes(2));

        // When
        crashy.tick();

        // Then
        String reason = "Checkout " + request.checkoutId() + " did not finish; nothing was charged";
        assertThat(crash).hasMessage("The server crashed");
        assertThat(heldAfterCrash).isEqualTo(1);
        assertThat(crashy.available("CHAIR")).isEqualTo(3);
        assertThat(crashy.shop.checkout.saga(request.checkoutId()).state()).isEqualTo(SagaState.FAILED);
        assertThat(crashy.payments.holdsPlaced()).isZero();
        assertThat(crashy.notifier.messages("ann")).containsExactly("Your checkout " + request.checkoutId() + " did not go through: " + reason);
        assertThat(catchThrowable(() -> crashy.shop.checkout.checkout(request))).hasMessage(reason);
    }

    @Test
    @DisplayName("A crash right after the card is authorized is finished by recovery: one order, one authorization")
    void aCrashAfterAuthorizingIsFinished() {
        // Given
        TestShop crashy = new TestShop(builder -> builder.sagaHooks(TestShop.crashOnce(SagaState.AUTHORIZED)));
        CheckoutRequest request = crashy.request("ann", BOSTON, crashy.line("LAMP", 2));
        Throwable crash = catchThrowable(() -> crashy.shop.checkout.checkout(request));
        crashy.clock.advance(Duration.ofMinutes(2));

        // When
        crashy.tick();
        CheckoutResult retried = crashy.shop.checkout.checkout(request);

        // Then
        assertThat(crash).hasMessage("The server crashed");
        assertThat(retried.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(crashy.shop.orders.order(retried.orderId()).total()).isEqualTo(Money.of("49.98"));
        assertThat(crashy.payments.holdsPlaced()).isEqualTo(1);
        assertThat(crashy.notifier.messages("ann")).containsExactly("Order " + retried.orderId() + " is placed: 2 items, 49.98, in 1 parcel");
        assertThat(crashy.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Retrying a checkout that crashed before asking the card provider carries on from where it stopped")
    void aRetryResumesACrashedCheckout() {
        // Given
        TestShop crashy = new TestShop(builder -> builder.sagaHooks(TestShop.crashOnce(SagaState.AUTHORIZING)));
        CheckoutRequest request = crashy.request("ann", BOSTON, crashy.line("MUG", 4));
        Throwable crash = catchThrowable(() -> crashy.shop.checkout.checkout(request));

        // When
        CheckoutResult retried = crashy.shop.checkout.checkout(request);

        // Then
        assertThat(crash).hasMessage("The server crashed");
        assertThat(retried.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(crashy.shop.checkout.saga(request.checkoutId()).history()).hasSize(4);
        assertThat(crashy.payments.holdsPlaced()).isEqualTo(1);
        assertThat(crashy.available("MUG")).isEqualTo(26);
    }

    @Test
    @DisplayName("Checkout refuses an empty cart, odd quantities, a product twice, an unknown product, and a missing key")
    void requestsAreValidated() {
        // When
        Throwable empty = catchThrowable(() -> t.shop.checkout.checkout(t.request("ann", BOSTON)));
        Throwable zero = catchThrowable(() -> t.buy("ann", BOSTON, t.line("MUG", 0)));
        Throwable tooMany = catchThrowable(() -> t.buy("ann", BOSTON, t.line("MUG", 11)));
        Throwable twice = catchThrowable(() -> t.buy("ann", BOSTON, t.line("MUG", 1), t.line("MUG", 2)));
        Throwable unknown = catchThrowable(() -> t.buy("ann", BOSTON, new CartLine("KITE", 1, Money.of("5.00"))));
        Throwable noKey = catchThrowable(() -> t.shop.checkout.checkout(new CheckoutRequest(" ", "ann", List.of(t.line("MUG", 1)), BOSTON)));

        // Then
        assertThat(empty).hasMessage("The cart is empty");
        assertThat(zero).hasMessage("Between 1 and 10 of MUG per order, not 0");
        assertThat(tooMany).hasMessage("Between 1 and 10 of MUG per order, not 11");
        assertThat(twice).hasMessage("MUG appears twice; change its quantity instead");
        assertThat(unknown).hasMessage("There is no product KITE");
        assertThat(noKey).hasMessage("A checkout needs a key, so that a retry is never a second order");
        assertThat(t.available("MUG")).isEqualTo(30);
    }
}
