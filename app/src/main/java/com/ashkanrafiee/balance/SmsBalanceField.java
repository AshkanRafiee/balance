package com.ashkanrafiee.balance;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Recognizes stated balances in SMS text already folded by {@link TextNormalizer}. */
final class SmsBalanceField {
    private static final String PERSIAN_LABEL = "(?:موجودی|مانده)"
        + "(?:ی?[ \\t]*حساب(?:[متش](?:ان)?)?|مان|تان|شان|ام|ات|اش)?";
    private static final String PREFIX = "(?<!\\p{L})(?:" + PERSIAN_LABEL
        + "(?:[ \\t]+(?:شما|مشتری))?|(?:available[ \\t]+)?balance(?:[ \\t]+is)?|bal)(?!\\p{L})"
        + "[ \\t]{0,12}(?:[:=][ \\t]{0,12})?";
    private static final String UNIT = "[ \\t]*(?:ریال|تومان|rials?|IRR|IRT|USD)(?!\\p{L})";
    private static final String LINK = "(?:\\b[A-Za-z][A-Za-z0-9+.-]{0,15}://|\\bwww\\.)\\S+";
    private static final String NUMERIC_FRAGMENT = "(?:[+\\-−][ \\t]*)?[0-9][0-9,./:+\\-−]*";
    private static final String NUMERIC_CONTINUATION = "(?:[ \\t]+" + NUMERIC_FRAGMENT + ")*";

    // A unit completes the field even when metadata follows. A bare amount needs a field boundary.
    // Read the complete number atomically so a malformed grouping cannot match a shorter prefix.
    private static final Pattern FIELD = Pattern.compile(
        LINK + "|" + PREFIX + "((?>[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+))"
            + "(?:" + UNIT + "|(?=[ \\t]*(?:[.;؛]?[ \\t]*(?:[\\r\\n]|$)|[,;؛][ \\t]*\\p{L})))",
        Pattern.CASE_INSENSITIVE);
    // Strip only balance-field spans and links. Malformed numeric continuations cannot become
    // movement amounts, and a real movement elsewhere may use exactly the same number.
    private static final Pattern FIELD_OR_LINK = Pattern.compile(
        LINK + "|" + PREFIX + NUMERIC_FRAGMENT + NUMERIC_CONTINUATION
            + "(?:" + UNIT + NUMERIC_CONTINUATION + ")?",
        Pattern.CASE_INSENSITIVE);

    private SmsBalanceField() {}

    static long lastBalance(String text) {
        Matcher fields = FIELD.matcher(text);
        long balance = -1;
        while (fields.find()) {
            String amount = fields.group(1);
            if (amount == null || !startsField(text, fields)) continue;
            try {
                balance = Long.parseLong(amount.replace(",", ""));
            } catch (NumberFormatException ignored) {
                // An overflowing token cannot replace an earlier valid field.
            }
        }
        return balance;
    }

    static String withoutBalancesAndLinks(String text) {
        return FIELD_OR_LINK.matcher(text).replaceAll(" ");
    }

    private static boolean startsField(String text, Matcher field) {
        String label = text.substring(field.start(), field.start(1)).trim();
        int beforeIs = label.length() - 3;
        if (label.indexOf(':') >= 0 || label.indexOf('=') >= 0
                || (beforeIs >= 0 && horizontalSpace(label.charAt(beforeIs))
                    && label.regionMatches(true, beforeIs + 1, "is", 0, 2))) return true;

        // A bare label may start a line or follow an earlier field in a compact SMS. A plain
        // word boundary in prose, such as "روی موجودی ۲ ریال", does not introduce a field.
        int previous = field.start() - 1;
        while (previous >= 0 && horizontalSpace(text.charAt(previous))) previous--;
        if (previous < 0) return true;
        char boundary = text.charAt(previous);
        return boundary == '\n' || boundary == '\r' || boundary == ',' || boundary == ';'
            || boundary == '؛' || boundary == '.' || (boundary >= '0' && boundary <= '9');
    }

    private static boolean horizontalSpace(char ch) {
        return ch == ' ' || ch == '\t';
    }
}
