package com.lld.bookstore.order;

import com.lld.bookstore.model.Isbn;

/** Told when a printed edition has copies anyone may buy again. Called outside every lock. */
public interface StockListener {

    void backInStock(Isbn isbn, int available);
}
