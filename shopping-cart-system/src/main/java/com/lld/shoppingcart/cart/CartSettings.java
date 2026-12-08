package com.lld.shoppingcart.cart;

import java.time.Duration;

/**
 * Rules of the cart.
 *
 * @param maxLines           different products a cart may hold
 * @param maxCoupons         codes a cart may hold at once
 * @param rememberedRequests recent add requests a cart remembers, to ignore retries
 * @param idleCartLifetime   guest carts, and carts that are merged or checked out, are deleted after this idle time
 * @param badCodeLimit       unknown coupon codes allowed per cart within {@code badCodeWindow}
 * @param badCodeWindow      the window for {@code badCodeLimit}
 */
public record CartSettings(int maxLines, int maxCoupons, int rememberedRequests, Duration idleCartLifetime,
                           int badCodeLimit, Duration badCodeWindow) {

    public static CartSettings defaults() {
        return new CartSettings(50, 5, 100, Duration.ofDays(30), 5, Duration.ofHours(1));
    }
}
