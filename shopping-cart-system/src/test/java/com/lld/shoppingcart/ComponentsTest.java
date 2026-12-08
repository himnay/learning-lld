package com.lld.shoppingcart;

import com.lld.shoppingcart.cart.Cart;
import com.lld.shoppingcart.cart.CartLine;
import com.lld.shoppingcart.cart.CartStatus;
import com.lld.shoppingcart.cart.CartStore;
import com.lld.shoppingcart.cart.Owner;
import com.lld.shoppingcart.catalog.Catalog;
import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;
import com.lld.shoppingcart.model.TaxCategory;
import com.lld.shoppingcart.pricing.BundleAmountOff;
import com.lld.shoppingcart.pricing.BuyXGetYFree;
import com.lld.shoppingcart.pricing.CategoryPercentOff;
import com.lld.shoppingcart.pricing.OrderAmountOff;
import com.lld.shoppingcart.pricing.OrderPercentOff;
import com.lld.shoppingcart.pricing.PricedCart;
import com.lld.shoppingcart.pricing.PricingEngine;
import com.lld.shoppingcart.pricing.Promotion;
import com.lld.shoppingcart.pricing.ShippingPolicy;
import com.lld.shoppingcart.pricing.SpendThresholdOff;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static com.lld.shoppingcart.model.TaxCategory.REDUCED;
import static com.lld.shoppingcart.model.TaxCategory.STANDARD;
import static com.lld.shoppingcart.model.TaxCategory.ZERO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ComponentsTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");
    private static final Product MUG = Product.of("MUG", "Mug", "kitchen", "10.00", STANDARD, 5);
    private static final Product TEA = Product.of("TEA", "Tea", "grocery", "4.00", REDUCED, 10);
    private static final Product COFFEE = Product.of("COFFEE", "Coffee", "grocery", "8.00", REDUCED, 10);
    private static final Product BOOK = Product.of("BOOK", "Book", "books", "20.00", ZERO, 3);
    private static final Product PHONE = Product.of("PHONE", "Phone", "electronics", "300.00", STANDARD, 2);
    private static final Product CASE = Product.of("CASE", "Phone case", "electronics", "20.00", STANDARD, 5);
    private static final ShippingPolicy SHIPPING = new ShippingPolicy(Money.of("5.00"), Money.of("50.00"));

    @Test
    @DisplayName("Money is exact cents: amounts with more than two decimals are refused and percentages round half up")
    void moneyIsExactAndRoundsHalfUp() {
        // When / Then
        assertThatThrownBy(() -> Money.of("10.005")).isInstanceOf(ArithmeticException.class);
        assertThat(Money.of("19.99").times(3)).isEqualTo(Money.of("59.97"));
        assertThat(Money.of("0.05").percent(10)).isEqualTo(Money.of("0.01"));
        assertThat(Money.of("0.04").percent(10)).isEqualTo(Money.ZERO);
        assertThat(Money.of("1.00").percent(new BigDecimal("12.5"))).isEqualTo(Money.of("0.13"));
        assertThat(Money.of("10.00").minus(Money.of("10.01"))).hasToString("-0.01");
    }

    @Test
    @DisplayName("An amount is split in proportion to weights so the parts add up exactly, leftover cents to the largest remainders")
    void allocationAddsUpExactly() {
        // When / Then
        assertThat(Money.of("10.00").allocate(List.of(Money.of("1.00"), Money.of("1.00"), Money.of("1.00"))))
                .containsExactly(Money.of("3.34"), Money.of("3.33"), Money.of("3.33"));
        assertThat(Money.of("0.05").allocate(List.of(Money.of("3.00"), Money.of("1.00"))))
                .containsExactly(Money.of("0.04"), Money.of("0.01"));
        assertThat(Money.of("5.00").allocate(List.of(Money.of("10.00"), Money.of("12.00"), Money.of("20.00"))))
                .containsExactly(Money.of("1.19"), Money.of("1.43"), Money.of("2.38"));
        assertThat(Money.of("1.00").allocate(List.of(Money.ZERO, Money.of("2.00"), Money.ZERO)))
                .containsExactly(Money.ZERO, Money.of("1.00"), Money.ZERO);
        assertThat(Money.of("1.00").allocate(List.of(Money.ZERO, Money.ZERO, Money.ZERO)))
                .containsExactly(Money.of("0.34"), Money.of("0.33"), Money.of("0.33"));
    }

    @Test
    @DisplayName("A cart is an immutable value: each change makes the next version and the old value stays as it was")
    void cartsAreImmutableValuesWithVersions() {
        // Given
        Cart empty = Cart.empty("G1", Owner.guest(), NOW);

        // When
        Cart withItems = empty.edit()
                .put(new CartLine("TEA", 2, Money.of("4.00")))
                .put(new CartLine("MUG", 1, Money.of("10.00")))
                .remember("r1", 2).remember("r2", 2).remember("r3", 2)
                .commit(NOW);

        // Then
        assertThat(empty.version()).isEqualTo(1);
        assertThat(empty.isEmpty()).isTrue();
        assertThat(withItems.version()).isEqualTo(2);
        assertThat(withItems.lines().keySet()).containsExactly("TEA", "MUG");
        assertThat(withItems.recentRequests()).as("only the latest requests are remembered").containsExactly("r2", "r3");
        assertThatThrownBy(() -> withItems.lines().clear()).isInstanceOf(UnsupportedOperationException.class);

        // When
        Cart saved = withItems.edit().save(withItems.line("TEA").orElseThrow()).commit(NOW);
        Cart back = saved.edit().put(saved.savedForLater().get("TEA")).commit(NOW);

        // Then
        assertThat(saved.lines().keySet()).containsExactly("MUG");
        assertThat(saved.savedForLater().keySet()).containsExactly("TEA");
        assertThat(back.lines().keySet()).containsExactly("MUG", "TEA");
        assertThat(back.savedForLater()).isEmpty();
    }

    @Test
    @DisplayName("A cart moves only from ACTIVE, to MERGED or CHECKED_OUT, and never back")
    void cartStatusMovesOnlyFromActive() {
        // Given
        Cart cart = Cart.empty("G1", Owner.guest(), NOW);

        // When
        Cart merged = cart.edit().mergedInto("U1").commit(NOW);

        // Then
        assertThat(merged.status()).isEqualTo(CartStatus.MERGED);
        assertThat(merged.mergedInto()).isEqualTo("U1");
        assertThatThrownBy(() -> merged.edit().status(CartStatus.CHECKED_OUT)).isInstanceOf(IllegalStateException.class);
        assertThat(CartStatus.ACTIVE.canMoveTo(CartStatus.CHECKED_OUT)).isTrue();
        assertThat(CartStatus.CHECKED_OUT.canMoveTo(CartStatus.ACTIVE)).isFalse();
    }

    @Test
    @DisplayName("The store swaps a cart only from the version that was read; of 50 writers starting from one version, one wins")
    void theStoreSwapsOnlyFromTheVersionThatWasRead() {
        // Given
        CartStore store = new CartStore();
        Cart v1 = Cart.empty("C1", Owner.customer("U1"), NOW);
        Cart other = Cart.empty("G2", Owner.guest(), NOW);
        store.insert(v1);
        store.insert(other);
        Cart v2 = v1.edit().addCoupon("SAVE10").commit(NOW);

        // When / Then
        assertThat(store.replace(v1, v2)).isTrue();
        assertThat(store.replace(v1, v1.edit().addCoupon("FIVEOFF").commit(NOW))).as("v1 is gone").isFalse();
        assertThat(store.find("C1")).contains(v2);
        assertThat(store.replaceBoth(other, other.edit().mergedInto("U1").commit(NOW),
                v1, v1.edit().commit(NOW))).as("one of the two is stale, so neither changes").isFalse();
        assertThat(store.find("G2")).contains(other);

        // When
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> writers;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            writers = IntStream.range(0, 50).mapToObj(i -> pool.submit(() -> {
                start.await();
                return store.replace(v2, v2.edit().addCoupon("CODE" + i).commit(NOW));
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(writers.stream().filter(Future::resultNow).count()).isEqualTo(1);
        assertThat(store.find("C1").orElseThrow().version()).isEqualTo(3);
    }

    @Test
    @DisplayName("A category discount is rounded once per line and never reaches other categories")
    void categoryPercentOffRoundsOncePerLine() {
        // Given
        Product cheap = Product.of("CLIP", "Clip", "kitchen", "0.33", STANDARD, 10);
        PricingEngine engine = engine(List.of(new CategoryPercentOff("10% off kitchen", "kitchen", 10)));

        // When
        PricedCart priced = engine.price("C1", 1, List.of(item(cheap, 3), item(MUG, 2), item(TEA, 1)), List.of(), null, NOW);

        // Then
        assertThat(priced.line("CLIP").discount()).as("10% of 0.99, rounded once").isEqualTo(Money.of("0.10"));
        assertThat(priced.line("MUG").discount()).isEqualTo(Money.of("2.00"));
        assertThat(priced.line("TEA").discount()).isEqualTo(Money.ZERO);
        assertThat(priced.offers()).singleElement().satisfies(offer -> assertThat(offer.amount()).isEqualTo(Money.of("2.10")));
    }

    @Test
    @DisplayName("Buy 2, get 1 free makes the cheapest unit of each group of three free; leftover units can take another offer")
    void buyTwoGetOneFreeMakesTheCheapestOfEachGroupFree() {
        // Given
        PricingEngine bogo = engine(List.of(new BuyXGetYFree("Buy 2 groceries, get 1 free", "grocery", 2, 1)));
        PricingEngine bogoThenTenPercent = engine(List.of(new BuyXGetYFree("Buy 2 groceries, get 1 free", "grocery", 2, 1),
                new CategoryPercentOff("10% off groceries", "grocery", 10)));

        // When
        PricedCart twoAndTwo = bogo.price("C1", 1, List.of(item(COFFEE, 2), item(TEA, 2)), List.of(), null, NOW);
        PricedCart threeAndThree = bogo.price("C1", 1, List.of(item(COFFEE, 3), item(TEA, 3)), List.of(), null, NOW);
        PricedCart leftover = bogoThenTenPercent.price("C1", 1, List.of(item(COFFEE, 2), item(TEA, 2)), List.of(), null, NOW);

        // Then
        assertThat(twoAndTwo.line("TEA").discount()).as("8, 8, 4 make a group; the 4 is free").isEqualTo(Money.of("4.00"));
        assertThat(twoAndTwo.line("COFFEE").discount()).isEqualTo(Money.ZERO);
        assertThat(threeAndThree.line("COFFEE").discount()).isEqualTo(Money.of("8.00"));
        assertThat(threeAndThree.line("TEA").discount()).isEqualTo(Money.of("4.00"));
        assertThat(leftover.line("TEA").discount()).as("one tea free, the other 10% off").isEqualTo(Money.of("4.40"));
        assertThat(leftover.line("COFFEE").discount()).as("paid units of a deal get nothing else").isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("A bundle gives its discount once per complete set, shared by the set's units in proportion to price")
    void bundlesNeedEveryProductOfTheSet() {
        // Given
        PricingEngine engine = engine(List.of(new BundleAmountOff("Phone with case: 20.00 off", List.of("PHONE", "CASE"),
                Money.of("20.00"))));

        // When
        PricedCart oneSet = engine.price("C1", 1, List.of(item(PHONE, 2), item(CASE, 1)), List.of(), null, NOW);
        PricedCart twoSets = engine.price("C1", 1, List.of(item(PHONE, 2), item(CASE, 2)), List.of(), null, NOW);
        PricedCart noSet = engine.price("C1", 1, List.of(item(PHONE, 1)), List.of(), null, NOW);

        // Then
        assertThat(oneSet.line("PHONE").discount()).isEqualTo(Money.of("18.75"));
        assertThat(oneSet.line("CASE").discount()).isEqualTo(Money.of("1.25"));
        assertThat(twoSets.discount()).isEqualTo(Money.of("40.00"));
        assertThat(noSet.discount()).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("An order discount is shared over the lines, tax is worked out per line on what it really costs, and lines add up to the total")
    void orderOffersAreSharedOverLinesAndTaxedPerLine() {
        // Given
        PricingEngine engine = engine(List.of(new OrderAmountOff("5.00 off", Money.of("5.00"))));

        // When
        PricedCart priced = engine.price("C1", 1, List.of(item(MUG, 1), item(TEA, 3), item(BOOK, 1)), List.of(), null, NOW);

        // Then
        assertThat(priced.lines()).extracting(line -> line.discount())
                .containsExactly(Money.of("1.19"), Money.of("1.43"), Money.of("2.38"));
        assertThat(priced.lines()).extracting(line -> line.tax())
                .containsExactly(Money.of("1.76"), Money.of("0.53"), Money.ZERO);
        assertThat(priced.subtotal()).isEqualTo(Money.of("42.00"));
        assertThat(priced.shipping()).isEqualTo(Money.of("5.00"));
        assertThat(priced.total()).isEqualTo(Money.of("44.29"));
        Money lines = priced.lines().stream().map(line -> line.total()).reduce(Money.ZERO, Money::plus);
        assertThat(lines.plus(priced.shipping())).isEqualTo(priced.total());
    }

    @Test
    @DisplayName("Spend thresholds use the highest tier reached; percent offers respect their cap; amount offers never exceed the items")
    void orderOfferRules() {
        // Given
        SpendThresholdOff tiers = new SpendThresholdOff("Spend more, save more", List.of(
                new SpendThresholdOff.Tier(Money.of("200.00"), Money.of("15.00")),
                new SpendThresholdOff.Tier(Money.of("100.00"), Money.of("5.00"))));

        // When / Then
        assertThat(tiers.discountOn(Money.of("99.99"))).isEqualTo(Money.ZERO);
        assertThat(tiers.discountOn(Money.of("100.00"))).isEqualTo(Money.of("5.00"));
        assertThat(tiers.discountOn(Money.of("300.00"))).isEqualTo(Money.of("15.00"));
        assertThat(new OrderPercentOff("10% off", 10, Money.of("15.00")).discountOn(Money.of("300.00")))
                .isEqualTo(Money.of("15.00"));
        assertThat(new OrderPercentOff("10% off", 10, null).discountOn(Money.of("300.00"))).isEqualTo(Money.of("30.00"));
        assertThat(new OrderAmountOff("10.00 off", Money.of("10.00")).discountOn(Money.of("8.00"))).isEqualTo(Money.of("8.00"));
        assertThat(SHIPPING.feeFor(Money.of("49.99"), true)).isEqualTo(Money.of("5.00"));
        assertThat(SHIPPING.feeFor(Money.of("50.00"), true)).isEqualTo(Money.ZERO);
        assertThat(SHIPPING.feeFor(Money.ZERO, false)).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("Of 100 checkouts racing for a coupon with 10 uses, exactly 10 count; counting is idempotent per order and can be undone")
    void couponUsesNeverExceedTheirLimit() {
        // Given
        CouponBook book = new CouponBook();
        Coupon limited = Coupon.builder("limited", new OrderAmountOff("4.00 off", Money.of("4.00"))).totalUses(10).build();
        Coupon once = Coupon.builder("ONCE", new OrderAmountOff("3.00 off", Money.of("3.00"))).oncePerCustomer().build();
        book.add(limited);
        book.add(once);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Optional<String>>> attempts;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = IntStream.range(0, 100).mapToObj(i -> pool.submit(() -> {
                start.await();
                return book.redeem(limited, "U" + i, "O" + i);
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(attempts.stream().filter(a -> a.resultNow().isEmpty()).count()).isEqualTo(10);
        assertThat(attempts.stream().map(Future::resultNow).flatMap(Optional::stream).distinct())
                .containsExactly("LIMITED has run out");
        assertThat(book.used("LIMITED")).isEqualTo(10);
        assertThat(book.hasRunOut(limited)).isTrue();

        // When
        String counted = IntStream.range(0, 100).filter(i -> attempts.get(i).resultNow().isEmpty())
                .mapToObj(i -> "O" + i).findFirst().orElseThrow();
        Optional<String> again = book.redeem(limited, "U-any", counted);
        book.release(limited, counted);
        book.release(limited, counted);

        // Then
        assertThat(again).as("the same order counts once").isEmpty();
        assertThat(book.used("LIMITED")).isEqualTo(9);
        assertThat(book.redeem(once, "U1", "O1")).isEmpty();
        assertThat(book.redeem(once, "U1", "O2")).contains("You have already used ONCE");
        assertThat(book.usedBy("ONCE", "U1")).isEqualTo(1);
        assertThat(book.find("  once ")).as("codes ignore case and spaces").contains(once);
    }

    @Test
    @DisplayName("A customer's first order is claimed once: of 20 checkouts at the same moment one is first, and a failed one gives the place back")
    void customersClaimTheirFirstOrderOnce() {
        // Given
        Customer customer = new Customer("U1", "Mira");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> claims;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            claims = IntStream.range(0, 20).mapToObj(i -> pool.submit(() -> {
                start.await();
                return customer.claimFirstOrder("O" + i);
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(claims.stream().filter(Future::resultNow).count()).isEqualTo(1);
        assertThat(customer.hasOrdered()).isTrue();

        // When
        String first = "O" + IntStream.range(0, 20).filter(i -> claims.get(i).resultNow()).findFirst().orElseThrow();
        customer.releaseFirstOrder("O-other");
        boolean sameOrderAgain = customer.claimFirstOrder(first);
        customer.releaseFirstOrder(first);

        // Then
        assertThat(sameOrderAgain).isTrue();
        assertThat(customer.hasOrdered()).isFalse();
        assertThat(customer.claimFirstOrder("O-next")).isTrue();
    }

    @Test
    @DisplayName("The catalogue changes prices, stops selling products and tracks stock; products refuse impossible values")
    void catalogAndProducts() {
        // Given
        Catalog catalog = new Catalog();
        catalog.add(MUG, 7);

        // When
        catalog.changePrice("MUG", Money.of("8.00"));
        catalog.setStock("MUG", 3);

        // Then
        assertThat(catalog.product("MUG").price()).isEqualTo(Money.of("8.00"));
        assertThat(catalog.inStock("MUG")).isEqualTo(3);
        assertThat(catalog.inStock("NOPE")).isZero();

        // When
        catalog.discontinue("MUG");

        // Then
        assertThat(catalog.product("MUG").active()).isFalse();
        assertThatThrownBy(() -> catalog.product("NOPE")).hasMessage("Unknown product NOPE");
        assertThatThrownBy(() -> Product.of("X", "X", "c", "-1.00", TaxCategory.STANDARD, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Product.of("X", "X", "c", "1.00", TaxCategory.STANDARD, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Stock is taken all or nothing: when one product is short, the products already taken are given back")
    void stockIsTakenAllOrNothing() {
        // Given
        Catalog catalog = new Catalog();
        catalog.add(MUG, 5);
        catalog.add(TEA, 2);
        Map<String, Integer> order = new LinkedHashMap<>();
        order.put("MUG", 3);
        order.put("TEA", 3);

        // When
        Optional<Catalog.Shortage> shortage = catalog.take(order);

        // Then
        assertThat(shortage).contains(new Catalog.Shortage(TEA, 2));
        assertThat(shortage.orElseThrow().notice()).isEqualTo("Only 2 of Tea left; please lower the quantity");
        assertThat(catalog.inStock("MUG")).as("mugs taken before the tea ran short are given back").isEqualTo(5);
        assertThat(catalog.inStock("TEA")).isEqualTo(2);

        // When
        order.put("TEA", 2);
        Optional<Catalog.Shortage> none = catalog.take(order);

        // Then
        assertThat(none).isEmpty();
        assertThat(catalog.inStock("MUG")).isEqualTo(2);
        assertThat(catalog.inStock("TEA")).isZero();
        assertThat(catalog.take(Map.of("TEA", 1)).orElseThrow().notice()).isEqualTo("Tea is out of stock");
    }

    @Test
    @DisplayName("Fifty checkouts taking the last ten mugs at the same moment get exactly ten, and stock never goes below zero")
    void stockIsNeverOversold() {
        // Given
        Catalog catalog = new Catalog();
        catalog.add(MUG, 10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Optional<Catalog.Shortage>>> takes;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            takes = IntStream.range(0, 50).mapToObj(i -> pool.submit(() -> {
                start.await();
                return catalog.take(Map.of("MUG", 1));
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(takes).filteredOn(take -> take.resultNow().isEmpty()).hasSize(10);
        assertThat(catalog.inStock("MUG")).isZero();
    }

    private static PricingEngine engine(List<Promotion> automatic) {
        return new PricingEngine(automatic, SHIPPING, new CouponBook());
    }

    private static PricingEngine.Item item(Product product, int quantity) {
        return new PricingEngine.Item(product, quantity);
    }
}
