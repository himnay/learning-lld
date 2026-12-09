package com.lld.bookstore.order;

import com.lld.bookstore.model.Isbn;

/** An edition and how many copies of it. */
public record CartItem(Isbn isbn, int quantity) {

    public CartItem {
        if (isbn == null || quantity < 1) {
            throw new IllegalArgumentException("A cart item needs an ISBN and a quantity of at least 1");
        }
    }

    public static CartItem of(Isbn isbn) {
        return new CartItem(isbn, 1);
    }
}
