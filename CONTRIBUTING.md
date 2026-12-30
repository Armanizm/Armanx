# مشارکت در نوا / Contributing to Nova

نوا یک پروژهٔ فارسی‌محور است؛ ایشو و PR فارسی یا انگلیسی هر دو خوش‌آمدند.
Nova is Persian-first; issues and PRs in Persian or English are both welcome.

## قبل از شروع / Before you start

- برای تغییر بزرگ اول ایشو باز کنید تا روی جهت کار توافق شود؛ اصلاح کوچک را مستقیم PR کنید.
- آسیب‌پذیری امنیتی را ایشوی عمومی نکنید؛ [`SECURITY.md`](SECURITY.md) را ببینید.
- Open an issue first for larger changes; small fixes can go straight to a PR. Never file security vulnerabilities publicly — see `SECURITY.md`.

## ساخت و تست / Build & test

- راهنمای کامل: [`docs/BUILDING.md`](docs/BUILDING.md) (JDK 17، Android SDK 36).
- تست‌ها: از پوشهٔ `app/` دستور `./gradlew testReleaseUnitTest` — همان چیزی که CI روی هر PR اجرا می‌کند.
- کلید امضا در مخزن نیست؛ بدون `app/keystore.properties` نسخهٔ release با کلید debug امضا می‌شود و روی نوا نصب‌شده به‌روزرسانی نمی‌شود. این طبیعی است.
- Build guide: `docs/BUILDING.md`. Tests: `./gradlew testReleaseUnitTest` from `app/`, same as CI. Signing keys are never in the repo; a debug-signed local build cannot update an installed Nova.

## قواعد تغییر / Change rules

- **یک PR، یک تغییر.** اصلاح و ریفکتور و قابلیت تازه را قاطی نکنید.
- **برابری رشته‌های fa/en:** هر رشتهٔ تازه یا ویرایش‌شده باید در هر دو زبان باشد؛ رابط فارسی راست‌به‌چپ است و متن انگلیسی هم کامل است.
- **پیش‌فرض‌های امنیتی را شل نکنید:** `autoApprove` پیش‌فرض خاموش است، «کل حافظهٔ گوشی داخل لینوکس» opt-in است و توانایی‌های گوشی پیش‌فرض خاموش‌اند. تغییر هر پیش‌فرض امنیتی باید در ایشو و نوت ریلیز صریح گفته شود.
- **تست همراه تغییر:** برای منطق تازه یا اصلاح باگ، تست واحد بنویسید؛ CI روی PR تست‌ها و APK امضاشده می‌سازد تا روی گوشی امتحان شود.
- **نوت ریلیز:** اگر تغییرتان رفتار کاربر را عوض می‌کند، یک خط فارسی و انگلیسی برای `CHANGELOG.md` / `release-notes.json` پیشنهاد بدهید (قالب PR همین را می‌پرسد). فرایند انتشار: [`docs/RELEASING.md`](docs/RELEASING.md) — بالا بردن نسخه و مرج به main یعنی انتشار خودکار، پس نسخه را فقط وقتی بالا ببرید که واقعاً قصد انتشار دارید.
- One PR, one change. Keep fa/en strings in parity. Do not loosen security defaults silently. Ship tests with logic changes. Suggest a fa/en release-note line when user-visible behavior changes; merging a version bump to main publishes automatically, so bump only when a release is intended.

## سبک کد / Code style

- Kotlin + Android Views، تک‌ماژول؛ الگوهای موجود همان فایل را دنبال کنید و ریفکتور بی‌ربط نکنید.
- کامنت‌ها «چرا» را می‌گویند، نه «چه» را؛ اگر تصمیمی ظریف است دلیلش را کنار کد بنویسید.
- Follow the existing patterns in the file you touch; comments explain why, not what.
