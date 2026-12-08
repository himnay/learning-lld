package com.lld.atm.hardware;

import java.util.ArrayList;
import java.util.List;

/** Prints while it has paper; without paper the ATM keeps working and says receipts are unavailable. */
public final class ReceiptPrinter {

    private final List<String> printed = new ArrayList<>();
    private int sheets;

    public ReceiptPrinter(int sheets) {
        this.sheets = sheets;
    }

    public boolean print(String text) {
        if (sheets == 0) {
            return false;
        }
        sheets--;
        printed.add(text);
        return true;
    }

    public boolean hasPaper() {
        return sheets > 0;
    }

    public void load(int sheets) {
        this.sheets += sheets;
    }

    public List<String> printed() {
        return List.copyOf(printed);
    }
}
