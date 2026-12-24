package com.lld.bookstore;

import com.lld.bookstore.digital.Library;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.order.OrderLine;
import com.lld.bookstore.order.OutOfStockException;
import com.lld.bookstore.order.PaymentDeclinedException;
import com.lld.bookstore.order.PaymentUnavailableException;
import com.lld.bookstore.order.StockLevel;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.lld.bookstore.order.LineStatus.BACKORDERED;
import static com.lld.bookstore.order.LineStatus.CANCELLED;
import static com.lld.bookstore.order.LineStatus.DELIVERED;
import static com.lld.bookstore.order.LineStatus.READY_TO_SHIP;
import static com.lld.bookstore.order.LineStatus.REFUNDED;
import static com.lld.bookstore.support.TestStore.BREAD_HC;
import static com.lld.bookstore.support.TestStore.CAFE_PB;
import static com.lld.bookstore.support.TestStore.DRAGONS_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_PB;
import static com.lld.bookstore.support.TestStore.STARS_EB;
import static com.lld.bookstore.support.TestStore.STARS_PB;
import static com.lld.bookstore.support.TestStore.TIDE_EB;
import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static com.lld.bookstore.support.TestStore.WINTER_EB;
import static com.lld.bookstore.support.TestStore.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

class OrderTest {

    private final TestStore t = new TestStore();

