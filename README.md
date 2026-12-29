ایجنت هوش مصنوعی فارسی روی خود گوشی: مدل آفلاین، لینوکس داخلی و OpenCode

# نوا (Nova) — نسخهٔ ۵.۱۵

> Nova (formerly Armanx, originally Ayar) — نوا (پیش‌تر آرمانکس، در آغاز ایار). از ۵.۴ نام برنامه **Nova** و آیکونش جغد نواست؛ شناسهٔ بسته و کلید امضا عوض نشده‌اند، پس به‌روزرسانی درجا و داده‌ها سر جایشان می‌مانند.

برنامهٔ اندروید فارسی (راست‌به‌چپ، با انگلیسی کامل) که یک لینوکس اوبونتوی داخلی (proot)، سرور **OpenCode** و یک **مدل آفلاین** (llama.cpp) را روی خود گوشی اجرا می‌کند و از آن‌ها یک ایجنت با حافظهٔ مشترک می‌سازد.

- نسخه: **5.15** (versionCode **61**) · حداقل اندروید ۸ (API 26) · هدف API 36 · Kotlin + Android Views
- آزمون‌ها: همهٔ آزمون‌های واحد و صفحه (Robolectric) پیش از هر انتشار در GitHub Actions اجرا می‌شوند
- معماری: لینوکس داخلی و مدل آفلاین فقط روی **arm64-v8a** کار می‌کنند؛ روی گوشی‌های **armeabi-v7a** برنامه نصب می‌شود ولی این دو بخش کار نمی‌کنند.

<p>
<img src="docs/screens-5.8/01-chat-home.jpg" width="200" alt="گفتگوی تازه / New chat">
<img src="docs/screens-5.8/02-chat-tools.jpg" width="200" alt="چت آنلاین / Online chat">
<img src="docs/screens-5.8/03-offline-chat.jpg" width="200" alt="چت آفلاین (Qwen3.5 4B) / Offline chat">
<img src="docs/screens-5.8/04-free-providers.jpg" width="200" alt="ارائه‌دهنده‌های رایگان / Free providers">
<img src="docs/screens-5.8/05-settings.jpg" width="200" alt="تنظیمات / Settings">
<img src="docs/screens-5.8/06-phone-abilities.jpg" width="200" alt="توانایی‌های گوشی / Phone abilities">
<img src="docs/screens-5.8/07-skills.jpg" width="200" alt="مهارت‌ها / Skills">
</p>

## تازه‌ها / What's new (5.0 – 5.15)

