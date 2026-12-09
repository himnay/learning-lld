package com.lld.bookstore.order;

/**
 * A printed edition's stock.
 *
 * @param reserved copies set aside for paid lines that have not shipped
 * @param waiting  paid lines queued for copies
 * @param onSale   released and its preorders processed; until then every order is a preorder
 */
public record StockLevel(int onHand, int reserved, int available, int waiting, boolean onSale) {
}
