package com.lld.shoppingcart.cart;

import com.lld.shoppingcart.CartException;
import com.lld.shoppingcart.catalog.Catalog;
import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.model.Product;
import com.lld.shoppingcart.pricing.PricedCart;
import com.lld.shoppingcart.pricing.PricingEngine;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Facade for carts: adding and changing items, saving for later, coupon codes, merging a guest cart at sign-in,
 * and pricing.
 *
 * <p>Carts are immutable values written by compare-and-set on their version. Changes that do not depend on what
 * the shopper saw (add one more, remove, save for later, add a code) are retried on the server when another
 * device got in first, so both devices' changes survive. Setting a quantity depends on what the shopper saw, so
 * it carries the version they saw and is refused with the current cart if that version is gone.
 */
public final class CartService {

    private static final int MAX_ATTEMPTS = 1_000;

    private final CartSettings settings;
    private final Clock clock;
    private final Catalog catalog;
    private final PricingEngine pricing;
    private final CouponBook coupons;
    private final CartStore store;
    private final Map<String, Customer> customers = new ConcurrentHashMap<>();
    private final Map<String, String> activeCartOf = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> badCodes = new ConcurrentHashMap<>();
    private final AtomicLong customerIds = new AtomicLong();
    private final AtomicLong cartIds = new AtomicLong();

    public CartService(CartSettings settings, Clock clock, Catalog catalog, PricingEngine pricing, CouponBook coupons,
                       CartStore store) {
        this.settings = settings;
        this.clock = clock;
        this.catalog = catalog;
        this.pricing = pricing;
        this.coupons = coupons;
        this.store = store;
    }

    // ---------------------------------------------------------------- shoppers and their carts

    public Customer registerCustomer(String name) {
        Customer customer = new Customer("U" + customerIds.incrementAndGet(), name);
        customers.put(customer.id(), customer);
        return customer;
    }

    public Customer customer(String customerId) {
        Customer customer = customers.get(customerId);
        if (customer == null) {
            throw new CartException("Unknown customer " + customerId);
        }
        return customer;
    }

    /** A cart for a visitor who has not signed in; its id lives in a cookie. */
    public Cart newGuestCart() {
        return newCart(Owner.guest(), "G");
    }

    /** The customer's active cart, created on first use and again after each checkout. */
    public Cart cartOf(String customerId) {
        customer(customerId);
        while (true) {
            String cartId = activeCartOf.get(customerId);
            Cart current = cartId == null ? null : store.find(cartId).orElse(null);
            if (current != null && current.status() == CartStatus.ACTIVE) {
                return current;
            }
            Cart fresh = newCart(Owner.customer(customerId), "C");
            boolean won = cartId == null
                    ? activeCartOf.putIfAbsent(customerId, fresh.id()) == null
                    : activeCartOf.replace(customerId, cartId, fresh.id());
            if (won) {
                return fresh;
            }
            store.delete(fresh); // another request created the customer's cart first
        }
    }

    public Cart cart(String cartId) {
        return store.find(cartId).orElseThrow(() -> new CartException("Unknown cart " + cartId));
    }

    // ---------------------------------------------------------------- items

    /**
     * Adds units to the cart. {@code requestId} identifies the tap: a retry of an add that already happened
     * changes nothing, because the cart remembers recent request ids in the same atomic write as the change.
     */
    public Cart addItem(String cartId, String sku, int quantity, String requestId) {
        Objects.requireNonNull(requestId, "requestId");
        if (quantity < 1) {
            throw new CartException("Quantity must be at least 1");
        }
        return change(cartId, cart -> {
            if (cart.remembers(requestId)) {
                return null;
            }
            Product product = sellable(sku);
            int wanted = cart.quantityOf(sku) + quantity;
            requireAllowed(product, wanted);
            requireRoomFor(cart, sku);
            return cart.edit().put(new CartLine(sku, wanted, product.price()))
                    .remember(requestId, settings.rememberedRequests());
        });
    }

