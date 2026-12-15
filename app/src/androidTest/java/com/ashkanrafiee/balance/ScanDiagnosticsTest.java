package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Tests for the scan diagnostics classifier: splitting an SMS-inbox snapshot into (a) content that
 * parsed into balances per bank, (b) senders of a known bank whose message layout did not parse, and
 * (c) wholly unknown senders — with counts, newest samples, and selection-aware report text.
 */
@RunWith(AndroidJUnit4.class)
public class ScanDiagnosticsTest {

    // Recognized senders: bank rules resolve these (see BankRulesTest).
    private static final String TEJARAT = "5000973189";
    private static final String SAMAN = "500095";

    private static List<Object[]> rows(Object[]... in) {
        List<Object[]> list = new ArrayList<>();
        for (Object[] r : in) list.add(r);
        return list;
    }

    // ---- analyze: counts and buckets ----

    @Test public void analyze_mixed_bucketsMessages() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "balance 1000", 1000L},
            new Object[]{SAMAN, "balance 2000", 2000L},
            new Object[]{TEJARAT, "payment bill done", 3000L},
            new Object[]{"+98unknown1", "otp 123456", 4000L}));
        assertEquals(4, s.messages);
        assertEquals(2, s.parsedMessages);
        assertEquals(2, s.unparsedMessages());
        // The known-bank message with unparsed layout is a format gap too.
        assertEquals(1, s.unparsedSendersMessages);
        assertEquals(1, s.unknownSendersMessages);
    }

    @Test public void analyze_allParsed_noProblemSenders() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "balance 1000", 1000L},
            new Object[]{SAMAN, "balance 2000", 2000L}));
        assertEquals(0, s.unparsedMessages());
        assertTrue(s.unknownSenders.isEmpty());
        assertTrue(s.unparsedSenders.isEmpty());
        assertTrue(ScanDiagnostics.problemSenders(s).isEmpty());
        assertEquals(2, s.banks.size());
        // Parsed messages stay reportable per sender, for wrong details (amount, date, ...).
        assertEquals(2, s.parsedSenders.size());
    }

    @Test public void analyze_parsedSenders_keepNewestSamplesPerSender() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "balance 3000", 3000L},
            new Object[]{TEJARAT, "balance 1000", 1000L},
            new Object[]{SAMAN, "balance 2000", 2000L}));
        assertEquals(3, s.parsedMessages);
        assertEquals(2, s.parsedSenders.size());
        ScanDiagnostics.SenderHit top = s.parsedSenders.get(0);
        assertEquals(TEJARAT, top.sender);
        assertEquals("Tejarat", top.bank);
        assertEquals(2, top.messages);
        assertEquals("balance 3000", top.stored.get(0).body);
        assertEquals("balance 1000", top.stored.get(1).body);
    }

    @Test public void analyze_parsedSamples_capped() {
        List<Object[]> r = new ArrayList<>();
        for (int i = ScanDiagnostics.MAX_SAMPLES_PER_SENDER + 4; i >= 0; i--)
            r.add(new Object[]{TEJARAT, "balance " + i, 1000L + i});
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(r);
        assertEquals(1, s.parsedSenders.size());
        ScanDiagnostics.SenderHit h = s.parsedSenders.get(0);
        assertEquals(ScanDiagnostics.MAX_SAMPLES_PER_SENDER + 5, h.messages);
        assertEquals(ScanDiagnostics.MAX_SAMPLES_PER_SENDER, h.stored.size());
    }

    @Test public void analyze_allUnrecognized_noBanks() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98unknown1", "hi", 1000L},
            new Object[]{"+98unknown2", "hi", 2000L}));
        assertEquals(2, s.unparsedMessages());
        assertTrue(s.banks.isEmpty());
        assertEquals(2, s.unknownSenders.size());
        assertTrue(s.unparsedSenders.isEmpty());
    }

    @Test public void analyze_knownBankSenderWithUnparsedContent_flaggedSeparately() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "some message without a balance word", 1000L}));
        assertEquals(0, s.parsedMessages);
        assertEquals(1, s.unparsedSenders.size());
        ScanDiagnostics.SenderHit h = s.unparsedSenders.get(0);
        assertEquals(TEJARAT, h.sender);
        assertEquals("Tejarat", h.bank);
        assertTrue(s.unknownSenders.isEmpty());
    }

    @Test public void analyze_emptyInbox_zeroCounts() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows());
        assertEquals(0, s.messages);
        assertEquals(0, s.parsedMessages);
        assertEquals(0, s.unparsedMessages());
        assertTrue(s.banks.isEmpty());
        assertTrue(s.unknownSenders.isEmpty());
        assertTrue(s.unparsedSenders.isEmpty());
    }

    // ---- analyze: segmentation and ordering ----

    @Test public void analyze_groupsBanksByResolvedName_sortedByCount() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "balance 1000", 1000L},
            new Object[]{SAMAN, "balance 2000", 2000L},
            new Object[]{TEJARAT, "balance 3000", 3000L}));
        // Tejarat twice, Saman once -> Tejarat first.
        assertEquals(2, s.banks.size());
        ScanDiagnostics.BankHit top = s.banks.get(0);
        assertEquals("Tejarat", top.bank);
        assertEquals(2, top.messages);
    }

    @Test public void analyze_skippedSenders_sortedByCountDescending() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98rare", "one", 1000L},
            new Object[]{"+98frequent", "a", 2000L},
            new Object[]{"+98frequent", "b", 2100L},
            new Object[]{"+98frequent", "c", 2200L}));
        assertEquals(2, s.unknownSenders.size());
        assertEquals("+98frequent", s.unknownSenders.get(0).sender);
        assertEquals(3, s.unknownSenders.get(0).messages);
        assertEquals("+98rare", s.unknownSenders.get(1).sender);
        assertEquals(1, s.unknownSenders.get(1).messages);
    }

    @Test public void problemSenders_knownBankSendersFirst_thenUnknown() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "unparsed layout here", 1000L},
            new Object[]{"+98unknown", "hi", 2000L}));
        List<ScanDiagnostics.SenderHit> all = ScanDiagnostics.problemSenders(s);
        assertEquals(2, all.size());
        assertEquals("Tejarat", all.get(0).bank);
        assertNull(all.get(1).bank);
    }

    // ---- reportText / senderReport / stored samples ----

    @Test public void reportText_selection_includesSenderCountAndNewestSample() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98unknown", "maskan 12,000 Rial", 1000L}));
        String txt = ScanDiagnostics.reportText(ScanDiagnostics.problemSenders(s));
        assertNotNull(txt);
        assertTrue(txt.contains("+98unknown"));
        assertTrue(txt.contains("maskan 12,000 Rial"));
        assertTrue(txt.contains("1 message"));
    }

    @Test public void reportText_knownBankSender_namesTheBank() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "bill paid", 1000L}));
        String txt = ScanDiagnostics.reportText(ScanDiagnostics.problemSenders(s));
        assertTrue(txt.contains("Tejarat"));
        assertTrue(txt.contains(TEJARAT));
    }

    @Test public void reportText_emptySelection_headersOnlyNoNull() {
        String txt = ScanDiagnostics.reportText(new ArrayList<>());
        assertNotNull(txt);
        assertTrue(txt.contains("## Bank SMS formats Balance could not parse"));
    }

    @Test public void reportText_embedsDeviceModelAndAndroidVersion() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98x", "a 1000", 1000L}));
        String txt = ScanDiagnostics.reportText(s.unknownSenders);
        assertTrue(txt.contains("Device:"));
        assertTrue(txt.contains(android.os.Build.MANUFACTURER));
        assertTrue(txt.contains(android.os.Build.MODEL));
        assertTrue(txt.contains("Android " + android.os.Build.VERSION.RELEASE));
        assertTrue(txt.contains(String.valueOf(android.os.Build.VERSION.SDK_INT)));
        if (!android.os.Build.DISPLAY.trim().isEmpty())
            assertTrue(txt.contains(android.os.Build.DISPLAY.trim()));
    }

    @Test public void reportText_embedsRomLineWhenFirmwareIsKnown() {
        // The report must carry a ROM line exactly when the device exposes a readable ro.* prop:
        // read one back through the same reflection the app uses so the test cannot drift.
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98x", "a 1000", 1000L}));
        String txt = ScanDiagnostics.reportText(s.unknownSenders);
        String knownProp = firstNonEmptyRomProp();
        if (knownProp != null) {
            assertTrue("a recognized ROM must be named: " + txt, txt.contains("ROM: "));
        }
    }

    private static String firstNonEmptyRomProp() {
        String[] props = {
            "ro.mi.os.version.name", "ro.miui.ui.version.name",
            "ro.build.version.emui", "ro.build.version.oneui",
            "ro.vendor.build.version.sem_oneui", "ro.oxygen.version",
            "ro.build.version.oplusrom", "ro.build.version.coloros",
            "ro.build.version.realmeui", "ro.xos.version",
            "ro.hios.version", "ro.vivo.os.build.display.id",
            "ro.lineage.version", "ro.crDroid.version",
            "ro.evolution.version", "ro.havoc.version",
            "ro.dotos.version", "ro.modversion",
        };
        for (String key : props) {
            String v = readSysProp(key);
            if (v != null && !v.trim().isEmpty()) return key;
        }
        return null;
    }

    // Mirrors ScanDiagnostics.sysProp (the report gets its ROM info through the same path).
    private static String readSysProp(String key) {
        try {
            java.lang.reflect.Method get = Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class);
            return (String) get.invoke(null, key);
        } catch (Throwable t) {
            return null;
        }
    }

    @Test public void reportText_knownBankAndUnknown_union() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, "layout that failed", 1000L},
            new Object[]{"+98x", "unknown one", 2000L}));
        // Pick only the unknown sender -> the known-bank entry must not leak in.
        String txt = ScanDiagnostics.reportText(s.unknownSenders);
        assertTrue(txt.contains("+98x"));
        assertTrue(!txt.contains(TEJARAT));
    }

    @Test public void reportText_pluralMessages() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98x", "a", 1000L},
            new Object[]{"+98x", "b", 2000L}));
        assertTrue(ScanDiagnostics.reportText(s.unknownSenders).contains("2 messages"));
    }

    @Test public void senderReport_marksThePickedIssueTypes() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("lay out 1,000 Toman", 1000L));
        String txt = ScanDiagnostics.senderReport("+98Saman", 3, sel,
            java.util.Arrays.asList(ScanDiagnostics.ISSUE_ACCOUNT, ScanDiagnostics.ISSUE_NUMBER));
        assertTrue(txt.contains("Issue type(s): Account detection, Sender number detection"));
        assertTrue(txt.contains("+98Saman"));
        assertTrue(txt.contains("3 message"));
        assertTrue(!txt.contains("Balance detection"));
    }

    @Test public void senderReport_marksTheNewDetailIssueTypes() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("lay out 1,000 Toman", 1000L));
        String txt = ScanDiagnostics.senderReport("+98Saman", 3, sel,
            java.util.Arrays.asList(ScanDiagnostics.ISSUE_AMOUNT, ScanDiagnostics.ISSUE_DATE,
                ScanDiagnostics.ISSUE_REASON, ScanDiagnostics.ISSUE_CHANNEL,
                ScanDiagnostics.ISSUE_MERCHANT));
        assertTrue(txt.contains("Amount detection"));
        assertTrue(txt.contains("Date detection"));
        assertTrue(txt.contains("Reason detection"));
        assertTrue(txt.contains("Channel detection"));
        assertTrue(txt.contains("Merchant detection"));
    }

    @Test public void senderReport_merchantIssueRedactsOtpButKeepsPaymentLayout() {
        String body = "پاسارگاد\nخرید\nفروشگاه نمونه\nمبلغ:45,500,000\nرمز: 72552\n20:37:32";
        String txt = ScanDiagnostics.senderReport("B.Pasargad", 1,
            java.util.Collections.singletonList(new ScanDiagnostics.Message(body, 0L)),
            "Pasargad", java.util.Collections.singletonList(ScanDiagnostics.ISSUE_MERCHANT), null);
        assertTrue(txt.contains("Merchant detection"));
        assertTrue(txt.contains("فروشگاه نمونه"));
        assertTrue(txt.contains("مبلغ:45,500,000"));
        assertTrue(txt.contains("[redacted]"));
        assertTrue(!txt.contains("72552"));
    }

    @Test public void senderReport_redactsParsianCodeAndRepeatedHashCode() {
        String body = "خرید\nفروشگاه نمونه\nمبلغ:120,000\nCode:123456789\n@bank.example #123456789";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("Code:[redacted]"));
        assertTrue(txt.contains("#[redacted]"));
        assertFalse(txt.contains("123456789"));
    }

    @Test public void senderReport_redactsArabicOtpMarkerAndDigits() {
        String body = "خرید\nفروشگاه نمونه\nمبلغ:۱۲۰٬۰۰۰\nكُد تَأْيِيد: ۱۲۳۴۵۶";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("[redacted]"));
        assertFalse(txt.contains("۱۲۳۴۵۶"));
    }

    @Test public void senderReport_redactsArabicOtpOnFollowingLine() {
        String body = "پويا\n１２３４５６";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("[redacted]"));
        assertFalse(txt.contains("１２３４５６"));
    }

    @Test public void senderReport_redactsOtpSeparatedByInvisibleOrBidiCharacters() {
        String body = "رمز: 1\u200B2\u20603\u20664\u0301\nرمز پویا: ۱۲\u202e۳۴۵۶";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("[redacted]"));
        assertFalse(txt.contains("1\u200B2\u20603\u20664"));
        assertFalse(txt.contains("۱۲\u202e۳۴۵۶"));
    }

    @Test public void senderReport_redactsSpacedAndCombiningMarkDigits() {
        String body = "رمز: 1 2\u03013 4\u00A0";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("[redacted]"));
        assertFalse(txt.contains("1 2\u03013 4"));
    }

    @Test public void senderReport_redactsCompatibilityDigits() {
        String body = "رمز: ①②③④ ㊿①②";
        String txt = ScanDiagnostics.sanitizeForReport(body);
        assertTrue(txt.contains("[redacted]"));
        assertFalse(txt.contains("①②③④"));
        assertFalse(txt.contains("㊿①②"));
    }

    @Test public void senderReport_redactsEveryHashedCodeOnALine() {
        String txt = ScanDiagnostics.sanitizeForReport("reference #1234 and ＃۵۶۷۸");
        assertEquals("reference #[redacted] and ＃[redacted]", txt);
    }

    @Test public void senderReport_redactsPasscodeAndDashSeparatedDigits() {
        String txt = ScanDiagnostics.sanitizeForReport("Your passcode is 12-34");
        assertEquals("Your passcode is [redacted]", txt);
    }

    @Test public void sanitizeForReport_redactsOtpAcrossBlankAndSeparatorLines() {
        String[] markers = {"OTP:", "Passcode:", "One-time code:", "رمز پویا:",
            "کد تأیید:", "كُد تَأْيِيد:"};
        String[] gaps = {"\n\n", "\n \t\u00A0\n", "\n---\n===\n:\n_*|\n",
            "\r\n\r\n", "\r\r"};
        for (String marker : markers) {
            for (String gap : gaps) {
                assertEquals(marker + gap + "[redacted]",
                    ScanDiagnostics.sanitizeForReport(marker + gap + "123456"));
            }
        }
    }

    @Test public void sanitizeForReport_preservesCrlfAndBidiSeparatorLayout() {
        String prefix = "Account:1234567890\r\nرمز پویا:\r\n\r\n"
            + "\u2066\u200F\u2069\r\n-\u202E-\u202C-\r\n";
        String suffix = "\r\nAmount:120,000\rBalance:450,000\n";
        assertEquals(prefix + "[redacted]" + suffix,
            ScanDiagnostics.sanitizeForReport(prefix + "۱۲\u202E۳۴۵۶" + suffix));
    }

    @Test public void sanitizeForReport_redactsUnicodeAndSeparatedCodesAfterGap() {
        String prefix = "OTP:\n\n---\n";
        String[] codes = {"123456", "۱۲۳۴۵۶", "١٢٣٤٥٦", "１２３４５６", "①②③④",
            "𝟙𝟚𝟛𝟜", "1 2 3 4", "12-34", "1\u200B2\u20603\u0301\u20664"};
        for (String code : codes) {
            assertEquals(prefix + "[redacted]",
                ScanDiagnostics.sanitizeForReport(prefix + code));
        }
    }

    @Test public void sanitizeForReport_meaningfulContentEndsPendingOtp() {
        String prefix = "OTP:\n\n---\n";
        String[] fields = {"Account:\n1234567890", "Amount: 123,456",
            "مبلغ:\n۱۲۳۴۵۶", "Payment complete", "$", "123,456", "12:34", "123456 Rial"};
        for (String field : fields) {
            String body = prefix + field + "\n\n654321";
            assertEquals(body, ScanDiagnostics.sanitizeForReport(body));
        }
    }

    @Test public void sanitizeForReport_pendingOtpKeepsExistingNumericBounds() {
        String prefix = "OTP:\n\n---\n";
        for (String nonCode : new String[]{"123", "12345678901234567"}) {
            String body = prefix + nonCode + "\n\n654321";
            assertEquals(body, ScanDiagnostics.sanitizeForReport(body));
        }
        assertEquals(prefix + "[redacted]",
            ScanDiagnostics.sanitizeForReport(prefix + "1234567890123456"));
    }

    @Test public void sanitizeForReport_redactsOnlyFirstNumericValueAfterMarker() {
        assertEquals("OTP:\n\n[redacted]\n\n---\n654321",
            ScanDiagnostics.sanitizeForReport("OTP:\n\n123456\n\n---\n654321"));
        assertEquals("OTP: [redacted]\n\n---\n654321",
            ScanDiagnostics.sanitizeForReport("OTP: 123456\n\n---\n654321"));
    }

    @Test public void sanitizeForReport_laterMarkerStartsNewPendingOtp() {
        assertEquals("OTP:\n\nBalance:\n123456\nرمز پویا:\n---\n\n[redacted]",
            ScanDiagnostics.sanitizeForReport(
                "OTP:\n\nBalance:\n123456\nرمز پویا:\n---\n\n۶۵۴۳۲۱"));
    }

    @Test public void sanitizeForReport_preservesOrdinaryFinancialFieldsAndLineEndings() {
        String body = "Account:1234567890\r\n\r\nAmount:120,000\rBalance:۱۲۳٬۴۵۶\n";
        assertEquals(body, ScanDiagnostics.sanitizeForReport(body));
        assertEquals("", ScanDiagnostics.sanitizeForReport(null));
        assertEquals("", ScanDiagnostics.sanitizeForReport(""));
    }

    @Test public void reports_redactOtpAfterGapAtBothReportEntryPoints() {
        String body = "OTP:\n\n---\n123456\nAmount:789,000";
        List<ScanDiagnostics.Message> samples = java.util.Collections.singletonList(
            new ScanDiagnostics.Message(body, 0L));
        ScanDiagnostics.SenderHit sender = new ScanDiagnostics.SenderHit("ADBBANK", null, 1, samples);
        String[] reports = {
            ScanDiagnostics.reportText(java.util.Collections.singletonList(sender)),
            ScanDiagnostics.senderReport("ADBBANK", 1, samples)
        };
        for (String report : reports) {
            assertTrue(report.contains("```\nOTP:\n\n---\n[redacted]\nAmount:789,000\n```"));
            assertFalse(report.contains("123456"));
        }
    }

    @Test public void senderReport_noIssues_omitsTheLine() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("lay out 1,000 Toman", 1000L));
        String txt = ScanDiagnostics.senderReport("+98Saman", 1, sel);
        assertTrue(!txt.contains("Issue type(s)"));
        assertTrue(txt.contains("1 message"));
    }

    @Test public void storedMessages_newestFirst_andCapped() {
        // analyze() preserves the inbox stream, which the screen reads newest-first.
        List<Object[]> r = new ArrayList<>();
        for (int i = ScanDiagnostics.MAX_SAMPLES_PER_SENDER + 4; i >= 0; i--)
            r.add(new Object[]{"+98bulk", "msg " + i, 1000L + i});
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(r);
        ScanDiagnostics.SenderHit h = s.unknownSenders.get(0);
        assertEquals(ScanDiagnostics.MAX_SAMPLES_PER_SENDER + 5, h.messages);
        assertEquals(ScanDiagnostics.MAX_SAMPLES_PER_SENDER, h.stored.size());
        assertEquals("msg " + (ScanDiagnostics.MAX_SAMPLES_PER_SENDER + 4), h.stored.get(0).body);
    }

    @Test public void storedMessages_keepsNewestMessageAsTheSampleForReport() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98x", "newest", 2000L},
            new Object[]{"+98x", "older", 1000L}));
        ScanDiagnostics.SenderHit h = s.unknownSenders.get(0);
        assertEquals(2, h.stored.size());
        assertEquals("newest", h.stored.get(0).body);
        assertEquals("older", h.stored.get(1).body);
        String report = ScanDiagnostics.reportText(s.unknownSenders);
        assertTrue(report.contains("newest"));
        assertFalse("only the newest sample is shared", report.contains("older"));
    }

    @Test public void nullBodyOrSender_tolerated() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{TEJARAT, null, 1000L},
            new Object[]{null, null, 2000L}));
        assertEquals(0, s.parsedMessages);
        assertEquals(2, s.unparsedMessages());
        assertEquals(1, s.unparsedSenders.size());
        assertEquals(1, s.unknownSenders.size());
        assertTrue(ScanDiagnostics.problemSenders(s).get(0).stored.get(0).body != null);
    }

    // ---- senderReport: the per-sender chooser text ----

    @Test public void senderReport_selectedSubset_containsOnlyThoseMessages() {
        ScanDiagnostics.Summary s = ScanDiagnostics.analyze(rows(
            new Object[]{"+98x", "first msg", 1000L},
            new Object[]{"+98x", "second msg", 2000L},
            new Object[]{"+98x", "third msg", 3000L}));
        ScanDiagnostics.SenderHit h = s.unknownSenders.get(0);
        List<ScanDiagnostics.Message> chosen = new ArrayList<>();
        chosen.add(h.stored.get(1)); // only "second msg"
        String txt = ScanDiagnostics.senderReport(h.sender, h.messages, chosen);
        assertTrue(txt.contains("+98x"));
        assertTrue(txt.contains("second msg"));
        assertTrue(!txt.contains("first msg"));
        assertTrue(!txt.contains("third msg"));
        assertTrue(txt.contains("3 messages in total"));
    }

    @Test public void senderReport_emptySelection_hasHeaderNoMessages() {
        String txt = ScanDiagnostics.senderReport("+98x", 2, new ArrayList<>());
        assertTrue(txt.contains("+98x"));
        assertTrue(txt.contains("2 messages in total"));
        assertFalse("an empty selection must not include a sample block", txt.contains("```"));
    }

    @Test public void senderReport_embedsDeviceModelAndAndroidVersion() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("lay out 1,000 Toman", 0L));
        String txt = ScanDiagnostics.senderReport("+98Saman", 1, sel);
        assertTrue(txt.contains(android.os.Build.MANUFACTURER));
        assertTrue(txt.contains(android.os.Build.MODEL));
        assertTrue(txt.contains("Android " + android.os.Build.VERSION.RELEASE));
    }

    @Test public void senderReport_embedsBalanceVersion() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("lay out 1,000 Toman", 0L));
        android.content.Context context = InstrumentationRegistry.getInstrumentation()
            .getTargetContext();
        String txt = ScanDiagnostics.senderReport("+98Saman", 1, sel,
            "Saman", java.util.Collections.emptyList(), context);
        assertTrue(txt.contains("Balance: " + ScanDiagnostics.appVersion(context)));
        assertTrue(txt.contains("(" + ScanDiagnostics.appVersionCode(context) + ")"));
    }

    @Test public void senderReport_explainsRecognizedSenderNumber() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("sample", 0L));
        String txt = ScanDiagnostics.senderReport("500095", 1, sel, "Saman",
            java.util.Collections.emptyList(), null);
        assertTrue(txt.contains("Sender number detection: `500095` was recognized as a Saman sender."));
    }

    @Test public void senderReport_explainsUnrecognizedSenderNumber() {
        List<ScanDiagnostics.Message> sel = new ArrayList<>();
        sel.add(new ScanDiagnostics.Message("sample", 0L));
        String txt = ScanDiagnostics.senderReport("+98unknown", 1, sel, null,
            java.util.Collections.emptyList(), null);
        assertTrue(txt.contains("Sender number detection: `+98unknown` was not recognized by Balance's bank-sender rules."));
    }

    @Test public void senderSubject_namesTheSender() {
        assertTrue(ScanDiagnostics.senderSubject("+98x").contains("+98x"));
    }

    @Test public void mailToUri_carriesRecipientSubjectAndBodyForAnyClient() {
        // Some mail apps (Gmail, ProtonMail) only read a mailto URI, ignoring the Intent extras the
        // activity also sets; the URI must hold the recipient, subject and body, un-mangled.
        String uri = SenderShareActivity.mailToUri("Balance: unrecognized bank SMS sender +98x",
            "snippet\nwith a second line & more");
        String prefix = "mailto:" + SenderShareActivity.MAILTO + "?subject=";
        assertTrue(uri, uri.startsWith(prefix));
        assertTrue(uri, uri.contains("&body="));
        int bodyAt = uri.indexOf("&body=");
        assertEquals("Balance: unrecognized bank SMS sender +98x",
            android.net.Uri.decode(uri.substring(prefix.length(), bodyAt)));
        assertEquals("snippet\nwith a second line & more",
            android.net.Uri.decode(uri.substring(bodyAt + "&body=".length())));
        // The URI the mail app actually receives through the intent must still carry the query
        // (the subject/body), not just the recipient.
        android.content.Intent mail = new android.content.Intent(
            android.content.Intent.ACTION_SENDTO, android.net.Uri.parse(uri));
        assertEquals(uri, mail.getData().toString());;
    }

    @Test public void senderCheck_requiresAtLeastOneIssueAndOneMessage() {
        assertEquals(R.string.sender_share_pick_issue, SenderShareActivity.missingSelection(false, 2));
        assertEquals(R.string.sender_share_pick_issue, SenderShareActivity.missingSelection(false, 0));
        assertEquals(R.string.sender_share_pick_one, SenderShareActivity.missingSelection(true, 0));
        assertEquals(0, SenderShareActivity.missingSelection(true, 1));
    }

    // ---- Screen-level smoke tests: the activity reads the real inbox and renders ----
    // The scan tests seed and clear the real SMS table through the smsinject helper app, exactly
    // like HistoryScanTest does, so the screen is verified against a deterministic inbox.

    private static final String UNKNOWN_1 = "ADBBANK";
    private static final String UNKNOWN_2 = "+9821OTP";

    private android.content.Context ctx;
    private boolean usesInbox;

    @Before public void setUpScreen() {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private void prepareScreenPreferences() {
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, android.content.Context.MODE_PRIVATE).edit().clear().commit();
        ctx.getSharedPreferences(BalanceData.PREFS_DATA, android.content.Context.MODE_PRIVATE).edit().clear().commit();
        // These assertions compare Activity text with the target context's system language.
        LocaleHelper.setLanguage(ctx, "");
    }

    private void prepareInbox() throws Exception {
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(ctx.getPackageName(), android.Manifest.permission.READ_SMS);
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED, ctx.getPackageManager()
                .checkPermission(android.Manifest.permission.READ_SMS, ctx.getPackageName()));
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .adoptShellPermissionIdentity(android.Manifest.permission.READ_SMS);
        usesInbox = true;
        prepareScreenPreferences();
        clearInbox();
    }

    @After public void tearDownScreen() throws Exception {
        try {
            if (usesInbox) clearInbox();
        } finally {
            if (usesInbox) InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .dropShellPermissionIdentity();
        }
    }

    private void exec(String cmd) throws Exception {
        android.os.ParcelFileDescriptor pfd = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(cmd);
        try (InputStream is = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            byte[] buf = new byte[2048];
            while (is.read(buf) >= 0) { }
        }
    }

    private void clearInbox() throws Exception {
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver -a com.ashkanrafiee.smsinject.CLEAR");
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{android.provider.Telephony.Sms._ID}, null, null, null)) {
                if (c != null && !c.moveToFirst()) return;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("SMS inbox did not clear in time");
    }

    private void seed(String sender, String body, long base) throws Exception {
        String b64 = android.util.Base64.encodeToString(
                body.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver -a com.ashkanrafiee.smsinject.SEED"
                + " -e sender " + sender + " -e body64 " + b64 + " -e base " + base);
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{android.provider.Telephony.Sms.ADDRESS, android.provider.Telephony.Sms.BODY,
                        android.provider.Telephony.Sms.DATE},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        if (sender.equals(c.getString(0)) && body.equals(c.getString(1))
                                && base == c.getLong(2)) return;
                    }
                }
            }
            Thread.sleep(150);
        }
        throw new AssertionError("seeded SMS did not arrive in time: sender=" + sender + " date=" + base);
    }

    /** Starts the diagnostics screen and returns it, so the test can inspect its rendered views. */
    private ScanDiagnosticsActivity launch() {
        android.content.Intent i = new android.content.Intent(ctx, ScanDiagnosticsActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        return (ScanDiagnosticsActivity) InstrumentationRegistry.getInstrumentation()
                .startActivitySync(i);
    }

    /** All text rendered anywhere in the activity's window, joined by newlines. */
    private String screenText(android.app.Activity act) {
        final List<String> out = new ArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            collectTexts(act.getWindow().getDecorView(), out);
        });
        StringBuilder sb = new StringBuilder();
        for (String t : out) { sb.append(t).append('\n'); }
        return sb.toString();
    }

    private void collectTexts(android.view.View v, List<String> out) {
        if (v instanceof android.widget.TextView) out.add(((android.widget.TextView) v).getText().toString());
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTexts(g.getChildAt(i), out);
        }
    }

    private String waitFor(android.app.Activity act, String needle) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 15_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            String all = screenText(act);
            if (all.contains(needle)) return all;
            Thread.sleep(150);
        }
        return screenText(act);
    }

    @Test public void screen_emptyInbox_showsNothingToReport() throws Exception {
        prepareInbox();
        ScanDiagnosticsActivity act = launch();
        try {
            String all = waitFor(act, ctx.getString(R.string.scan_diag_none_skipped));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_title)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_none_skipped)));
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(act::finish);
        }
    }

    @Test public void screen_seededMix_separatesRecognizedKnownBankAndUnknownSenders() throws Exception {
        prepareInbox();
        seed(TEJARAT, "موجودی شما: 1,250,000 تومان", 1_710_000_000_000L);
        seed(TEJARAT, "پرداخت قبض انجام شد", 1_710_000_001_000L);
        seed(UNKNOWN_1, "card purchase 45,000 T", 1_710_000_002_000L);
        seed(UNKNOWN_1, "transfer 10,500 T", 1_710_000_003_000L);
        seed(UNKNOWN_2, "otp 123456", 1_710_000_004_000L);
        ScanDiagnosticsActivity act = launch();
        try {
            String all = waitFor(act, ctx.getString(R.string.scan_diag_unparsed_banks_title));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_recognized)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_recognized_banks)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_recognized_hint)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_unparsed_banks_title)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_skipped_senders)));
            assertTrue(all.contains("Tejarat")); // the parses card and the flagged bank line
            assertTrue(all.contains("پرداخت قبض انجام شد")); // the known-bank message that failed
            assertTrue(all.contains(UNKNOWN_1));
            assertTrue(all.contains(UNKNOWN_2));
            // Selection is not on this screen: it happens inside each sender's messages, so there
            // must be no checkboxes or whole-report buttons here.
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                List<android.widget.CheckBox> checks = new ArrayList<>();
                findChecks(act.getWindow().getDecorView(), checks);
                assertTrue("the diagnostics screen must not carry its own checkboxes", checks.isEmpty());
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(act::finish);
        }
    }

    @Test public void screen_allParsed_recognizedSendersStayReportable() throws Exception {
        prepareInbox();
        seed(TEJARAT, "موجودی شما: 1,250,000 تومان", 1_710_000_000_000L);
        ScanDiagnosticsActivity act = launch();
        try {
            String all = waitFor(act, ctx.getString(R.string.scan_diag_recognized_banks));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_recognized)));
            assertTrue(all.contains("Tejarat"));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_recognized_hint)));
            assertTrue(all.contains(ctx.getString(R.string.scan_diag_all_recognized)));
            assertTrue(all.contains("موجودی شما: 1,250,000 تومان".substring(0, 8)));
            // Tappable rows, not checkboxes: selection still lives inside the sender chooser.
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                List<android.widget.CheckBox> checks = new ArrayList<>();
                findChecks(act.getWindow().getDecorView(), checks);
                assertTrue("the diagnostics screen must not carry its own checkboxes", checks.isEmpty());
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(act::finish);
        }
    }

    /** Launches the per-sender chooser with two sample messages and checks it renders both with the
     *  multi-selection controls, nothing preselected and counters at zero, without sending anything. */
    @Test public void senderScreen_listsMessagesAndOffersSelectionButDoesNotSend() throws Exception {
        prepareScreenPreferences();
        android.content.Intent i = new android.content.Intent(ctx, SenderShareActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(SenderShareActivity.EXTRA_SENDER, UNKNOWN_1)
                .putStringArrayListExtra(SenderShareActivity.EXTRA_MESSAGES,
                    new ArrayList<>(Arrays.asList("sample one", "sample two")));
        SenderShareActivity act = (SenderShareActivity) InstrumentationRegistry.getInstrumentation()
                .startActivitySync(i);
        try {
            String all = waitFor(act, ctx.getString(R.string.sender_share_send, 0));
            assertTrue(all.contains(UNKNOWN_1));
            assertTrue(all.contains("sample one"));
            assertTrue(all.contains("sample two"));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_select_all)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_copy, 0)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_send, 0)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_title)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_unknown_sender)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_account)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_balance)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_number)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_amount)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_date)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_reason)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_channel)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_merchant)));
            assertTrue(all.contains(ctx.getString(R.string.sender_share_issue_otp)));
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                List<android.widget.CheckBox> checks = new ArrayList<>();
                findChecks(act.getWindow().getDecorView(), checks);
                assertEquals("two message choices and nine issue choices", 11, checks.size());
                for (android.widget.CheckBox check : checks)
                    assertNotNull("each selection control must be labeled", check.getContentDescription());
                for (int message = 1; message <= 2; message++) {
                    String description = ctx.getString(R.string.sender_share_message_checkbox, message);
                    int matches = 0;
                    for (android.widget.CheckBox check : checks)
                        if (description.contentEquals(check.getContentDescription())) matches++;
                    assertEquals("each message needs its own selection control", 1, matches);
                }
                for (android.widget.CheckBox c : checks) {
                    assertTrue("no message should be preselected", !c.isChecked());
                }
            });
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(act::finish);
        }
    }

    private void findChecks(android.view.View v, List<android.widget.CheckBox> out) {
        if (v instanceof android.widget.CheckBox) out.add((android.widget.CheckBox) v);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) findChecks(g.getChildAt(i), out);
        }
    }
}
