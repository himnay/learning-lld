package com.lld.shoppingcart.model;

import java.math.BigDecimal;

/** Sales tax by kind of product. Prices are shown before tax; tax is added per line on the discounted amount. */
public enum TaxCategory {
    STANDARD("20"),
    REDUCED("5"),
    ZERO("0");

    private final BigDecimal percent;

    TaxCategory(String percent) {
        this.percent = new BigDecimal(percent);
    }

    public Money taxOn(Money net) {
        return net.percent(percent);
    }

    public BigDecimal percent() {
        return percent;
    }
}
