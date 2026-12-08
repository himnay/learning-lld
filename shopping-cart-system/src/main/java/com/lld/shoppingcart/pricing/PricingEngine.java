package com.lld.shoppingcart.pricing;

import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.model.Money;
import com.lld.shoppingcart.model.Product;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Prices a cart. The order of work is fixed:
 * <ol>
 *   <li>item offers, automatic ones in the merchant's order and then item coupons; each unit gets at most one;</li>
 *   <li>order offers on the items' total after item offers, automatic first, each shared out over the lines in
 *       proportion to what they cost so far (so line totals always add up to the order total);</li>
 *   <li>delivery, free above a threshold or with a shipping coupon;</li>
 *   <li>tax per line on what the line costs after all discounts.</li>
 * </ol>
 * Coupons follow stacking rules: one coupon per kind (item, order, shipping), and an exclusive coupon stands alone,
 * without automatic offers. Among the allowed combinations of the cart's coupons the engine picks the one with the
 * lowest total, so the shopper never has to work out which codes to remove.
 */
public final class PricingEngine {

    /** A product and how many of it to price. */
    public record Item(Product product, int quantity) {
    }

    private record Evaluation(List<PricedLine> lines, List<AppliedOffer> offers, Money itemsAfterItemOffers,
                              Money subtotal, Money discount, Money shipping, Money tax, Money total) {
    }

    private final List<Promotion> automatic;
    private final ShippingPolicy shipping;
    private final CouponBook coupons;

    public PricingEngine(List<Promotion> automatic, ShippingPolicy shipping, CouponBook coupons) {
        if (automatic.stream().anyMatch(promotion -> promotion.scope() == Promotion.Scope.SHIPPING)) {
            throw new IllegalArgumentException("Automatic free delivery is the shipping policy's threshold");
        }
        this.automatic = List.copyOf(automatic);
        this.shipping = shipping;
        this.coupons = coupons;
    }

    /**
     * @param customer the signed-in customer, or null for a guest
     * @param codes    coupon codes in the order they were added to the cart
     */
    public PricedCart price(String cartId, long cartVersion, List<Item> items, List<String> codes, Customer customer,
                            Instant now) {
        Evaluation automaticOnly = evaluate(items, List.of(), true);
        Map<String, String> reasons = new LinkedHashMap<>();
        List<Coupon> usable = new ArrayList<>();
        for (String code : codes) {
            Optional<Coupon> coupon = coupons.find(code);
            String problem = coupon.isEmpty() ? "This code is not valid"
                    : problem(coupon.get(), customer, automaticOnly.itemsAfterItemOffers(), now);
            if (problem == null) {
                usable.add(coupon.get());
            } else {
                reasons.put(code, problem);
            }
        }

        Evaluation best = automaticOnly;
        List<Coupon> chosen = List.of();
        for (List<Coupon> combination : combinations(usable)) {
            boolean exclusive = combination.stream().anyMatch(Coupon::exclusive);
            Evaluation candidate = evaluate(items, combination, !exclusive);
            int byTotal = candidate.total().compareTo(best.total());
            if (byTotal < 0 || (byTotal == 0 && combination.size() < chosen.size())) {
                best = candidate;
                chosen = combination;
            }
        }
        for (Coupon coupon : usable) {
            if (!chosen.contains(coupon)) {
                reasons.put(coupon.code(), whyNotChosen(coupon, chosen));
            }
        }

        Map<String, String> rejected = new LinkedHashMap<>();
        for (String code : codes) {
            if (reasons.containsKey(code)) {
                rejected.put(code, reasons.get(code));
            }
        }
        return new PricedCart(cartId, cartVersion, best.lines(), best.offers(),
                chosen.stream().map(Coupon::code).toList(), rejected, best.subtotal(), best.discount(),
                best.shipping(), best.tax(), best.total(), List.of(), !best.lines().isEmpty());
    }

    /** Why a coupon cannot be used at all on this cart now, or null if it can. */
    private String problem(Coupon coupon, Customer customer, Money itemsAfterItemOffers, Instant now) {
        if (!coupon.hasStarted(now)) {
            return "This code is not active yet";
        }
        if (coupon.hasEnded(now)) {
            return "This code has expired";
        }
        if ((coupon.firstOrderOnly() || coupon.perCustomerLimit() > 0) && customer == null) {
            return "Sign in to use this code";
        }
        if (coupon.firstOrderOnly() && customer.hasOrdered()) {
            return "This code is only for your first order";
        }
        if (coupon.perCustomerLimit() > 0 && coupons.usedBy(coupon.code(), customer.id()) >= coupon.perCustomerLimit()) {
            return "You have already used this code";
        }
        if (coupons.hasRunOut(coupon)) {
            return "This code has run out";
        }
        if (itemsAfterItemOffers.isLessThan(coupon.minimumSpend())) {
            return "Add " + coupon.minimumSpend().minus(itemsAfterItemOffers) + " more to use this code (minimum "
                    + coupon.minimumSpend() + ")";
        }
        return null;
    }

