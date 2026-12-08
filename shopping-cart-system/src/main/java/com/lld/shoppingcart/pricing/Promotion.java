package com.lld.shoppingcart.pricing;

/**
 * An offer, applied automatically or through a coupon. Item offers discount units, order offers discount the
 * items' total after item offers, shipping offers remove the delivery fee.
 */
public sealed interface Promotion permits ItemPromotion, OrderPromotion, FreeShipping {

    enum Scope { ITEM, ORDER, SHIPPING }

    String label();

    Scope scope();
}
