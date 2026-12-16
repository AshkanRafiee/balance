package com.ashkanrafiee.balance;

import android.content.Context;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Classifies an SMS-inbox snapshot into what Balance could fully parse and what it could not, for
 *  the Scan diagnostics screen. A message has three fates, decided exactly the way {@link
 *  BalanceData#scanSms} decides them (sender resolved by {@link BankRules#resolve}, content by
 *  {@link BalanceData#extract}):
 *  <ul>
 *    <li><b>parsed</b> — a recognized bank-sender whose message text yielded a balance; these feed
 *        the per-bank "recognized" counts, and each sender stays tappable so a parsed message
     *        whose details (amount, date, account, reason, channel or merchant) are wrong can still be
 *        reported.</li>
 *    <li><b>known sender, unparsed content</b> — the sender matches a supported bank but the message
 *        layout did not parse. These are undetected structures from a bank we already know, and they
 *        count as format gaps exactly like an unknown sender.</li>
 *    <li><b>unknown sender</b> — the sender resolves to no bank at all.</li>
 *  </ul>
 *  The last two groups are the contribution funnel: the user picks which senders to include and
     *  copies or emails a report of the selected texts, with OTP values redacted. Nothing is persisted — a summary is assembled on
 *  demand and leaves the device only through the user's own copy/send actions. */
final class ScanDiagnostics {
    private ScanDiagnostics() { }

    /** Newest messages kept per skipped sender (bounds memory on huge inboxes). */
    static final int MAX_SAMPLES_PER_SENDER = 25;

    /** The report-issue categories a user can flag about a sender, embedded in the prefilled email
     *  template header. Kept language-neutral English so the maintainer-side report reads the same
     *  regardless of the reporter's interface language. */
    static final String ISSUE_ACCOUNT = "Account detection";
    static final String ISSUE_BALANCE = "Balance detection";
    static final String ISSUE_NUMBER = "Sender number detection";
    static final String ISSUE_AMOUNT = "Amount detection";
    static final String ISSUE_DATE = "Date detection";
    static final String ISSUE_REASON = "Reason detection";
    static final String ISSUE_CHANNEL = "Channel detection";
    static final String ISSUE_MERCHANT = "Merchant detection";
    static final String ISSUE_OTP = "OTP redaction";

    /** OTP values must never leave the device through a diagnostics report. The surrounding
     * authorization layout remains shareable so merchant parsing can still be fixed. */
    private static final Pattern OTP_MARKER = Pattern.compile(
        "(?:رمز|پویا|otp|passcode|one[- ]?time|کد\\s*(?:تایید|تأیید)|"
            + "(?<![A-Za-z])code(?![A-Za-z]))", Pattern.CASE_INSENSITIVE);

    /** One recognized bank and how many of its SMS messages the scan parsed. */
    static final class BankHit {
        final String bank;
        final int messages;
        BankHit(String bank, int messages) { this.bank = bank; this.messages = messages; }
    }

    /** One skipped sender's stored SMS, newest first, so the user can choose which to share. */
    static final class Message {
        final String body;
        final long date;
        Message(String body, long date) { this.body = body; this.date = date; }
    }

    /** One sender that needs a format contribution: either a sender Balance does not know at all
     *  ({@code bank == null}) or a known bank's sender whose message layout did not parse. */
    static final class SenderHit {
        final String sender;
        final String bank; // resolved bank name, or null when the sender is unknown
        final int messages;
        final List<Message> stored;
        SenderHit(String sender, String bank, int messages, List<Message> stored) {
            this.sender = sender;
            this.bank = bank;
            this.messages = messages;
            this.stored = stored;
        }
    }

    static final class Summary {
        int messages, parsedMessages;
        int unparsedMessages() { return unknownSendersMessages + unparsedSendersMessages; }
        int unknownSendersMessages, unparsedSendersMessages;
        final List<BankHit> banks = new ArrayList<>();
        final List<SenderHit> unknownSenders = new ArrayList<>();
        final List<SenderHit> unparsedSenders = new ArrayList<>();
        /** Every recognized sender with its newest parsed samples, so a message that parsed can
         *  still be reported when one of its details (amount, date, account, reason, channel or merchant)
         *  is wrong. Sorted by message count, highest first. */
        final List<SenderHit> parsedSenders = new ArrayList<>();
    }

    /** Splits inbox rows ({sender, body, date}) into parsed messages, known-bank senders with
     *  unparsed content, and wholly unknown senders — counting messages and keeping, for every
     *  sender (parsed or problem), its newest messages (newest first, capped). All lists come back
     *  sorted by message count, highest first. */
    static Summary analyze(List<Object[]> rows) {
        Summary s = new Summary();
        Map<String, int[]> banks = new LinkedHashMap<>();
        Map<String, Mutable> parsed = new LinkedHashMap<>();
        Map<String, Mutable> unknown = new LinkedHashMap<>();
        Map<String, Mutable> unparsed = new LinkedHashMap<>();
        for (Object[] row : rows) {
            s.messages++;
            String sender = row[0] == null ? "" : (String) row[0];
            String body = row[1] == null ? "" : (String) row[1];
            long date = row.length > 2 && row[2] != null ? (Long) row[2] : 0L;
            String bank = BankRules.resolve(sender);
            if (bank == null) {
                s.unknownSendersMessages++;
                add(unknown, sender, null, body, date);
            } else if (BalanceData.extract(bank, body) < 0) {
                s.unparsedSendersMessages++;
                add(unparsed, sender, bank, body, date);
            } else {
                s.parsedMessages++;
                int[] c = banks.get(bank);
                banks.put(bank, new int[]{c == null ? 1 : c[0] + 1});
                add(parsed, sender, bank, body, date);
            }
        }
        List<Map.Entry<String, int[]>> bl = new ArrayList<>(banks.entrySet());
        bl.sort((a, b) -> Integer.compare(b.getValue()[0], a.getValue()[0]));
        for (Map.Entry<String, int[]> e : bl) s.banks.add(new BankHit(e.getKey(), e.getValue()[0]));
        s.parsedSenders.addAll(sortedHits(parsed));
        s.unknownSenders.addAll(sortedHits(unknown));
        s.unparsedSenders.addAll(sortedHits(unparsed));
        return s;
    }

    /** Every sender the user may include in a report, known-bank senders first (they are often the
     *  surprising ones), each bucket sorted by message count. */
    static List<SenderHit> problemSenders(Summary s) {
        List<SenderHit> all = new ArrayList<>(s.unparsedSenders);
        all.addAll(s.unknownSenders);
        return all;
    }

    private static void add(Map<String, Mutable> into, String sender, String bank, String body, long date) {
        Mutable m = into.get(sender);
        if (m == null) into.put(sender, m = new Mutable(sender, bank));
        m.messages++;
        m.add(body, date);
    }

    private static List<SenderHit> sortedHits(Map<String, Mutable> map) {
        List<Mutable> l = new ArrayList<>(map.values());
        l.sort((a, b) -> Integer.compare(b.messages, a.messages));
        List<SenderHit> out = new ArrayList<>();
        for (Mutable m : l) out.add(new SenderHit(m.sender, m.bank, m.messages, m.messagesList()));
        return out;
    }

    /** A ready-to-paste report body for exactly the chosen senders (the originals, newest sample
     *  each, so the user sees beforehand what leaves the device). Each entry names the bank when
     *  one is known. Null-safe: an empty selection composes a header with no entries. */
    static String reportText(List<SenderHit> selected) {
        return reportText(selected, (Context) null);
    }

    /** Like {@link #reportText(List)} with the Balance app version from {@code context} embedded
     *  in the footer, so the maintainer knows which release produced the report. A null context
     *  reports the version as unknown. */
    static String reportText(List<SenderHit> selected, Context context) {
        StringBuilder out = new StringBuilder();
        out.append("## Bank SMS formats Balance could not parse\n\n")
            .append("Please add these formats. Each entry names the sender and a sample message exactly\n")
            .append("as the bank sent it; numbers can be scrambled as long as the digit count and\n")
            .append("layout stay the same. OTP values are removed from shared samples.\n\n");
        for (SenderHit h : selected) {
            out.append("### ");
            if (h.bank != null) out.append("Bank: ").append(h.bank).append(" — ");
            out.append("Sender `").append(h.sender).append("` — ").append(h.messages).append(
                h.messages == 1 ? " message" : " messages").append("\n")
                .append(senderDetectionLine(h.sender, h.bank)).append("\n\n```\n");
            if (!h.stored.isEmpty()) out.append(sanitizeForReport(h.stored.get(0).body));
            out.append("\n```\n\n");
        }
        appendReportFooter(out, context);
        return out.toString();
    }

    /** Balance's own version name (as shown in About), or {@code "unknown"} when the package
     *  manager cannot tell (null context included). Mirrors {@link BackupManager} and
     *  {@link AboutActivity}, which read the same field. */
    static String appVersion(Context context) {
        if (context == null) return "unknown";
        try {
            String v = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            return v == null ? "unknown" : v;
        } catch (Exception e) {
            return "unknown";
        }
    }

    /** Balance's numeric version code, or 0 when it cannot be told. */
    static int appVersionCode(Context context) {
        if (context == null) return 0;
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Device, Android-version, build, Balance-version and ROM facts embedded in every report
     *  footer, so the maintainer can reproduce the message layout without asking. Everything is
     *  read from the platform at report time; a field the system does not expose is simply
     *  omitted, and the Balance version reads {@code unknown} without a context. */
    static String deviceLine() {
        return firmwareDetails().toString();
    }

    private static String deviceLine(Context context) {
        StringBuilder out = firmwareDetails();
        out.append('\n').append("Balance: ").append(appVersion(context));
        int code = appVersionCode(context);
        if (code > 0) out.append(" (").append(code).append(")");
        return out.toString();
    }

    private static StringBuilder firmwareDetails() {
        StringBuilder out = new StringBuilder();
        String make = android.os.Build.MANUFACTURER == null ? "" : android.os.Build.MANUFACTURER.trim();
        String model = android.os.Build.MODEL == null ? "" : android.os.Build.MODEL.trim();
        String device = (make + " " + model).trim();
        if (device.isEmpty()) device = "Unknown device";
        out.append("Device: ").append(device).append(" \u00b7 Android ")
            .append(android.os.Build.VERSION.RELEASE).append(" (API ")
            .append(android.os.Build.VERSION.SDK_INT).append(")");
        String display = android.os.Build.DISPLAY == null ? "" : android.os.Build.DISPLAY.trim();
        if (!display.isEmpty()) out.append(" \u00b7 build ").append(display);
        String rom = romLine();
        if (rom != null) out.append('\n').append("ROM: ").append(rom);
        return out;
    }

    private static void appendReportFooter(StringBuilder out, Context context) {
        out.append("---\n").append(deviceLine(context)).append('\n');
        String results = ScanSupportDetails.savedResults(context);
        if (results != null) {
            out.append("\n### Saved scan details\n")
                .append("These scans may be unrelated to the selected samples.\n")
                .append(results).append('\n');
        }
    }

    /** Explains the sender-number result in maintainer-facing language, including the rule
     *  outcome for unknown numbers instead of leaving the reader to infer it from the sample. */
    private static String senderDetectionLine(String sender, String bank) {
        if (bank != null) {
            return "Sender number detection: `" + sender + "` was recognized as a " + bank
                + " sender.";
        }
        return "Sender number detection: `" + sender
            + "` was not recognized by Balance's bank-sender rules.";
    }

    private static final String[][] ROM_PROPS = {
        {"ro.mi.os.version.name", "HyperOS"},
        {"ro.miui.ui.version.name", "MIUI"},
        {"ro.build.version.emui", "EMUI/HarmonyOS"},
        {"ro.build.version.oneui", "One UI"},
        {"ro.vendor.build.version.sem_oneui", "One UI"},
        {"ro.oxygen.version", "OxygenOS"},
        {"ro.build.version.oplusrom", "ColorOS"},
        {"ro.build.version.coloros", "ColorOS"},
        {"ro.build.version.realmeui", "Realme UI"},
        {"ro.xos.version", "XOS"},
        {"ro.hios.version", "HiOS"},
        {"ro.vivo.os.build.display.id", "FunTouch OS"},
        {"ro.lineage.version", "LineageOS"},
        {"ro.crDroid.version", "crDroid"},
        {"ro.evolution.version", "Evolution X"},
        {"ro.havoc.version", "HavocOS"},
        {"ro.dotos.version", "dotOS"},
        {"ro.modversion", "custom"},
    };

    /** The OEM/custom-ROM name and version when the firmware exposes it through one of the
     *  well-known {@code ro.*} properties; otherwise a best-effort stock guess from the build
     *  fingerprint, or null when nothing can be told (the build id line above already pins the
     *  exact firmware then). */
    private static String romLine() {
        for (String[] p : ROM_PROPS) {
            String v = sysProp(p[0]);
            if (v != null && !v.trim().isEmpty()) {
                String val = v.trim();
                if (val.length() > 48) val = val.substring(0, 48);
                return p[1] + " " + val;
            }
        }
        String fp = android.os.Build.FINGERPRINT == null ? "" : android.os.Build.FINGERPRINT;
        if (fp.startsWith("google/")) return "Google stock firmware";
        return null;
    }

    /** Reads one Android {@code ro.*} system property by reflection; the class is hidden from the
     *  SDK but the read stays usable for apps, and any future restriction degrades to null. */
    private static String sysProp(String key) {
        try {
            java.lang.reflect.Method get = Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class);
            return (String) get.invoke(null, key);
        } catch (Throwable t) {
            return null;
        }
    }

    /** The report body for one sender with a chosen subset of its messages (the originals, so the
     *  user sees beforehand exactly what leaves the device). {@code total} is the sender's message
     *  count; an empty selection composes a header with no messages. */
    static String senderReport(String sender, int total, List<Message> selected) {
        return senderReport(sender, total, selected, java.util.Collections.emptyList());
    }

    /** Like {@link #senderReport(String, int, List)} with the user-picked issue categories listed
     *  right below the title, so the maintainer knows which stage of detection failed. The list uses
     *  the {@code ISSUE_*} constants; unselected categories stay out of the report. */
    static String senderReport(String sender, int total, List<Message> selected,
            List<String> issues) {
        return senderReport(sender, total, selected, null, issues, null);
    }

    /** Like {@link #senderReport(String, int, List, List)} with the resolved bank and Balance app
     *  version from {@code context}. A null bank means the sender number was not recognized. */
    static String senderReport(String sender, int total, List<Message> selected,
            String bank, List<String> issues, Context context) {
        StringBuilder out = new StringBuilder();
        out.append("## Bank SMS format Balance could not parse\n\n");
        if (!issues.isEmpty()) {
            out.append("Issue type(s): ").append(String.join(", ", issues)).append("\n\n");
        }
        out.append("Sender `").append(sender).append("` — ").append(total).append(
            total == 1 ? " message in total" : " messages in total").append(".\n")
            .append(senderDetectionLine(sender, bank)).append("\n")
            .append("Sample message(s) as the bank sent them (OTP values removed):\n\n");
        for (Message m : selected) {
            out.append("```\n").append(sanitizeForReport(m.body)).append("\n```\n\n");
        }
        appendReportFooter(out, context);
        return out.toString();
    }

    /** Redacts explicit one-time-code values while preserving the rest of the bank layout. */
    static String sanitizeForReport(String body) {
        if (body == null || body.isEmpty()) return body == null ? "" : body;
        StringBuilder out = new StringBuilder(body.length());
        boolean redactNextNumericLine = false;
        for (int start = 0; start < body.length();) {
            int end = start;
            while (end < body.length() && body.charAt(end) != '\r' && body.charAt(end) != '\n') end++;
            String original = body.substring(start, end);
            String normalized = TextNormalizer.normalize(original);
            boolean marker = OTP_MARKER.matcher(normalized).find();
            String line = marker ? redactDigitRuns(original) : original;
            if (!marker) line = redactHashCodes(line);
            if (!marker && redactNextNumericLine && isNumericOtpLine(normalized)) {
                line = redactDigitRuns(original);
            }
            out.append(line);
            if (marker) {
                redactNextNumericLine = !containsOtpRun(normalized);
            } else if (redactNextNumericLine && !isOtpSeparatorLine(normalized)) {
                // Only formatting may separate the marker from its value. The first meaningful
                // line consumes the pending marker, whether it is a code or an unrelated field.
                redactNextNumericLine = false;
            }
            if (end < body.length()) {
                int next = end + 1;
                if (body.charAt(end) == '\r' && next < body.length() && body.charAt(next) == '\n') next++;
                out.append(body, end, next);
                end = next;
            }
            start = end;
        }
        return out.toString();
    }

    /** Redacts digit sequences even when Unicode compatibility digits, bidi controls, combining
     * marks, or spaces separate the code points in the source SMS. A marker line is intentionally
     * conservative: any sequence of four or more digit characters is safer to remove than to leak. */
    private static String redactDigitRuns(String input) {
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (!otpDigit(cp)) {
                out.appendCodePoint(cp);
                i = next;
                continue;
            }
            int end = next;
            int digits = 1;
            while (end < input.length()) {
                int separated = end;
                while (separated < input.length()) {
                    int separator = input.codePointAt(separated);
                    if (!otpSeparator(separator)) break;
                    separated += Character.charCount(separator);
                }
                if (separated >= input.length() || !otpDigit(input.codePointAt(separated))) break;
                end = separated + Character.charCount(input.codePointAt(separated));
                digits++;
            }
            if (digits >= 4) out.append("[redacted]");
            else out.append(input, i, end);
            i = end;
        }
        return out.toString();
    }

    /** Redacts every hash-prefixed code, not just the last one on a line. */
    private static String redactHashCodes(String input) {
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            int next = i + Character.charCount(cp);
            out.appendCodePoint(cp);
            i = next;
            if (cp != '#' && cp != '＃') continue;

            int separated = i;
            while (separated < input.length()) {
                int separator = input.codePointAt(separated);
                if (!otpSeparator(separator)) break;
                separated += Character.charCount(separator);
            }
            if (separated >= input.length()) continue;
            int digit = input.codePointAt(separated);
            if (!otpDigit(digit)) continue;

            int end = separated + Character.charCount(digit);
            int digits = otpDigitCount(digit);
            while (end < input.length()) {
                int nextSeparated = end;
                while (nextSeparated < input.length()) {
                    int separator = input.codePointAt(nextSeparated);
                    if (!otpSeparator(separator)) break;
                    nextSeparated += Character.charCount(separator);
                }
                if (nextSeparated >= input.length()) break;
                int nextDigit = input.codePointAt(nextSeparated);
                if (!otpDigit(nextDigit)) break;
                digits += otpDigitCount(nextDigit);
                end = nextSeparated + Character.charCount(nextDigit);
            }
            if (digits >= 4) {
                out.append("[redacted]");
                i = end;
            } else {
                out.append(input, i, end);
                i = end;
            }
        }
        return out.toString();
    }

    private static boolean otpDigit(int cp) {
        return otpDigitCount(cp) > 0;
    }

    private static int otpDigitCount(int cp) {
        if (Character.digit(cp, 10) >= 0) return 1;
        String compatible = Normalizer.normalize(new String(Character.toChars(cp)),
            Normalizer.Form.NFKC);
        int count = 0;
        for (int i = 0; i < compatible.length();) {
            int normalized = compatible.codePointAt(i);
            i += Character.charCount(normalized);
            if (Character.digit(normalized, 10) >= 0) count++;
        }
        return count;
    }

    private static boolean otpSeparator(int cp) {
        int type = Character.getType(cp);
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
            || type == Character.NON_SPACING_MARK
            || type == Character.COMBINING_SPACING_MARK
            || type == Character.ENCLOSING_MARK
            || type == Character.FORMAT
            || type == Character.DASH_PUNCTUATION
            || cp == 0x061C || cp == 0x200C || cp == 0x200D || cp == 0x200E || cp == 0x200F
            || cp == 0xFEFF || (cp >= 0x202A && cp <= 0x202E)
            || (cp >= 0x2066 && cp <= 0x2069);
    }

    /** Blank/decorative lines do not end a pending OTP field. Keep the extra divider characters
     * explicit rather than accepting arbitrary symbols (for example, a currency-only field). */
    private static boolean isOtpSeparatorLine(String input) {
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);
            if (!otpSeparator(cp) && cp != ':' && cp != '=' && cp != '_'
                    && cp != '*' && cp != '|') return false;
        }
        return true;
    }

    private static boolean isNumericOtpLine(String input) {
        int digits = 0;
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);
            if (otpDigit(cp)) digits += otpDigitCount(cp);
            else if (!otpSeparator(cp)) return false;
        }
        return digits >= 4 && digits <= 16;
    }

    private static boolean containsOtpRun(String input) {
        for (int i = 0; i < input.length();) {
            int cp = input.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (!otpDigit(cp)) {
                i = next;
                continue;
            }
            int digits = otpDigitCount(cp);
            int end = next;
            while (end < input.length()) {
                int separated = end;
                while (separated < input.length()) {
                    int separator = input.codePointAt(separated);
                    if (!otpSeparator(separator)) break;
                    separated += Character.charCount(separator);
                }
                if (separated >= input.length()) break;
                int nextDigit = input.codePointAt(separated);
                if (!otpDigit(nextDigit)) break;
                digits += otpDigitCount(nextDigit);
                end = separated + Character.charCount(nextDigit);
            }
            if (digits >= 4) return true;
            i = end;
        }
        return false;
    }

    /** The subject line for a per-sender report. */
    static String senderSubject(String sender) {
        return "Balance: unrecognized bank SMS sender " + sender;
    }

    private static final class Mutable {
        final String sender;
        final String bank;
        int messages;
        final List<Message> newest = new ArrayList<>();
        Mutable(String sender, String bank) { this.sender = sender; this.bank = bank; }

        // analyze() feeds rows newest-first (the inbox query is DATE DESC), so appending keeps the
        // newest messages in order and the cap just bounds memory on huge inboxes.
        void add(String body, long date) {
            if (newest.size() < MAX_SAMPLES_PER_SENDER) newest.add(new Message(body, date));
        }

        List<Message> messagesList() {
            return newest;
        }
    }
}
