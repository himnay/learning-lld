package com.lld.shoppingcart.coupon;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coupon definitions and how often each was used. A use is counted when an order is placed, not when a code is
 * typed into a cart, and counting is atomic per coupon, so a code limited to 10 uses is used exactly 10 times
 * however many shoppers check out at once. Counting is idempotent per order and can be undone if the checkout
 * fails afterwards.
 */
public final class CouponBook {

    private static final class Usage {
        int used;
        final Map<String, Integer> byCustomer = new HashMap<>();
        final Map<String, String> customerOfOrder = new HashMap<>();
    }

    private final Map<String, Coupon> coupons = new ConcurrentHashMap<>();
    private final Map<String, Usage> usage = new ConcurrentHashMap<>();

    public void add(Coupon coupon) {
        coupons.put(coupon.code(), coupon);
    }

    public Optional<Coupon> find(String code) {
        return Optional.ofNullable(coupons.get(Coupon.normalise(code)));
    }

    public int used(String code) {
        Usage counts = usage.get(Coupon.normalise(code));
        if (counts == null) {
            return 0;
        }
        synchronized (counts) {
            return counts.used;
        }
    }

    public int usedBy(String code, String customerId) {
        Usage counts = usage.get(Coupon.normalise(code));
        if (counts == null || customerId == null) {
            return 0;
        }
        synchronized (counts) {
            return counts.byCustomer.getOrDefault(customerId, 0);
        }
    }

    public boolean hasRunOut(Coupon coupon) {
        return coupon.totalLimit() > 0 && used(coupon.code()) >= coupon.totalLimit();
    }

    /** Counts one use of the coupon by this order. Returns the reason if it cannot; counting twice is harmless. */
    public Optional<String> redeem(Coupon coupon, String customerId, String orderId) {
        Usage counts = usage.computeIfAbsent(coupon.code(), code -> new Usage());
        synchronized (counts) {
            if (counts.customerOfOrder.containsKey(orderId)) {
                return Optional.empty();
            }
            if (coupon.totalLimit() > 0 && counts.used >= coupon.totalLimit()) {
                return Optional.of(coupon.code() + " has run out");
            }
            int byThisCustomer = counts.byCustomer.getOrDefault(customerId, 0);
            if (coupon.perCustomerLimit() > 0 && byThisCustomer >= coupon.perCustomerLimit()) {
                return Optional.of("You have already used " + coupon.code());
            }
            counts.used++;
            counts.byCustomer.put(customerId, byThisCustomer + 1);
            counts.customerOfOrder.put(orderId, customerId);
            return Optional.empty();
        }
    }

    /** Undoes this order's use, if it was counted. */
    public void release(Coupon coupon, String orderId) {
        Usage counts = usage.get(coupon.code());
        if (counts == null) {
            return;
        }
        synchronized (counts) {
            String customerId = counts.customerOfOrder.remove(orderId);
            if (customerId != null) {
                counts.used--;
                counts.byCustomer.merge(customerId, -1, Integer::sum);
            }
        }
    }
}
