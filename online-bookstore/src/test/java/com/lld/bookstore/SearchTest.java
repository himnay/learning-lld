package com.lld.bookstore;

import com.lld.bookstore.model.Format;
import com.lld.bookstore.search.Facet;
import com.lld.bookstore.search.FacetCount;
import com.lld.bookstore.search.Hit;
import com.lld.bookstore.search.SearchQuery;
import com.lld.bookstore.search.SearchResult;
import com.lld.bookstore.search.Sort;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.lld.bookstore.support.TestStore.BREAD_HC;
import static com.lld.bookstore.support.TestStore.CLOCKS_HC;
import static com.lld.bookstore.support.TestStore.HARVEST_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_EB;
import static com.lld.bookstore.support.TestStore.ORCHARD_HC;
import static com.lld.bookstore.support.TestStore.ORCHARD_PB;
import static com.lld.bookstore.support.TestStore.RELEASED;
import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static com.lld.bookstore.support.TestStore.money;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class SearchTest {

    private final TestStore t = new TestStore();

    @Test
    @DisplayName("A word in the title ranks above the same word in a description")
    void titleMatchesOutrankDescriptionMatches() {
        // Given
        String query = "clockwork";

        // When
        SearchResult result = t.search(query);

        // Then
        assertThat(result.titles()).containsExactly("The Clockwork Orchard", "A Field Guide to Dragons");
        assertThat(result.hits().get(0).score()).isGreaterThan(result.hits().get(1).score());
    }

    @Test
    @DisplayName("Accents, capitals and plurals do not matter: \"CAFE story\" finds Café Stories")
    void accentsAndPluralsAreFolded() {
        // Given
        String plain = "CAFE story";

        // When
        SearchResult result = t.search(plain);

        // Then
        assertThat(result.titles()).containsExactly("Café Stories");
        assertThat(t.search("café").titles()).containsExactly("Café Stories");
        assertThat(t.search("dragon").titles()).containsExactly("A Field Guide to Dragons");
    }

    @Test
    @DisplayName("Misspelt words still find the book, and the search says what it understood")
    void typosAreForgiven() {
        // Given
        String misspelt = "clokwork orchrd";

        // When
        SearchResult result = t.search(misspelt);

        // Then
        assertThat(result.titles()).containsExactly("The Clockwork Orchard");
        assertThat(result.didYouMean()).isEqualTo("clockwork orchard");
        assertThat(result.relaxed()).isFalse();
        assertThat(t.search("clockwork orchard").didYouMean()).isNull();
    }

    @Test
    @DisplayName("Words of three letters or fewer must be spelt exactly, since too many short words are one letter apart")
    void shortWordsMustBeExact() {
        // Given
        String shortTypo = "tde";

        // When
        SearchResult result = t.search(shortTypo);

        // Then
        assertThat(result.total()).isZero();
        assertThat(t.search("gass").titles()).containsExactly("The Glass Tide");
    }

    @Test
    @DisplayName("Every word must match; only when no book has them all does the search settle for some of them")
    void allWordsUnlessNothingHasThemAll() {
        // Given
        String bothInOneBook = "brass trees";
        String neverTogether = "glass trees";

        // When
        SearchResult strict = t.search(bothInOneBook);
        SearchResult relaxed = t.search(neverTogether);

        // Then
        assertThat(strict.titles()).containsExactly("The Clockwork Orchard");
        assertThat(strict.relaxed()).isFalse();
        assertThat(relaxed.relaxed()).isTrue();
        assertThat(relaxed.titles()).containsExactlyInAnyOrder("The Glass Tide", "The Clockwork Orchard");
    }

    @Test
    @DisplayName("An ISBN, even an ISBN-10 with hyphens, finds exactly that edition; a withdrawn edition is not found, though its work still is (and the series name finds the rest of the series)")
    void anIsbnFindsItsEdition() {
        // Given
        String ten = ORCHARD_PB.toIsbn10();
        String hyphenated = ten.charAt(0) + "-" + ten.substring(1, 4) + "-" + ten.substring(4, 9) + "-" + ten.charAt(9);

        // When
        SearchResult result = t.search(hyphenated);

        // Then
        assertThat(result.hits()).extracting(Hit::title, Hit::isbn, Hit::format, Hit::price)
                .containsExactly(tuple("The Clockwork Orchard", ORCHARD_PB, Format.PAPERBACK, money("12.99")));
        t.store.withdraw(ORCHARD_PB);
        assertThat(t.search(hyphenated).total()).isZero();
        assertThat(t.search("orchard").titles()).containsExactly("The Clockwork Orchard", "The Iron Harvest", "Winter of Gears");
    }

    @Test
    @DisplayName("Facet counts ignore their own filter, so ticking Paperback still shows how many e-books there are")
    void facetCountsKeepOtherChoicesVisible() {
        // Given
        SearchQuery paperbacks = SearchQuery.of("").filter(Facet.FORMAT, "Paperback").limit(20);

        // When
        SearchResult result = t.search(paperbacks);

        // Then
        assertThat(result.total()).isEqualTo(6);
        assertThat(result.facets().get(Facet.FORMAT)).extracting(FacetCount::value, FacetCount::count, FacetCount::selected)
                .containsExactly(tuple("Hardcover", 6, false), tuple("Paperback", 6, true), tuple("E-book", 7, false),
                        tuple("Audiobook", 1, false));
        assertThat(result.count(Facet.CATEGORY, "Fiction")).isEqualTo(5);
        assertThat(result.count(Facet.CATEGORY, "Nonfiction")).isEqualTo(1);
        assertThat(t.search(paperbacks.filter(Facet.FORMAT, "E-book")).total()).isEqualTo(8);
    }

    @Test
    @DisplayName("Format and price must hold for one edition: a 24.99 hardcover and a 9.99 e-book do not make a hardcover under 10")
    void editionFiltersMatchOneEdition() {
        // Given
        SearchQuery hardcovers = SearchQuery.of("clockwork orchard").filter(Facet.FORMAT, "Hardcover");

        // When
        SearchResult cheap = t.search(hardcovers.filter(Facet.PRICE, "Under 10"));
        SearchResult mid = t.search(hardcovers.filter(Facet.PRICE, "20 to 50"));

        // Then
        assertThat(cheap.total()).isZero();
        assertThat(cheap.count(Facet.PRICE, "Under 10")).isZero();
        assertThat(cheap.count(Facet.PRICE, "20 to 50")).isEqualTo(1);
        assertThat(mid.hits()).extracting(Hit::format, Hit::price).containsExactly(tuple(Format.HARDCOVER, money("24.99")));
        assertThat(t.search("clockwork orchard").hits().getFirst().price()).isEqualTo(money("9.99"));
    }

    @Test
    @DisplayName("Filtering by a category includes everything below it, and category counts show the whole tree")
    void aCategoryIncludesItsSubcategories() {
        // Given
        SearchQuery fantasy = SearchQuery.of("").filter(Facet.CATEGORY, "Fiction/Fantasy").limit(20);

        // When
        SearchResult result = t.search(fantasy);

        // Then
        assertThat(result.titles()).containsExactlyInAnyOrder("The Clockwork Orchard", "The Iron Harvest",
                "Winter of Gears", "A Field Guide to Dragons");
        assertThat(result.count(Facet.CATEGORY, "Fiction")).isEqualTo(7);
        assertThat(result.count(Facet.CATEGORY, "Fiction/Fantasy/Epic Fantasy")).isEqualTo(3);
        assertThat(result.count(Facet.LANGUAGE, "en")).isEqualTo(4);
    }

    @Test
    @DisplayName("Star filters use the average shown, but sorting by rating uses the Bayesian average, so one 5-star review loses to twenty averaging 4.8")
    void starFiltersUseTheShownAverageAndRankingUsesBayes() {
        // Given
        t.store.ratings.submit("r0", "W-CAFE", 5, null);
        for (int i = 1; i <= 20; i++) {
            t.store.ratings.submit("r" + i, "W-TIDE", i <= 16 ? 5 : 4, null);
        }
        for (int i = 21; i <= 30; i++) {
            t.store.ratings.submit("r" + i, "W-BREAD", 2, null);
        }

        // When
        SearchResult byRating = t.search(SearchQuery.of("").sortedBy(Sort.RATING).limit(20));
        SearchResult fourAndUp = t.search(SearchQuery.of("").filter(Facet.RATING, Facet.stars(4)).limit(20));

        // Then
        assertThat(byRating.titles().subList(0, 2)).containsExactly("The Glass Tide", "Café Stories");
        assertThat(byRating.titles().getLast()).isEqualTo("Slow Bread");
        assertThat(fourAndUp.titles()).containsExactlyInAnyOrder("The Glass Tide", "Café Stories");
        assertThat(fourAndUp.count(Facet.RATING, "2 stars & up")).isEqualTo(3);
        assertThat(fourAndUp.hits()).extracting(Hit::title, Hit::stars, Hit::ratings)
                .contains(tuple("Café Stories", 5.0, 1), tuple("The Glass Tide", 4.8, 20));
    }

    @Test
    @DisplayName("Changes become searchable at the next refresh, not before: near real time, like Lucene")
    void changesAppearAfterRefresh() {
        // Given
        t.store.catalog.changePrice(TIDE_PB, money("5.99"));
        t.work("W-LANTERN", "The Lantern Keeper", "Ada Quill", null, "Fiction/Mystery", "en", "A keeper of lighthouse lanterns.");
        t.edition(TestStore.isbn(50), "W-LANTERN", Format.PAPERBACK, "10.00", RELEASED);
        t.store.withdraw(CLOCKS_HC);

        // When
        SearchResult stale = t.store.search.search(SearchQuery.of("glass"));
        long staleLantern = t.store.search.search(SearchQuery.of("lantern")).total();
        t.store.search.refresh();

        // Then
        assertThat(stale.hits().getFirst().price()).isEqualTo(money("6.99"));
        assertThat(staleLantern).isZero();
        assertThat(t.store.search.search(SearchQuery.of("glass")).hits().getFirst().price()).isEqualTo(money("5.99"));
        assertThat(t.store.search.search(SearchQuery.of("lantern")).titles()).containsExactly("The Lantern Keeper");
        assertThat(t.store.search.search(SearchQuery.of("clocks")).total()).isZero();
        assertThat(t.store.search.check()).isEmpty();
    }

    @Test
    @DisplayName("Paging with a cursor never repeats a book and reads the snapshot of the first page, even after the index changes")
    void pagesNeverRepeatAndReadOneSnapshot() {
        // Given
        SearchQuery browse = SearchQuery.of("").limit(3);
        SearchResult first = t.search(browse);
        t.work("W-AAA", "Aardvark Almanac", "Owen Brask", null, "Nonfiction/History", "en", "Everything about aardvarks.");
        t.edition(TestStore.isbn(60), "W-AAA", Format.PAPERBACK, "10.00", RELEASED);
        t.store.search.refresh();

        // When
        List<String> seen = new ArrayList<>(first.titles());
        List<Long> snapshots = new ArrayList<>();
        SearchResult page = first;
        while (page.nextCursor() != null) {
            page = t.store.search.search(browse.after(page.nextCursor()));
            snapshots.add(page.snapshot());
            seen.addAll(page.titles());
        }

        // Then
        assertThat(seen).hasSize(10).doesNotHaveDuplicates().doesNotContain("Aardvark Almanac");
        assertThat(snapshots).containsOnly(first.snapshot());
        assertThat(t.store.search.search(browse).total()).isEqualTo(11);
    }

    @Test
    @DisplayName("A cursor works only for its own search, and once its snapshot is gone later pages read the current one")
    void aCursorBelongsToItsSearch() {
        // Given
        SearchResult first = t.search(SearchQuery.of("").limit(3));

        // When
        for (int i = 0; i < 16; i++) {
            t.store.catalog.changePrice(ORCHARD_HC, money((20 + i) + ".00"));
            t.store.search.refresh();
        }
        SearchResult second = t.store.search.search(SearchQuery.of("").limit(3).after(first.nextCursor()));

        // Then
        assertThat(second.snapshot()).isEqualTo(t.store.search.version()).isNotEqualTo(first.snapshot());
        assertThatThrownBy(() -> t.store.search.search(SearchQuery.of("the").limit(3).after(first.nextCursor())))
                .hasMessage("This page link belongs to a different search");
        assertThatThrownBy(() -> t.store.search.search(SearchQuery.of("").limit(3).after("not-a-cursor")))
                .hasMessage("This page link is broken: please search again");
    }

    @Test
    @DisplayName("Every refresh adds a segment, and merging keeps their number bounded without losing or duplicating a book")
    void segmentsMergeWithoutLosingAnything() {
        // Given
        List<Integer> segments = new ArrayList<>();

        // When
        for (int i = 0; i < 10; i++) {
            t.store.catalog.changePrice(BREAD_HC, money((30 + i) + ".00"));
            t.store.search.refresh();
            segments.add(t.store.search.segments());
        }

        // Then
        assertThat(segments).allMatch(n -> n <= 4);
        assertThat(t.store.search.liveDocuments()).isEqualTo(10);
        assertThat(t.search("bread").hits()).extracting(Hit::price).containsExactly(money("39.00"));
        assertThat(t.store.search.check()).isEmpty();
    }

    @Test
    @DisplayName("Autocomplete matches the start of any word of a title or author, most popular first")
    void autocompleteMatchesWordStartsByPopularity() {
        // Given
        t.buy("ann", HARVEST_EB);
        t.buy("bob", HARVEST_EB);
        t.buy("cy", ORCHARD_EB);
        t.store.search.refresh();

        // When
        List<String> byAuthor = t.store.search.suggest("quill", 5);

        // Then
        assertThat(byAuthor).containsExactly("The Iron Harvest", "The Clockwork Orchard", "Winter of Gears");
        assertThat(t.store.search.suggest("orch", 5)).containsExactly("The Clockwork Orchard");
        assertThat(t.store.search.suggest("Cafe", 5)).containsExactly("Café Stories");
        assertThat(t.store.search.suggest("c", 5)).isEmpty();
    }
}
