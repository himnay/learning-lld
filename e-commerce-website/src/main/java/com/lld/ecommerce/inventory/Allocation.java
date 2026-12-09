package com.lld.ecommerce.inventory;

/** Units of one product promised from one warehouse. */
public record Allocation(String sku, String warehouseId, int quantity) {

    @Override
    public String toString() {
        return quantity + " " + sku + " from " + warehouseId;
    }
}