    @Test
    @DisplayName("A mixed order is charged once: the e-book is in the library at once and taxed, the paperback is set aside and ships")
    void aMixedOrderIsChargedOnce() {
        // Given
        CartItem paperback = CartItem.of(TIDE_PB);
        CartItem ebook = CartItem.of(ORCHARD_EB);

        // When
        Order order = t.buy("ann", false, paperback, ebook);

        // Then
        assertThat(order.checkoutCharged()).isEqualTo(money("23.47"));
        assertThat(order.shipping()).isEqualTo(money("3.99"));
        assertThat(order.lines()).extracting(OrderLine::describe, OrderLine::tax, OrderLine::status).containsExactly(
                tuple("The Glass Tide (paperback)", Money.ZERO, READY_TO_SHIP),
                tuple("The Clockwork Orchard (e-book)", money("0.50"), DELIVERED));
        assertThat(t.store.library.owns("ann", ORCHARD_EB)).isTrue();
        assertThat(t.store.orders.stock(TIDE_PB)).isEqualTo(new StockLevel(3, 1, 2, 0, true));
        assertThat(t.payments.charged("ann")).isEqualTo(money("23.47"));
        assertThat(t.notifier.last("ann")).isEqualTo("Order " + order.id() + " is placed: charged 23.47; 1 e-book now in your library");
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("Shipping is free from 35.00 of printed books; e-books do not count toward it")
    void shippingIsFreeFrom35OfPrintedBooks() {
        // Given
        CartItem bread = CartItem.of(BREAD_HC);

        // When
        Order bob = t.buy("bob", false, bread, CartItem.of(DRAGONS_EB));
        Order cy = t.buy("cy", false, bread, CartItem.of(CAFE_PB));

        // Then
        assertThat(bob.shipping()).isEqualTo(money("3.99"));
        assertThat(bob.checkoutCharged()).isEqualTo(money("41.23"));
        assertThat(cy.shipping()).isEqualTo(Money.ZERO);
        assertThat(cy.checkoutCharged()).isEqualTo(money("43.50"));
    }

    @Test
    @DisplayName("An e-book is bought once per customer, one copy at a time")
    void anEbookIsBoughtOnce() {
        // Given
        t.buy("ann", ORCHARD_EB);

        // When
        Throwable again = catchThrowable(() -> t.buy("ann", ORCHARD_EB));

        // Then
        assertThat(again).isInstanceOf(BookstoreException.class).hasMessage("You already own The Clockwork Orchard (e-book)");
        assertThatThrownBy(() -> t.buy("bob", false, new CartItem(TIDE_EB, 2)))
                .hasMessage("An e-book is bought once: The Glass Tide (e-book) cannot have quantity 2");
        assertThat(t.payments.attempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("Two tabs buying the same e-book at once: the licence claim lets one through and stops the other before any charge")
    void twoTabsCannotBuyTheSameEbook() throws Exception {
        // Given
        CountDownLatch start = new CountDownLatch(1);
        Callable<Object> tab = () -> {
            start.await();
            try {
                return t.buy("ann", ORCHARD_EB);
            } catch (BookstoreException refused) {
                return refused.getMessage();
            }
        };

        // When
        List<Object> outcomes = race(start, tab, tab);

        // Then
        assertThat(outcomes).filteredOn(Order.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(String.class::isInstance).singleElement().asString().matches(
                "You already own The Clockwork Orchard \\(e-book\\)|The Clockwork Orchard \\(e-book\\) is already being bought in order O-\\d+");
        assertThat(t.payments.charged("ann")).isEqualTo(money("10.49"));
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("Eight shoppers race for the last copy: exactly one gets it and the stock never goes negative")
    void theLastCopyGoesToOneShopper() throws Exception {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 2));
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Object>> shoppers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String customer = "s" + i;
            shoppers.add(() -> {
                start.await();
                try {
                    return t.buy(customer, TIDE_PB);
                } catch (OutOfStockException soldOut) {
                    return soldOut.getMessage();
                }
            });
        }

        // When
        List<Object> outcomes = race(start, shoppers.toArray(Callable[]::new));

        // Then
        assertThat(outcomes).filteredOn(Order.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(String.class::isInstance).hasSize(7).containsOnly("The Glass Tide (paperback) is out of stock");
        assertThat(t.store.orders.stock(TIDE_PB)).isEqualTo(new StockLevel(3, 3, 0, 0, true));
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("When one line cannot be had the whole checkout fails and gives back what the other lines took")
    void aFailedLineUndoesTheOthers() {
        // Given
        CartItem[] cart = {CartItem.of(ORCHARD_PB), new CartItem(TIDE_PB, 5), CartItem.of(ORCHARD_EB)};

        // When
        Throwable thrown = catchThrowable(() -> t.buy("ann", false, cart));

        // Then
        assertThat(thrown).isInstanceOf(OutOfStockException.class).hasMessage("Only 3 copies of The Glass Tide are left");
        assertThat(t.store.orders.stock(ORCHARD_PB).reserved()).isZero();
        assertThat(t.store.library.license("ann", ORCHARD_EB)).isEmpty();
        assertThat(t.payments.attempts()).isZero();
        assertThat(t.store.orders.ordersOf("ann")).isEmpty();
    }

    @Test
    @DisplayName("An edition withdrawn while the card is being charged cannot strand a backorder: the line is cancelled and refunded with its shipping")
    void aWithdrawalDuringCheckoutCannotStrandABackorder() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 3));
        t.payments.duringNextCharge(() -> t.store.withdraw(TIDE_PB));

        // When
        Order ann = t.buy("ann", true, CartItem.of(TIDE_PB), CartItem.of(ORCHARD_EB));

        // Then
        assertThat(ann.line(TIDE_PB).status()).isEqualTo(CANCELLED);
        assertThat(ann.line(ORCHARD_EB).status()).isEqualTo(DELIVERED);
        assertThat(t.notifier.messages("ann")).containsExactly(
                "Order " + ann.id() + " is placed: charged 23.47; 1 e-book now in your library; 1 line backordered",
                "Sorry: The Glass Tide (paperback) is no longer sold, so it was cancelled from order " + ann.id() + ": refunded 12.98");
        assertThat(t.store.orders.stock(TIDE_PB)).isEqualTo(new StockLevel(3, 3, 0, 0, true));
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        t.store.search.refresh();
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("A declined card keeps nothing: copies and the e-book claim go back")
    void aDeclinedCardKeepsNothing() {
        // Given
        t.payments.decline("ann", "insufficient funds");

        // When
        Throwable thrown = catchThrowable(() -> t.buy("ann", ORCHARD_PB, ORCHARD_EB));

        // Then
        assertThat(thrown).isInstanceOf(PaymentDeclinedException.class)
                .hasMessage("Your card was declined (insufficient funds): nothing was charged");
        assertThat(t.store.orders.stock(ORCHARD_PB).reserved()).isZero();
        assertThat(t.store.library.license("ann", ORCHARD_EB)).isEmpty();
        t.payments.approve("ann");
        assertThat(t.buy("ann", ORCHARD_PB, ORCHARD_EB).checkoutCharged()).isEqualTo(money("27.47"));
    }

    @Test
    @DisplayName("Retrying a checkout with its key returns the same order; the key cannot buy a different cart, and a declined attempt frees it")
    void aRetryReturnsTheSameOrder() {
        // Given
        List<CartItem> cart = List.of(CartItem.of(ORCHARD_PB));
        Order first = t.store.orders.checkout("k1", "ann", cart, false);

        // When
        Order again = t.store.orders.checkout("k1", "ann", cart, false);

        // Then
        assertThat(again).isSameAs(first);
        assertThat(t.payments.attempts()).isEqualTo(1);
        assertThatThrownBy(() -> t.store.orders.checkout("k1", "ann", List.of(CartItem.of(TIDE_PB)), false))
                .hasMessage("Checkout key k1 was already used for a different order");
        t.payments.decline("bob", "expired card");
        assertThatThrownBy(() -> t.store.orders.checkout("k2", "bob", cart, false)).isInstanceOf(PaymentDeclinedException.class);
        t.payments.approve("bob");
        assertThat(t.store.orders.checkout("k2", "bob", cart, false).line(ORCHARD_PB).status()).isEqualTo(READY_TO_SHIP);
    }

    @Test
    @DisplayName("Backorders are served strictly in order: one copy waits for the first customer who needs two")
    void backordersAreServedInOrder() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 3));
        Order ann = t.buy("ann", true, new CartItem(TIDE_PB, 2));
        Order bob = t.buy("bob", true, CartItem.of(TIDE_PB));

