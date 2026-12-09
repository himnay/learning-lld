package com.lld.ecommerce;

import com.lld.ecommerce.events.DomainEvent.ShipmentShipped;
import com.lld.ecommerce.events.OutboxEvent;
import com.lld.ecommerce.inventory.NearestFirst;
import com.lld.ecommerce.inventory.StockView;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.LineView;
import com.lld.ecommerce.order.OrderStatus;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ReturnStatus;
import com.lld.ecommerce.order.ReturnView;
import com.lld.ecommerce.order.ShipmentStatus;
import com.lld.ecommerce.order.ShipmentView;
import com.lld.ecommerce.support.TestShop;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static com.lld.ecommerce.support.TestShop.AUSTIN;
import static com.lld.ecommerce.support.TestShop.BOSTON;
import static com.lld.ecommerce.support.TestShop.DENVER;
import static com.lld.ecommerce.support.TestShop.SEATTLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

class FulfilmentTest {

    private final TestShop t = new TestShop();

    @Test
    @DisplayName("Shipping a parcel charges its amount with the shipping fee, then releases the rest of the hold")
    void shippingChargesTheParcel() {
        // Given
        OrderView order = t.placeOrder("ann", SEATTLE, t.line("LAMP", 1), t.line("CABLE", 1));
        String parcel = order.shipments().getFirst().id();

        // When
        t.ship(parcel);
        t.publish();

        // Then
        OrderView shipped = t.shop.orders.order(order.id());
        assertThat(shipped.status()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(shipped.captured()).isEqualTo(Money.of("38.47"));
        assertThat(t.payments.log()).containsExactly("authorize AUTH-1 38.47", "capture AUTH-1 38.47", "void AUTH-1");
        assertThat(t.shop.inventory.stock("LAMP", "EAST")).isEqualTo(new StockView("LAMP", "EAST", 4, 0));
        assertThat(t.notifier.messages("ann")).containsExactly(
                "Order " + order.id() + " is placed: 2 items, 38.47, in 1 parcel",
                "Parcel " + parcel + " has shipped from Newark (tracking TRK-" + parcel + ")",
                "You were charged 38.47 for parcel " + parcel);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A split order is charged parcel by parcel as each ships, and its status follows the parcels")
    void aSplitOrderIsChargedPerParcel() {
        // Given
        OrderView order = t.placeOrder("ann", AUSTIN, t.line("CHAIR", 3));
        String central = order.shipmentFrom("CENTRAL").id();
        String east = order.shipmentFrom("EAST").id();

        // When
        t.ship(central);
        t.publish();
        OrderView halfway = t.shop.orders.order(order.id());
        Money heldHalfway = t.payments.held(order.authorizationId());
        t.ship(east);
        t.shop.orders.deliver(central);
        t.shop.orders.deliver(east);
        t.publish();

        // Then
        OrderView done = t.shop.orders.order(order.id());
        assertThat(halfway.status()).isEqualTo(OrderStatus.PARTIALLY_SHIPPED);
        assertThat(halfway.captured()).isEqualTo(Money.of("298.00"));
        assertThat(heldHalfway).isEqualTo(Money.of("149.00"));
        assertThat(done.status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(done.captured()).isEqualTo(Money.of("447.00"));
        assertThat(done.line("CHAIR")).extracting(LineView::shipped, LineView::delivered).containsExactly(3, 3);
        assertThat(t.payments.openHolds()).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("The shipping fee is charged once, with the first parcel to ship")
    void theShippingFeeIsChargedOnce() {
        // Given
        TestShop nearest = new TestShop(builder -> builder.strategy(new NearestFirst()));
        OrderView order = nearest.placeOrder("ann", SEATTLE, nearest.line("LAMP", 1), nearest.line("CABLE", 1));

        // When
        nearest.ship(order.shipmentFrom("EAST").id());
        nearest.ship(order.shipmentFrom("WEST").id());
        nearest.publish();

        // Then
        OrderView after = nearest.shop.orders.order(order.id());
        assertThat(after.shipmentFrom("EAST").amount()).isEqualTo(Money.of("13.48"));
        assertThat(after.shipmentFrom("WEST").amount()).isEqualTo(Money.of("24.99"));
        assertThat(after.captured()).isEqualTo(Money.of("38.47"));
        assertThat(nearest.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Cancelling an order before packing gives its stock back, voids the card hold, and charges nothing")
    void cancellingBeforePackingReleasesEverything() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("LAMP", 2), t.line("MUG", 1));

        // When
        OrderView cancelled = t.shop.orders.cancelAll(order.id());
        t.publish();

        // Then
        assertThat(cancelled.status()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(t.available("LAMP")).isEqualTo(10);
        assertThat(t.payments.voided(order.authorizationId())).isTrue();
        assertThat(t.payments.captured()).isEqualTo(Money.ZERO);
        assertThat(t.shop.ledger.unitsSold("LAMP")).isZero();
        assertThat(t.notifier.messages("ann")).last()
                .isEqualTo("Order " + order.id() + " is cancelled; the hold on your card will be released");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Cancelling part of a split order takes the units from the last parcel first, and only the rest is charged")
    void partOfAnOrderCanBeCancelled() {
        // Given
        OrderView order = t.placeOrder("ann", AUSTIN, t.line("CHAIR", 3));

        // When
        OrderView changed = t.shop.orders.cancel(order.id(), "CHAIR", 1);
        t.ship(changed.shipmentFrom("CENTRAL").id());
        t.publish();

        // Then
        OrderView after = t.shop.orders.order(order.id());
        assertThat(changed.shipmentFrom("EAST").status()).isEqualTo(ShipmentStatus.CANCELLED);
        assertThat(t.shop.inventory.stock("CHAIR", "EAST").available()).isEqualTo(1);
        assertThat(after.status()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(after.captured()).isEqualTo(Money.of("298.00"));
        assertThat(t.payments.openHolds()).isEqualTo(Money.ZERO);
        assertThat(t.shop.ledger.unitsSold("CHAIR")).isEqualTo(2);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Items the warehouse has started packing can no longer be cancelled, only returned after delivery")
    void packedItemsCannotBeCancelled() {
        // Given
        OrderView order = t.placeOrder("ann", AUSTIN, t.line("CHAIR", 3));
        t.shop.orders.startPicking(order.shipmentFrom("CENTRAL").id());

        // When
        Throwable three = catchThrowable(() -> t.shop.orders.cancel(order.id(), "CHAIR", 3));
        OrderView rest = t.shop.orders.cancelAll(order.id());
        Throwable again = catchThrowable(() -> t.shop.orders.cancelAll(order.id()));

        // Then
        assertThat(three).hasMessage("Only 1 CHAIR in order " + order.id()
                + " can still be cancelled; the rest is being packed or has shipped");
        assertThat(rest.line("CHAIR").cancelled()).isEqualTo(1);
        assertThat(rest.shipmentFrom("CENTRAL").status()).isEqualTo(ShipmentStatus.PICKING);
        assertThat(again).hasMessage("Nothing in order " + order.id() + " can be cancelled any more: it is being packed or has shipped");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("When a cancellation and the start of packing race, exactly one of them wins, every time")
    void cancellationAndPackingRaceCleanly() throws Exception {
        // Given
        List<OrderView> orders = IntStream.range(0, 25).mapToObj(i -> t.placeOrder("c" + i, BOSTON, t.line("MUG", 1))).toList();

        // When
        List<List<Object>> outcomes = new ArrayList<>();
        for (OrderView order : orders) {
            String parcel = order.shipments().getFirst().id();
            outcomes.add(TestShop.race(2, i -> i == 0 ? t.shop.orders.startPicking(parcel) : t.shop.orders.cancelAll(order.id())));
        }

        // Then
        long cancelled = orders.stream().filter(o -> t.shop.orders.order(o.id()).status() == OrderStatus.CANCELLED).count();
        assertThat(outcomes).allSatisfy(pair -> assertThat(pair).filteredOn(CommerceException.class::isInstance).hasSize(1));
        assertThat(t.available("MUG")).isEqualTo(30 - 25 + (int) cancelled);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A delivered item can be returned within thirty days: it goes back on the shelf and the money comes back")
    void aReturnRestocksAndRefunds() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("LAMP", 2));
        t.deliverAll(order.id());
        t.clock.advance(Duration.ofDays(29));

        // When
        ReturnView opened = t.shop.orders.requestReturn(order.id(), "LAMP", 1, "too bright");
        ReturnView received = t.shop.orders.receiveReturn(opened.id(), true);
        t.publish();

        // Then
        OrderView after = t.shop.orders.order(order.id());
        assertThat(received.status()).isEqualTo(ReturnStatus.RECEIVED);
        assertThat(after.returns().getFirst().status()).isEqualTo(ReturnStatus.REFUNDED);
        assertThat(after.refunded()).isEqualTo(Money.of("24.99"));
        assertThat(t.payments.refunded()).isEqualTo(Money.of("24.99"));
        assertThat(t.shop.inventory.stock("LAMP", "EAST")).isEqualTo(new StockView("LAMP", "EAST", 4, 0));
        assertThat(t.shop.ledger.unitsSold("LAMP")).isEqualTo(1);
        assertThat(t.notifier.messages("ann")).contains("Refunded 24.99 for return " + opened.id());
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Returns are refused before delivery, beyond what was delivered, and after the thirty-day window")
    void returnsAreLimited() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("LAMP", 2));

        // When
        Throwable early = catchThrowable(() -> t.shop.orders.requestReturn(order.id(), "LAMP", 1, "changed my mind"));
        t.deliverAll(order.id());
        Throwable three = catchThrowable(() -> t.shop.orders.requestReturn(order.id(), "LAMP", 3, "changed my mind"));
        t.shop.orders.requestReturn(order.id(), "LAMP", 1, "changed my mind");
        Throwable twoMore = catchThrowable(() -> t.shop.orders.requestReturn(order.id(), "LAMP", 2, "changed my mind"));
        t.clock.advance(Duration.ofDays(30));
        Throwable late = catchThrowable(() -> t.shop.orders.requestReturn(order.id(), "LAMP", 1, "changed my mind"));

        // Then
        assertThat(early).hasMessage("Only delivered items can be returned, and no LAMP has been delivered yet");
        assertThat(three).hasMessage("Only 2 LAMP can still be returned");
        assertThat(twoMore).hasMessage("Only 1 LAMP can still be returned");
        assertThat(late).hasMessage("The 30-day return window for LAMP has closed");
    }

    @Test
    @DisplayName("A damaged return is refunded but not put back on the shelf, and scanning it twice changes nothing")
    void aDamagedReturnIsRefundedNotRestocked() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("LAMP", 2));
        t.deliverAll(order.id());
        ReturnView opened = t.shop.orders.requestReturn(order.id(), "LAMP", 1, "arrived broken");

        // When
        t.shop.orders.receiveReturn(opened.id(), false);
        t.shop.orders.receiveReturn(opened.id(), false);
        t.publish();

        // Then
        assertThat(t.shop.inventory.stock("LAMP", "EAST").onHand()).isEqualTo(3);
        assertThat(t.payments.refunded()).isEqualTo(Money.of("24.99"));
        assertThat(t.shop.orders.order(order.id()).line("LAMP").returned()).isEqualTo(1);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("If the card hold expired before the parcel shipped, the charge fails, the amount is owed, and the customer is asked for a new card")
    void aFailedChargeIsRecorded() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("CHAIR", 1));
        String parcel = order.shipments().getFirst().id();
        t.payments.expire(order.authorizationId());

        // When
        t.ship(parcel);
        t.publish();

        // Then
        OrderView after = t.shop.orders.order(order.id());
        assertThat(after.unpaid()).isEqualTo(Money.of("149.00"));
        assertThat(after.captured()).isEqualTo(Money.ZERO);
        assertThat(after.shipments().getFirst().captureFailed()).isTrue();
        assertThat(t.notifier.messages("ann")).last().asString()
                .isEqualTo("We could not charge 149.00 for parcel " + parcel + " (the authorization expired); please update your card");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Returning items whose charge failed refunds nothing: their price is taken off what the customer owes instead, newest parcel first")
    void aReturnOfAnUnpaidParcelIsForgiven() {
        // Given
        OrderView order = t.placeOrder("ann", AUSTIN, t.line("CHAIR", 3));
        String central = order.shipmentFrom("CENTRAL").id();
        String east = order.shipmentFrom("EAST").id();
        t.ship(central);
        t.publish();
        t.payments.expire(order.authorizationId());
        t.ship(east);
        t.shop.orders.deliver(central);
        t.clock.advance(Duration.ofDays(1));
        t.shop.orders.deliver(east);
        t.publish();
        Money owedBefore = t.shop.orders.order(order.id()).unpaid();

        // When
        ReturnView fromEast = t.shop.orders.requestReturn(order.id(), "CHAIR", 1, "wrong colour");
        t.shop.orders.receiveReturn(fromEast.id(), true);
        ReturnView fromCentral = t.shop.orders.requestReturn(order.id(), "CHAIR", 1, "wrong colour");
        t.shop.orders.receiveReturn(fromCentral.id(), true);
        t.publish();

        // Then
        OrderView after = t.shop.orders.order(order.id());
        assertThat(owedBefore).isEqualTo(Money.of("149.00"));
        assertThat(after.unpaid()).isEqualTo(Money.ZERO);
        assertThat(after.refunded()).isEqualTo(Money.of("149.00"));
        assertThat(t.payments.refunded()).isEqualTo(Money.of("149.00"));
        assertThat(after.returns()).extracting(ReturnView::status).containsOnly(ReturnStatus.REFUNDED);
        assertThat(t.notifier.messages("ann")).contains(
                "Return " + fromEast.id() + " is settled: 149.00 is taken off what you owe",
                "Refunded 149.00 for return " + fromCentral.id());
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("When the picker cannot find an item, it is written off and sent from another warehouse, and the customer is told")
    void aMissingItemIsSentFromElsewhere() {
        // Given
        OrderView order = t.placeOrder("ann", BOSTON, t.line("LAMP", 2), t.line("MUG", 1));
        String parcel = order.shipments().getFirst().id();
        t.shop.orders.startPicking(parcel);

        // When
        OrderView after = t.shop.orders.reportMissing(parcel, "LAMP", 1);
        t.shop.orders.ship(parcel, "TRK-1");
        String extra = after.shipmentFrom("WEST").id();
        t.ship(extra);
        t.publish();

        // Then
        OrderView done = t.shop.orders.order(order.id());
        assertThat(after.shipments()).extracting(ShipmentView::warehouseId, ShipmentView::items).containsExactly(
                tuple("EAST", Map.of("LAMP", 1, "MUG", 1)), tuple("WEST", Map.of("LAMP", 1)));
        assertThat(t.shop.inventory.stock("LAMP", "EAST")).isEqualTo(new StockView("LAMP", "EAST", 3, 0));
        assertThat(t.shop.inventory.stock("LAMP", "WEST")).isEqualTo(new StockView("LAMP", "WEST", 4, 0));
        assertThat(done.captured()).isEqualTo(Money.of("59.97"));
        assertThat(t.notifier.messages("ann")).contains("1 x LAMP could not be found in Newark; it now comes in parcel " + extra);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("An item that cannot be found anywhere is cancelled by the shop: it is not charged, and the shipping promised free stays free")
    void aMissingItemThatIsNowhereIsCancelled() {
        // Given
        OrderView order = t.placeOrder("ann", DENVER, t.line("HEADSET", 1), t.line("MUG", 2));
        String parcel = order.shipmentFrom("WEST").id();
        t.shop.orders.startPicking(parcel);

        // When
        OrderView after = t.shop.orders.reportMissing(parcel, "HEADSET", 1);
        Throwable tooMany = catchThrowable(() -> t.shop.orders.reportMissing(parcel, "MUG", 3));
        t.shop.orders.ship(parcel, "TRK-1");
        t.publish();

        // Then
        assertThat(after.line("HEADSET").cancelled()).isEqualTo(1);
        assertThat(tooMany).hasMessage("Parcel " + parcel + " has 2 MUG, so 3 cannot be missing");
        assertThat(t.shop.inventory.stock("HEADSET", "WEST")).isEqualTo(new StockView("HEADSET", "WEST", 0, 0));
        assertThat(t.shop.orders.order(order.id())).extracting(OrderView::captured, OrderView::shippingFee)
                .containsExactly(Money.of("19.98"), Money.ZERO);
        assertThat(t.payments.openHolds()).isEqualTo(Money.ZERO);
        assertThat(t.shop.ledger.unitsSold("HEADSET")).isZero();
        assertThat(t.notifier.messages("ann")).contains("Sorry: we could not find 1 x HEADSET for order " + order.id()
                + ", so it was cancelled and you will not be charged for it");
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("While the message bus is down, events wait in the outbox; afterwards they all go out, each order's in sequence")
    void aBusOutageDelaysButLosesNothing() {
        // Given
        t.bus.failNext(1000);
        OrderView order = t.placeOrder("ann", SEATTLE, t.line("LAMP", 1), t.line("CABLE", 1));
        t.ship(order.shipments().getFirst().id());
        int publishedWhileDown = t.shop.relay.publishPending();
        int waiting = t.shop.outbox.pending().size();
        t.bus.heal();

        // When
        t.publish();

        // Then
        assertThat(publishedWhileDown).isZero();
        assertThat(waiting).isEqualTo(3);
        assertThat(t.payments.log()).containsExactly("authorize AUTH-1 38.47", "capture AUTH-1 38.47", "void AUTH-1");
        assertThat(t.shop.outbox.published()).extracting(OutboxEvent::version).containsExactly(1L, 2L, 3L, 4L);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A relay that crashes after publishing sends the event again, and every consumer handles it once: one charge, one email, one count")
    void aRepublishedEventIsHandledOnce() {
        // Given
        AtomicBoolean crashed = new AtomicBoolean();
        TestShop crashy = new TestShop(builder -> builder.afterPublish(event -> {
            if (event.payload() instanceof ShipmentShipped && crashed.compareAndSet(false, true)) {
                throw new IllegalStateException("The relay crashed");
            }
        }));
        OrderView order = crashy.placeOrder("ann", BOSTON, crashy.line("LAMP", 2));
        crashy.ship(order.shipments().getFirst().id());
        Throwable crash = catchThrowable(crashy.shop.relay::publishPending);

        // When
        crashy.publish();

        // Then
        assertThat(crash).hasMessage("The relay crashed");
        assertThat(crashy.payments.log()).filteredOn(entry -> entry.startsWith("capture")).hasSize(1);
        assertThat(crashy.shop.duplicatesIgnored()).isEqualTo(3);
        assertThat(crashy.notifier.messages("ann")).filteredOn(message -> message.contains("has shipped")).hasSize(1);
        assertThat(crashy.shop.ledger.unitsSold("LAMP")).isEqualTo(2);
        assertThat(crashy.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("The sales ledger counts net units: placed, less cancelled, less returned")
    void theLedgerCountsNetUnits() {
        // Given
        OrderView first = t.placeOrder("ann", BOSTON, t.line("MUG", 3));
        OrderView second = t.placeOrder("bob", BOSTON, t.line("MUG", 2));
        t.shop.orders.cancel(second.id(), "MUG", 2);
        t.deliverAll(first.id());
        ReturnView opened = t.shop.orders.requestReturn(first.id(), "MUG", 1, "chipped");
        t.shop.orders.receiveReturn(opened.id(), false);

        // When
        t.publish();

        // Then
        assertThat(t.shop.ledger.unitsSold("MUG")).isEqualTo(2);
        assertThat(t.shop.check()).isEmpty();
    }
}
