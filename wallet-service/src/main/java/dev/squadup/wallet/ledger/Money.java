package dev.squadup.wallet.ledger;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/** Formats whole cents as Sri Lankan rupees, e.g. 200000 → "Rs 2,000". */
public final class Money {

    private Money() {
    }

    public static String rupees(long cents) {
        DecimalFormat format = new DecimalFormat(cents % 100 == 0 ? "#,##0" : "#,##0.00",
                DecimalFormatSymbols.getInstance(Locale.ENGLISH));
        return "Rs " + format.format(cents / 100.0);
    }
}
