package com.lld.shoppingcart.cart;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A cart as one immutable value with a version. Every change makes a new value with the next version, and the
 * store swaps it in only if the stored version is still the one the change started from (optimistic locking).
 * Products keep the order they were added in.
 */
public record Cart(String id, Owner owner, CartStatus status, long version, Map<String, CartLine> lines,
                   Map<String, CartLine> savedForLater, List<String> coupons, List<String> recentRequests,
                   String mergedInto, Instant updatedAt) {

    public Cart {
        lines = Collections.unmodifiableMap(new LinkedHashMap<>(lines));
        savedForLater = Collections.unmodifiableMap(new LinkedHashMap<>(savedForLater));
        coupons = List.copyOf(coupons);
        recentRequests = List.copyOf(recentRequests);
    }

    public static Cart empty(String id, Owner owner, Instant now) {
        return new Cart(id, owner, CartStatus.ACTIVE, 1, Map.of(), Map.of(), List.of(), List.of(), null, now);
    }

    public Optional<CartLine> line(String sku) {
        return Optional.ofNullable(lines.get(sku));
    }

    public int quantityOf(String sku) {
        CartLine line = lines.get(sku);
        return line == null ? 0 : line.quantity();
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public boolean remembers(String requestId) {
        return recentRequests.contains(requestId);
    }

    /** A copy to change; {@link Draft#commit} makes the next version. */
    public Draft edit() {
        return new Draft(this);
    }

    /** Changes to one cart, applied together as one new version. */
    public static final class Draft {

        private final Cart base;
        private final LinkedHashMap<String, CartLine> lines;
        private final LinkedHashMap<String, CartLine> saved;
        private final List<String> coupons;
        private final List<String> requests;
        private CartStatus status;
        private String mergedInto;

        private Draft(Cart base) {
            this.base = base;
            this.lines = new LinkedHashMap<>(base.lines);
            this.saved = new LinkedHashMap<>(base.savedForLater);
            this.coupons = new ArrayList<>(base.coupons);
            this.requests = new ArrayList<>(base.recentRequests);
            this.status = base.status;
            this.mergedInto = base.mergedInto;
        }

        public Draft put(CartLine line) {
            lines.put(line.sku(), line);
            saved.remove(line.sku());
            return this;
        }

        public Draft remove(String sku) {
            lines.remove(sku);
            return this;
        }

        public Draft save(CartLine line) {
            lines.remove(line.sku());
            saved.put(line.sku(), line);
            return this;
        }

        public Draft unsave(String sku) {
            saved.remove(sku);
            return this;
        }

        public Draft addCoupon(String code) {
            if (!coupons.contains(code)) {
                coupons.add(code);
            }
            return this;
        }

        public Draft removeCoupon(String code) {
            coupons.remove(code);
            return this;
        }

        /** Remembers a request id, forgetting the oldest beyond {@code limit}. */
        public Draft remember(String requestId, int limit) {
            requests.add(requestId);
            while (requests.size() > limit) {
                requests.removeFirst();
            }
            return this;
        }

        public Draft status(CartStatus next) {
            if (!status.canMoveTo(next)) {
                throw new IllegalStateException("Cart " + base.id + " cannot go from " + status + " to " + next);
            }
            status = next;
            return this;
        }

        public Draft mergedInto(String customerId) {
            status(CartStatus.MERGED);
            mergedInto = customerId;
            return this;
        }

        public int lineCount() {
            return lines.size();
        }

        public int quantityOf(String sku) {
            CartLine line = lines.get(sku);
            return line == null ? 0 : line.quantity();
        }

        public boolean hasSaved(String sku) {
            return saved.containsKey(sku);
        }

        public int couponCount() {
            return coupons.size();
        }

        public Cart commit(Instant now) {
            return new Cart(base.id, base.owner, status, base.version + 1, lines, saved, coupons, requests,
                    mergedInto, now);
        }
    }
}
