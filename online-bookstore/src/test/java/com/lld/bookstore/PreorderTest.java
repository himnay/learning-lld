package com.lld.bookstore;

import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.order.LineStatus;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.order.OrderLine;
import com.lld.bookstore.order.StockLevel;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.lld.bookstore.order.LineStatus.BACKORDERED;
import static com.lld.bookstore.order.LineStatus.CANCELLED;
import static com.lld.bookstore.order.LineStatus.DELIVERED;
import static com.lld.bookstore.order.LineStatus.PREORDERED;
import static com.lld.bookstore.order.LineStatus.READY_TO_SHIP;
import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static com.lld.bookstore.support.TestStore.WINTER_EB;
import static com.lld.bookstore.support.TestStore.WINTER_HC;
import static com.lld.bookstore.support.TestStore.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PreorderTest {

    private final TestStore t = new TestStore();

    @Test
    @DisplayName("A preorder is not charged at checkout; on release day it is charged and delivered, the e-book to the library")
    void preordersAreChargedOnRelease() {
        // Given
        t.store.orders.receiveStock(WINTER_HC, 5);
        Order order = t.buy("ann", WINTER_HC, WINTER_EB);
        List<LineStatus> before = order.lines().stream().map(OrderLine::status).toList();
        int attemptsBefore = t.payments.attempts();

        // When
        int processed = t.release();

        // Then
        assertThat(before).containsOnly(PREORDERED);
        assertThat(attemptsBefore).isZero();
        assertThat(order.checkoutCharged()).isEqualTo(Money.ZERO);
        assertThat(t.notifier.messages("ann").getFirst())
                .isEqualTo("Order " + order.id() + " is placed: nothing charged yet; 2 preorders charged on release");
        assertThat(processed).isEqualTo(2);
        assertThat(order.lines()).extracting(OrderLine::status).containsExactly(READY_TO_SHIP, DELIVERED);
        assertThat(t.payments.charged("ann")).isEqualTo(money("41.63"));
        assertThat(t.store.library.owns("ann", WINTER_EB)).isTrue();
        assertThat(t.store.orders.stock(WINTER_HC)).isEqualTo(new StockLevel(5, 1, 4, 0, true));
        assertThat(t.notifier.last("ann")).isEqualTo("Winter of Gears (e-book) is out today: charged 13.64 and it is now in your library");
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("A preorder pays the lowest price the edition had between the order and release day")
    void thePriceIsTheLowestSinceTheOrder() {
        // Given
        Order ann = t.buy("ann", WINTER_EB);
        t.advance(Duration.ofDays(1));
        t.store.catalog.changePrice(WINTER_EB, money("9.99"));
        t.advance(Duration.ofDays(1));
        t.store.catalog.changePrice(WINTER_EB, money("14.99"));
        Order bob = t.buy("bob", WINTER_EB);

        // When
        t.release();

        // Then
        assertThat(ann.line(WINTER_EB).unitPrice()).isEqualTo(money("9.99"));
        assertThat(t.payments.charged("ann")).isEqualTo(money("10.49"));
        assertThat(t.notifier.last("ann"))
                .isEqualTo("Winter of Gears (e-book) is out today: charged 10.49 (the lowest price since you ordered) and it is now in your library");
        assertThat(bob.line(WINTER_EB).unitPrice()).isEqualTo(money("14.99"));
        assertThat(t.payments.charged("bob")).isEqualTo(money("15.74"));
    }

    @Test
    @DisplayName("When release-day stock runs short the earliest preorders get it; the rest are charged and wait for the next delivery")
    void limitedStockGoesToTheEarliestPreorders() {
        // Given
        t.store.orders.receiveStock(WINTER_HC, 2);
        Order a = t.buy("a", WINTER_HC);
        t.advance(Duration.ofMinutes(1));
        Order b = t.buy("b", WINTER_HC);
        t.advance(Duration.ofMinutes(1));
        Order c = t.buy("c", WINTER_HC);

        // When
        t.release();

        // Then
        assertThat(List.of(a, b, c)).extracting(o -> o.line(WINTER_HC).status()).containsExactly(READY_TO_SHIP, READY_TO_SHIP, BACKORDERED);
        assertThat(t.payments.charged("c")).isEqualTo(money("27.99"));
        assertThat(t.notifier.last("c"))
                .isEqualTo("Winter of Gears (hardcover) is out today: charged 27.99: copies are on their way to us and it ships as soon as they arrive");
        t.store.orders.receiveStock(WINTER_HC, 1);
        assertThat(c.line(WINTER_HC).status()).isEqualTo(READY_TO_SHIP);
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("An order placed on release day before the release job has run is still a preorder, and queues behind the earlier ones")
    void anOrderBeforeTheReleaseJobQueuesBehindPreorders() {
        // Given
        t.store.orders.receiveStock(WINTER_HC, 1);
        Order early = t.buy("early", WINTER_HC);
        t.reachReleaseDay();
        Order dawn = t.buy("dawn", WINTER_HC);
        LineStatus dawnBefore = dawn.line(WINTER_HC).status();

        // When
        t.store.orders.releaseDue();

        // Then
        assertThat(dawnBefore).isEqualTo(PREORDERED);
        assertThat(early.line(WINTER_HC).status()).isEqualTo(READY_TO_SHIP);
        assertThat(dawn.line(WINTER_HC).status()).isEqualTo(BACKORDERED);
        Order later = t.buy("later", true, CartItem.of(WINTER_HC));
        assertThat(t.store.orders.queuePosition(later.id(), WINTER_HC)).isEqualTo(2);
        assertThat(t.store.orders.stock(WINTER_HC).onSale()).isTrue();
    }

    @Test
    @DisplayName("A preorder whose card is declined on release day is cancelled, and its copy goes to the next preorder")
    void aDeclinedPreorderPassesItsCopyOn() {
        // Given
        t.store.orders.receiveStock(WINTER_HC, 1);
        Order a = t.buy("a", WINTER_HC);
        Order b = t.buy("b", WINTER_HC);
        t.payments.decline("a", "card expired");

        // When
        t.release();

        // Then
        assertThat(a.line(WINTER_HC).status()).isEqualTo(CANCELLED);
        assertThat(a.line(WINTER_HC).cancelReason()).isEqualTo("card declined");
        assertThat(t.notifier.last("a"))
                .isEqualTo("We could not charge your card for your preorder of Winter of Gears (hardcover) (card expired), so it was cancelled");
        assertThat(b.line(WINTER_HC).status()).isEqualTo(READY_TO_SHIP);
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("If the card processor fails during the release job, the preorder keeps its place and its price, the edition stays on preorder, and the next run charges the card exactly once")
    void aProcessorOutageDuringReleaseIsRetriedSafely() {
        // Given
        t.store.orders.receiveStock(WINTER_HC, 2);
        Order ann = t.buy("ann", WINTER_HC);
        Order bob = t.buy("bob", WINTER_HC);
        t.reachReleaseDay();
        t.payments.failNext(1, true);

        // When
        int firstRun = t.store.orders.releaseDue();
        LineStatus annAfterOutage = ann.line(WINTER_HC).status();
        boolean onSaleAfterOutage = t.store.orders.stock(WINTER_HC).onSale();
        Order cy = t.buy("cy", WINTER_HC);
        t.store.catalog.changePrice(WINTER_HC, money("19.99"));
        int secondRun = t.store.orders.releaseDue();

        // Then
        assertThat(firstRun).isZero();
        assertThat(annAfterOutage).isEqualTo(PREORDERED);
        assertThat(onSaleAfterOutage).isFalse();
        assertThat(cy.line(WINTER_HC).unitPrice()).isEqualTo(money("19.99"));
        assertThat(secondRun).isEqualTo(3);
        assertThat(List.of(ann, bob, cy)).extracting(o -> o.line(WINTER_HC).status())
                .containsExactly(READY_TO_SHIP, READY_TO_SHIP, BACKORDERED);
        assertThat(t.payments.charged("ann")).isEqualTo(money("27.99"));
        assertThat(ann.line(WINTER_HC).unitPrice()).isEqualTo(money("27.99"));
        assertThat(bob.line(WINTER_HC).unitPrice()).isEqualTo(money("19.99"));
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        t.store.search.refresh();
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("An edition withdrawn while a preorder is being charged on release day: that line is refunded, and the preorders behind it are cancelled without a charge")
    void aWithdrawalDuringTheReleaseChargeRefundsTheLine() {
        // Given
        Order ann = t.buy("ann", WINTER_HC);
        Order bob = t.buy("bob", WINTER_HC);
        t.reachReleaseDay();
        t.payments.duringNextCharge(() -> t.store.withdraw(WINTER_HC));

        // When
        int processed = t.store.orders.releaseDue();

        // Then
        assertThat(processed).isEqualTo(1);
        assertThat(ann.line(WINTER_HC).status()).isEqualTo(CANCELLED);
        assertThat(t.notifier.last("ann")).isEqualTo("Sorry: Winter of Gears (hardcover) is no longer sold, so it was cancelled from order "
                + ann.id() + ": refunded 27.99");
        assertThat(bob.line(WINTER_HC).status()).isEqualTo(CANCELLED);
        assertThat(t.payments.charged("bob")).isEqualTo(Money.ZERO);
        assertThat(t.payments.net()).isEqualTo(Money.ZERO).isEqualTo(t.store.orders.netTaken());
        t.store.search.refresh();
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("A preorder can be cancelled any time before release at no cost, and the e-book can then be preordered again")
    void preordersCanBeCancelledBeforeRelease() {
        // Given
        Order order = t.buy("ann", WINTER_EB, WINTER_HC);

        // When
        Money refund = t.store.orders.cancel(order.id(), WINTER_EB);

        // Then
        assertThat(refund).isEqualTo(Money.ZERO);
        assertThat(order.line(WINTER_EB).status()).isEqualTo(CANCELLED);
        assertThat(t.store.library.license("ann", WINTER_EB)).isEmpty();
        assertThat(t.payments.attempts()).isZero();
        Order again = t.buy("ann", WINTER_EB);
        assertThat(t.release()).isEqualTo(2);
        assertThat(again.line(WINTER_EB).status()).isEqualTo(DELIVERED);
        assertThat(order.line(WINTER_HC).status()).isEqualTo(BACKORDERED);
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("Withdrawing an edition cancels and refunds what still waits for it, while lines with copies set aside still ship")
    void aWithdrawnEditionCancelsWhatIsWaiting() {
        // Given
        Order x = t.buy("x", false, new CartItem(TIDE_PB, 3));
        Order ann = t.buy("ann", true, CartItem.of(TIDE_PB));
        Order bob = t.buy("bob", WINTER_EB);

        // When
        t.store.withdraw(TIDE_PB);
        t.store.withdraw(WINTER_EB);

        // Then
        assertThat(ann.line(TIDE_PB).status()).isEqualTo(CANCELLED);
        assertThat(t.notifier.last("ann")).isEqualTo("Sorry: The Glass Tide (paperback) is no longer sold, so it was cancelled from order "
                + ann.id() + ": refunded 12.98");
        assertThat(x.line(TIDE_PB).status()).isEqualTo(READY_TO_SHIP);
        assertThat(bob.line(WINTER_EB).status()).isEqualTo(CANCELLED);
        assertThat(t.store.library.license("bob", WINTER_EB)).isEmpty();
        assertThatThrownBy(() -> t.buy("cy", TIDE_PB)).hasMessage("The Glass Tide (paperback) is no longer sold");
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        t.store.search.refresh();
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("Cancelling a preorder whose charge got no answer gives the money back")
    void cancellingAfterALostAnswerGivesTheMoneyBack() {
        // Given
        Order order = t.buy("ann", WINTER_EB);
        t.reachReleaseDay();
        t.payments.failNext(1, true);
        t.store.orders.releaseDue();

        // When
        t.store.orders.cancel(order.id(), WINTER_EB);

        // Then
        assertThat(order.line(WINTER_EB).status()).isEqualTo(CANCELLED);
        assertThat(t.payments.net()).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("An edition withdrawn while its preorder is charged without an answer: the preorder is cancelled, not charged by the next run")
    void aWithdrawalDuringALostAnswerCancelsThePreorder() {
        // Given
        Order order = t.buy("ann", WINTER_EB);
        t.reachReleaseDay();
        t.payments.duringNextCharge(() -> t.store.withdraw(WINTER_EB));
        t.payments.failNext(1, true);

        // When
        t.store.orders.releaseDue();
        t.store.orders.releaseDue();

        // Then
        assertThat(order.line(WINTER_EB).status()).isEqualTo(CANCELLED);
        assertThat(t.payments.net()).isEqualTo(Money.ZERO);
        assertThat(t.store.orders.check()).isEmpty();
    }
}
