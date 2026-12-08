package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.model.Money;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A cart priced now: lines, offers applied, coupons that did not apply and why, totals, and notices about
 * changes since the shopper added things (prices, stock). Checkout needs {@code canCheckOut}.
 */
public record PricedCart(String cartId, long cartVersion, List<PricedLine> lines, List<AppliedOffer> offers,
                         List<String> appliedCoupons, Map<String, String> rejectedCoupons, Money subtotal,
                         Money discount, Money shipping, Money tax, Money total, List<String> notices,
                         boolean canCheckOut) {

    public PricedCart {
        lines = List.copyOf(lines);
        offers = List.copyOf(offers);
        appliedCoupons = List.copyOf(appliedCoupons);
        rejectedCoupons = Collections.unmodifiableMap(new LinkedHashMap<>(rejectedCoupons));
        notices = List.copyOf(notices);
    }

    public PricedCart withReview(List<String> newNotices, boolean checkoutAllowed) {
        return new PricedCart(cartId, cartVersion, lines, offers, appliedCoupons, rejectedCoupons, subtotal, discount,
                shipping, tax, total, newNotices, checkoutAllowed);
    }

    /** Everything the offers saved, delivery included. */
    public Money savings() {
        return offers.stream().map(AppliedOffer::amount).reduce(Money.ZERO, Money::plus);
    }

    public PricedLine line(String sku) {
        return lines.stream().filter(line -> line.sku().equals(sku)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException(sku + " is not priced in this cart"));
    }

    public String describe() {
        StringBuilder text = new StringBuilder();
        for (PricedLine line : lines) {
            text.append(String.format("  %2d x %-22s %8s", line.quantity(), line.name(), line.subtotal()));
            if (line.discount().isPositive()) {
                text.append(String.format("  -%s", line.discount()));
            }
            text.append(System.lineSeparator());
        }
        for (AppliedOffer offer : offers) {
            text.append(String.format("     %-34s -%s%n",
                    offer.isCoupon() ? offer.label() + " (" + offer.couponCode() + ")" : offer.label(), offer.amount()));
        }
        rejectedCoupons.forEach((code, reason) -> text.append(String.format("     %s not applied: %s%n", code, reason)));
        text.append(String.format("     %-34s %9s%n", "Items after offers", subtotal.minus(discount)));
        text.append(String.format("     %-34s %9s%n", "Delivery", shipping));
        text.append(String.format("     %-34s %9s%n", "Tax", tax));
        text.append(String.format("     %-34s %9s", "Total", total));
        for (String notice : notices) {
            text.append(System.lineSeparator()).append("     ! ").append(notice);
        }
        return text.toString();
    }
}
