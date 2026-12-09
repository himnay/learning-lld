package com.lld.bookstore.catalog;

/**
 * Told about every change to the catalog, in order for each edition: changes to one edition are made and announced
 * under that edition's lock. Listeners must not change the catalog from here.
 */
public interface CatalogListener {

    void workChanged(Work work);

    /** {@code before} is null for a new edition. */
    void editionChanged(Edition before, Edition now);
}