    /**
     * Sets a quantity (0 removes the line). The shopper chose it looking at version {@code expectedVersion}; if
     * the cart has changed since, nothing changes and {@link StaleCartException} carries the current cart.
     */
    public Cart updateQuantity(String cartId, long expectedVersion, String sku, int quantity) {
        if (quantity < 0) {
            throw new CartException("Quantity cannot be negative");
        }
        Cart cart = cart(cartId);
        requireActive(cart);
        if (cart.version() != expectedVersion) {
            throw new StaleCartException(cart);
        }
        CartLine line = cart.line(sku).orElseThrow(() -> new CartException(nameOf(sku) + " is not in your cart"));
        Cart.Draft draft = cart.edit();
        if (quantity == 0) {
            draft.remove(sku);
        } else {
            Product product = sellable(sku);
            requireAllowed(product, quantity);
            draft.put(line.withQuantity(quantity, product.price()));
        }
        Cart next = draft.commit(clock.instant());
        if (!store.replace(cart, next)) {
            throw new StaleCartException(cart(cartId));
        }
        return next;
    }

    /** Removing what is already gone changes nothing. */
    public Cart removeItem(String cartId, String sku) {
        return change(cartId, cart -> cart.line(sku).isEmpty() ? null : cart.edit().remove(sku));
    }

    public Cart saveForLater(String cartId, String sku) {
        return change(cartId, cart -> {
            Optional<CartLine> line = cart.line(sku);
            if (line.isEmpty()) {
                if (cart.savedForLater().containsKey(sku)) {
                    return null;
                }
                throw new CartException(nameOf(sku) + " is not in your cart");
            }
            return cart.edit().save(line.get());
        });
    }

    /** Moves a saved product back, checking limits, stock and price again as if it were added now. */
    public Cart moveToCart(String cartId, String sku) {
        return change(cartId, cart -> {
            CartLine saved = cart.savedForLater().get(sku);
            if (saved == null) {
                if (cart.line(sku).isPresent()) {
                    return null;
                }
                throw new CartException(nameOf(sku) + " is not in your saved items");
            }
            Product product = sellable(sku);
            requireAllowed(product, saved.quantity());
            requireRoomFor(cart, sku);
            return cart.edit().put(saved.withQuantity(saved.quantity(), product.price()));
        });
    }

    // ---------------------------------------------------------------- coupon codes

    /**
     * Adds a code. Only whether the code exists and has not ended is checked here; whether it applies (minimum
     * spend, first order, limits, stacking) is decided each time the cart is priced, because carts change.
     * Unknown codes are counted per cart to slow down guessing.
     */
    public Cart applyCoupon(String cartId, String code) {
        String normalised = Coupon.normalise(code);
        Instant now = clock.instant();
        requireNotGuessing(cartId, now);
        Coupon coupon = coupons.find(normalised).orElse(null);
        if (coupon == null) {
            recordBadCode(cartId, now);
            throw new CartException("This code is not valid");
        }
        if (coupon.hasEnded(now)) {
            throw new CartException("This code has expired");
        }
        return change(cartId, cart -> {
            if (cart.coupons().contains(normalised)) {
                return null;
            }
            if (cart.coupons().size() >= settings.maxCoupons()) {
                throw new CartException("You can add up to " + settings.maxCoupons() + " codes");
            }
            return cart.edit().addCoupon(normalised);
        });
    }

    public Cart removeCoupon(String cartId, String code) {
        String normalised = Coupon.normalise(code);
        return change(cartId, cart -> cart.coupons().contains(normalised) ? cart.edit().removeCoupon(normalised) : null);
    }

    // ---------------------------------------------------------------- sign-in

