ایجنت هوش مصنوعی فارسی روی خود گوشی: مدل آفلاین، لینوکس داخلی و OpenCode

# آرمانکس (Armanx) — نسخهٔ ۳.۵.۱

برنامهٔ اندروید فارسی (راست‌به‌چپ، با انگلیسی کامل) که یک لینوکس اوبونتوی داخلی (proot)، سرور **OpenCode** و یک **مدل آفلاین** (llama.cpp) را روی خود گوشی اجرا می‌کند و از آن‌ها یک ایجنت با حافظهٔ مشترک می‌سازد.

- بسته: `com.ayar.agent` (نام قبلی «دستیار کد» / Ayar؛ شناسه و کلید امضا عوض نمی‌شوند)
- نسخه: **3.6** (versionCode **28**) · حداقل اندروید ۸ (API 26) · هدف API 36 · Kotlin + Android Views
- آزمون‌ها: 759 tests (756 pass, 0 failed, 3 skipped)
- معماری: لینوکس داخلی و مدل آفلاین فقط روی **arm64-v8a** کار می‌کنند؛ روی گوشی‌های **armeabi-v7a** برنامه نصب می‌شود ولی این دو بخش کار نمی‌کنند.

<p>
<img src="docs/screens-3.5.1/12-home-approval-en-light.png" width="200" alt="Home">
<img src="docs/screens-3.5.2/10-offline-sources-en-light.png" width="200" alt="Offline chat with sources">
<img src="docs/screens-3.6/01-offline-interrupted-en-light.png" width="200" alt="Interrupted answer: Continue / Retry (3.6)">
<img src="docs/screens-3.5.2/20-skills-switches-en-light.png" width="200" alt="Skills switches">
<img src="docs/screens-3.5.3/353-34-toolbox-wiki-card-fa-light.png" width="200" alt="Toolbox (fa, RTL)">
</p>

## امکانات / Features

| امکان | توضیح | Feature |
|---|---|---|
| گفتگو با OpenCode | سرور OpenCode در لینوکس داخلی، انتخاب مدل، خط زمانی مراحل، کارت اجازه | OpenCode chat client with step timeline and approvals |
| مدل آفلاین | llama.cpp، Qwen3.5-4B پیش‌فرض (با بینایی)، Gemma اختیاری؛ پیوست متن/PDF/عکس/صدا | Offline llama.cpp model with attachments |
| حالت ایجنت آفلاین | حلقهٔ برنامه→ابزار→مشاهده با اجازه‌های «همیشه بپرس / فقط حساس / خودکار» | Offline agent loop with approval modes |
| حافظهٔ بلندمدت | حافظهٔ مشترک برای همهٔ مدل‌ها (`armanx-mem`)، گفتگوی خصوصی | Shared long-term memory |
| اهداف | کارهای پس‌زمینه با بودجه، زمان‌بندی، شرط و نقطهٔ بازگشت | Background goals |
| توانایی‌های گوشی | ۱۲ توانایی اختیاری (اعلان، هشدار، تقویم، مخاطبان، مکان، «کنترل صفحه»…)، همه پیش‌فرض خاموش | Opt-in phone abilities |
| مهارت‌ها و حالت پروژه | مهارت‌های آماده، پروژهٔ سورس با جست‌وجوی کد، ویرایش با diff و بازگردانی | Skills, source-project mode |
| ابزارها | ترمینال، مدیر فایل کل گوشی، ویرایشگر کد، ویکی‌پدیای آفلاین، OCR/گفتار، خودآزمایی | Terminal, file manager, editor, offline Wikipedia, self-test |

## مجوزهای حساس / Sensitive permissions

این مجوزها برای **توزیع مستقیم APK** (نصب دستی، GitHub Releases) مشکلی ندارند، چون کاربر خودش برنامه را نصب و هر کدام را جدا فعال می‌کند؛ ولی **Google Play** آن‌ها را برای چنین برنامه‌ای (که کار اصلی‌اش مدیر فایل، ساعت زنگ‌دار، فروشگاه یا ابزار دسترس‌پذیری نیست) معمولاً رد می‌کند.

