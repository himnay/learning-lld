package com.lld.bookstore.model;

/** How an edition is sold. Digital formats have no stock: they are licensed, not shipped. */
public enum Format {
    HARDCOVER("Hardcover", false),
    PAPERBACK("Paperback", false),
    EBOOK("E-book", true),
    AUDIOBOOK("Audiobook", true);

    private final String label;
    private final boolean digital;

    Format(String label, boolean digital) {
        this.label = label;
        this.digital = digital;
    }

    public String label() {
        return label;
    }

    public boolean digital() {
        return digital;
    }
}
