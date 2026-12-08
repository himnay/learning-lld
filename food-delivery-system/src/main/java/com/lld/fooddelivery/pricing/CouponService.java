package com.lld.fooddelivery.pricing;

import com.lld.fooddelivery.FoodDeliveryException;
import com.lld.fooddelivery.model.Money;

import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coupon rules and usage limits. {@link #evaluate} checks eligibility and computes the discount without
 * side effects (used for quotes); {@link #redeem} atomically counts a use when an order is placed, so a
 * limited coupon is never over-redeemed, and {@link #release} gives the use back if the order fails or
 * is cancelled free of charge. Both are idempotent per order.
 */
public final class CouponService {

    private static final class Usage {
        int total;
        final Map<String, Integer> byCustomer = new HashMap<>();
        final Map<String, String> customerByOrder = new HashMap<>();
    }

    private final Map<String, Coupon> coupons = new ConcurrentHashMap<>();
    private final Map<String, Usage> usage = new ConcurrentHashMap<>();

    public void define(Coupon coupon) {
        String code = normalise(coupon.code());
        if (coupons.putIfAbsent(code, coupon) != null) {
            throw new FoodDeliveryException("Coupon " + code + " already exists");
        }
        usage.put(code, new Usage());
    }

    public Discount evaluate(String code, String customerId, String restaurantId, Money subtotal, Money deliveryFee,
                             boolean firstOrder, Instant now) {
        String key = normalise(code);
        Coupon coupon = coupon(key);
        if (now.isBefore(coupon.validFrom()) || !now.isBefore(coupon.validUntil())) {
            throw new FoodDeliveryException("Coupon " + key + " is not valid right now");
        }
        if (coupon.restaurantId() != null && !coupon.restaurantId().equals(restaurantId)) {
            throw new FoodDeliveryException("Coupon " + key + " is not valid at this restaurant");
        }
        if (coupon.firstOrderOnly() && !firstOrder) {
            throw new FoodDeliveryException("Coupon " + key + " is only for your first order");
        }
        if (subtotal.isLessThan(coupon.minSubtotal())) {
            throw new FoodDeliveryException("Add " + coupon.minSubtotal().minus(subtotal) + " more to use coupon " + key);
        }
        Usage used = usage.get(key);
        synchronized (used) {
            checkLimits(key, coupon, used, customerId);
        }
        return switch (coupon.rule()) {
            case DiscountRule.PercentOff off -> new Discount(subtotal.percent(off.percent()).min(off.cap()), Money.ZERO);
            case DiscountRule.FlatOff off -> new Discount(off.amount().min(subtotal), Money.ZERO);
            case DiscountRule.FreeDelivery free -> new Discount(Money.ZERO, deliveryFee);
        };
    }

    /** Counts one use of the coupon for this order, or fails if a limit is reached. Repeating is a no-op. */
    public void redeem(String code, String customerId, String orderId) {
        String key = normalise(code);
        Coupon coupon = coupon(key);
        Usage used = usage.get(key);
        synchronized (used) {
            if (used.customerByOrder.containsKey(orderId)) {
                return;
            }
            checkLimits(key, coupon, used, customerId);
            used.total++;
            used.byCustomer.merge(customerId, 1, Integer::sum);
            used.customerByOrder.put(orderId, customerId);
        }
    }

    /** Gives back the use counted for this order, if any. Repeating is a no-op. */
    public void release(String code, String orderId) {
        Usage used = usage.get(normalise(code));
        if (used == null) {
            return;
        }
        synchronized (used) {
            String customerId = used.customerByOrder.remove(orderId);
            if (customerId != null) {
                used.total--;
                used.byCustomer.merge(customerId, -1, Integer::sum);
            }
        }
    }

    public int timesUsed(String code) {
        Usage used = usage.get(normalise(code));
        synchronized (used) {
            return used.total;
        }
    }

    private static void checkLimits(String key, Coupon coupon, Usage used, String customerId) {
        if (coupon.totalLimit() > 0 && used.total >= coupon.totalLimit()) {
            throw new FoodDeliveryException("Coupon " + key + " has been fully used");
        }
        if (coupon.perCustomerLimit() > 0 && used.byCustomer.getOrDefault(customerId, 0) >= coupon.perCustomerLimit()) {
            throw new FoodDeliveryException("You have already used coupon " + key);
        }
    }

    private Coupon coupon(String key) {
        Coupon coupon = coupons.get(key);
        if (coupon == null) {
            throw new FoodDeliveryException("Coupon " + key + " does not exist");
        }
        return coupon;
    }

    private static String normalise(String code) {
        return code.trim().toUpperCase(Locale.ROOT);
    }
}