| مجوز | چرا در آرمانکس | چرا Google Play رد می‌کند | Why (EN) |
|---|---|---|---|
| `MANAGE_EXTERNAL_STORAGE` | مدیر فایل کل گوشی و دسترسی ایجنت به «دانلودها» و حافظه | فقط برای مدیر فایل، پشتیبان‌گیر، آنتی‌ویروس و… با فرم اعلام مجاز است | All-files access for the file manager and the agent; Play allows it only for core file-manager-type apps |
| `USE_EXACT_ALARM` | زمان‌بندی دقیق «اهداف» و یادآورها | فقط برای برنامه‌هایی که کار اصلی‌شان ساعت زنگ‌دار یا تقویم است | Exact timing for goals/reminders; Play restricts it to alarm/calendar apps |
| `REQUEST_INSTALL_PACKAGES` | نصب APKهایی که کاربر در پروژه‌هایش می‌سازد | فقط وقتی نصب بسته کار اصلی برنامه باشد | Installing APKs the user builds; Play allows it only when installing packages is the core purpose |
| سرویس دسترس‌پذیری (Accessibility) | «کنترل صفحه» اختیاری برای ایجنت، با هشدار، هر اقدام می‌پرسد، برنامه‌های بانکی/رمز مستثنا | استفاده از API دسترس‌پذیری برای خودکارسازی عمومی (نه کمک به معلولان) ممنوع یا نیازمند اعلام سخت است | Optional screen control; Play rejects non-accessibility automation uses of this API |

## ساخت / Build

راهنمای کامل: [`docs/BUILDING.md`](docs/BUILDING.md) (JDK 17، Android SDK 36، `ANDROID_HOME`، ساختن `keystore.properties`، `./gradlew assembleRelease` از پوشهٔ `app/`).

**کلیدهای امضا در این مخزن نیستند و هرگز commit نمی‌شوند**؛ فقط در پشتیبان آفلاین‌اند. بدون `app/keystore.properties` نسخهٔ release با کلید debug امضا می‌شود (یا با `-PunsignedRelease` بدون امضا) و روی آرمانکس نصب‌شده به‌روزرسانی نمی‌شود. راه‌اندازی گیت‌هاب: [`docs/GITHUB-SETUP-fa.md`](docs/GITHUB-SETUP-fa.md).

## انتشار / Releases

برنامه: APK امضاشدهٔ هر نسخه در **GitHub Releases** با برچسب نسخه (اولی: **`v3.5.1`**، فایل `Armanx-3.5.1.apk` و SHA-256 آن) گذاشته می‌شود؛ APKها در خود مخزن commit نمی‌شوند.

## مجوز / License

فعلاً **Apache-2.0** (`LICENSE`، `NOTICE`). این مخزن **خصوصی** است و می‌توان مجوز را پیش از انتشار عمومی عوض کرد. اجزای دیگران مجوز خودشان را دارند: [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) (proot GPL-2.0، talloc LGPL-3.0، llama.cpp MIT، OpenCode MIT، Vazirmatn OFL-1.1، Lucide ISC، و مدل‌ها/داده‌های بارگیری‌شونده).

## ساختار مخزن

| مسیر | محتوا |
|---|---|
| `app/` | پروژهٔ Gradle (rootProject هنوز `Ayar`)، سورس، آزمون‌ها، کتابخانه‌های Termux، proot/talloc در `jniLibs/` |
| `scripts/` | اسکریپت‌های داخل لینوکس (`armanx-mem`، `armanx-wiki`، `armanx-skill`)، تولید رشته‌ها، `fetch_runtime.sh` |
| `docs/` | یادداشت‌های هر نسخه، عکس‌ها، مجوزها، `BUILDING.md`، `GITHUB-SETUP-fa.md`، راهنمای کامل برنامه `README-app-fa.md` |
| `CHANGELOG.md` | تاریخچهٔ نسخه‌ها از ۲.۶.۱ تا ۳.۵.۱ |

---

## English summary

**Armanx** — a Persian AI agent that runs on the phone itself: offline model, built-in Linux and OpenCode.
Android app (package `com.ayar.agent`, Kotlin + Android Views, minSdk 26, targetSdk 36), version **3.6** (versionCode 28),
759 unit tests (756 pass, 0 failed, 3 skipped). It runs a proot Ubuntu, an OpenCode server and a llama.cpp model on the
phone, with an offline agent mode, shared long-term memory, background goals, opt-in phone abilities, skills, project mode,
terminal, file manager and editor. The built-in Linux and offline model need arm64-v8a; on armeabi-v7a they do not work.

The sensitive permissions above (all-files access, exact alarms, package installs, accessibility) are fine for direct APK
distribution but would likely be rejected on Google Play. Releases go to GitHub Releases (first: `v3.5.1`).
Build: see `docs/BUILDING.md`. Signing keys are never committed. License: Apache-2.0 for now (private repo; may change
before publishing); third-party components keep their own licenses (`THIRD-PARTY-NOTICES.md`).