    private static String whyNotChosen(Coupon coupon, List<Coupon> chosen) {
        for (Coupon other : chosen) {
            if (other.exclusive() || other.scope() == coupon.scope()) {
                return "Cannot be combined with " + other.code();
            }
        }
        return coupon.exclusive() ? "Your other offers save more" : "Gives no extra saving on this cart";
    }

    /** Every non-empty set of coupons allowed together: one per kind, and an exclusive coupon only alone. */
    private static List<List<Coupon>> combinations(List<Coupon> usable) {
        List<List<Coupon>> result = new ArrayList<>();
        for (int mask = 1; mask < 1 << usable.size(); mask++) {
            List<Coupon> set = new ArrayList<>();
            Set<Promotion.Scope> scopes = EnumSet.noneOf(Promotion.Scope.class);
            boolean allowed = true;
            for (int i = 0; i < usable.size() && allowed; i++) {
                if ((mask & (1 << i)) != 0) {
                    Coupon coupon = usable.get(i);
                    allowed = scopes.add(coupon.scope());
                    set.add(coupon);
                }
            }
            if (allowed && (set.size() == 1 || set.stream().noneMatch(Coupon::exclusive))) {
                result.add(List.copyOf(set));
            }
        }
        return result;
    }

    private Evaluation evaluate(List<Item> items, List<Coupon> couponSet, boolean withAutomatic) {
        List<Unit> units = new ArrayList<>();
        for (int line = 0; line < items.size(); line++) {
            for (int i = 0; i < items.get(line).quantity(); i++) {
                units.add(new Unit(line, items.get(line).product()));
            }
        }
        List<AppliedOffer> offers = new ArrayList<>();

        for (Applicable offer : offersFor(couponSet, withAutomatic, Promotion.Scope.ITEM)) {
            Money discount = ((ItemPromotion) offer.promotion()).apply(units);
            if (discount.isPositive()) {
                offers.add(new AppliedOffer(offer.promotion().label(), offer.code(), discount));
            }
        }
        Money[] subtotal = new Money[items.size()];
        Money[] discount = new Money[items.size()];
        Money[] net = new Money[items.size()];
        for (int line = 0; line < items.size(); line++) {
            subtotal[line] = items.get(line).product().price().times(items.get(line).quantity());
            discount[line] = Money.ZERO;
        }
        for (Unit unit : units) {
            discount[unit.line()] = discount[unit.line()].plus(unit.discount());
        }
        for (int line = 0; line < items.size(); line++) {
            net[line] = subtotal[line].minus(discount[line]);
        }
        Money itemsAfterItemOffers = sum(net);

        for (Applicable offer : offersFor(couponSet, withAutomatic, Promotion.Scope.ORDER)) {
            Money off = ((OrderPromotion) offer.promotion()).discountOn(sum(net));
            if (off.isPositive()) {
                List<Money> shares = off.allocate(List.of(net));
                for (int line = 0; line < net.length; line++) {
                    net[line] = net[line].minus(shares.get(line));
                    discount[line] = discount[line].plus(shares.get(line));
                }
                offers.add(new AppliedOffer(offer.promotion().label(), offer.code(), off));
            }
        }

        Money itemsTotal = sum(net);
        Money delivery = shipping.feeFor(itemsTotal, !items.isEmpty());
        if (delivery.isPositive()) {
            for (Applicable offer : offersFor(couponSet, withAutomatic, Promotion.Scope.SHIPPING)) {
                offers.add(new AppliedOffer(offer.promotion().label(), offer.code(), delivery));
                delivery = Money.ZERO;
            }
        }

        List<PricedLine> lines = new ArrayList<>();
        Money tax = Money.ZERO;
        for (int line = 0; line < items.size(); line++) {
            Product product = items.get(line).product();
            Money lineTax = product.taxCategory().taxOn(net[line]);
            tax = tax.plus(lineTax);
            lines.add(new PricedLine(product.sku(), product.name(), items.get(line).quantity(), product.price(),
                    subtotal[line], discount[line], net[line], lineTax));
        }
        return new Evaluation(lines, offers, itemsAfterItemOffers, sum(subtotal), sum(discount), delivery, tax,
                itemsTotal.plus(delivery).plus(tax));
    }

    private record Applicable(Promotion promotion, String code) {
    }

    /** Automatic offers of this kind (in the merchant's order), then the coupons of this kind. */
    private List<Applicable> offersFor(List<Coupon> couponSet, boolean withAutomatic, Promotion.Scope scope) {
        List<Applicable> offers = new ArrayList<>();
        if (withAutomatic) {
            automatic.stream().filter(promotion -> promotion.scope() == scope)
                    .forEach(promotion -> offers.add(new Applicable(promotion, null)));
        }
        couponSet.stream().filter(coupon -> coupon.scope() == scope)
                .forEach(coupon -> offers.add(new Applicable(coupon.promotion(), coupon.code())));
        return offers;
    }

    private static Money sum(Money[] amounts) {
        Money total = Money.ZERO;
        for (Money amount : amounts) {
            total = total.plus(amount);
        }
        return total;
    }
}
