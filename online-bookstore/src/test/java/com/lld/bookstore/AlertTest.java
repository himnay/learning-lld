package com.lld.bookstore;

import com.lld.bookstore.order.CartItem;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static com.lld.bookstore.support.TestStore.CLOCKS_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_HC;
import static com.lld.bookstore.support.TestStore.TIDE_EB;
import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static com.lld.bookstore.support.TestStore.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertTest {

    private final TestStore t = new TestStore();

    private List<String> told(String... customers) {
        return List.of(customers).stream().filter(c -> !t.notifier.messages(c).isEmpty()).toList();
    }

    @Test
    @DisplayName("A price watch fires once, when the price first reaches the target, and is then gone")
    void aPriceWatchFiresOnce() {
        // Given
        t.store.alerts.watchPrice("ann", ORCHARD_HC, money("20.00"));

        // When
        t.store.catalog.changePrice(ORCHARD_HC, money("22.00"));
        List<String> afterSmallDrop = t.notifier.messages("ann");
        t.store.catalog.changePrice(ORCHARD_HC, money("19.50"));
        t.store.catalog.changePrice(ORCHARD_HC, money("18.00"));

        // Then
        assertThat(afterSmallDrop).isEmpty();
        assertThat(t.notifier.messages("ann")).containsExactly(
                "Price drop: The Clockwork Orchard (hardcover) is now 19.50 (was 22.00), at or below your target of 20.00");
        assertThat(t.store.alerts.priceWatches(ORCHARD_HC)).isZero();
    }

    @Test
    @DisplayName("A watch set when the price is already low enough fires at once; a new target replaces the old one")
    void aWatchAlreadyMetFiresAtOnce() {
        // Given
        String customer = "ann";

        // When
        t.store.alerts.watchPrice(customer, ORCHARD_HC, money("30.00"));
        t.store.alerts.watchPrice("bob", ORCHARD_HC, money("20.00"));
        t.store.alerts.watchPrice("bob", ORCHARD_HC, money("15.00"));

        // Then
        assertThat(t.notifier.messages(customer))
                .containsExactly("The Clockwork Orchard (hardcover) is already 24.99, at or below your target of 30.00");
        assertThat(t.store.alerts.priceWatches(ORCHARD_HC)).isEqualTo(1);
    }

    @Test
    @DisplayName("Back in stock tells only as many waiting customers as there are copies, first come first served; e-books and withdrawn editions cannot be watched")
    void backInStockTellsOnlyAsManyAsThereAreCopies() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 3));
        String[] watchers = IntStream.rangeClosed(1, 5).mapToObj(i -> "w" + i).toArray(String[]::new);
        for (String watcher : watchers) {
            t.store.alerts.watchStock(watcher, TIDE_PB);
        }

        // When
        t.store.orders.receiveStock(TIDE_PB, 2);
        List<String> first = told(watchers);
        t.buy("w1", TIDE_PB);
        t.store.orders.receiveStock(TIDE_PB, 1);

        // Then
        assertThat(first).containsExactly("w1", "w2");
        assertThat(t.notifier.messages("w2")).containsExactly("Back in stock: The Glass Tide (paperback). 2 copies, first come first served");
        assertThat(told(watchers)).containsExactly("w1", "w2", "w3", "w4");
        assertThat(t.store.alerts.stockWatchers(TIDE_PB)).isEqualTo(1);
        assertThatThrownBy(() -> t.store.alerts.watchStock("ann", TIDE_EB)).hasMessage("The Glass Tide (e-book) is digital: it never runs out");
        t.store.withdraw(CLOCKS_HC);
        assertThatThrownBy(() -> t.store.alerts.watchStock("ann", CLOCKS_HC)).hasMessage("Clocks and Clockmakers (hardcover) is no longer sold");
    }

    @Test
    @DisplayName("New copies serve the backorder queue first; watchers hear only about copies left over")
    void backordersComeBeforeAlerts() {
        // Given
        t.buy("x", false, new CartItem(TIDE_PB, 3));
        t.buy("ann", true, CartItem.of(TIDE_PB));
        t.store.alerts.watchStock("w1", TIDE_PB);

        // When
        t.store.orders.receiveStock(TIDE_PB, 1);
        List<String> afterFirst = t.notifier.messages("w1");
        t.store.orders.receiveStock(TIDE_PB, 1);

        // Then
        assertThat(afterFirst).isEmpty();
        assertThat(t.notifier.messages("w1")).containsExactly("Back in stock: The Glass Tide (paperback). 1 copy, first come first served");
    }
}