    /**
     * Folds a guest cart into the customer's cart at sign-in: quantities add up (within the per-order limit and
     * stock, never lowering what the customer's cart already had), saved items and codes carry over, and the guest
     * cart is closed. Both carts change in one atomic write, so a retried or simultaneous sign-in merges once.
     */
    public MergeResult mergeGuestCart(String guestCartId, String customerId) {
        customer(customerId);
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Cart guest = store.find(guestCartId).orElse(null);
            Cart target = cartOf(customerId);
            if (guest == null || guest.status() != CartStatus.ACTIVE) {
                return new MergeResult(target, List.of()); // expired, or merged already: nothing to add
            }
            if (!guest.owner().isGuest()) {
                throw new CartException("Only a guest cart can be merged into an account");
            }
            List<String> notices = new ArrayList<>();
            Instant now = clock.instant();
            Cart merged = absorb(target, guest, notices).commit(now);
            Cart closed = guest.edit().mergedInto(customerId).commit(now);
            if (store.replaceBoth(guest, closed, target, merged)) {
                return new MergeResult(merged, notices);
            }
        }
        throw busy();
    }

    private Cart.Draft absorb(Cart target, Cart guest, List<String> notices) {
        Cart.Draft draft = target.edit();
        for (CartLine line : guest.lines().values()) {
            Product product = catalog.find(line.sku()).filter(Product::active).orElse(null);
            if (product == null) {
                notices.add(nameOf(line.sku()) + " is no longer sold and was not added");
                continue;
            }
            int existing = draft.quantityOf(line.sku());
            if (existing == 0 && draft.lineCount() >= settings.maxLines()) {
                notices.add(product.name() + " was not added: your cart is full");
                continue;
            }
            int wanted = existing + line.quantity();
            int inStock = catalog.inStock(product.sku());
            int cap = Math.min(product.maxPerOrder(), inStock);
            int quantity = Math.max(existing, Math.min(wanted, cap));
            if (quantity < wanted) {
                notices.add(String.format("%s: %d in your cart (%s)", product.name(), quantity,
                        cap == product.maxPerOrder() ? "at most " + cap + " per order" : "only " + inStock + " left"));
            }
            if (quantity > 0) {
                draft.put(new CartLine(line.sku(), quantity, line.priceSeen())); // the guest saw the price last
            }
        }
        for (CartLine saved : guest.savedForLater().values()) {
            if (draft.quantityOf(saved.sku()) == 0 && !draft.hasSaved(saved.sku())) {
                draft.save(saved);
            }
        }
        for (String code : guest.coupons()) {
            if (draft.couponCount() < settings.maxCoupons()) {
                draft.addCoupon(code);
            } else {
                notices.add("Code " + code + " was not carried over: up to " + settings.maxCoupons() + " codes");
            }
        }
        return draft;
    }

    // ---------------------------------------------------------------- pricing and housekeeping

    public PricedCart price(String cartId) {
        return price(cart(cartId));
    }

    /**
     * Prices a cart with today's prices and offers, and adds notices: prices that changed since the shopper
     * added a product, products no longer sold (left out), and lines above the stock or the per-order limit
     * (which block checkout until fixed).
     */
    public PricedCart price(Cart cart) {
        List<PricingEngine.Item> items = new ArrayList<>();
        List<String> notices = new ArrayList<>();
        boolean fixable = true;
        for (CartLine line : cart.lines().values()) {
            Product product = catalog.find(line.sku()).orElse(null);
            if (product == null || !product.active()) {
                notices.add(nameOf(line.sku()) + " is no longer sold and is not included");
                continue;
            }
            if (!product.price().equals(line.priceSeen())) {
                notices.add(String.format("%s %s %s (was %s when you added it)", product.name(),
                        product.price().isLessThan(line.priceSeen()) ? "is now cheaper:" : "now costs",
                        product.price(), line.priceSeen()));
            }
            int inStock = catalog.inStock(line.sku());
            if (line.quantity() > inStock) {
                notices.add(new Catalog.Shortage(product, inStock).notice());
                fixable = false;
            }
            if (line.quantity() > product.maxPerOrder()) {
                notices.add("You can buy at most " + product.maxPerOrder() + " of " + product.name());
                fixable = false;
            }
            items.add(new PricingEngine.Item(product, line.quantity()));
        }
        Customer customer = cart.owner().isGuest() ? null : customers.get(cart.owner().customerId());
        PricedCart priced = pricing.price(cart.id(), cart.version(), items, cart.coupons(), customer, clock.instant());
        return priced.withReview(notices, priced.canCheckOut() && fixable && cart.status() == CartStatus.ACTIVE);
    }

    /**
     * Deletes guest carts idle for the cart lifetime, and merged or checked-out carts after the same time.
     * Customers' active carts stay. Each cart is deleted only if it did not change meanwhile.
     */
    public int purgeIdleCarts() {
        Instant cutoff = clock.instant().minus(settings.idleCartLifetime());
        badCodes.values().removeIf(attempts -> {
            synchronized (attempts) {
                return attempts.isEmpty() || attempts.peekLast().isBefore(cutoff);
            }
        });
        return store.removeIf(cart -> !cart.updatedAt().isAfter(cutoff)
                && (cart.owner().isGuest() || cart.status() != CartStatus.ACTIVE));
    }

    // ---------------------------------------------------------------- helpers

    /** Applies a change by compare-and-set, re-reading and re-applying it if another write got in first. */
    private Cart change(String cartId, Function<Cart, Cart.Draft> change) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            Cart cart = cart(cartId);
            requireActive(cart);
            Cart.Draft draft = change.apply(cart);
            if (draft == null) {
                return cart; // nothing to do: a retry, or already as asked
            }
            Cart next = draft.commit(clock.instant());
            if (store.replace(cart, next)) {
                return next;
            }
        }
        throw busy();
    }

    private Cart newCart(Owner owner, String prefix) {
        Cart cart = Cart.empty(prefix + cartIds.incrementAndGet(), owner, clock.instant());
        store.insert(cart);
        return cart;
    }

    private Product sellable(String sku) {
        Product product = catalog.product(sku);
        if (!product.active()) {
            throw new CartException(product.name() + " is no longer sold");
        }
        return product;
    }

    private void requireAllowed(Product product, int quantity) {
        if (quantity > product.maxPerOrder()) {
            throw new CartException("You can buy at most " + product.maxPerOrder() + " of " + product.name());
        }
        int inStock = catalog.inStock(product.sku());
        if (quantity > inStock) {
            throw new CartException(inStock == 0 ? product.name() + " is out of stock"
                    : "Only " + inStock + " of " + product.name() + " left");
        }
    }

    private void requireRoomFor(Cart cart, String sku) {
        if (cart.line(sku).isEmpty() && cart.lines().size() >= settings.maxLines()) {
            throw new CartException("Your cart is full (" + settings.maxLines() + " different products)");
        }
    }

    private static void requireActive(Cart cart) {
        switch (cart.status()) {
            case ACTIVE -> {
            }
            case MERGED -> throw new CartException("This cart was moved to your account when you signed in");
            case CHECKED_OUT -> throw new CartException("This cart has been checked out");
        }
    }

    private void requireNotGuessing(String cartId, Instant now) {
        Deque<Instant> attempts = badCodes.get(cartId);
        if (attempts == null) {
            return;
        }
        synchronized (attempts) {
            while (!attempts.isEmpty() && !attempts.peekFirst().isAfter(now.minus(settings.badCodeWindow()))) {
                attempts.pollFirst();
            }
            if (attempts.size() >= settings.badCodeLimit()) {
                throw new CartException("Too many invalid codes; please try again later");
            }
        }
    }

    private void recordBadCode(String cartId, Instant now) {
        Deque<Instant> attempts = badCodes.computeIfAbsent(cartId, id -> new ArrayDeque<>());
        synchronized (attempts) {
            attempts.addLast(now);
        }
    }

    private String nameOf(String sku) {
        return catalog.find(sku).map(Product::name).orElse(sku);
    }

    private static CartException busy() {
        return new CartException("Your cart is busy; please try again");
    }
}
