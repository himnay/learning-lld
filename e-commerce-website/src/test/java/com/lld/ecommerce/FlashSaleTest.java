package com.lld.ecommerce;

import com.lld.ecommerce.checkout.CheckoutResult;
import com.lld.ecommerce.checkout.CheckoutStatus;
import com.lld.ecommerce.flashsale.ClaimStatus;
import com.lld.ecommerce.flashsale.ClaimView;
import com.lld.ecommerce.flashsale.FlashSale;
import com.lld.ecommerce.model.Money;
import com.lld.ecommerce.order.LineView;
import com.lld.ecommerce.order.OrderView;
import com.lld.ecommerce.order.ShipmentView;
import com.lld.ecommerce.support.TestShop;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.lld.ecommerce.support.TestShop.BOSTON;
import static com.lld.ecommerce.support.TestShop.START;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class FlashSaleTest {

    private static final String SOLD_OUT = "Sold out for now: unpaid claims expire after a few minutes, so units may come back";

    private final TestShop t = new TestShop();

    @Test
    @DisplayName("Four hundred buyers rush fifty units: exactly fifty get a claim, and the rest are told it is sold out")
    void aFlashSaleNeverOversells() throws Exception {
        // Given
        t.shop.inventory.receive("CONSOLE", "EAST", 100);
        t.schedule("drop", 50, 1, Duration.ofHours(1));

        // When
        List<Object> outcomes = TestShop.race(400, i -> t.shop.flashSales.claim("drop", "buyer" + i));

        // Then
        assertThat(outcomes).filteredOn(ClaimView.class::isInstance).hasSize(50);
        assertThat(outcomes).filteredOn(Throwable.class::isInstance)
                .extracting(outcome -> ((Throwable) outcome).getMessage())
                .hasSize(350)
                .containsOnly(SOLD_OUT);
        assertThat(t.shop.flashSales.sale("drop").unclaimed()).isZero();
        assertThat(t.available("CONSOLE")).isEqualTo(70);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("One customer tapping ten times at once gets one unit: the rate limit stops seven taps and the per-customer limit two")
    void oneCustomerGetsOneUnitHoweverOftenTheyTap() throws Exception {
        // Given
        t.schedule("drop", 10, 1, Duration.ofHours(1));

        // When
        List<Object> outcomes = TestShop.race(10, i -> t.shop.flashSales.claim("drop", "ann"));

        // Then
        assertThat(outcomes).filteredOn(ClaimView.class::isInstance).hasSize(1);
        assertThat(outcomes).filteredOn(Throwable.class::isInstance)
                .extracting(outcome -> ((Throwable) outcome).getMessage())
                .containsOnly("Too many attempts; please wait a moment and try again",
                        "The limit is 1 per customer, and you already have 1")
                .filteredOn(message -> message.startsWith("Too many")).hasSize(7);
        assertThat(t.shop.flashSales.sale("drop").unclaimed()).isEqualTo(9);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Claims are taken only while the sale is open")
    void claimsOnlyWhileTheSaleIsOpen() {
        // Given
        t.shop.flashSales.schedule(new FlashSale("evening", "CONSOLE", Money.of("299.00"),
                START.plus(Duration.ofHours(1)), START.plus(Duration.ofHours(2)), 5, 1));

        // When
        Throwable early = catchThrowable(() -> t.shop.flashSales.claim("evening", "ann"));
        t.clock.advance(Duration.ofMinutes(90));
        ClaimView during = t.shop.flashSales.claim("evening", "bob");
        t.clock.advance(Duration.ofMinutes(30));
        Throwable late = catchThrowable(() -> t.shop.flashSales.claim("evening", "cy"));

        // Then
        assertThat(early).hasMessage("The sale starts at 2026-12-01 10:00 UTC");
        assertThat(during.status()).isEqualTo(ClaimStatus.ACTIVE);
        assertThat(late).hasMessage("The sale has ended");
    }

    @Test
    @DisplayName("A claim nobody checks out expires after five minutes, and its unit goes to the next buyer")
    void anAbandonedClaimComesBack() {
        // Given
        t.schedule("drop", 1, 1, Duration.ofHours(1));
        ClaimView ann = t.shop.flashSales.claim("drop", "ann");
        Throwable soldOut = catchThrowable(() -> t.shop.flashSales.claim("drop", "bob"));
        t.clock.advance(Duration.ofMinutes(5));

        // When
        t.tick();
        ClaimView bob = t.shop.flashSales.claim("drop", "bob");

        // Then
        assertThat(soldOut).hasMessage(SOLD_OUT);
        assertThat(t.shop.flashSales.claim(ann.id()).status()).isEqualTo(ClaimStatus.EXPIRED);
        assertThat(bob.status()).isEqualTo(ClaimStatus.ACTIVE);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A claim is checked out at the sale price, with ordinary items alongside, and its unit leaves the sale's pool")
    void aClaimIsBoughtAtTheSalePrice() {
        // Given
        t.schedule("drop", 5, 1, Duration.ofHours(1));
        ClaimView claim = t.shop.flashSales.claim("drop", "ann");

        // When
        CheckoutResult result = t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, claim.id(), t.line("CABLE", 2)));

        // Then
        OrderView order = t.order(result);
        assertThat(order.line("CONSOLE")).extracting(LineView::unitPrice, LineView::quantity, LineView::flashSale)
                .containsExactly(Money.of("299.00"), 1, true);
        assertThat(order.total()).isEqualTo(Money.of("313.98"));
        assertThat(order.shipments()).extracting(ShipmentView::warehouseId).containsExactly("EAST");
        assertThat(t.shop.flashSales.claim(claim.id()).status()).isEqualTo(ClaimStatus.SPENT);
        assertThat(t.shop.inventory.poolUnits("sale-drop")).isEqualTo(4);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A claim whose checkout waits on a slow card provider does not expire, so the buyer keeps the unit")
    void aClaimInCheckoutCannotExpire() {
        // Given
        t.schedule("drop", 1, 1, Duration.ofHours(1));
        ClaimView claim = t.shop.flashSales.claim("drop", "ann");
        t.payments.timeOutNext(1, false);
        CheckoutResult pending = t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, claim.id()));
        t.clock.advance(Duration.ofMinutes(6));

        // When
        t.shop.flashSales.expireClaims();
        ClaimStatus afterSweep = t.shop.flashSales.claim(claim.id()).status();
        t.tick();

        // Then
        assertThat(pending.status()).isEqualTo(CheckoutStatus.PENDING);
        assertThat(afterSweep).isEqualTo(ClaimStatus.CHECKING_OUT);
        assertThat(t.shop.flashSales.claim(claim.id()).status()).isEqualTo(ClaimStatus.SPENT);
        assertThat(t.shop.orders.forCheckout(t.shop.flashSales.claim(claim.id()).checkoutId()))
                .hasValueSatisfying(order -> assertThat(order.total()).isEqualTo(Money.of("299.00")));
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A declined card gives the claim back, so the buyer can try another card before it expires")
    void aDeclinedCardGivesTheClaimBack() {
        // Given
        t.schedule("drop", 1, 1, Duration.ofHours(1));
        ClaimView claim = t.shop.flashSales.claim("drop", "ann");
        t.payments.declineNext(1);
        Throwable declined = catchThrowable(() -> t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, claim.id())));
        ClaimStatus afterDecline = t.shop.flashSales.claim(claim.id()).status();

        // When
        CheckoutResult second = t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, claim.id()));

        // Then
        assertThat(declined).isInstanceOf(PaymentDeclinedException.class);
        assertThat(afterDecline).isEqualTo(ClaimStatus.ACTIVE);
        assertThat(second.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(t.shop.flashSales.claim(claim.id()).status()).isEqualTo(ClaimStatus.SPENT);
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("A claim works only for its customer, only before it expires, and not with the same product in the cart")
    void aClaimHasRules() {
        // Given
        t.schedule("drop", 2, 1, Duration.ofHours(1));
        ClaimView ann = t.shop.flashSales.claim("drop", "ann");

        // When
        Throwable stolen = catchThrowable(() -> t.shop.checkout.checkout(t.requestWithClaim("bob", BOSTON, ann.id())));
        Throwable twice = catchThrowable(() -> t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, ann.id(), t.line("CONSOLE", 1))));
        ClaimStatus afterRefusal = t.shop.flashSales.claim(ann.id()).status();
        t.clock.advance(Duration.ofMinutes(5));
        Throwable expired = catchThrowable(() -> t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, ann.id())));

        // Then
        assertThat(stolen).hasMessage("You have no flash-sale claim " + ann.id());
        assertThat(twice).hasMessage("CONSOLE is on flash sale: buy it with the claim alone, one per claim");
        assertThat(afterRefusal).isEqualTo(ClaimStatus.ACTIVE);
        assertThat(expired).hasMessage("Flash-sale claim " + ann.id() + " has expired");
        assertThat(t.payments.holdsPlaced()).isZero();
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("When the sale ends, unclaimed units return to ordinary stock at once, and open claims follow as they expire")
    void theEndOfTheSaleReturnsUnits() {
        // Given
        t.schedule("drop", 15, 1, Duration.ofMinutes(2));
        int ordinaryDuringSale = t.available("CONSOLE");
        ClaimView ann = t.shop.flashSales.claim("drop", "ann");
        t.shop.flashSales.claim("drop", "bob");
        t.shop.flashSales.claim("drop", "cy");
        t.shop.checkout.checkout(t.requestWithClaim("ann", BOSTON, ann.id()));
        t.clock.advance(Duration.ofMinutes(2));

        // When
        t.tick();
        int afterEnd = t.available("CONSOLE");
        t.clock.advance(Duration.ofMinutes(5));
        t.tick();

        // Then
        assertThat(ordinaryDuringSale).isEqualTo(5);
        assertThat(afterEnd).isEqualTo(17);
        assertThat(t.available("CONSOLE")).isEqualTo(19);
        assertThat(t.shop.flashSales.sale("drop").ended()).isTrue();
        assertThat(t.shop.inventory.poolUnits("sale-drop")).isZero();
        assertThat(t.shop.check()).isEmpty();
    }

    @Test
    @DisplayName("Units set aside for a sale cannot be bought at the ordinary price")
    void saleUnitsAreSetAside() {
        // Given
        t.schedule("drop", 15, 1, Duration.ofHours(1));

        // When
        Throwable six = catchThrowable(() -> t.buy("ann", BOSTON, t.line("CONSOLE", 6)));
        CheckoutResult five = t.buy("bob", BOSTON, t.line("CONSOLE", 5));

        // Then
        assertThat(six).hasMessage("Not enough stock: CONSOLE (6 wanted, 5 left)");
        assertThat(five.status()).isEqualTo(CheckoutStatus.CONFIRMED);
        assertThat(t.available("CONSOLE")).isZero();
        assertThat(t.shop.flashSales.sale("drop").unclaimed()).isEqualTo(15);
    }

    @Test
    @DisplayName("A sale cannot promise more units than the warehouses have free")
    void aSaleNeedsTheStock() {
        // When
        Throwable tooBig = catchThrowable(() -> t.schedule("drop", 21, 1, Duration.ofHours(1)));

        // Then
        assertThat(tooBig).hasMessage("Not enough stock: CONSOLE (21 wanted, 20 left)");
        assertThat(t.available("CONSOLE")).isEqualTo(20);
    }
}