        // When
        t.store.orders.receiveStock(TIDE_PB, 1);
        List<Object> afterOne = List.of(ann.line(TIDE_PB).status(), bob.line(TIDE_PB).status(),
                t.store.orders.queuePosition(bob.id(), TIDE_PB));
        t.store.orders.receiveStock(TIDE_PB, 1);
        List<Object> afterTwo = List.of(ann.line(TIDE_PB).status(), bob.line(TIDE_PB).status(),
                t.store.orders.queuePosition(bob.id(), TIDE_PB));
        t.store.orders.receiveStock(TIDE_PB, 1);

        // Then
        assertThat(afterOne).containsExactly(BACKORDERED, BACKORDERED, 2);
        assertThat(afterTwo).containsExactly(READY_TO_SHIP, BACKORDERED, 1);
        assertThat(bob.line(TIDE_PB).status()).isEqualTo(READY_TO_SHIP);
        assertThat(ann.checkoutCharged()).isEqualTo(money("21.97"));
        assertThat(t.notifier.last("ann")).isEqualTo("Good news: 2 x The Glass Tide (paperback) in order " + ann.id()
                + " is in stock and will ship soon");
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("A new order cannot take copies that are promised to the backorder queue")
    void newOrdersDoNotJumpTheQueue() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 3));
        t.buy("ann", true, new CartItem(TIDE_PB, 2));
        t.store.orders.receiveStock(TIDE_PB, 1);

        // When
        Throwable thrown = catchThrowable(() -> t.buy("cy", TIDE_PB));

        // Then
        assertThat(thrown).isInstanceOf(OutOfStockException.class)
                .hasMessage("The Glass Tide (paperback) is out of stock: the copies we have are promised to earlier orders");
        assertThat(t.store.orders.stock(TIDE_PB)).isEqualTo(new StockLevel(4, 3, 1, 1, true));
    }

    @Test
    @DisplayName("Cancelling refunds the line, passes its copies to the queue, and refunds shipping with the last printed line")
    void cancellingRefundsAndPassesCopiesOn() {
        // Given
        Order x = t.buy("x", false, new CartItem(TIDE_PB, 3));
        Order ann = t.buy("ann", true, CartItem.of(TIDE_PB));
        Order cy = t.buy("cy", ORCHARD_PB, STARS_PB);

        // When
        Money xRefund = t.store.orders.cancel(x.id(), TIDE_PB);
        Money cyRefund = t.store.orders.cancel(cy.id(), ORCHARD_PB);

        // Then
        assertThat(xRefund).isEqualTo(money("30.96"));
        assertThat(x.line(TIDE_PB).status()).isEqualTo(CANCELLED);
        assertThat(x.shippingRefunded()).isTrue();
        assertThat(ann.line(TIDE_PB).status()).isEqualTo(READY_TO_SHIP);
        assertThat(cyRefund).isEqualTo(money("12.99"));
        assertThat(cy.shippingRefunded()).isFalse();
        assertThat(t.payments.refunded()).isEqualTo(money("43.95"));
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("Shipped books cannot be cancelled and delivered e-books are returned instead; shipping takes the copies off the shelf")
    void shippedBooksCannotBeCancelled() {
        // Given
        Order order = t.buy("ann", ORCHARD_PB, STARS_EB);

        // When
        t.store.orders.ship(order.id());

        // Then
        assertThatThrownBy(() -> t.store.orders.cancel(order.id(), ORCHARD_PB))
                .hasMessage("The Clockwork Orchard (paperback) has shipped, so it can be returned but no longer cancelled");
        assertThatThrownBy(() -> t.store.orders.cancel(order.id(), STARS_EB))
                .hasMessage("Cartographers of the Dark (e-book) is already in your library: return it within 7 days instead");
        assertThatThrownBy(() -> t.store.orders.ship(order.id())).hasMessage("Order " + order.id() + " has nothing ready to ship");
        assertThat(t.store.orders.stock(ORCHARD_PB)).isEqualTo(new StockLevel(9, 0, 9, 0, true));
        t.store.orders.deliver(order.id());
        assertThat(order.line(ORCHARD_PB).status()).isEqualTo(DELIVERED);
    }

    @Test
    @DisplayName("An e-book can be returned within 7 days if it has not been downloaded, and then bought again")
    void anEbookCanBeReturnedUntilDownloaded() {
        // Given
        Order ann = t.buy("ann", ORCHARD_EB);
        Order bob = t.buy("bob", ORCHARD_EB);
        Order cy = t.buy("cy", ORCHARD_EB);
        t.store.library.registerDevice("bob", "bob-reader");
        t.store.library.redeem(t.store.library.downloadLink("bob", ORCHARD_EB, "bob-reader"));

        // When
        Money refund = t.store.orders.returnEbook(ann.id(), ORCHARD_EB);

        // Then
        assertThat(refund).isEqualTo(money("10.49"));
        assertThat(ann.line(ORCHARD_EB).status()).isEqualTo(REFUNDED);
        assertThat(t.store.library.license("ann", ORCHARD_EB)).map(Library.License::status).contains(Library.LicenseStatus.REVOKED);
        assertThat(t.buy("ann", ORCHARD_EB).line(ORCHARD_EB).status()).isEqualTo(DELIVERED);
        assertThatThrownBy(() -> t.store.orders.returnEbook(bob.id(), ORCHARD_EB))
                .hasMessage("The Clockwork Orchard (e-book) has been downloaded, so it can no longer be returned");
        t.advance(Duration.ofDays(8));
        assertThatThrownBy(() -> t.store.orders.returnEbook(cy.id(), ORCHARD_EB))
                .hasMessage("The Clockwork Orchard (e-book) was delivered more than 7 days ago, so it can no longer be returned");
        assertThat(t.store.check()).isEmpty();
    }

    @Test
    @DisplayName("A return and a download racing for the same e-book: exactly one wins, every time")
    void aReturnAndADownloadCannotBothWin() throws Exception {
        // Given
        List<List<Object>> outcomes = new ArrayList<>();

        // When
        for (int i = 0; i < 20; i++) {
            String customer = "c" + i;
            Order order = t.buy(customer, ORCHARD_EB);
            t.store.library.registerDevice(customer, customer + "-reader");
            String link = t.store.library.downloadLink(customer, ORCHARD_EB, customer + "-reader");
            CountDownLatch start = new CountDownLatch(1);
            outcomes.add(race(start, () -> {
                start.await();
                try {
                    t.store.orders.returnEbook(order.id(), ORCHARD_EB);
                    return "returned";
                } catch (BookstoreException refused) {
                    return refused.getMessage();
                }
            }, () -> {
                start.await();
                try {
                    t.store.library.redeem(link);
                    return "downloaded";
                } catch (BookstoreException refused) {
                    return refused.getMessage();
                }
            }));
        }

        // Then
        assertThat(outcomes).allSatisfy(pair -> assertThat(pair).isIn(
                List.of("returned", "The Clockwork Orchard (e-book) is no longer in your library"),
                List.of("The Clockwork Orchard (e-book) has been downloaded, so it can no longer be returned", "downloaded")));
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        assertThat(t.store.check()).isEmpty();
    }

    @SafeVarargs
    private static List<Object> race(CountDownLatch start, Callable<Object>... tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.length);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(task));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("When the answer to a checkout charge is lost, the money goes back, and trying again charges once")
    void aLostAnswerAtCheckoutGivesTheMoneyBack() {
        // Given
        List<CartItem> cart = List.of(CartItem.of(ORCHARD_PB));
        t.payments.failNext(1, true);
        t.payments.setRefundsDown(true);
        assertThatThrownBy(() -> t.store.orders.checkout("k1", "ann", cart, false)).isInstanceOf(PaymentUnavailableException.class);

        // When
        t.payments.setRefundsDown(false);
        t.store.orders.retryRefunds();

        // Then
        assertThat(t.payments.net()).isEqualTo(Money.ZERO);
        Order order = t.store.orders.checkout("k1", "ann", cart, false);
        assertThat(t.payments.net()).isEqualTo(order.checkoutCharged());
    }

    @Test
    @DisplayName("When the processor is down, a cancellation and an e-book return still go through, and the refunds follow")
    void refundsFollowWhenTheProcessorIsBack() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 2));
        Order ann = t.buy("ann", TIDE_PB, ORCHARD_EB);
        Order bob = t.buy("bob", true, CartItem.of(TIDE_PB));
        t.payments.setRefundsDown(true);

        // When
        t.store.orders.cancel(ann.id(), TIDE_PB);
        t.store.orders.returnEbook(ann.id(), ORCHARD_EB);

        // Then
        assertThat(ann.line(TIDE_PB).status()).isEqualTo(CANCELLED);
        assertThat(bob.line(TIDE_PB).status()).isEqualTo(READY_TO_SHIP);
        assertThat(t.notifier.last("bob")).contains("is in stock and will ship soon");
        assertThat(t.store.orders.check()).isNotEmpty(); // three refunds are open: the book, its shipping, the e-book

        // When
        t.payments.setRefundsDown(false);

        // Then
        assertThat(t.store.orders.retryRefunds()).isZero();
        assertThat(t.payments.net()).isEqualTo(t.store.orders.netTaken());
        assertThat(t.store.orders.check()).isEmpty();
    }

    @Test
    @DisplayName("A mail server that is down does not undo an order: retrying the checkout finds it, and its preorder is charged on release")
    void aFailingNotifierDoesNotUndoAnOrder() {
        // Given
        List<CartItem> cart = List.of(CartItem.of(ORCHARD_PB), CartItem.of(WINTER_EB));
        t.notifier.goDown();

        // When
        Order order = t.store.orders.checkout("k1", "ann", cart, false);
        Order again = t.store.orders.checkout("k1", "ann", cart, false);
        t.release();

        // Then
        assertThat(again).isSameAs(order);
        assertThat(order.line(WINTER_EB).status()).isEqualTo(DELIVERED);
        assertThat(t.payments.attempts()).isEqualTo(2); // checkout and release
        assertThat(t.store.orders.check()).isEmpty();
    }
}