- **۵.۱۵ اشتراک‌گذاری به نوا:** از منوی Share هر برنامه‌ای متن، لینک، PDF یا عکس را به نوا بفرستید و همان‌جا بگویید خلاصه، ترجمه، توضیح یا نگه‌داری در حافظه کند و در گفتگوی تازه یا ادامهٔ فعلی برود؛ متن آماده در کادر پیام می‌نشیند و تا ارسال نکنید چیزی به مدل نمی‌رود. سقف فایل روشن است (۱۰ فایل، هر کدام ۵۰ مگابایت، روی هم ۱۰۰ مگابایت) و اشتراک قبل از پایان راه‌اندازی هم گم نمی‌شود.
- **۵.۱۴ چک سلامت ارائه‌دهنده‌ها:** دکمهٔ «چک سلامت همه» با یک پیام یک‌توکنی وضعیت هر ارائه‌دهنده را سبز/زرد/قرمز می‌کند، با زمان پاسخ و دلیل کوتاه؛ قرمز تازه نیم ساعت از زنجیرهٔ جایگزین رد می‌شود و انتخاب دستی همیشه مقدم است.
- **۵.۱۳ فهرست ارائه‌دهنده‌ها از راه دور:** فایل `providers.json` روی مخزن، کنار `version.json`، روزی یک بار خوانده می‌شود؛ اگر ارائه‌دهنده‌ای بمیرد یا پولی شود بدون نسخهٔ جدید پنهان می‌شود و کلید ذخیره‌شده‌ات سر جایش می‌ماند. کم‌اعتمادها با نشان ⚠ و دلیل دیده می‌شوند. فایل فقط می‌تواند پنهان یا کم‌اعتماد کند و نمی‌تواند آدرس، مدل یا کلید تازه تزریق کند.
- **۵.۱۲ حافظه و شناخت سلیقه:** پروفایل سلیقهٔ ساخت‌یافته (لحن، قالب پاسخ، علاقه‌ها، پروژه‌ها، چیزهایی که دوست ندارید) که نوا از گفتگوها پر می‌کند و شما اصلاحش می‌کنید؛ نشان «از حافظه استفاده شد» زیر پاسخ و فراموشی کنترل‌شده. همه روی گوشی و بدون توکن اضافه.
- **۵.۱۱ حذف LLM7.io:** چون دیگر رایگان نیست حذف شد، بدون جایگزین؛ کلید ذخیره‌شده‌اش خودکار پاک می‌شود و بقیهٔ ارائه‌دهنده‌ها سر جایشان‌اند.
- **۵.۱۰ راهنمای راه‌اندازی:** راه‌اندازی کاربر جدید قدم‌به‌قدم با چک‌لیست زندهٔ نصب و قدم‌های اختیاری؛ از تنظیمات هم در دسترس است.
- **۵.۹ دربارهٔ سازنده:** کارت سازنده در صفحهٔ «درباره»، و به‌روزرسان داخل برنامه به مخزن Armanizm/Nova_AI رفت.
- **۵.۸ مرکز ارائه‌دهنده‌های رایگان:** در «مدل آنلاین و کلید API» هر ارائه‌دهندهٔ رایگان کارت خودش را دارد (Google Gemini، Groq، Cloudflare Workers AI، Z.ai، NVIDIA NIM، Cohere، SambaNova، Requesty؛ و بدون کلید: Kilo Gateway) با «آزمایش اتصال»؛ کلیدها رمزنگاری‌شده روی گوشی می‌مانند. زنجیرهٔ جایگزین بزرگ‌تر شد تا اگر مدلی به سقف سهمیه خورد، نوا خودکار سراغ بعدی برود.
- **۵.۷ آواتار زندهٔ نوا:** طرح تازهٔ جغد با انیمیشن برای هر حالت (انتظار، فکر، کار، موفق، خطا) و حالت‌های گوش‌دادن و حرف‌زدن در گفت‌وگوی صوتی.
- **۵.۶ تم مشکی واقعی:** پس‌زمینهٔ `#000000`، رنگ فیروزه‌ای نوا به‌جای بنفش، و کارت جدا برای هر تنظیم.
- **۵.۵ کم‌مصرف:** سقف خروجی ابزارها، فشرده‌سازی سبک‌تر و ایجنت لاغرتر برای چت اصلی، تا توکن کمتری مصرف شود.
- **۵.۳ پاسخ سریع:** پیام‌های چتی و سؤال‌ها به ایجنت سبک می‌روند و کارهای واقعی (فایل، کد، ترمینال، پروژه) روی ایجنت کامل می‌مانند.
- **۵.۰–۵.۴ نوا:** نام برنامه Nova و آیکونش جغد نوا شد، و نوا بالای وسط چت نشست.
- EN: share to Nova (5.15), provider health check (5.14), memory and taste profile (5.12), LLM7.io removed (5.11), step-by-step setup guide (5.10), creator card and Nova_AI updater (5.9), free-provider hub with a longer automatic fallback chain (5.8), living animated avatar (5.7), true-black theme (5.6), low-token core (5.5), fast replies (5.3), Nova rebrand (5.0–5.4).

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
| ارائه‌دهنده‌های رایگان | کارت جدا برای Gemini، Groq، Cloudflare، Kilo و…، با زنجیرهٔ جایگزین خودکار وقتی سهمیهٔ مدلی تمام شود و چک سلامت سبز/زرد/قرمز | Free online providers with automatic fallback and a health check |
| اشتراک‌گذاری به نوا | از منوی Share هر برنامه متن، لینک، PDF یا عکس را بفرستید و کار دلخواه (خلاصه، ترجمه، توضیح، حافظه) را انتخاب کنید | Share text, links, PDFs and photos into Nova |
| پاسخ سریع و کم‌مصرف | چت ساده با ایجنت سبک، کارهای واقعی با ایجنت کامل؛ خروجی ابزارها و حافظه سبک‌تر | Fast mode and low-token core |
| کار از داخل چت | ایجنت کارها را از چت انجام می‌دهد و برای صفحه‌ها دکمه می‌گذارد (`armanx://`)؛ ترمینال، فایل‌ها، ابزار ساخت APK و… در «تنظیمات ← پیشرفته» | Chat-first: the agent acts from the chat and adds screen buttons; terminal, files, APK toolchain etc. under Settings → Advanced |

## مجوزهای حساس / Sensitive permissions

این مجوزها برای **توزیع مستقیم APK** (نصب دستی، GitHub Releases) مشکلی ندارند، چون کاربر خودش برنامه را نصب و هر کدام را جدا فعال می‌کند؛ ولی **Google Play** آن‌ها را برای چنین برنامه‌ای (که کار اصلی‌اش مدیر فایل، ساعت زنگ‌دار، فروشگاه یا ابزار دسترس‌پذیری نیست) معمولاً رد می‌کند.

