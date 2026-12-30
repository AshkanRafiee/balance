<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="88" alt="Balance icon">
</p>

<h1 align="center">Balance</h1>

<p align="center">
  <strong>A clearer picture of your money. Without giving up your privacy.</strong>
  <br>
  No internet access · No sign-up · No ads or tracking
</p>

<p align="center">
  <a href="https://github.com/ashkanrafiee/balance/releases">Download APK</a> ·
  <a href="https://f-droid.org/en/packages/com.ashkanrafiee.balance/">F-Droid</a> ·
  <a href="https://cafebazaar.ir/app/com.ashkanrafiee.balance">Cafe Bazaar</a> ·
  <a href="https://myket.ir/app/com.ashkanrafiee.balance">Myket</a>
</p>

Balance turns the bank SMS already on your Android phone into an overview of your balances and transaction history, with tools to plan upcoming payments. No bank login. No cloud connection. Just your money, easier to understand.

> **Built for Persian SMS from Iranian banks and selected financial services.** Other countries and message formats are not currently supported.

## Private by design, not just by promise

Balance has **no internet permission**. Your messages are processed on your phone, not uploaded to a server. There are no ads, analytics or tracking, and the app is [free and open source](LICENSE).

- **Protect what you keep.** Saved financial records are encrypted. Set a PIN or password and optionally enable biometric unlock. Android Keystore requires fresh biometric approval for each unlock.
- **Choose what others see.** Hide balances on demand, with optional automatic hiding. Balance hiding is off by default.
- **Stay in control of sharing.** Export CSV or create password-encrypted backups where you choose. CSV files are **not encrypted**; backups also contain saved bank-message samples.

## More than a balance checker

| Benefit | What you can do |
| --- | --- |
| **Your money at a glance** | See balances across banks, choose which accounts count toward your total and Bank insights, and spot out-of-date figures. |
| **Possible double charges** | With SMS and notification access, Balance checks incoming texts even when closed. It flags equal withdrawals from the same bank within 10 minutes, skipping different known accounts. If neither text identifies an account, the withdrawals could be from different accounts. Alerts are on by default. Turn them off in Display. |
| **History you can make sense of** | Search and filter deposits and withdrawals, add private notes and tags, and see payment reasons such as transfers or subsidies when the bank provides them. |
| **Bank insights (experimental)** | Enable under **Display** to check for possible double charges, including today’s, and spot recurring payments. Compare months and weeks, test a purchase against past weeks or plan for late deposits. |
| **Clarity when something is missing** | Check the bank messages behind your figures when available. Spot balance changes the available transactions don't explain, without inventing missing payments. |
| **A plan for what's next** | Track one-off and recurring payments and money you're expecting, with reminders and separate totals for what you owe and what's owed to you. |

Make it yours with **Persian or English**, Persian or Gregorian calendars, Toman or Rial amounts, light or dark themes, and a home-screen widget.

## A look inside

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01-dashboard-dark.png" width="230" alt="Dashboard with a combined balance and individual bank accounts">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02-history-dark.png" width="230" alt="Searchable transaction history with deposits, withdrawals, notes and tags">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/03-commitments-dark.png" width="230" alt="Scheduled payments and expected receipts with separate totals">
</p>

## Before you start

**Already using biometric unlock?** After updating, unlock with your PIN or password, then turn biometrics back on in Settings. Your balances stay intact.

Balance needs **SMS access** to read supported messages. It does not connect to your bank: missing messages can leave gaps, and the latest SMS balance may not be your current balance. Balance separates accounts by recognized account number. Wepod and Pasargad messages for the same account appear together under Pasargad. Android restrictions can delay reminders.

**Transfers between your accounts** are detected by default, including for excluded accounts. Balance can match transfers within two minutes automatically. Later deposits up to 72 hours after a withdrawal need your confirmation. Matches can be wrong or missed. Select **Review** on either entry in History to confirm, reject or reset a match. Only estimated fees count as spending for automatic and confirmed transfers. Account balances stay unchanged. Encrypted backups include your confirmations and rejections with transaction history. Restore keeps existing choices and skips ambiguous matches. Turn detection off under **Display** to count both entries again.

Bank insights runs on your device and shows amounts even when dashboard balances are hidden. Day rankings skip unusually large withdrawals; totals include them. Excluded accounts stay in History but don’t count toward insights. For Iran Zamin and Pasargad (including Wepod), excluding an account also skips that bank’s texts without an account number. Past patterns cannot guarantee what you can afford.

Android 17 can delay access to certain types of one-time code messages for three hours. Balance picks them up on the next refresh after they become available.

Available for **Android 8.0+**. [Obtainium](https://obtainium.imranr.dev/) can keep GitHub downloads updated. What’s new appears after an update. Read notes for the last 10 versions offline under **About → What’s new**.

## Help Balance grow

Use **Report → Copy scan details** to share the latest checks, last saved failure and device information without sharing SMS or financial data. Bank SMS reports also include the samples you select. Review them before sharing or [opening an issue](https://github.com/AshkanRafiee/balance/issues). See [help and contributing](CONTRIBUTING.md) for more guidance.

## Donate

If Balance makes your day a little easier, you can [support its development](https://balance.ashkanrafiee.com/#donate).
