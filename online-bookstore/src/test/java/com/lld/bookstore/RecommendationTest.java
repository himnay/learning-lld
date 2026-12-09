package com.lld.bookstore;

import com.lld.bookstore.recommend.Recommendation;
import com.lld.bookstore.recommend.RecommendationService;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.lld.bookstore.support.TestStore.DRAGONS_EB;
import static com.lld.bookstore.support.TestStore.DRAGONS_PB;
import static com.lld.bookstore.support.TestStore.HARVEST_EB;
import static com.lld.bookstore.support.TestStore.HARVEST_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_PB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

class RecommendationTest {

    private final TestStore t = new TestStore();
    private final RecommendationService recommendations = t.store.recommendations;

    private void bought(String customer, String... works) {
        recommendations.purchased(customer, List.of(works), t.clock.instant());
    }

    @Test
    @DisplayName("\"Also bought\" uses cosine similarity, so a bestseller everybody buys does not top the list")
    void alsoBoughtNormalisesPopularity() {
        // Given
        for (int i = 0; i < 10; i++) {
            bought("c" + i, "W-TIDE");
        }
        bought("c0", "W-ORCHARD", "W-HARVEST");
        bought("c1", "W-ORCHARD", "W-HARVEST");
        bought("c2", "W-ORCHARD");

        // When
        List<Recommendation> also = recommendations.alsoBought("W-ORCHARD", 5);

        // Then
        assertThat(also).extracting(Recommendation::title).containsExactly("The Iron Harvest", "The Glass Tide");
        assertThat(also.getFirst().reason()).isEqualTo("Customers who bought The Clockwork Orchard also bought this");
    }

    @Test
    @DisplayName("A pair bought together by only one customer is noise; it becomes a recommendation at two")
    void pairsNeedTwoCustomers() {
        // Given
        bought("c0", "W-ORCHARD", "W-STARS");
        bought("c1", "W-ORCHARD");
        List<Recommendation> fromOne = recommendations.alsoBought("W-ORCHARD", 5);

        // When
        bought("c1", "W-STARS");

        // Then
        assertThat(fromOne).isEmpty();
        assertThat(recommendations.alsoBought("W-ORCHARD", 5)).extracting(Recommendation::title)
                .containsExactly("Cartographers of the Dark");
    }

    @Test
    @DisplayName("Editions fold into their work and buying again changes nothing: a customer counts once per pair")
    void editionsAndRepeatPurchasesCountOnce() {
        // Given
        t.buy("ann", ORCHARD_PB, ORCHARD_EB);
        t.buy("ann", ORCHARD_HC, HARVEST_EB);
        t.buy("ann", HARVEST_HC);
        List<Recommendation> fromAnnAlone = recommendations.alsoBought("W-ORCHARD", 5);

        // When
        t.buy("bob", ORCHARD_PB, HARVEST_HC);

        // Then
        assertThat(fromAnnAlone).isEmpty();
        assertThat(recommendations.alsoBought("W-ORCHARD", 5)).extracting(Recommendation::title).containsExactly("The Iron Harvest");
        assertThat(recommendations.check()).isEmpty();
    }

    @Test
    @DisplayName("The next unowned book of a series a customer reads comes first, filling gaps in the series")
    void nextInSeriesComesFirst() {
        // Given
        bought("ann", "W-ORCHARD");
        bought("bob", "W-ORCHARD", "W-WINTER");

        // When
        List<Recommendation> forAnn = recommendations.forCustomer("ann", 3);

        // Then
        assertThat(forAnn.getFirst()).isEqualTo(new Recommendation("W-HARVEST", "The Iron Harvest", "Next in Orchard Cycle: book 2"));
        assertThat(recommendations.forCustomer("bob", 1)).extracting(Recommendation::title).containsExactly("The Iron Harvest");
    }

    @Test
    @DisplayName("A new customer gets what sells now: sales decay with a 7-day half-life, so 6 this week beat 10 a month ago")
    void newCustomersGetWhatIsPopularNow() {
        // Given
        Instant monthAgo = t.clock.instant().minus(Duration.ofDays(30));
        for (int i = 0; i < 10; i++) {
            recommendations.purchased("old" + i, List.of("W-BREAD"), monthAgo);
        }
        for (int i = 0; i < 6; i++) {
            bought("new" + i, "W-CLOCKS");
        }

        // When
        List<Recommendation> forNewcomer = recommendations.forCustomer("zed", 2);

        // Then
        assertThat(forNewcomer).extracting(Recommendation::title, Recommendation::reason).containsExactly(
                tuple("Clocks and Clockmakers", "Popular right now"), tuple("Slow Bread", "Popular right now"));
        assertThat(recommendations.bestsellers("Nonfiction/Cooking", 5)).extracting(Recommendation::title, Recommendation::reason)
                .containsExactly(tuple("Slow Bread", "Bestseller in Cooking"));
    }

    @Test
    @DisplayName("Forward decay moves its epoch before the weights overflow, so scores stay finite after years of sales")
    void decayStaysFiniteForYears() {
        // Given
        RecommendationService fast = new RecommendationService(t.store.catalog, Duration.ofHours(1), TestStore.START);
        Instant at = TestStore.START;

        // When
        for (int month = 0; month < 36; month++) {
            fast.purchased("c" + month, List.of(month % 2 == 0 ? "W-BREAD" : "W-CLOCKS"), at);
            at = at.plus(Duration.ofDays(30));
        }

        // Then
        assertThat(fast.check()).isEmpty();
        assertThat(fast.heat("W-CLOCKS")).isCloseTo(1.0, within(1e-9));
        assertThat(fast.bestsellers(null, 2)).extracting(Recommendation::title).containsExactly("Clocks and Clockmakers", "Slow Bread");
    }

    @Test
    @DisplayName("Owned and withdrawn works are never suggested")
    void ownedAndWithdrawnWorksAreNeverSuggested() {
        // Given
        for (int i = 0; i < 3; i++) {
            bought("c" + i, "W-ORCHARD", "W-DRAGONS");
        }
        bought("ann", "W-ORCHARD");
        List<Recommendation> before = recommendations.forCustomer("ann", 5);

        // When
        t.store.withdraw(DRAGONS_PB);
        t.store.withdraw(DRAGONS_EB);

        // Then
        assertThat(before).extracting(Recommendation::title, Recommendation::reason).containsExactly(
                tuple("The Iron Harvest", "Next in Orchard Cycle: book 2"),
                tuple("A Field Guide to Dragons", "Because you bought The Clockwork Orchard"));
        assertThat(recommendations.forCustomer("ann", 5)).extracting(Recommendation::title).containsExactly("The Iron Harvest");
    }
}