| مجوز | چرا در نوا | چرا Google Play رد می‌کند | Why (EN) |
|---|---|---|---|
| `MANAGE_EXTERNAL_STORAGE` | مدیر فایل کل گوشی و دسترسی ایجنت به «دانلودها» و حافظه | فقط برای مدیر فایل، پشتیبان‌گیر، آنتی‌ویروس و… با فرم اعلام مجاز است | All-files access for the file manager and the agent; Play allows it only for core file-manager-type apps |
| `USE_EXACT_ALARM` | زمان‌بندی دقیق «اهداف» و یادآورها | فقط برای برنامه‌هایی که کار اصلی‌شان ساعت زنگ‌دار یا تقویم است | Exact timing for goals/reminders; Play restricts it to alarm/calendar apps |
| `REQUEST_INSTALL_PACKAGES` | نصب APKهایی که کاربر در پروژه‌هایش می‌سازد | فقط وقتی نصب بسته کار اصلی برنامه باشد | Installing APKs the user builds; Play allows it only when installing packages is the core purpose |
| سرویس دسترس‌پذیری (Accessibility) | «کنترل صفحه» اختیاری برای ایجنت، با هشدار، هر اقدام می‌پرسد، برنامه‌های بانکی/رمز مستثنا | استفاده از API دسترس‌پذیری برای خودکارسازی عمومی (نه کمک به معلولان) ممنوع یا نیازمند اعلام سخت است | Optional screen control; Play rejects non-accessibility automation uses of this API |

## ساخت / Build

راهنمای کامل: [`docs/BUILDING.md`](docs/BUILDING.md) (JDK 17، Android SDK 36، `ANDROID_HOME`، ساختن `keystore.properties`، `./gradlew assembleRelease` از پوشهٔ `app/`).

**کلیدهای امضا در این مخزن نیستند و هرگز commit نمی‌شوند**؛ فقط در پشتیبان آفلاین‌اند. بدون `app/keystore.properties` نسخهٔ release با کلید debug امضا می‌شود (یا با `-PunsignedRelease` بدون امضا) و روی نوا نصب‌شده به‌روزرسانی نمی‌شود. راه‌اندازی گیت‌هاب: [`docs/GITHUB-SETUP-fa.md`](docs/GITHUB-SETUP-fa.md).

## انتشار / Releases

این مخزن **عمومی** است. APK امضاشدهٔ هر نسخه در **GitHub Releases** (برچسب `vX.Y`) و همچنین در پوشهٔ `apk/` همین مخزن گذاشته می‌شود، چون به‌روزرسان داخل برنامه `version.json` و APK را از شاخهٔ `main` (raw) می‌خواند و SHA-256 و گواهی امضا را بررسی می‌کند. کلیدهای امضا هرگز commit نمی‌شوند.

## مجوز / License

فعلاً **Apache-2.0** (`LICENSE`، `NOTICE`).  اجزای دیگران مجوز خودشان را دارند: [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md) (proot GPL-2.0، talloc LGPL-3.0، llama.cpp MIT، OpenCode MIT، Vazirmatn OFL-1.1، Lucide ISC، و مدل‌ها/داده‌های بارگیری‌شونده).

## ساختار مخزن

| مسیر | محتوا |
|---|---|
| `app/` | پروژهٔ Gradle (rootProject هنوز `Ayar`)، سورس، آزمون‌ها، کتابخانه‌های Termux، proot/talloc در `jniLibs/` |
| `scripts/` | اسکریپت‌های داخل لینوکس (`armanx-mem`، `armanx-wiki`، `armanx-skill`)، تولید رشته‌ها، `fetch_runtime.sh` |
| `docs/` | یادداشت‌های هر نسخه، عکس‌ها، مجوزها، `BUILDING.md`، `GITHUB-SETUP-fa.md`، راهنمای کامل برنامه `README-app-fa.md` |
| `CHANGELOG.md` | تاریخچهٔ نسخه‌ها از ۲.۶.۱ تا ۵.۱۵ |

---

## English summary

**Nova** — a Persian AI agent that runs on the phone itself: offline model, built-in Linux and OpenCode.
Android app (package `com.ayar.agent`, Kotlin + Android Views, minSdk 26, targetSdk 36), version **5.15** (versionCode 61);
all unit and Robolectric screen tests run in GitHub Actions before every release. It runs a proot Ubuntu, an OpenCode server and a llama.cpp model on the
phone, with an offline agent mode, hands-free voice conversation (4.5), scheduled jobs created from chat with a confirmation card (4.6), fast replies and a low-token core (5.3–5.5), a living Nova avatar (5.7), a hub of free online providers with automatic fallback (5.8), a step-by-step setup guide (5.10), a learned taste profile with controlled forgetting (5.12), a free-provider list that updates from a remote providers.json without a release (5.13), a provider health check (5.14), sharing text, links, PDFs and photos into Nova from any app (5.15), shared long-term memory, background goals, opt-in phone abilities, skills, project mode,
terminal, file manager and editor. The built-in Linux and offline model need arm64-v8a; on armeabi-v7a they do not work.

The sensitive permissions above (all-files access, exact alarms, package installs, accessibility) are fine for direct APK
distribution but would likely be rejected on Google Play. The repo is public. Signed APKs go to GitHub Releases and to `apk/` in this repo, because the in-app updater downloads from raw `main` (and checks SHA-256 and the signing certificate).
Build: see `docs/BUILDING.md`. Signing keys are never committed. License: Apache-2.0; third-party components keep their own licenses (`THIRD-PARTY-NOTICES.md`).
