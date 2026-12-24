package com.lld.shoppingcart.checkout;

import com.lld.shoppingcart.CartException;
import com.lld.shoppingcart.cart.Cart;
import com.lld.shoppingcart.cart.CartService;
import com.lld.shoppingcart.cart.CartStatus;
import com.lld.shoppingcart.cart.CartStore;
import com.lld.shoppingcart.cart.StaleCartException;
import com.lld.shoppingcart.catalog.Catalog;
import com.lld.shoppingcart.coupon.Coupon;
import com.lld.shoppingcart.coupon.CouponBook;
import com.lld.shoppingcart.model.Customer;
import com.lld.shoppingcart.pricing.PricedCart;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Turns the cart the shopper reviewed into an order. In order:
 * <ol>
 *   <li>the cart must still be the version the shopper reviewed, and its total, priced now, the total they saw;</li>
 *   <li>the customer's first order is claimed if still free, each coupon's use is counted, and the stock is taken
 *   (each all or nothing);</li>
 *   <li>the cart is closed by compare-and-set from the version that was priced.</li>
 * </ol>
 * If a later step fails, earlier ones are undone (stock given back, coupon uses released, the first-order claim
 * given back), so a failed checkout leaves nothing behind. Retries with the same key return the same order.
 * Payment and delivery belong to the order service that receives the order.
 */
public final class CheckoutService {

    private record Claim(CheckoutRequest request, CompletableFuture<Order> result) {
    }

    /** A coupon another checkout used up between pricing and now. */
    private static final class CouponRefused extends RuntimeException {
        CouponRefused(String reason) {
            super(reason);
        }
    }

    private final Clock clock;
    private final Catalog catalog;
    private final CartService carts;
    private final CartStore store;
    private final CouponBook coupons;
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Claim> requests = new ConcurrentHashMap<>();
    private final AtomicLong orderIds = new AtomicLong(1000);

    public CheckoutService(Clock clock, Catalog catalog, CartService carts, CartStore store, CouponBook coupons) {
        this.clock = clock;
        this.catalog = catalog;
        this.carts = carts;
        this.store = store;
        this.coupons = coupons;
    }

    public Order checkout(CheckoutRequest request) {
        return once(request, () -> placeOrder(request));
    }

    public Order order(String orderId) {
        Order order = orders.get(orderId);
        if (order == null) {
            throw new CartException("Unknown order " + orderId);
        }
        return order;
    }

    private Order placeOrder(CheckoutRequest request) {
        Cart cart = carts.cart(request.cartId());
        if (cart.owner().isGuest()) {
            throw new CartException("Please sign in to check out");
        }
        if (cart.status() != CartStatus.ACTIVE) {
            throw new CartException("This cart has already been checked out");
        }
        if (cart.version() != request.expectedVersion()) {
            throw new StaleCartException(cart);
        }
        if (cart.isEmpty()) {
            throw new CartException("Your cart is empty");
        }
        PricedCart priced = carts.price(cart);
        if (!priced.canCheckOut()) {
            throw new CartException("Please review your cart: " + String.join("; ", priced.notices()));
        }
        if (!priced.total().equals(request.expectedTotal())) {
            throw new PriceChangedException("Prices or offers changed since you reviewed your cart", priced);
        }

        Customer customer = carts.customer(cart.owner().customerId());
        String orderId = "O" + orderIds.incrementAndGet();
        List<Runnable> undo = new ArrayList<>();
        try {
            boolean firstOrder = customer.claimFirstOrder(orderId);
            if (firstOrder) {
                undo.add(() -> customer.releaseFirstOrder(orderId));
            }
            for (String code : priced.appliedCoupons()) {
                Coupon coupon = coupons.find(code).orElseThrow();
                if (coupon.firstOrderOnly() && !firstOrder) {
                    throw new CouponRefused(code + " is only for your first order");
                }
                coupons.redeem(coupon, customer.id(), orderId).ifPresent(reason -> {
                    throw new CouponRefused(reason);
                });
                undo.add(() -> coupons.release(coupon, orderId));
            }
            Map<String, Integer> units = new LinkedHashMap<>();
            priced.lines().forEach(line -> units.put(line.sku(), line.quantity()));
            catalog.take(units).ifPresent(shortage -> {
                throw new CartException("Please review your cart: " + shortage.notice());
            });
            undo.add(() -> catalog.giveBack(units));
            Cart closed = cart.edit().status(CartStatus.CHECKED_OUT).commit(clock.instant());
            if (!store.replace(cart, closed)) {
                throw new StaleCartException(carts.cart(cart.id()));
            }
        } catch (RuntimeException e) {
            undo.forEach(Runnable::run);
            if (e instanceof CouponRefused) { // priced only now: before the undo, our own claims would count against us
                throw new PriceChangedException(e.getMessage(), carts.price(cart));
            }
            throw e;
        }
        customer.orderPlaced();
        Order order = Order.from(orderId, customer.id(), priced, clock.instant());
        orders.put(orderId, order);
        return order;
    }

    private Order once(CheckoutRequest request, Supplier<Order> action) {
        Claim mine = new Claim(request, new CompletableFuture<>());
        Claim first = requests.putIfAbsent(request.idempotencyKey(), mine);
        if (first != null) {
            if (!first.request().equals(request)) {
                throw new CartException("Request " + request.idempotencyKey() + " was already used for another checkout");
            }
            try {
                return first.result().join();
            } catch (CompletionException e) {
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
        try {
            Order order = action.get();
            mine.result().complete(order);
            return order;
        } catch (RuntimeException e) {
            requests.remove(request.idempotencyKey(), mine); // refusals are not remembered: fix the cart and retry
            mine.result().completeExceptionally(e);
            throw e;
        }
    }
}
