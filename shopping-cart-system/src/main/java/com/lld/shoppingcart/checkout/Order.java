package com.lld.shoppingcart.checkout;

import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.pricing.AppliedOffer;
import com.lld.shoppingcart.pricing.PricedCart;
import com.lld.shoppingcart.pricing.PricedLine;

import java.time.Instant;
import java.util.List;

/**
 * The cart frozen at checkout: every line with its own share of the discounts and tax, so the order never
 * depends on later price or offer changes, and a partial return can refund exactly what a line cost.
 */
public record Order(String id, String customerId, String cartId, long cartVersion, List<PricedLine> lines,
                    List<AppliedOffer> offers, List<String> coupons, Money subtotal, Money discount, Money shipping,
                    Money tax, Money total, Instant placedAt) {

    public Order {
        lines = List.copyOf(lines);
        offers = List.copyOf(offers);
        coupons = List.copyOf(coupons);
    }

    static Order from(String id, String customerId, PricedCart priced, Instant placedAt) {
        return new Order(id, customerId, priced.cartId(), priced.cartVersion(), priced.lines(), priced.offers(),
                priced.appliedCoupons(), priced.subtotal(), priced.discount(), priced.shipping(), priced.tax(),
                priced.total(), placedAt);
    }
}
