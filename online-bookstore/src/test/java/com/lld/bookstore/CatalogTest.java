package com.lld.bookstore;

import com.lld.bookstore.catalog.Categories;
import com.lld.bookstore.catalog.Edition;
import com.lld.bookstore.catalog.Work;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.model.Isbn;
import com.lld.bookstore.model.Money;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.lld.bookstore.support.TestStore.ORCHARD_HC;
import static com.lld.bookstore.support.TestStore.RELEASED;
import static com.lld.bookstore.support.TestStore.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogTest {

    private final TestStore t = new TestStore();

    @Test
    @DisplayName("An ISBN-13 is checked against its check digit, so one mistyped digit is refused instead of matching nothing")
    void isbnCheckDigitsAreVerified() {
        // Given
        String valid = "978-0-306-40615-7";

        // When
        Isbn isbn = Isbn.parse(valid);

        // Then
        assertThat(isbn.value()).isEqualTo("9780306406157");
        assertThatThrownBy(() -> Isbn.parse("978-0-306-40615-8"))
                .hasMessage("The check digit of ISBN-13 978-0-306-40615-8 is wrong");
        assertThatThrownBy(() -> Isbn.parse("123-4-567-89012-3"))
                .hasMessage("An ISBN-13 starts with 978 or 979, not 123");
        assertThatThrownBy(() -> Isbn.parse("12345")).hasMessage("An ISBN has 10 or 13 digits, not 5: 12345");
    }

    @Test
    @DisplayName("An ISBN-10, including one ending in X, becomes the same book's ISBN-13 and converts back")
    void isbn10ConvertsBothWays() {
        // Given
        String plain = "0-306-40615-2";
        String endsInX = "080442957X";

        // When
        Isbn fromPlain = Isbn.parse(plain);
        Isbn fromX = Isbn.parse(endsInX);

        // Then
        assertThat(fromPlain.value()).isEqualTo("9780306406157");
        assertThat(fromPlain.toIsbn10()).isEqualTo("0306406152");
        assertThat(fromX.toIsbn10()).isEqualTo("080442957X");
        assertThatThrownBy(() -> Isbn.parse("0306406153")).hasMessage("The check digit of ISBN-10 0306406153 is wrong");
        assertThatThrownBy(() -> new Isbn(Isbn.withCheckDigit("979100000000")).toIsbn10())
                .hasMessageContaining("has no ISBN-10 form");
    }

    @Test
    @DisplayName("Every price an edition had is kept, so the lowest price since any moment can be found")
    void priceHistoryGivesTheLowestPriceSince() {
        // Given
        Instant ordered = t.clock.instant();
        t.advance(Duration.ofDays(1));
        t.store.catalog.changePrice(ORCHARD_HC, money("19.99"));
        t.advance(Duration.ofDays(1));
        t.store.catalog.changePrice(ORCHARD_HC, money("29.99"));
        Instant afterRise = t.clock.instant();

        // When
        Money sinceOrder = t.store.catalog.lowestPriceSince(ORCHARD_HC, ordered);
        Money sinceRise = t.store.catalog.lowestPriceSince(ORCHARD_HC, afterRise);

        // Then
        assertThat(sinceOrder).isEqualTo(money("19.99"));
        assertThat(sinceRise).isEqualTo(money("29.99"));
        assertThat(t.store.catalog.lowestPriceSince(ORCHARD_HC, ordered.minus(Duration.ofDays(30)))).isEqualTo(money("19.99"));
    }

    @Test
    @DisplayName("A category path includes its ancestors, and a series lists its books in order")
    void categoriesNestAndSeriesAreOrdered() {
        // Given
        String path = "Fiction/Fantasy/Epic Fantasy";

        // When
        List<String> ancestors = Categories.withAncestors(path);

        // Then
        assertThat(ancestors).containsExactly("Fiction", "Fiction/Fantasy", "Fiction/Fantasy/Epic Fantasy");
        assertThat(Categories.isWithin(path, "Fiction/Fantasy")).isTrue();
        assertThat(Categories.isWithin("Fiction/Fantasyland", "Fiction/Fantasy")).isFalse();
        assertThat(t.store.catalog.series("Orchard Cycle")).extracting(Work::title)
                .containsExactly("The Clockwork Orchard", "The Iron Harvest", "Winter of Gears");
    }

    @Test
    @DisplayName("The catalog refuses a second edition with the same ISBN, an edition of an unknown work, and a work without an author")
    void catalogRulesAreEnforced() {
        // Given
        Edition duplicate = new Edition(ORCHARD_HC, "W-ORCHARD", Format.HARDCOVER, money("1.00"), RELEASED, false);
        Edition orphan = new Edition(TestStore.isbn(99), "W-NOPE", Format.PAPERBACK, money("1.00"), RELEASED, false);

        // When / Then
        assertThatThrownBy(() -> t.store.catalog.addEdition(duplicate)).hasMessage("ISBN " + ORCHARD_HC + " is already in the catalog");
        assertThatThrownBy(() -> t.store.catalog.addEdition(orphan)).hasMessage("There is no book W-NOPE");
        assertThatThrownBy(() -> new Work("W-X", "Untitled", List.of(), null, "Fiction", "en", ""))
                .hasMessage("Work Untitled needs at least one author");
        assertThatThrownBy(() -> new Edition(TestStore.isbn(98), "W-ORCHARD", Format.EBOOK, Money.ZERO, RELEASED, false))
                .hasMessage("A price must be positive: 0.00");
    }
}
