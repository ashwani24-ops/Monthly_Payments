# Monthly Payments (offline Android app)

Checklist of monthly payments that resets to unpaid on the 1st of every month.
Tap an item to mark it paid today; use ⋮ to pick another date. Past months keep their paid dates (← arrow).
Items can repeat every month, every 2 (alternate), 3 (quarterly), 4, 6 (half-yearly) or 12 months, or on any months you pick. They appear only in their due months; the rest are listed under "Not due this month".
Reminders: a daily notification at your chosen time (Settings ⚙) for unpaid items, starting N days before the due date.
No internet permission — all data stays on the phone.

## What's in version 1.3
- Variable amounts: record the actual amount paid; "Amount changes every month" items ask for it when you tick them.
- Paid via (UPI, card, net banking, autopay, cash, cheque) and a reference / transaction ID on each payment; full payment history per item.
- Search and filters (All / Unpaid / Overdue / Paid).
- Notification buttons: "Mark paid" and "Remind in 1 hour".
- Loan / EMI tracking: total and already-paid instalments, "EMI 25 of 60", stops after the last one, then listed under "Closed loans".
- Monthly budget in Settings, shown against this month's payments.
- Weekly automatic backup to Downloads/PaymentsBackup (keeps the last 5), plus "Back up now" and "Restore from a backup file".
- App lock using the phone's fingerprint, face or screen lock.
- Home screen widget "Payments due" (long-press home screen → Widgets → Payments).

## Option A — Build on GitHub (no installs needed)
1. Create a new GitHub repository and upload the contents of this folder (keep the `.github` folder).
2. Open the repo's **Actions** tab → "Build APK" runs automatically (or click *Run workflow*).
3. When it finishes (~4 min), open the run → **Artifacts** → download `MonthlyPayments-apk` → unzip → `app-debug.apk`.

## Option B — Android Studio
1. File → Open → select this folder. Let Gradle sync.
2. Build → Build Bundle(s) / APK(s) → Build APK(s).
3. APK: `app/build/outputs/apk/debug/app-debug.apk`

## Install on phone
Copy the APK to the phone, open it, and allow "Install unknown apps" for your file manager when prompted.

## Backups
Data is stored only on the phone. Before uninstalling or installing a newer build,
use **Back up or restore data** (bottom of the screen) → Save backup → send to Drive/WhatsApp/email.
After reinstalling, paste that text into the restore box.
From version 1.1 every build is signed with the same key (app/debug.keystore), so new builds install over the old one and keep your data.

## Customise
- App name: `app/src/main/res/values/strings.xml`
- UI and logic: `app/src/main/assets/index.html`
