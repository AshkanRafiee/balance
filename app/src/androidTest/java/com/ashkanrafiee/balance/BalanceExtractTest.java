package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

/** Balance amount extraction edge cases (instrumented, pure logic, no UI). */
@RunWith(AndroidJUnit4.class)
public class BalanceExtractTest {

    // ---- Persian balance messages ------------------------------------------------------
    @Test public void extract_mojudiHesab_withCommas() {
        assertEquals(1250000L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 1,250,000 \u0631\u06CC\u0627\u0644"));
    }

    @Test public void extract_mandeHesab_withCommas() {
        assertEquals(2400000L, BalanceData.extract("\u0645\u0627\u0646\u062F\u0647 \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 2,400,000 \u0631\u06CC\u0627\u0644"));
    }

    @Test public void extract_mojudi_withoutSeparators() {
        assertEquals(850000L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627 850000 \u0631\u06CC\u0627\u0644"));
    }

    @Test public void extract_mojudi_compact() {
        assertEquals(300000L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC: 300,000"));
    }

    @Test public void extract_persianAccountLabels_acceptJoinedAndSpacedForms() {
        for (String label : new String[]{
            "موجودی\u200Cحساب", "مانده\u200Cی حساب", "ماندهٔ حساب",
            "موجودی\tحساب", "مانده\u00A0حساب", "موجودي\u200Dحساب"
        }) {
            assertEquals(label, 1_250_000L, BalanceData.extract(label + " مشتری: ۱٬۲۵۰٬۰۰۰ ریال"));
        }
    }

    @Test public void extract_persianBalanceLabels_acceptPossessives() {
        for (String label : new String[]{
            "موجودی\u200Cتان", "موجودی\u200Cام", "مانده\u200Cشان",
            "موجودی\u200Cحساب\u200Cتان", "مانده\u200Cی حسابتان"
        }) {
            assertEquals(label, 900L, BalanceData.extract(label + ": ۹۰۰ ریال"));
        }
    }

    @Test public void extract_persianBalanceLabels_stillRequireLetterBoundaries() {
        assertEquals(-1L, BalanceData.extract("ناموجودی\u200Cتان: ۲"));
        assertEquals(-1L, BalanceData.extract("موجودی\u200Cتانما: ۲"));
        assertEquals(-1L, BalanceData.extract("موجودی\u200Cحسابداری: ۲"));
        assertEquals(-1L, BalanceData.extract("مانده\u200Cیاد: ۲"));
        assertEquals(-1L, BalanceData.extract("روی موجودیت ۲ بار حساب کن"));
    }

    // ---- English balance messages ------------------------------------------------------
    @Test public void extract_englishAvailableBalance() {
        assertEquals(5000L, BalanceData.extract("Your available balance is 5,000"));
        assertEquals(123456789L, BalanceData.extract("Your balance is 123,456,789 USD"));
    }

    @Test public void extract_shortEnglishKeywordBal() {
        assertEquals(500L, BalanceData.extract("bal 500"));
        assertEquals(1_234L, BalanceData.extract("Balance: 1,234 rials"));
    }

    // ---- Persian/Arabic digits ---------------------------------------------------------
    @Test public void extract_persianDigits_withThousandsSeparator() {
        assertEquals(1250000L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: \u06F1\u066C\u06F2\u06F5\u06F0\u066C\u06F0\u06F0\u06F0 \u0631\u06CC\u0627\u0644"));
    }

    @Test public void extract_arabicIndicDigits() {
        assertEquals(5000L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC: \u0665\u0660\u0660\u0660"));
    }

    @Test public void extract_arabicLetterForms_readTheSameBalance() {
        // A bank that spells its labels with the Arabic yeh and kaf states the same balance.
        assertEquals(234567890L, BalanceData.extract(
            "\u0645\u0648\u062c\u0648\u062f\u064a: 234,567,890 \u0631\u064a\u0627\u0644"));
        assertEquals(1250000L, BalanceData.extract(
            "\u0645\u0648\u062c\u0648\u062f\u06cc \u062d\u0633\u0627\u0628 \u0634\u0645\u0627: 1,250,000 \u0631\u06cc\u0627\u0644"));
    }

    @Test public void extract_arabicVariantsDiacriticsAndFullwidthPunctuation_readTheSameBalance() {
        assertEquals(1250000L, BalanceData.extract(
            "\u0645\u064e\u0648\u062c\u0648\u062f\u0649\uFF1A \u0661\u066C\u0662\u0665\u0660\u066C\u0660\u0660\u0660 \u0631\u064a\u0627\u0644"));
    }

    // ---- OTP must never be parsed as a balance -----------------------------------------
    @Test public void extract_otpPersianRamz_rejected() {
        assertEquals(-1L, BalanceData.extract("\u0631\u0645\u0632 \u0648\u0631\u0648\u062F \u0634\u0645\u0627: 123456"));
    }

    @Test public void extract_otpPersianKodTaeed_rejected() {
        assertEquals(-1L, BalanceData.extract("\u06A9\u062F \u062A\u0627\u06CC\u06CC\u062F \u0627\u0631\u0633\u0627\u0644\u06CC: 4455"));
        assertEquals(-1L, BalanceData.extract("\u06A9\u062F  \u062A\u0623\u06CC\u06CC\u062F \u0648\u0631\u0648\u062F: 987"));
    }

    @Test public void extract_otpPersianPouya_rejected() {
        assertEquals(-1L, BalanceData.extract("\u067E\u0648\u06CC\u0627 \u0648\u0631\u0648\u062F \u062E\u0648\u062F: 1111"));
    }

    @Test public void extract_otpEnglishCodeAndOtp_rejected() {
        assertEquals(-1L, BalanceData.extract("Verification code: 44221"));
        assertEquals(-1L, BalanceData.extract("Your OTP is 1234"));
    }

    @Test public void extract_otpArabicLetterForms_rejected() {
        // The OTP guard folds letter forms too: a code spelled with the Arabic kaf next to a
        // Persian balance keyword was previously read as that balance, and is now refused.
        assertEquals(-1L, BalanceData.extract(
            "\u0643\u062f \u062a\u0627\u06cc\u06cc\u062f: 123456 \u0645\u0648\u062c\u0648\u062f\u06cc: 5000"));
        assertEquals(-1L, BalanceData.extract(
            "\u0643\u064f\u062f \u062a\u064e\u0623\u0652\u064a\u0650\u064a\u062f: 123456 \u0645\u0648\u062c\u0648\u062f\u06cc: 5000"));
    }

    // ---- candidate selection -----------------------------------------------------------
    @Test public void extract_multipleCandidates_keepsLast() {
        assertEquals(200L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC 100 \u062A\u0648\u0645\u0627\u0646\u060C \u0645\u0648\u062C\u0648\u062F\u06CC 200"));
    }

    // ---- malformed / garbage -----------------------------------------------------------
    @Test public void extract_noKeyword_returnsMinusOne() {
        assertEquals(-1L, BalanceData.extract("سلام چطوری 123"));
        assertEquals(-1L, BalanceData.extract(""));
        assertEquals(-1L, BalanceData.extract(null));
    }

    @Test public void extract_zero_returnsZero() {
        assertEquals(0L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC: 0"));
    }

    @Test public void extractRejectsNumbersThatAreNotCompleteWholeBalances() {
        for (String token : new String[]{
            "۰۹:۱۴", "09:14:30", "1405/07/06", "1405.07.06", "0706-11:48",
            "1,23", "12,,345", "۱٬۲۳۴٬۵۶", "۱٬۲۳۴٬", "1,234, +567", "1.5", "۱٫۵", "-500", "500−",
            "۲ بار", "۲ برابر", "2x", "2%", "12345678901234567890"
        }) {
            assertEquals(token, -1L, BalanceData.extract("موجودی حساب شما: " + token));
        }
    }

    @Test public void extractNeverLooksForAnAmountOnAnotherLineOrInProse() {
        for (String newline : new String[]{"\n", "\r\n", "\r"}) {
            assertEquals(-1L, BalanceData.extract("مانده:" + newline + "09:14"));
            assertEquals(-1L, BalanceData.extract("مانده:" + newline + "900,000"));
        }
        assertEquals(-1L, BalanceData.extract("موجودی لازم برای دریافت جایزه: ۲ ریال"));
        assertEquals(-1L, BalanceData.extract("Mellat", "افزایش موجودی ۲ برابر می‌شود"));
        assertEquals(-1L, BalanceData.extract("Mellat", "روی موجودی ۲ ریال"));
        assertEquals(-1L, BalanceData.extract("https://example.test/offer?balance=2"));
        assertEquals(900L, BalanceData.extract("مانده: 900 ریال\nhttps://example.test/offer?balance=2"));
        assertEquals(2L, BalanceData.extract("Mellat", "موجودی: ۲ ریال"));
    }

    @Test public void extractLastValidFieldIgnoresLaterMalformedOrOverflowingFields() {
        for (String invalid : new String[]{"۰۹:۱۴", "1,23", "12345678901234567890"}) {
            assertEquals(invalid, 900L, BalanceData.extract("مانده: 900 ریال\nموجودی: " + invalid));
        }
        assertEquals(900_000L, BalanceData.extract("برداشت45,500 مانده 900,000"));
        assertEquals(3_000_000L, BalanceData.extract(
            "مبلغ 200,000 ریال به حساب شما واریز شد، موجودی: 3,000,000 ریال شماره پیگیری:123456"));
    }

    @Test public void extract_numberTooFarFromKeyword_returnsMinusOne() {
        assertEquals(-1L, BalanceData.extract("\u0645\u0648\u062C\u0648\u062F\u06CC " + "\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0" + "999"));
    }

    // ---- digits ------------------------------------------------------------------------
    @Test public void digits_convertsPersian() {
        assertEquals("abc12def", BalanceData.digits("abc\u06F1\u06F2def"));
    }

    @Test public void digits_convertsArabicIndic() {
        assertEquals("091", BalanceData.digits("\u0660\u0669\u0661"));
    }

    @Test public void digits_mixesBothDigitSets() {
        assertEquals("1234", BalanceData.digits("\u06F1\u06F2\u0663\u0664"));
    }

    @Test public void digits_leavesOtherTextAlone() {
        assertEquals("", BalanceData.digits(""));
        assertEquals("سلام", BalanceData.digits("سلام"));
    }

    // ---- The reported balance rides along with the parsed movement -----------------------

    @Test public void parseMovement_capturesTheStatedBalance() {
        // The stored balance is the only evidence a later scan can use to prove a message never
        // arrived, so it has to come out of the parse rather than being re-read from the inbox.
        Transaction t = BalanceData.parseMovement("Mellat", "10002533",
            "مبلغ 500,000-\nموجودی حساب شما: 1,250,000 ریال", 1700000000000L, false, 0L);
        assertNotNull(t);
        assertEquals(-500_000L, t.amount);
        assertEquals(Long.valueOf(1_250_000L), t.balance);
    }

    @Test public void parseMovement_bluFixtureKeepsTheJoinedBalanceSeparateFromTheWithdrawal() {
        for (String label : new String[]{"موجودی\u200Cحساب", "مانده\u200Cی حساب", "موجودی\u200Cتان"}) {
            String body = BluMessages.WITHDRAWAL.replace("موجودی:", label + ":");
            Transaction t = BalanceData.parseMovement("Blu", BluMessages.SENDER,
                body, 1700000000000L, false, 0L);
            assertNotNull(label, t);
            assertEquals(label, -6_666_000L, t.amount);
            assertEquals(label, Long.valueOf(12_345_683L), t.balance);
        }
    }

    @Test public void parseMovement_noStatedBalance_isNotRecordedAtAll() {
        // The app's standing rule: a movement is only added to history when the message also states
        // the resulting balance. So a movement without one never becomes a stored row and can never
        // be mistaken for a balance witness later — which is what keeps a gap from being invented
        // between two messages that merely looked like statements.
        assertNull(BalanceData.parseMovement("Mellat", "10002533",
            "مبلغ 500,000-\nاز حساب شما برداشت شد", 1700000000000L, false, 0L));
    }

    @Test public void malformedBalanceFragmentsCannotBecomeMovementAmounts() {
        String reportedBalance = "مانده: 900 ریال\n";
        assertNull(BalanceData.extractTransaction(reportedBalance + "موجودی: 1,234, +567"));
        assertNull(BalanceData.extractTransaction(reportedBalance + "موجودی: 1,234,+567"));
        assertNull(BalanceData.extractTransaction("موجودی: 900 ریال +567"));
        assertNull(BalanceData.extractTransaction("پرداخت انجام شد\n" + reportedBalance
            + "موجودی: 1, 234 ریال"));
    }

    @Test public void parseMovement_zeroBalance_isKeptAsStated() {
        // An emptied account is a real balance and often the moment a gap becomes visible, so zero
        // has to survive as "the bank said zero" rather than "the bank said nothing".
        Transaction t = BalanceData.parseMovement("Mellat", "10002533",
            "مبلغ 500,000-\nموجودی حساب شما: 0 ریال", 1700000000000L, false, 0L);
        assertNotNull(t);
        assertEquals(Long.valueOf(0L), t.balance);
    }

    @Test public void parseMovement_otpMessageIsNotCapturedAsABalance() {
        // A one-time code states no balance, and the OTP guards that already keep it from becoming
        // a movement must keep it from becoming a witness either.
        assertNull(BalanceData.parseMovement("Mellat", "10002533",
            "رمز ورود شما: 123456", 1700000000000L, false, 0L));
    }

    @Test public void extractTransaction_otpArabicFormsAreRejectedBeforeMovementParsing() {
        assertNull(BalanceData.extractTransaction(
            "كُد تَأْيِيد: ۱۲۳۴۵۶\nموجودى: ۵۰۰۰"));
    }
}
