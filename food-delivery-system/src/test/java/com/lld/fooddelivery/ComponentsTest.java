package com.lld.fooddelivery;

import com.lld.fooddelivery.dispatch.BalancedAssignmentStrategy;
import com.lld.fooddelivery.dispatch.Candidate;
import com.lld.fooddelivery.dispatch.DeliveryPartner;
import com.lld.fooddelivery.dispatch.DispatchRequest;
import com.lld.fooddelivery.dispatch.DispatchService;
import com.lld.fooddelivery.dispatch.NearestPartnerStrategy;
import com.lld.fooddelivery.dispatch.OfferListener;
import com.lld.fooddelivery.geo.GeoPoint;
import com.lld.fooddelivery.geo.GridIndex;
import com.lld.fooddelivery.geo.TravelEstimator;
import com.lld.fooddelivery.model.Money;
import com.lld.fooddelivery.model.OpeningHours;
import com.lld.fooddelivery.pricing.Coupon;
import com.lld.fooddelivery.pricing.CouponService;
import com.lld.fooddelivery.pricing.DeliveryFeePolicy;
import com.lld.fooddelivery.pricing.Discount;
import com.lld.fooddelivery.pricing.DiscountRule.FlatOff;
import com.lld.fooddelivery.pricing.DiscountRule.FreeDelivery;
import com.lld.fooddelivery.pricing.DiscountRule.PercentOff;
import com.lld.fooddelivery.pricing.PriceBreakdown;
import com.lld.fooddelivery.pricing.PriceCalculator;
import com.lld.fooddelivery.pricing.SurgePolicy;
import com.lld.fooddelivery.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class ComponentsTest {

    private static final GeoPoint CENTER = new GeoPoint(52.5200, 13.4050);
    private static final Instant NOW = Instant.parse("2026-06-05T11:00:00Z");
    private static final Money DELIVERY = Money.of("3.00");

    @Test
    @DisplayName("Haversine distance matches a known city pair and offsets land where expected")
    void haversineDistanceMatchesAKnownCityPairAndOffsetsLandWhereExpected() {
        // Given
        GeoPoint london = new GeoPoint(51.5074, -0.1278);
        GeoPoint paris = new GeoPoint(48.8566, 2.3522);

        // When
        double distance = london.distanceKm(paris);
        GeoPoint moved = CENTER.offsetKm(3, 4);

        // Then
        assertThat(distance).isCloseTo(343.56, within(0.01));
        assertThat(CENTER.distanceKm(moved)).isCloseTo(5.0, within(0.01));
        assertThatThrownBy(() -> new GeoPoint(91, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Grid index returns only points inside the radius, nearest first, and follows moves")
    void gridIndexReturnsOnlyPointsInsideTheRadiusNearestFirstAndFollowsMoves() {
        // Given
        GridIndex index = new GridIndex(0.01);
        index.put("near", CENTER.offsetKm(0.5, 0));
        index.put("mid", CENTER.offsetKm(0, -1.5));
        index.put("edge", CENTER.offsetKm(-2.5, 0));
        index.put("far", CENTER.offsetKm(6, 0));

        // When
        List<GridIndex.Hit> hits = index.within(CENTER, 3);

        // Then
        assertThat(hits).extracting(GridIndex.Hit::id).containsExactly("near", "mid", "edge");

        // When
        index.put("far", CENTER.offsetKm(1, 0));
        index.remove("near");

        // Then
        assertThat(index.within(CENTER, 3)).extracting(GridIndex.Hit::id).containsExactly("far", "mid", "edge");
        assertThat(index.size()).isEqualTo(3);
    }

    @Test
    @DisplayName("Grid index finds neighbours on both sides of the antimeridian")
    void gridIndexFindsNeighboursOnBothSidesOfTheAntimeridian() {
        // Given
        GridIndex index = new GridIndex(0.01);
        index.put("east", new GeoPoint(0, 179.999));
        index.put("west", new GeoPoint(0, -179.999));

        // When
        List<GridIndex.Hit> hits = index.within(new GeoPoint(0, 179.9995), 1);

        // Then
        assertThat(hits).extracting(GridIndex.Hit::id).containsExactly("east", "west");
    }

    @Test
    @DisplayName("Opening hours can span midnight in the restaurant's time zone")
    void openingHoursCanSpanMidnightInTheRestaurantsTimeZone() {
        // Given
        OpeningHours lateNight = OpeningHours.daily("18:00", "02:00", "Europe/Berlin");

        // When / Then
        assertThat(lateNight.isOpenAt(Instant.parse("2026-06-05T15:59:00Z"))).isFalse(); // 17:59 in Berlin
        assertThat(lateNight.isOpenAt(Instant.parse("2026-06-05T16:00:00Z"))).isTrue();  // 18:00
        assertThat(lateNight.isOpenAt(Instant.parse("2026-06-05T22:30:00Z"))).isTrue();  // 00:30 the next day
        assertThat(lateNight.isOpenAt(Instant.parse("2026-06-06T00:00:00Z"))).isFalse(); // 02:00
        assertThat(OpeningHours.daily("00:00", "00:00", "UTC").isOpenAt(NOW)).isTrue();
    }

    @Test
    @DisplayName("Delivery fee grows per started kilometre, scales with surge, and small orders pay extra")
    void deliveryFeeGrowsPerStartedKilometreScalesWithSurgeAndSmallOrdersPayExtra() {
        // Given
        DeliveryFeePolicy fees = DeliveryFeePolicy.standard();

        // When / Then
        assertThat(fees.deliveryFee(1.2, 100)).isEqualTo(Money.of("2.00"));
        assertThat(fees.deliveryFee(2.0, 100)).isEqualTo(Money.of("2.00"));
        assertThat(fees.deliveryFee(5.2, 100)).isEqualTo(Money.of("4.00"));
        assertThat(fees.deliveryFee(5.2, 150)).isEqualTo(Money.of("6.00"));
        assertThat(fees.smallOrderFee(Money.of("9.99"))).isEqualTo(Money.of("1.50"));
        assertThat(fees.smallOrderFee(Money.of("10.00"))).isEqualTo(Money.ZERO);
    }

    @Test
    @DisplayName("Surge steps up with waiting orders per available partner and is capped")
    void surgeStepsUpWithWaitingOrdersPerAvailablePartnerAndIsCapped() {
        // Given
        SurgePolicy surge = SurgePolicy.standard();

        // When / Then
        assertThat(surge.percentFor(0, 0)).isEqualTo(100);
        assertThat(surge.percentFor(2, 4)).isEqualTo(100);
        assertThat(surge.percentFor(4, 4)).isEqualTo(125);
        assertThat(surge.percentFor(6, 4)).isEqualTo(150);
        assertThat(surge.percentFor(9, 0)).isEqualTo(200);
        assertThat(new SurgePolicy(150).percentFor(9, 0)).isEqualTo(150);
    }

    @Test
    @DisplayName("Tax is charged on the discounted food and fees are added after it")
    void taxIsChargedOnTheDiscountedFoodAndFeesAreAddedAfterIt() {
        // Given
        PriceCalculator calculator = new PriceCalculator(DeliveryFeePolicy.standard(), 5);
        Discount fiveOff = new Discount(Money.of("5.00"), Money.ZERO);

        // When
        PriceBreakdown price = calculator.price(Money.of("21.50"), DELIVERY, 100, fiveOff, Money.of("2.00"));

        // Then
        assertThat(price.tax()).isEqualTo(Money.of("0.83"));       // 5% of 16.50, rounded half-up
        assertThat(price.foodTotal()).isEqualTo(Money.of("17.33"));
        assertThat(price.total()).isEqualTo(Money.of("22.33"));
    }

    @Test
    @DisplayName("Coupon rules are checked before any discount is given")
    void couponRulesAreCheckedBeforeAnyDiscountIsGiven() {
        // Given
        CouponService coupons = new CouponService();
        coupons.define(Coupon.builder("HALF", new PercentOff(50, Money.of("10.00"))).minSubtotal("15.00").build());
        coupons.define(Coupon.builder("FLAT5", new FlatOff(Money.of("5.00"))).onlyAt("r1").build());
        coupons.define(Coupon.builder("FREEDEL", new FreeDelivery()).firstOrderOnly().build());
        coupons.define(Coupon.builder("OLD", new FlatOff(Money.of("1.00")))
                .validBetween(NOW.minus(Duration.ofDays(10)), NOW).build());

        // When / Then
        assertThat(coupons.evaluate("half", "c1", "r1", Money.of("16.00"), DELIVERY, false, NOW))
                .isEqualTo(new Discount(Money.of("8.00"), Money.ZERO));
        assertThat(coupons.evaluate("HALF", "c1", "r1", Money.of("30.00"), DELIVERY, false, NOW).items())
                .isEqualTo(Money.of("10.00"));
        assertThatThrownBy(() -> coupons.evaluate("HALF", "c1", "r1", Money.of("12.00"), DELIVERY, false, NOW))
                .hasMessage("Add 3.00 more to use coupon HALF");
        assertThat(coupons.evaluate("FLAT5", "c1", "r1", Money.of("3.00"), DELIVERY, false, NOW).items())
                .isEqualTo(Money.of("3.00"));
        assertThatThrownBy(() -> coupons.evaluate("FLAT5", "c1", "r2", Money.of("30.00"), DELIVERY, false, NOW))
                .hasMessage("Coupon FLAT5 is not valid at this restaurant");
        assertThat(coupons.evaluate("FREEDEL", "c1", "r1", Money.of("20.00"), DELIVERY, true, NOW))
                .isEqualTo(new Discount(Money.ZERO, DELIVERY));
        assertThatThrownBy(() -> coupons.evaluate("FREEDEL", "c1", "r1", Money.of("20.00"), DELIVERY, false, NOW))
                .hasMessage("Coupon FREEDEL is only for your first order");
        assertThatThrownBy(() -> coupons.evaluate("OLD", "c1", "r1", Money.of("20.00"), DELIVERY, false, NOW))
                .hasMessage("Coupon OLD is not valid right now");
        assertThatThrownBy(() -> coupons.evaluate("NOPE", "c1", "r1", Money.of("20.00"), DELIVERY, false, NOW))
                .hasMessage("Coupon NOPE does not exist");
    }

    @Test
    @DisplayName("A limited coupon is never redeemed more often than its limit, even under concurrency")
    void aLimitedCouponIsNeverRedeemedMoreOftenThanItsLimitEvenUnderConcurrency() {
        // Given
        CouponService coupons = new CouponService();
        coupons.define(Coupon.builder("LAUNCH", new FlatOff(Money.of("2.00"))).totalLimit(10).build());
        AtomicInteger redeemed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 50; i++) {
                int n = i;
                pool.submit(() -> {
                    start.await();
                    try {
                        coupons.redeem("LAUNCH", "c" + n, "o" + n);
                        redeemed.incrementAndGet();
                    } catch (FoodDeliveryException fullyUsed) {
                        // expected for 40 of the 50 customers
                    }
                    return null;
                });
            }
            start.countDown();
        }

        // Then
        assertThat(redeemed).hasValue(10);
        assertThat(coupons.timesUsed("LAUNCH")).isEqualTo(10);
    }

    @Test
    @DisplayName("Redeeming is idempotent per order and releasing gives the use back")
    void redeemingIsIdempotentPerOrderAndReleasingGivesTheUseBack() {
        // Given
        CouponService coupons = new CouponService();
        coupons.define(Coupon.builder("ONCE", new FlatOff(Money.of("2.00"))).perCustomerLimit(1).build());

        // When
        coupons.redeem("ONCE", "c1", "o1");
        coupons.redeem("ONCE", "c1", "o1"); // retry of the same order

        // Then
        assertThat(coupons.timesUsed("ONCE")).isEqualTo(1);
        assertThatThrownBy(() -> coupons.redeem("ONCE", "c1", "o2")).hasMessage("You have already used coupon ONCE");

        // When
        coupons.release("ONCE", "o1");
        coupons.release("ONCE", "o1");
        coupons.redeem("ONCE", "c1", "o2");

        // Then
        assertThat(coupons.timesUsed("ONCE")).isEqualTo(1);
    }

    @Test
    @DisplayName("Nearest strategy picks the closest partner; balanced picks the one who arrives as the food is ready")
    void nearestStrategyPicksTheClosestPartnerBalancedPicksTheOneWhoArrivesAsTheFoodIsReady() {
        // Given
        DispatchService dispatch = new DispatchService(new MutableClock(NOW), TravelEstimator.cityRiding(),
                new NearestPartnerStrategy(), List.of(3.0), Duration.ofSeconds(30), OfferListener.none());
        DispatchRequest request = new DispatchRequest("o1", CENTER, CENTER.offsetKm(2, 0),
                NOW.plus(Duration.ofMinutes(15)), NOW);
        Candidate close = candidate(dispatch, "Close", 0.5, 2, 1);    // waits 13 min at the counter
        Candidate timely = candidate(dispatch, "Timely", 4.0, 15, 20); // arrives as the food is ready
        Candidate late = candidate(dispatch, "Late", 8.0, 30, 60);     // food waits 15 min
        List<Candidate> all = List.of(late, timely, close);

        // When
        List<Candidate> nearest = new NearestPartnerStrategy().rank(request, all, NOW);
        List<Candidate> balanced = new BalancedAssignmentStrategy(0.2).rank(request, all, NOW);

        // Then
        assertThat(nearest).extracting(c -> c.partner().name()).containsExactly("Close", "Timely", "Late");
        assertThat(balanced).extracting(c -> c.partner().name()).containsExactly("Timely", "Close", "Late");
    }

    private static Candidate candidate(DispatchService dispatch, String name, double km, int minutesAway, int idleMinutes) {
        DeliveryPartner partner = dispatch.registerPartner(name);
        return new Candidate(partner, km, Duration.ofMinutes(minutesAway), Duration.ofMinutes(idleMinutes));
    }
}
