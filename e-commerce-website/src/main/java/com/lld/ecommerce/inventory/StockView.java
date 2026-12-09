package com.lld.ecommerce.inventory;

/** One product in one warehouse: on the shelves, promised to orders, and free to promise. */
public record StockView(String sku, String warehouseId, int onHand, int reserved) {

    public int available() {
        return onHand - reserved;
    }
}
