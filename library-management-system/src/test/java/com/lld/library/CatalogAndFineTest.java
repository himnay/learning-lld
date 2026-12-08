package com.lld.library;

import com.lld.library.catalog.Catalog;
import com.lld.library.model.Book;
import com.lld.library.policy.PerDayFinePolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogAndFineTest {

    private Catalog catalog;

    @BeforeEach
    void setUp() {
        catalog = new Catalog();
        catalog.add(Book.lendable("978-0132350884", "Clean Code", "Robert C. Martin", "Software Engineering", 2008, "40.00"));
        catalog.add(Book.lendable("978-1449373320", "Designing Data-Intensive Applications", "Martin Kleppmann",
                "Distributed Systems", 2017, "50.00"));
        catalog.add(Book.lendable("978-0060883287", "Cien años de soledad", "Gabriel García Márquez", "Fiction", 1967, "15.00"));
    }

    private static String[] titles(java.util.List<Book> books) {
        return books.stream().map(Book::title).toArray(String[]::new);
    }

    @Test
    void everyWordMustMatchAndEachWordMatchesAsAPrefix() {
        assertThat(titles(catalog.search("rob mart"))).containsExactly("Clean Code");
        assertThat(titles(catalog.search("MART"))).containsExactly("Clean Code", "Designing Data-Intensive Applications");
        assertThat(catalog.search("clean dragons")).isEmpty();
        assertThat(catalog.search("   ")).isEmpty();
    }

    @Test
    void fieldPrefixLimitsATermToOneField() {
        assertThat(titles(catalog.search("author:martin"))).containsExactly("Clean Code", "Designing Data-Intensive Applications");
        assertThat(catalog.search("title:martin")).isEmpty();
        assertThat(titles(catalog.search("subject:distrib"))).containsExactly("Designing Data-Intensive Applications");
    }

    @Test
    void searchIgnoresAccentsAndFindsIsbnsWithHyphens() {
        assertThat(titles(catalog.search("garcia AÑOS"))).containsExactly("Cien años de soledad");
        assertThat(titles(catalog.search("978-0132350884"))).containsExactly("Clean Code");
        assertThat(catalog.find("9780132350884")).isPresent();
    }

    @Test
    void sameIsbnCannotBeCataloguedTwice() {
        assertThatThrownBy(() -> catalog.add(Book.lendable("9780132350884", "Clean Code 2", "Someone", "X", 2020, "1")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void finesStartAfterTheGracePeriodAndAreCapped() {
        PerDayFinePolicy policy = new PerDayFinePolicy(new BigDecimal("0.50"), 2, new BigDecimal("10.00"));
        LocalDate due = LocalDate.of(2026, 3, 16);

        assertThat(policy.fineFor(due, due.minusDays(3))).isEqualByComparingTo("0");
        assertThat(policy.fineFor(due, due.plusDays(2))).isEqualByComparingTo("0");
        assertThat(policy.fineFor(due, due.plusDays(3))).isEqualByComparingTo("0.50");
        assertThat(policy.fineFor(due, due.plusDays(100))).isEqualByComparingTo("10.00");
    }
}
