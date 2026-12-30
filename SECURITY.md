# امنیت نوا / Security Policy

## گزارش آسیب‌پذیری / Reporting a vulnerability

آسیب‌پذیری را **ایشوی عمومی نکنید**. از مسیر خصوصی گیت‌هاب گزارش بدهید:
[Report a vulnerability](https://github.com/Armanizm/Nova_AI/security/advisories/new)
(در صفحهٔ Security مخزن). اگر آن مسیر در دسترس نبود، یک ایشوی بدون جزئیات فنی باز کنید و فقط بنویسید «گزارش امنیتی دارم» تا مسیر خصوصی هماهنگ شود.

در گزارش، نسخهٔ نوا، مدل گوشی و قدم‌های بازتولید را بنویسید؛ کلید API یا دادهٔ شخصی نفرستید.

Please do **not** file vulnerabilities as public issues. Use GitHub's private reporting:
[Report a vulnerability](https://github.com/Armanizm/Nova_AI/security/advisories/new).
Include the Nova version, phone model and reproduction steps; never send API keys or personal data.

## پیش‌فرض‌های امنیتی فعلی / Current security defaults

- `autoApprove` (تأیید خودکار فرمان‌های مدل آنلاین) **پیش‌فرض خاموش** است؛ روشن‌کردنش انتخاب صریح کاربر با هشدار است و نصب‌های موجود بعد از به‌روزرسانی یک بار این انتخاب را صریح می‌بینند. اجازه‌ها سطح‌بندی‌اند: جستجو و خواندن وب (`websearch`/`webfetch`، فقط خواندنی) بدون پرسیدن انجام می‌شود، ولی اجرای دستور، ویرایش فایل و دسترسی بیرون از پروژه (`bash`/`edit`/`external_directory`) در حالت خاموش همیشه تأیید می‌خواهد.
- «کل حافظهٔ گوشی داخل لینوکس مهمان» **opt-in جدا و پیش‌فرض خاموش** است؛ پوشهٔ مشترک از آن جداست. حالت خصوصی با دسترسی کامل به فایل‌ها پیش‌فرض روشن است.
- توانایی‌های گوشی (مخاطبان، مکان، کنترل صفحه، اعلان‌ها و…) همه **پیش‌فرض خاموش** و اختیاری‌اند.
- کلیدهای API رمزنگاری‌شده (AES-256-GCM با کلید Keystore) فقط روی گوشی می‌مانند؛ آنالیتیکس و ردیابی در برنامه نیست.
- سرورهای محلی فقط روی loopback و با احراز هویت گوش می‌دهند.
- به‌روزرسان داخل برنامه پیش از نصب، SHA-256 و گواهی امضای APK را بررسی می‌کند و نصب فقط با تأیید کاربر است.

- `autoApprove` is **off by default**; enabling it is an explicit, warned choice, and existing installs get a one-time explicit choice after updating. Permissions are tiered: read-only web (`websearch`/`webfetch`) runs without asking, while shell, file edits and outside-project access (`bash`/`edit`/`external_directory`) always ask when it is off.
- Whole-phone-storage access inside the guest Linux is a **separate opt-in, off by default**; private mode defaults on with all-files access.
- Phone abilities are opt-in and off by default. API keys stay encrypted on the phone (AES-256-GCM, Keystore-backed); no analytics.
- Local servers listen on loopback only, with authentication. The in-app updater verifies SHA-256 and the signing certificate before installing, only with user confirmation.

## دامنه / Scope

گزارش دربارهٔ خود برنامه، به‌روزرسان، لینوکس داخلی و مسیرهای دسترسی مدل به فایل/شل در دامنه است. ضعف ارائه‌دهنده‌های آنلاین ثالث یا مدل‌های بارگیری‌شونده را به خودشان گزارش بدهید؛ اگر نوا آن را بدتر می‌کند، همین‌جا بگویید.
