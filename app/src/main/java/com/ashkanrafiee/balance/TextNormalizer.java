package com.ashkanrafiee.balance;

import java.text.Normalizer;

/**
 * Normalizes the harmless spelling and presentation differences found in Persian and Arabic SMS
 * text before a parser rule sees it. This deliberately does not change whitespace or ordinary
 * punctuation, because line boundaries and separators carry meaning to the bank layouts.
 */
final class TextNormalizer {
    /** Bump when parser-visible normalization changes so stored SMS results are rescanned. */
    static final String VERSION = "arabic-persian-parser-v3";

    private TextNormalizer() {}

    /**
     * Returns a parser-safe form while preserving the text's line structure. Compatibility
     * normalization folds presentation forms and fullwidth punctuation; the explicit mappings cover
     * Arabic/Persian letter variants and the two numeric scripts used by Iranian banks.
     */
    static String normalize(String raw) {
        if (raw == null) return null;
        String compatible = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        StringBuilder out = null;
        int unchangedFrom = 0;
        for (int i = 0; i < compatible.length();) {
            int cp = compatible.codePointAt(i);
            int next = i + Character.charCount(cp);
            int folded = fold(cp);
            if (folded != cp) {
                if (out == null) out = new StringBuilder(compatible.length());
                if (unchangedFrom < i) out.append(compatible, unchangedFrom, i);
                if (folded >= 0) out.appendCodePoint(folded);
                unchangedFrom = next;
            }
            i = next;
        }
        return out == null ? compatible : out.append(compatible, unchangedFrom, compatible.length())
            .toString();
    }

    private static int fold(int cp) {
        if (cp < 0x80) return cp;
        if (cp >= 0x06F0 && cp <= 0x06F9) return '0' + cp - 0x06F0;
        if (cp >= 0x0660 && cp <= 0x0669) return '0' + cp - 0x0660;
        return switch (cp) {
            case 0x064A, 0x0649 -> 0x06CC; // Arabic yeh and alef maksura.
            case 0x0643 -> 0x06A9; // Arabic kaf.
            case 0x0622, 0x0623, 0x0625, 0x0671 -> 0x0627; // Alef with hamza or madda.
            case 0x0629 -> 0x0647; // Arabic teh marbuta.
            case 0x066C, 0x060C -> ',';
            case 0x066B -> '.';
            case 0x0640, 0x061C, 0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF,
                 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069 -> -1;
            default -> {
                int type = Character.getType(cp);
                yield type == Character.FORMAT || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK
                    ? -1 : cp;
            }
        };
    }

    /** Converts only Persian and Arabic-Indic digits, preserving every other code point exactly. */
    static String asciiDigits(String raw) {
        StringBuilder out = null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            char ascii;
            if (c >= '\u06F0' && c <= '\u06F9') ascii = (char) ('0' + c - '\u06F0');
            else if (c >= '\u0660' && c <= '\u0669') ascii = (char) ('0' + c - '\u0660');
            else continue;
            if (out == null) out = new StringBuilder(raw);
            out.setCharAt(i, ascii);
        }
        return out == null ? raw : out.toString();
    }
}
