package com.lld.ecommerce.flashsale;

import com.lld.ecommerce.model.Money;

/** A flash sale's progress: its units, how many nobody has claimed yet, and whether it has closed. */
public record SaleView(String id, String sku, Money price, int units, int unclaimed, boolean ended) {
}
