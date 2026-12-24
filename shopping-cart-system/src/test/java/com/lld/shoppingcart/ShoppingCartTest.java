package com.lld.shoppingcart;

import com.lld.shoppingcart.cart.Cart;
import com.lld.shoppingcart.cart.CartLine;
import com.lld.shoppingcart.cart.CartService;
import com.lld.shoppingcart.cart.CartSettings;
import com.lld.shoppingcart.cart.CartStatus;
import com.lld.shoppingcart.cart.CartStore;
import com.lld.shoppingcart.cart.MergeResult;
import com.lld.shoppingcart.cart.StaleCartException;
import com.lld.shoppingcart.catalog.Catalog;
import com.lld.shoppingcart.checkout.CheckoutRequest;
import com.lld.shoppingcart.checkout.CheckoutService;
import com.lld.shoppingcart.checkout.Order;
import com.lld.shoppingcart.checkout.PriceChangedException;
import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;
import com.lld.shoppingcart.pricing.AppliedOffer;
import com.lld.shoppingcart.pricing.BundleAmountOff;
import com.lld.shoppingcart.pricing.BuyXGetYFree;
import com.lld.shoppingcart.pricing.CategoryPercentOff;
import com.lld.shoppingcart.pricing.FreeShipping;
import com.lld.shoppingcart.pricing.OrderAmountOff;
import com.lld.shoppingcart.pricing.OrderPercentOff;
import com.lld.shoppingcart.pricing.PricedCart;
import com.lld.shoppingcart.pricing.PricedLine;
import com.lld.shoppingcart.pricing.PricingEngine;
import com.lld.shoppingcart.pricing.Promotion;
import com.lld.shoppingcart.pricing.ShippingPolicy;
import com.lld.shoppingcart.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static com.lld.shoppingcart.model.TaxCategory.REDUCED;
import static com.lld.shoppingcart.model.TaxCategory.STANDARD;
import static com.lld.shoppingcart.model.TaxCategory.ZERO;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

class ShoppingCartTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    private final MutableClock clock = new MutableClock(NOW);
    private final AtomicInteger taps = new AtomicInteger();
    private Catalog catalog;
    private CouponBook coupons;
    private CartService carts;
    private CheckoutService checkout;

    @BeforeEach
    void setUp() {
        shop(List.of());
    }

    // ------------------------------------------------------------------ adding and changing items

    @Test
    @DisplayName("Adding items keeps them in the order added, remembers the price seen and makes a new version each time")
    void addingItemsRemembersThePriceAndMakesANewVersion() {
        // Given
        Cart cart = carts.newGuestCart();

        // When
        Cart afterTea = carts.addItem(cart.id(), "TEA", 2, "tap-1");
        carts.addItem(cart.id(), "MUG", 1, "tap-2");
        Cart moreTea = carts.addItem(cart.id(), "TEA", 1, "tap-3");

        // Then
        assertThat(cart.version()).isEqualTo(1);
        assertThat(afterTea.version()).isEqualTo(2);
        assertThat(moreTea.version()).isEqualTo(4);
        assertThat(moreTea.lines().keySet()).containsExactly("TEA", "MUG");
        assertThat(moreTea.line("TEA")).contains(new CartLine("TEA", 3, Money.of("4.00")));
        assertThat(carts.cart(cart.id())).isEqualTo(moreTea);
    }

    @Test
    @DisplayName("Adding checks the per-order limit, stock, whether the product is still sold and the size of the cart")
    void addingChecksLimitsStockAndWhetherTheProductIsSold() {
        // Given
        shop(List.of(), new CartSettings(2, 5, 100, Duration.ofDays(30), 5, Duration.ofHours(1)));
        Cart cart = carts.newGuestCart();
        add(cart, "PHONE", 1);
        catalog.discontinue("BOOK");
        catalog.setStock("COFFEE", 0);

        // When / Then
        assertThatThrownBy(() -> add(cart, "MUG", 0)).hasMessage("Quantity must be at least 1");
        assertThatThrownBy(() -> add(cart, "PHONE", 2)).hasMessage("You can buy at most 2 of Phone");
        assertThatThrownBy(() -> add(cart, "CASE", 4)).hasMessage("Only 3 of Phone case left");
        assertThatThrownBy(() -> add(cart, "COFFEE", 1)).hasMessage("Coffee is out of stock");
        assertThatThrownBy(() -> add(cart, "BOOK", 1)).hasMessage("Book is no longer sold");
        assertThatThrownBy(() -> add(cart, "NOPE", 1)).hasMessage("Unknown product NOPE");

        // When
        add(cart, "CASE", 1);

        // Then
        assertThatThrownBy(() -> add(cart, "MUG", 1)).hasMessage("Your cart is full (2 different products)");
        assertThat(carts.cart(cart.id()).version()).as("refused requests change nothing").isEqualTo(3);
    }

    @Test
    @DisplayName("Ten simultaneous retries of one add tap add the units once; the same tap later changes nothing")
    void aRetriedAddIsCountedOnce() {
        // Given
        Cart cart = carts.newGuestCart();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 10; i++) {
                pool.submit(() -> {
                    start.await();
                    return carts.addItem(cart.id(), "MUG", 1, "tap-1");
                });
            }
            start.countDown();
        }
        Cart afterRetries = carts.cart(cart.id());
        Cart later = carts.addItem(cart.id(), "MUG", 1, "tap-1");

        // Then
        assertThat(afterRetries.quantityOf("MUG")).isEqualTo(1);
        assertThat(afterRetries.version()).isEqualTo(2);
        assertThat(later).isEqualTo(afterRetries);
    }

    @Test
    @DisplayName("Fifty adds from several devices at the same moment are all kept: lost compare-and-sets retry on the server")
    void addsFromSeveralDevicesAtOnceAreAllKept() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart cart = carts.cartOf(mira.id());
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                String sku = i < 40 ? "PEN" : "TEA";
                String tap = "device-tap-" + i;
                pool.submit(() -> {
                    start.await();
                    return carts.addItem(cart.id(), sku, 1, tap);
                });
            }
            start.countDown();
        }
        Cart after = carts.cart(cart.id());

        // Then
        assertThat(after.quantityOf("PEN")).isEqualTo(40);
        assertThat(after.quantityOf("TEA")).isEqualTo(10);
        assertThat(after.version()).isEqualTo(51);
    }

    @Test
    @DisplayName("Setting a quantity needs the version the shopper saw; after a change on another device it is refused with the current cart")
    void settingAQuantityNeedsTheVersionTheShopperSaw() {
        // Given
        Cart cart = carts.newGuestCart();
        Cart seenOnPhone = add(cart, "MUG", 1);
        Cart changedOnLaptop = add(cart, "TEA", 2);

        // When / Then
        assertThatThrownBy(() -> carts.updateQuantity(cart.id(), seenOnPhone.version(), "MUG", 3))
                .isInstanceOfSatisfying(StaleCartException.class, stale -> {
                    assertThat(stale).hasMessage("Your cart was changed on another device; please review it and try again");
                    assertThat(stale.current()).isEqualTo(changedOnLaptop);
                });
        assertThat(carts.cart(cart.id()).quantityOf("MUG")).isEqualTo(1);

        // When
        Cart three = carts.updateQuantity(cart.id(), changedOnLaptop.version(), "MUG", 3);
        Cart withoutTea = carts.updateQuantity(cart.id(), three.version(), "TEA", 0);

        // Then
        assertThat(three.quantityOf("MUG")).isEqualTo(3);
        assertThat(withoutTea.lines().keySet()).containsExactly("MUG");
        assertThatThrownBy(() -> carts.updateQuantity(cart.id(), withoutTea.version(), "TEA", 1))
                .hasMessage("Tea is not in your cart");
        assertThatThrownBy(() -> carts.updateQuantity(cart.id(), withoutTea.version(), "MUG", 6))
                .hasMessage("You can buy at most 5 of Mug");
        assertThatThrownBy(() -> carts.updateQuantity(cart.id(), withoutTea.version(), "MUG", -1))
                .hasMessage("Quantity cannot be negative");
    }

    @Test
    @DisplayName("Removing a product or a code twice is harmless: the second request changes nothing")
    void removingIsIdempotent() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "MUG", 1);
        add(cart, "TEA", 1);
        carts.applyCoupon(cart.id(), "FREESHIP");

        // When
        Cart once = carts.removeItem(cart.id(), "MUG");
        Cart twice = carts.removeItem(cart.id(), "MUG");
        Cart codeOnce = carts.removeCoupon(cart.id(), "freeship");
        Cart codeTwice = carts.removeCoupon(cart.id(), "FREESHIP");

        // Then
        assertThat(once.lines().keySet()).containsExactly("TEA");
        assertThat(twice.version()).isEqualTo(once.version());
        assertThat(codeOnce.coupons()).isEmpty();
        assertThat(codeTwice.version()).isEqualTo(codeOnce.version());
    }

    @Test
    @DisplayName("Saved-for-later products leave the total, and moving one back checks stock and takes today's price")
    void savedForLaterItemsLeaveTheTotalAndComeBackCheckedAgain() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "MUG", 2);
        add(cart, "BOOK", 2);

        // When
        Cart saved = carts.saveForLater(cart.id(), "BOOK");
        Cart savedAgain = carts.saveForLater(cart.id(), "BOOK");

        // Then
        assertThat(saved.lines().keySet()).containsExactly("MUG");
        assertThat(saved.savedForLater().keySet()).containsExactly("BOOK");
        assertThat(savedAgain.version()).isEqualTo(saved.version());
        assertThat(carts.price(cart.id()).subtotal()).isEqualTo(Money.of("20.00"));

        // When
        catalog.setStock("BOOK", 1);

        // Then
        assertThatThrownBy(() -> carts.moveToCart(cart.id(), "BOOK")).hasMessage("Only 1 of Book left");

        // When
        catalog.setStock("BOOK", 100);
        catalog.changePrice("BOOK", Money.of("22.00"));
        Cart back = carts.moveToCart(cart.id(), "BOOK");

        // Then
        assertThat(back.line("BOOK")).contains(new CartLine("BOOK", 2, Money.of("22.00")));
        assertThat(back.savedForLater()).isEmpty();
        assertThat(carts.price(cart.id()).notices()).as("the new price was seen when moving it back").isEmpty();
        assertThat(carts.moveToCart(cart.id(), "BOOK").version()).isEqualTo(back.version());
        assertThatThrownBy(() -> carts.saveForLater(cart.id(), "TEA")).hasMessage("Tea is not in your cart");
    }

    @Test
    @DisplayName("Pricing uses today's prices and tells the shopper what changed: cheaper, dearer, low stock, no longer sold")
    void pricesShowWhatChangedSinceItemsWereAdded() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "MUG", 1);
        add(cart, "TEA", 2);
        add(cart, "CASE", 2);
        add(cart, "BOOK", 1);
        catalog.changePrice("MUG", Money.of("8.00"));
        catalog.changePrice("TEA", Money.of("4.50"));
        catalog.setStock("CASE", 1);
        catalog.discontinue("BOOK");

        // When
        PricedCart priced = carts.price(cart.id());

        // Then
        assertThat(priced.notices()).containsExactly(
                "Mug is now cheaper: 8.00 (was 10.00 when you added it)",
                "Tea now costs 4.50 (was 4.00 when you added it)",
                "Only 1 of Phone case left; please lower the quantity",
                "Book is no longer sold and is not included");
        assertThat(priced.lines()).extracting(PricedLine::sku).containsExactly("MUG", "TEA", "CASE");
        assertThat(priced.subtotal()).isEqualTo(Money.of("57.00"));
        assertThat(priced.tax()).isEqualTo(Money.of("10.05"));
        assertThat(priced.shipping()).isEqualTo(Money.ZERO);
        assertThat(priced.total()).isEqualTo(Money.of("67.05"));
        assertThat(priced.canCheckOut()).isFalse();
        assertConsistent(priced);
    }

    // ------------------------------------------------------------------ offers and coupons

    @Test
    @DisplayName("Automatic item offers never discount a unit twice, so the merchant's order of offers decides which one a unit gets")
    void automaticOffersNeverDiscountAUnitTwice() {
        // Given
        Promotion threeForTwo = new BuyXGetYFree("Buy 2 groceries, get 1 free", "grocery", 2, 1);
        Promotion tenPercent = new CategoryPercentOff("10% off groceries", "grocery", 10);
        shop(List.of(threeForTwo, tenPercent));
        Cart dealFirst = carts.newGuestCart();
        add(dealFirst, "COFFEE", 2);
        add(dealFirst, "TEA", 2);

        // When
        PricedCart priced = carts.price(dealFirst.id());

        // Then
        assertThat(priced.offers()).containsExactly(
                new AppliedOffer("Buy 2 groceries, get 1 free", null, Money.of("4.00")),
                new AppliedOffer("10% off groceries", null, Money.of("0.40")));
        assertThat(priced.line("COFFEE").discount()).as("paid units of the deal").isEqualTo(Money.ZERO);
        assertThat(priced.line("TEA").discount()).as("one free, the other 10% off").isEqualTo(Money.of("4.40"));
        assertThat(priced.total()).isEqualTo(Money.of("25.58"));

        // When
        shop(List.of(tenPercent, threeForTwo));
        Cart percentFirst = carts.newGuestCart();
        add(percentFirst, "COFFEE", 2);
        add(percentFirst, "TEA", 2);
        PricedCart other = carts.price(percentFirst.id());

        // Then
        assertThat(other.offers()).containsExactly(new AppliedOffer("10% off groceries", null, Money.of("2.40")));
        assertThat(other.total()).isEqualTo(Money.of("27.68"));
    }

    @Test
    @DisplayName("Codes are checked each time the cart is priced: start and end dates, minimum spend after item offers, signed in")
    void couponsAreCheckedForDatesSpendAndSignIn() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "MUG", 1);

        // When / Then
        assertThatThrownBy(() -> carts.applyCoupon(cart.id(), "OLD")).hasMessage("This code has expired");
        assertThatThrownBy(() -> carts.applyCoupon(cart.id(), "NOPE")).hasMessage("This code is not valid");

        // When
        for (String code : List.of("SOON", " save10 ", "WELCOME", "ONCE", "SAVE10")) {
            carts.applyCoupon(cart.id(), code);
        }
        PricedCart priced = carts.price(cart.id());

        // Then
        assertThat(carts.cart(cart.id()).coupons()).containsExactly("SOON", "SAVE10", "WELCOME", "ONCE");
        assertThat(priced.rejectedCoupons()).containsExactly(
                entry("SOON", "This code is not active yet"),
                entry("SAVE10", "Add 20.00 more to use this code (minimum 30.00)"),
                entry("WELCOME", "Sign in to use this code"),
                entry("ONCE", "Sign in to use this code"));
        assertThat(priced.appliedCoupons()).isEmpty();

        // When
        add(cart, "MUG", 2);

        // Then
        assertThat(carts.price(cart.id()).appliedCoupons()).containsExactly("SAVE10");
    }

    @Test
    @DisplayName("Some codes depend on the customer: first order only, once per customer, and a limited number of uses in all")
    void couponEligibilityDependsOnTheCustomer() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart first = carts.cartOf(mira.id());
        add(first, "MUG", 3);
        carts.applyCoupon(first.id(), "WELCOME");

        // When
        Order firstOrder = checkoutAsReviewed(first);
        Cart second = carts.cartOf(mira.id());
        add(second, "MUG", 3);
        carts.applyCoupon(second.id(), "WELCOME");
        carts.applyCoupon(second.id(), "ONCE");
        PricedCart secondPriced = carts.price(second.id());
        Order secondOrder = checkoutAsReviewed(second);
        Cart third = carts.cartOf(mira.id());
        add(third, "MUG", 3);
        carts.applyCoupon(third.id(), "ONCE");
        carts.applyCoupon(third.id(), "LIMITED");
        IntStream.range(0, 10).forEach(i -> coupons.redeem(coupons.find("LIMITED").orElseThrow(), "U-other-" + i, "O-other-" + i));

        // Then
        assertThat(firstOrder.coupons()).containsExactly("WELCOME");
        assertThat(secondPriced.rejectedCoupons()).containsExactly(entry("WELCOME", "This code is only for your first order"));
        assertThat(secondOrder.coupons()).containsExactly("ONCE");
        assertThat(carts.price(third.id()).rejectedCoupons()).containsExactly(
                entry("ONCE", "You have already used this code"),
                entry("LIMITED", "This code has run out"));
    }

    @Test
    @DisplayName("One coupon of each kind applies, and the engine picks the combination with the lowest total, explaining the rest")
    void theBestAllowedCombinationOfCouponsIsChosen() {
        // Given
        Cart big = carts.newGuestCart();
        add(big, "BOOK", 3);
        add(big, "MUG", 1);
        Cart small = carts.newGuestCart();
        add(small, "MUG", 3);
        for (Cart cart : List.of(big, small)) {
            for (String code : List.of("SAVE10", "FIVEOFF", "FREESHIP")) {
                carts.applyCoupon(cart.id(), code);
            }
        }

        // When
        PricedCart bigPriced = carts.price(big.id());
        PricedCart smallPriced = carts.price(small.id());

        // Then
        assertThat(bigPriced.appliedCoupons()).containsExactly("SAVE10");
        assertThat(bigPriced.rejectedCoupons()).containsExactly(
                entry("FIVEOFF", "Cannot be combined with SAVE10"),
                entry("FREESHIP", "Gives no extra saving on this cart"));
        assertThat(bigPriced.total()).isEqualTo(Money.of("64.80"));
        assertThat(smallPriced.appliedCoupons()).containsExactly("FIVEOFF", "FREESHIP");
        assertThat(smallPriced.rejectedCoupons()).containsExactly(entry("SAVE10", "Cannot be combined with FIVEOFF"));
        assertThat(smallPriced.total()).isEqualTo(Money.of("30.00"));
        assertThat(smallPriced.savings()).isEqualTo(Money.of("10.00"));
    }

    @Test
    @DisplayName("An exclusive code stands alone, without automatic offers, and is used only when it saves more than everything else")
    void anExclusiveCouponStandsAloneAndOnlyWhenItSavesMore() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "MUG", 3);
        for (String code : List.of("FIVEOFF", "FREESHIP", "HALF")) {
            carts.applyCoupon(cart.id(), code);
        }

        // When
        PricedCart halfWins = carts.price(cart.id());

        // Then
        assertThat(halfWins.appliedCoupons()).containsExactly("HALF");
        assertThat(halfWins.rejectedCoupons()).containsExactly(
                entry("FIVEOFF", "Cannot be combined with HALF"),
                entry("FREESHIP", "Cannot be combined with HALF"));
        assertThat(halfWins.total()).isEqualTo(Money.of("23.00"));

        // When
        shop(List.of(new BuyXGetYFree("Buy 1 tea, get 1 free", "grocery", 1, 1)));
        Cart tea = carts.newGuestCart();
        add(tea, "TEA", 2);
        carts.applyCoupon(tea.id(), "FREESHIP");
        carts.applyCoupon(tea.id(), "HALF");
        PricedCart halfLoses = carts.price(tea.id());

        // Then
        assertThat(halfLoses.appliedCoupons()).containsExactly("FREESHIP");
        assertThat(halfLoses.rejectedCoupons()).containsExactly(entry("HALF", "Your other offers save more"));
        assertThat(halfLoses.offers()).extracting(AppliedOffer::label).containsExactly("Buy 1 tea, get 1 free", "Free delivery");
        assertThat(halfLoses.total()).isEqualTo(Money.of("4.20"));
    }

    @Test
    @DisplayName("An item code only discounts units no automatic offer took: 3 mugs for 25.00, then 20% off the fourth mug")
    void itemCodesOnlyDiscountUnitsNoAutomaticOfferTook() {
        // Given
        shop(List.of(new BundleAmountOff("3 mugs for 25.00", List.of("MUG", "MUG", "MUG"), Money.of("5.00"))));
        Cart mugs = carts.newGuestCart();
        add(mugs, "MUG", 4);
        carts.applyCoupon(mugs.id(), "MUGS20");

        // When
        PricedCart mugsPriced = carts.price(mugs.id());

        // Then
        assertThat(mugsPriced.offers()).containsExactly(
                new AppliedOffer("3 mugs for 25.00", null, Money.of("5.00")),
                new AppliedOffer("20% off kitchen", "MUGS20", Money.of("2.00")));
        assertThat(mugsPriced.line("MUG").discount()).isEqualTo(Money.of("7.00"));
        assertThat(mugsPriced.total()).isEqualTo(Money.of("44.60"));
        assertConsistent(mugsPriced);
    }

    @Test
    @DisplayName("Percentage codes stop at their cap: 10% of 600.00 is 60.00, but SAVE10 gives at most 15.00")
    void percentCodesStopAtTheirCap() {
        // Given
        Cart cart = carts.newGuestCart();
        add(cart, "PHONE", 2);
        carts.applyCoupon(cart.id(), "SAVE10");

        // When
        PricedCart priced = carts.price(cart.id());

        // Then
        assertThat(priced.offers()).containsExactly(new AppliedOffer("10% off your order", "SAVE10", Money.of("15.00")));
        assertThat(priced.total()).isEqualTo(Money.of("702.00"));
    }

    // ------------------------------------------------------------------ signing in

    @Test
    @DisplayName("Signing in folds the guest cart into the account cart: quantities add up within limits, saved items and codes carry over")
    void signingInMergesTheGuestCartWithinLimits() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart mine = carts.cartOf(mira.id());
        add(mine, "PHONE", 1);
        add(mine, "TEA", 2);
        carts.applyCoupon(mine.id(), "FIVEOFF");
        Cart guest = carts.newGuestCart();
        add(guest, "PHONE", 2);
        add(guest, "MUG", 1);
        add(guest, "COFFEE", 1);
        add(guest, "BOOK", 1);
        carts.saveForLater(guest.id(), "BOOK");
        carts.applyCoupon(guest.id(), "FREESHIP");
        carts.applyCoupon(guest.id(), "FIVEOFF");
        catalog.discontinue("COFFEE");

        // When
        MergeResult result = carts.mergeGuestCart(guest.id(), mira.id());

        // Then
        Cart merged = result.cart();
        assertThat(merged.id()).isEqualTo(mine.id());
        assertThat(merged.lines().values()).extracting(CartLine::sku, CartLine::quantity)
                .containsExactly(tuple("PHONE", 2), tuple("TEA", 2), tuple("MUG", 1));
        assertThat(merged.savedForLater().keySet()).containsExactly("BOOK");
        assertThat(merged.coupons()).containsExactly("FIVEOFF", "FREESHIP");
        assertThat(result.notices()).containsExactly(
                "Phone: 2 in your cart (at most 2 per order)",
                "Coffee is no longer sold and was not added");
        assertThat(carts.cart(guest.id()).status()).isEqualTo(CartStatus.MERGED);
        assertThat(carts.cart(guest.id()).mergedInto()).isEqualTo(mira.id());
    }

    @Test
    @DisplayName("Ten simultaneous sign-ins merge a guest cart once, and the same guest cart adds nothing to a second account")
    void aRetriedOrSimultaneousSignInMergesOnce() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Customer noor = carts.registerCustomer("Noor");
        Cart guest = carts.newGuestCart();
        add(guest, "MUG", 2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MergeResult>> signIns;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            signIns = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.await();
                return carts.mergeGuestCart(guest.id(), mira.id());
            })).toList();
            start.countDown();
        }
        MergeResult intoNoor = carts.mergeGuestCart(guest.id(), noor.id());

        // Then
        assertThat(carts.cartOf(mira.id()).quantityOf("MUG")).isEqualTo(2);
        assertThat(signIns).allSatisfy(signIn -> assertThat(signIn.resultNow().cart().quantityOf("MUG")).isEqualTo(2));
        assertThat(signIns.stream().map(signIn -> signIn.resultNow().cart().id()).distinct()).hasSize(1);
        assertThat(intoNoor.cart().isEmpty()).isTrue();
    }

    // ------------------------------------------------------------------ checkout

    @Test
    @DisplayName("Checkout turns the reviewed cart into an order, takes the stock, counts the coupon's use and starts a fresh cart")
    void checkoutTurnsTheReviewedCartIntoAnOrder() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart cart = carts.cartOf(mira.id());
        add(cart, "MUG", 1);
        add(cart, "TEA", 3);
        add(cart, "BOOK", 1);
        carts.applyCoupon(cart.id(), "FIVEOFF");
        PricedCart reviewed = carts.price(cart.id());

        // When
        Order order = checkout.checkout(new CheckoutRequest(cart.id(), reviewed.cartVersion(), reviewed.total(), "order-1"));

        // Then
        assertThat(order.id()).isEqualTo("O1001");
        assertThat(order.total()).isEqualTo(Money.of("44.29"));
        assertThat(order.lines()).isEqualTo(reviewed.lines());
        assertThat(order.lines()).extracting(PricedLine::net)
                .containsExactly(Money.of("8.81"), Money.of("10.57"), Money.of("17.62"));
        assertThat(order.coupons()).containsExactly("FIVEOFF");
        assertThat(carts.cart(cart.id()).status()).isEqualTo(CartStatus.CHECKED_OUT);
        assertThat(coupons.used("FIVEOFF")).isEqualTo(1);
        assertThat(mira.ordersPlaced()).isEqualTo(1);
        assertThat(List.of(catalog.inStock("MUG"), catalog.inStock("TEA"), catalog.inStock("BOOK"))).containsExactly(99, 97, 99);
        Cart next = carts.cartOf(mira.id());
        assertThat(next.id()).isNotEqualTo(cart.id());
        assertThat(next.isEmpty()).isTrue();
    }

    @Test
    @DisplayName("Checkout refuses guests, empty carts, a cart changed since review, stock problems and a total that is no longer the one reviewed")
    void checkoutRefusesWhatTheShopperDidNotReview() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart cart = carts.cartOf(mira.id());
        add(cart, "MUG", 2);
        add(cart, "CASE", 3);
        PricedCart reviewed = carts.price(cart.id());
        Cart guest = carts.newGuestCart();
        add(guest, "MUG", 1);
        Cart empty = carts.cartOf(carts.registerCustomer("Noor").id());

        // When / Then
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(guest.id(), 2, Money.of("17.00"), "k0")))
                .hasMessage("Please sign in to check out");
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(empty.id(), empty.version(), Money.ZERO, "k1")))
                .hasMessage("Your cart is empty");

        // When
        Cart changed = add(cart, "TEA", 1);

        // Then
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(cart.id(), reviewed.cartVersion(), reviewed.total(), "k2")))
                .isInstanceOfSatisfying(StaleCartException.class, stale -> assertThat(stale.current()).isEqualTo(changed));

        // When
        catalog.setStock("CASE", 2);
        PricedCart lowStock = carts.price(cart.id());

        // Then
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(cart.id(), lowStock.cartVersion(), lowStock.total(), "k3")))
                .hasMessage("Please review your cart: Only 2 of Phone case left; please lower the quantity");

        // When
        Cart fixed = carts.updateQuantity(cart.id(), lowStock.cartVersion(), "CASE", 2);
        PricedCart beforePriceChange = carts.price(cart.id());
        catalog.changePrice("MUG", Money.of("12.00"));

        // Then
        assertThat(beforePriceChange.total()).isEqualTo(Money.of("76.20"));
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(cart.id(), fixed.version(), beforePriceChange.total(), "k4")))
                .isInstanceOfSatisfying(PriceChangedException.class, changedPrice -> {
                    assertThat(changedPrice).hasMessage("Prices or offers changed since you reviewed your cart; "
                            + "your total is now 81.00, please review your cart");
                    assertThat(changedPrice.current().total()).isEqualTo(Money.of("81.00"));
                });

        // When
        Order order = checkout.checkout(new CheckoutRequest(cart.id(), fixed.version(), Money.of("81.00"), "k5"));

        // Then
        assertThat(order.total()).isEqualTo(Money.of("81.00"));
    }

    @Test
    @DisplayName("Ten simultaneous retries of one checkout place one order and count the coupon once; the key cannot be reused")
    void retriedCheckoutsPlaceOneOrder() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        Cart cart = carts.cartOf(mira.id());
        add(cart, "MUG", 3);
        carts.applyCoupon(cart.id(), "FIVEOFF");
        PricedCart reviewed = carts.price(cart.id());
        CheckoutRequest request = new CheckoutRequest(cart.id(), reviewed.cartVersion(), reviewed.total(), "order-1");
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Order>> attempts;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.await();
                return checkout.checkout(request);
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(attempts.stream().map(attempt -> attempt.resultNow().id()).distinct()).hasSize(1);
        assertThat(coupons.used("FIVEOFF")).isEqualTo(1);
        assertThat(mira.ordersPlaced()).isEqualTo(1);
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(cart.id(), reviewed.cartVersion(), Money.of("1.00"), "order-1")))
                .hasMessage("Request order-1 was already used for another checkout");
    }

    @Test
    @DisplayName("A checkout racing an edit on another device either orders exactly the reviewed cart or is refused, never a mix")
    void checkoutRacingAnEditNeverOrdersUnreviewedItems() {
        // Given
        List<String> outcomes = new ArrayList<>();

        // When
        for (int i = 0; i < 20; i++) {
            Customer shopper = carts.registerCustomer("Shopper" + i);
            Cart cart = carts.cartOf(shopper.id());
            add(cart, "MUG", 1);
            PricedCart reviewed = carts.price(cart.id());
            CountDownLatch start = new CountDownLatch(1);
            Future<Order> placing;
            Future<Cart> editing;
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                placing = pool.submit(() -> {
                    start.await();
                    return checkout.checkout(new CheckoutRequest(cart.id(), reviewed.cartVersion(), reviewed.total(), "race-" + cart.id()));
                });
                editing = pool.submit(() -> {
                    start.await();
                    return carts.addItem(cart.id(), "TEA", 1, "edit-" + cart.id());
                });
                start.countDown();
            }
            if (placing.state() == Future.State.SUCCESS) {
                outcomes.add(placing.resultNow().lines().stream().map(PricedLine::sku).toList()
                        + " ordered, edit refused: " + editing.exceptionNow().getMessage());
            } else {
                outcomes.add("checkout refused: " + placing.exceptionNow().getClass().getSimpleName()
                        + ", cart now " + editing.resultNow().lines().keySet());
            }
        }

        // Then
        assertThat(outcomes).isSubsetOf(
                "[MUG] ordered, edit refused: This cart has been checked out",
                "checkout refused: StaleCartException, cart now [MUG, TEA]");
        long placed = outcomes.stream().filter(outcome -> outcome.startsWith("[MUG] ordered")).count();
        assertThat(catalog.inStock("MUG")).as("stock taken by a checkout that then lost is given back")
                .isEqualTo(100 - (int) placed);
    }

    @Test
    @DisplayName("Ten shoppers check out the last phone at the same moment: one order, the others are told it sold out")
    void theLastUnitIsSoldOnlyOnce() {
        // Given
        catalog.setStock("PHONE", 1);
        List<CheckoutRequest> requests = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            Cart cart = carts.cartOf(carts.registerCustomer("Shopper" + i).id());
            add(cart, "TEA", 1);
            add(cart, "PHONE", 1);
            requests.add(reviewedRequest(cart, "order-" + i));
        }

        // When
        List<Future<Order>> attempts = race(requests);

        // Then
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.SUCCESS).hasSize(1);
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.FAILED).hasSize(9)
                .allSatisfy(attempt -> assertThat(attempt.exceptionNow())
                        .hasMessage("Please review your cart: Phone is out of stock"));
        assertThat(catalog.inStock("PHONE")).isZero();
        assertThat(catalog.inStock("TEA")).as("tea taken before the phone ran short is given back").isEqualTo(99);
    }

    @Test
    @DisplayName("Thirty shoppers race to check out with a code limited to 10 uses: exactly 10 get it, the others see the new total")
    void aCouponWithLimitedUsesIsNeverOverRedeemed() {
        // Given
        List<CheckoutRequest> requests = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            Cart cart = carts.cartOf(carts.registerCustomer("Shopper" + i).id());
            add(cart, "MUG", 2);
            carts.applyCoupon(cart.id(), "LIMITED");
            requests.add(reviewedRequest(cart, "order-" + i));
        }

        // When
        List<Future<Order>> attempts = race(requests);

        // Then
        assertThat(requests).allSatisfy(request -> assertThat(request.expectedTotal()).isEqualTo(Money.of("24.20")));
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.SUCCESS).hasSize(10)
                .allSatisfy(attempt -> assertThat(attempt.resultNow().coupons()).containsExactly("LIMITED"));
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.FAILED).hasSize(20)
                .allSatisfy(attempt -> assertThat(attempt.exceptionNow()).isInstanceOfSatisfying(PriceChangedException.class,
                        lost -> {
                            // lost the race at the counter, or the code had already run out when pricing started
                            assertThat(lost.getMessage()).isIn(
                                    "LIMITED has run out; your total is now 29.00, please review your cart",
                                    "Prices or offers changed since you reviewed your cart; your total is now 29.00, "
                                            + "please review your cart");
                            assertThat(lost.current().rejectedCoupons()).containsExactly(entry("LIMITED", "This code has run out"));
                        }));
        assertThat(coupons.used("LIMITED")).isEqualTo(10);

        // When
        List<Order> retried = new ArrayList<>();
        for (int i = 0; i < attempts.size(); i++) {
            if (attempts.get(i).state() == Future.State.FAILED) {
                PricedCart again = carts.price(requests.get(i).cartId());
                retried.add(checkout.checkout(new CheckoutRequest(again.cartId(), again.cartVersion(), again.total(), "retry-" + i)));
            }
        }

        // Then
        assertThat(retried).hasSize(20).allSatisfy(order -> {
            assertThat(order.total()).isEqualTo(Money.of("29.00"));
            assertThat(order.coupons()).isEmpty();
        });
        assertThat(coupons.used("LIMITED")).isEqualTo(10);
        assertThat(catalog.inStock("MUG")).isEqualTo(40);
    }

    // ------------------------------------------------------------------ housekeeping and safety

    @Test
    @DisplayName("A shopper who loses the race for the last use of a code is shown a total they can then really pay")
    void theTotalShownAfterALostRaceCanBePaid() {
        // Given
        coupons.add(Coupon.builder("NEWMUG", new CategoryPercentOff("New here: 20% off kitchen", "kitchen", 20)).firstOrderOnly().build());
        List<Cart> shoppers = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            Cart cart = carts.cartOf(carts.registerCustomer("Shopper" + i).id());
            add(cart, "MUG", 1);
            carts.applyCoupon(cart.id(), "NEWMUG");
            shoppers.add(carts.applyCoupon(cart.id(), "LIMITED"));
        }

        // When
        List<Future<Order>> attempts = race(shoppers.stream().map(cart -> reviewedRequest(cart, "race-" + cart.id())).toList());

        // Then
        for (Future<Order> attempt : attempts) {
            if (attempt.state() == Future.State.FAILED) {
                PricedCart shown = ((PriceChangedException) attempt.exceptionNow()).current();
                assertThat(shown.appliedCoupons()).containsExactly("NEWMUG");
                assertThat(checkout.checkout(new CheckoutRequest(shown.cartId(), shown.cartVersion(), shown.total(),
                        "again-" + shown.cartId())).total()).isEqualTo(shown.total());
            }
        }
        assertThat(attempts).filteredOn(attempt -> attempt.state() == Future.State.SUCCESS).hasSize(10);
    }

    @Test
    @DisplayName("Idle guest carts and old checked-out carts are deleted after 30 days; customers' active carts and orders stay")
    void idleCartsArePurged() {
        // Given
        Cart idleGuest = carts.newGuestCart();
        Customer mira = carts.registerCustomer("Mira");
        Cart checkedOut = carts.cartOf(mira.id());
        add(checkedOut, "MUG", 1);
        Order order = checkoutAsReviewed(checkedOut);
        Cart active = carts.cartOf(mira.id());
        add(active, "TEA", 1);
        clock.advance(Duration.ofDays(29));
        Cart busyGuest = carts.newGuestCart();
        add(busyGuest, "TEA", 1);
        clock.advance(Duration.ofDays(1));

        // When
        int purged = carts.purgeIdleCarts();

        // Then
        assertThat(purged).isEqualTo(2);
        assertThatThrownBy(() -> carts.cart(idleGuest.id())).hasMessage("Unknown cart " + idleGuest.id());
        assertThatThrownBy(() -> carts.cart(checkedOut.id())).hasMessage("Unknown cart " + checkedOut.id());
        assertThat(carts.cart(busyGuest.id()).quantityOf("TEA")).isEqualTo(1);
        assertThat(carts.cartOf(mira.id()).id()).isEqualTo(active.id());
        assertThat(checkout.order(order.id())).isEqualTo(order);
    }

    @Test
    @DisplayName("After five unknown codes a cart must wait an hour before trying more codes, which slows down guessing")
    void tooManyUnknownCodesSlowDownGuessing() {
        // Given
        Cart cart = carts.newGuestCart();
        for (int i = 0; i < 5; i++) {
            String guess = "GUESS" + i;
            assertThatThrownBy(() -> carts.applyCoupon(cart.id(), guess)).hasMessage("This code is not valid");
        }

        // When / Then
        assertThatThrownBy(() -> carts.applyCoupon(cart.id(), "SAVE10")).hasMessage("Too many invalid codes; please try again later");
        assertThat(carts.applyCoupon(carts.newGuestCart().id(), "SAVE10").coupons()).as("other carts can still add codes")
                .containsExactly("SAVE10");

        // When
        clock.advance(Duration.ofHours(1));

        // Then
        assertThat(carts.applyCoupon(cart.id(), "SAVE10").coupons()).containsExactly("SAVE10");
    }

    @Test
    @DisplayName("Forty guesses sent at the same moment count one by one: five are looked up, the others must wait")
    void aBurstOfGuessesIsCountedOneByOne() {
        // Given
        Cart cart = carts.newGuestCart();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Cart>> guesses;

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            guesses = IntStream.range(0, 40).mapToObj(i -> pool.submit(() -> {
                start.await();
                return carts.applyCoupon(cart.id(), "GUESS" + i);
            })).toList();
            start.countDown();
        }

        // Then
        assertThat(guesses).filteredOn(guess -> guess.exceptionNow().getMessage().equals("This code is not valid")).hasSize(5);
    }

    @Test
    @DisplayName("A merged guest cart and a checked-out cart can no longer be changed or checked out")
    void closedCartsCannotBeChanged() {
        // Given
        Cart guest = carts.newGuestCart();
        add(guest, "MUG", 1);
        Customer mira = carts.registerCustomer("Mira");
        carts.mergeGuestCart(guest.id(), mira.id());
        Cart mine = carts.cartOf(mira.id());
        Order order = checkoutAsReviewed(mine);
        long closedVersion = carts.cart(mine.id()).version();

        // When / Then
        assertThatThrownBy(() -> add(guest, "TEA", 1)).hasMessage("This cart was moved to your account when you signed in");
        assertThatThrownBy(() -> carts.applyCoupon(guest.id(), "SAVE10"))
                .hasMessage("This cart was moved to your account when you signed in");
        assertThatThrownBy(() -> add(mine, "TEA", 1)).hasMessage("This cart has been checked out");
        assertThatThrownBy(() -> carts.updateQuantity(mine.id(), closedVersion, "MUG", 2)).hasMessage("This cart has been checked out");
        assertThatThrownBy(() -> carts.removeItem(mine.id(), "MUG")).hasMessage("This cart has been checked out");
        assertThat(carts.price(mine.id()).canCheckOut()).isFalse();
        assertThatThrownBy(() -> checkout.checkout(new CheckoutRequest(mine.id(), closedVersion, order.total(), "again")))
                .hasMessage("This cart has already been checked out");
    }

    @Test
    @DisplayName("Under random concurrent adds, retries, removals, moves, codes, quantity changes and pricing, the cart stays consistent")
    void randomConcurrentShoppingKeepsTheCartConsistent() {
        // Given
        Customer mira = carts.registerCustomer("Mira");
        String cartId = carts.cartOf(mira.id()).id();
        Set<String> penTaps = ConcurrentHashMap.newKeySet();
        AtomicInteger unexpected = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int thread = 0; thread < 8; thread++) {
                int t = thread;
                pool.submit(() -> {
                    start.await();
                    Random random = new Random(t);
                    for (int step = 0; step < 200; step++) {
                        try {
                            randomStep(random, cartId, "t" + t + "-s" + step, penTaps);
                        } catch (CartException refusedOrLostARace) {
                            // limits, a stale version or a missing line: exactly what concurrent shoppers see
                        } catch (RuntimeException e) {
                            unexpected.incrementAndGet();
                        }
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        Cart cart = carts.cart(cartId);
        assertThat(unexpected).hasValue(0);
        assertThat(cart.quantityOf("PEN")).as("one unit per distinct tap, retries ignored").isEqualTo(penTaps.size());
        assertThat(cart.quantityOf("MUG")).isLessThanOrEqualTo(5);
        assertThat(cart.coupons()).doesNotHaveDuplicates().hasSizeLessThanOrEqualTo(5);
        assertThat(cart.lines().keySet()).filteredOn(cart.savedForLater()::containsKey).isEmpty();
        assertConsistent(carts.price(cartId));
    }

    // ------------------------------------------------------------------ helpers

    private void shop(List<Promotion> automatic) {
        shop(automatic, CartSettings.defaults());
    }

    private void shop(List<Promotion> automatic, CartSettings settings) {
        catalog = new Catalog();
        catalog.add(Product.of("MUG", "Mug", "kitchen", "10.00", STANDARD, 5), 100);
        catalog.add(Product.of("TEA", "Tea", "grocery", "4.00", REDUCED, 10), 100);
        catalog.add(Product.of("COFFEE", "Coffee", "grocery", "8.00", REDUCED, 10), 100);
        catalog.add(Product.of("BOOK", "Book", "books", "20.00", ZERO, 3), 100);
        catalog.add(Product.of("PHONE", "Phone", "electronics", "300.00", STANDARD, 2), 5);
        catalog.add(Product.of("CASE", "Phone case", "electronics", "20.00", STANDARD, 5), 3);
        catalog.add(Product.of("PEN", "Pen", "stationery", "1.00", STANDARD, 1_000), 10_000);
        coupons = new CouponBook();
        coupons.add(Coupon.builder("SAVE10", new OrderPercentOff("10% off your order", 10, Money.of("15.00")))
                .minimumSpend("30.00").build());
        coupons.add(Coupon.builder("FIVEOFF", new OrderAmountOff("5.00 off your order", Money.of("5.00")))
                .minimumSpend("20.00").build());
        coupons.add(Coupon.builder("FREESHIP", new FreeShipping("Free delivery")).build());
        coupons.add(Coupon.builder("WELCOME", new OrderAmountOff("Welcome: 8.00 off", Money.of("8.00"))).firstOrderOnly().build());
        coupons.add(Coupon.builder("HALF", new OrderPercentOff("Half price on everything", 50, null)).exclusive().build());
        coupons.add(Coupon.builder("MUGS20", new CategoryPercentOff("20% off kitchen", "kitchen", 20)).build());
        coupons.add(Coupon.builder("ONCE", new OrderAmountOff("3.00 off", Money.of("3.00"))).oncePerCustomer().build());
        coupons.add(Coupon.builder("LIMITED", new OrderAmountOff("Launch offer: 4.00 off", Money.of("4.00"))).totalUses(10).build());
        coupons.add(Coupon.builder("OLD", new OrderAmountOff("Summer: 2.00 off", Money.of("2.00")))
                .validBetween(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofDays(1))).build());
        coupons.add(Coupon.builder("SOON", new OrderAmountOff("Winter: 2.00 off", Money.of("2.00")))
                .validBetween(NOW.plus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(30))).build());
        CartStore store = new CartStore();
        PricingEngine engine = new PricingEngine(automatic, new ShippingPolicy(Money.of("5.00"), Money.of("50.00")), coupons);
        carts = new CartService(settings, clock, catalog, engine, coupons, store);
        checkout = new CheckoutService(clock, catalog, carts, store, coupons);
    }

    private Cart add(Cart cart, String sku, int quantity) {
        return carts.addItem(cart.id(), sku, quantity, "tap-" + taps.incrementAndGet());
    }

    /** Prices the cart as the shopper sees it and places the order with that version and total. */
    private Order checkoutAsReviewed(Cart cart) {
        return checkout.checkout(reviewedRequest(cart, "checkout-" + taps.incrementAndGet()));
    }

    /** The checkout request the app sends after showing the shopper the cart priced now. */
    private CheckoutRequest reviewedRequest(Cart cart, String idempotencyKey) {
        PricedCart reviewed = carts.price(cart.id());
        return new CheckoutRequest(cart.id(), reviewed.cartVersion(), reviewed.total(), idempotencyKey);
    }

    /** Sends every request at the same moment, each on its own virtual thread, and waits for all of them. */
    private List<Future<Order>> race(List<CheckoutRequest> requests) {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Order>> attempts;
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            attempts = requests.stream().map(request -> pool.submit(() -> {
                start.await();
                return checkout.checkout(request);
            })).toList();
            start.countDown();
        }
        return attempts;
    }

    /** Lines add up: items minus discounts are the nets, and nets plus tax plus delivery are the total. */
    private static void assertConsistent(PricedCart priced) {
        Money nets = priced.lines().stream().map(PricedLine::net).reduce(Money.ZERO, Money::plus);
        Money discounts = priced.lines().stream().map(PricedLine::discount).reduce(Money.ZERO, Money::plus);
        Money lineTotals = priced.lines().stream().map(PricedLine::total).reduce(Money.ZERO, Money::plus);
        assertThat(discounts).isEqualTo(priced.discount());
        assertThat(priced.subtotal().minus(priced.discount())).isEqualTo(nets);
        assertThat(lineTotals.plus(priced.shipping())).isEqualTo(priced.total());
        assertThat(priced.lines()).allSatisfy(line -> assertThat(line.net().isNegative()).isFalse());
    }

    private void randomStep(Random random, String cartId, String tap, Set<String> penTaps) {
        switch (random.nextInt(8)) {
            case 0 -> {
                carts.addItem(cartId, "PEN", 1, "pen-" + tap);
                penTaps.add("pen-" + tap);
                if (random.nextBoolean()) {
                    carts.addItem(cartId, "PEN", 1, "pen-" + tap); // the app timed out and sent the tap again
                }
            }
            case 1 -> carts.addItem(cartId, random.nextBoolean() ? "MUG" : "TEA", 1, "item-" + tap);
            case 2 -> carts.removeItem(cartId, random.nextBoolean() ? "MUG" : "TEA");
            case 3 -> {
                if (random.nextBoolean()) {
                    carts.saveForLater(cartId, "MUG");
                } else {
                    carts.moveToCart(cartId, "MUG");
                }
            }
            case 4 -> {
                String code = List.of("SAVE10", "FIVEOFF", "FREESHIP").get(random.nextInt(3));
                if (random.nextBoolean()) {
                    carts.applyCoupon(cartId, code);
                } else {
                    carts.removeCoupon(cartId, code);
                }
            }
            case 5 -> {
                Cart seen = carts.cart(cartId);
                carts.updateQuantity(cartId, seen.version(), "TEA", random.nextInt(4));
            }
            default -> assertConsistent(carts.price(cartId));
        }
    }
}
