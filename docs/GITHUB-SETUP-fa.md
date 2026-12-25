# راهنمای گذاشتن آرمانکس روی گیت‌هاب (مخزن خصوصی)

این مخزن گیت از سورس ۳.۵.۱ ساخته شده و **هیچ کلید امضایی در آن نیست**. کلیدها (`ayar-release.jks` و `keystore.properties`) فقط در پشتیبان آفلاین (`Armanx-full-backup-3.5.1.zip`، پوشهٔ `signing/`) نگه داشته می‌شوند.

> **دسترسی از ایران:** ممکن است دسترسی به گیت‌هاب (سایت، `git push` یا ساخت توکن) از ایران محدود یا ناپایدار باشد و شاید به VPN نیاز داشته باشید. این وضعیت قطعی نیست و ممکن است تغییر کند؛ اگر اتصال قطع شد یا خطای 403/timeout گرفتید، اول همین را بررسی کنید.

## ۱. ساختن مخزن خصوصی

1. وارد github.com شوید ← بالا سمت راست «+» ← **New repository**.
2. نام: مثلاً `armanx`.
3. حتماً **Private** را انتخاب کنید.
4. هیچ README، `.gitignore` یا LICENSE اضافه نکنید (این مخزن خودش آن‌ها را دارد؛ اگر اضافه کنید اولین push رد می‌شود).
5. **Create repository** را بزنید.

## ۲. راه ورود: توکن یا کلید SSH

### الف) توکن دسترسی شخصی (Personal Access Token) — ساده‌تر
1. Settings ← Developer settings ← Personal access tokens ← **Fine-grained tokens** ← Generate new token.
2. Repository access: فقط مخزن `armanx`. Permissions ← Repository ← **Contents: Read and write**.
3. یک تاریخ انقضا بگذارید و توکن را کپی کنید (فقط یک‌بار نشان داده می‌شود).
4. هنگام `git push` نام کاربری گیت‌هاب را بدهید و به‌جای رمز، **توکن** را بچسبانید.
5. توکن را هرگز در فایلی داخل مخزن ننویسید.

### ب) کلید SSH
```sh
ssh-keygen -t ed25519 -C "armanx"          # Enter بزنید تا در ~/.ssh/id_ed25519 ذخیره شود
cat ~/.ssh/id_ed25519.pub                   # این متن را کپی کنید
```
در گیت‌هاب: Settings ← **SSH and GPG keys** ← New SSH key ← متن را بچسبانید. آزمایش: `ssh -T git@github.com`.

## ۳. وصل کردن و فرستادن (push)

از پوشهٔ مخزن (یا پس از باز کردن `Armanx-3.5.1-git-repo.zip`):

```sh
cd armanx
git status                                   # باید تمیز باشد، روی شاخهٔ main
# با توکن (HTTPS):
git remote add origin https://github.com/<نام-کاربری>/armanx.git
# یا با SSH:
# git remote add origin git@github.com:<نام-کاربری>/armanx.git
git push -u origin main
```

اگر فقط فایل bundle دارید:
```sh
git clone Armanx-3.5.1-git.bundle armanx
cd armanx
git remote remove origin                     # origin به فایل bundle اشاره می‌کند
git remote add origin https://github.com/<نام-کاربری>/armanx.git
git push -u origin main
```

برای نسخه‌های بعد: سورس تازه را روی پوشه بریزید (بدون کلیدها)، سپس `git add -A && git commit -m "Armanx X.Y" && git push`.

## ۴. کلیدها فقط در پشتیبان آفلاین

- `ayar-release.jks` و `keystore.properties` **هرگز** commit یا push نمی‌شوند؛ `.gitignore` آن‌ها (و `*.jks`، `*.keystore`، `local.properties`، `build/`، `.gradle/`، `out/`، `*.apk`، `*.gguf`، `*.zim`) را کنار می‌گذارد.
- پیش از هر commit بررسی کنید:
  ```sh
  git ls-files | grep -Ei 'jks|keystore|local.properties|\.apk'   # نباید چیزی چاپ کند
  ```
- اگر روزی کلید به‌اشتباه push شد، پاک کردن آن در commit بعدی کافی نیست (در تاریخچه می‌ماند). باید تاریخچه را بازنویسی کرد و رمزهای آن کلید را لو رفته فرض کرد؛ چون کلید امضای برنامه قابل عوض کردن نیست (به‌روزرسانی روی نسخهٔ نصب‌شده به همین کلید نیاز دارد)، **پیشگیری تنها راه امن است**.
- پشتیبان آفلاین را دست‌کم در دو جای امن نگه دارید.

## ۵. ساخت بدون `keystore.properties`

پس از clone از گیت‌هاب، فایل‌های کلید وجود ندارند. رفتار ساخت:

| حالت | نتیجه |
|---|---|
| `app/keystore.properties` و `app/ayar-release.jks` هستند | release با کلید اصلی امضا می‌شود (گواهی `3d24a406b4909943…`) |
| نیستند، `./gradlew assembleRelease` | Gradle هشدار می‌دهد و release را با **کلید debug** امضا می‌کند؛ نصب‌شدنی است ولی **روی آرمانکس نصب‌شده به‌روزرسانی نمی‌شود** (گواهی متفاوت) |
| نیستند، `./gradlew assembleRelease -PunsignedRelease` | APK بدون امضا (`Armanx-release-unsigned.apk` یا مشابه) که بعداً می‌توان جدا امضا کرد |
| `./gradlew assembleDebug` / `testReleaseUnitTest` | همیشه بدون کلید کار می‌کند |

اسکریپت رسمی ساخت (`build_3.5.1.sh`، فقط در پشتیبان آفلاین) عمداً بدون `keystore.properties` متوقف می‌شود تا APK رسمی اشتباهی با کلید دیگری ساخته نشود. برای ساخت رسمی، دو فایل را از `signing/` پشتیبان در `app/` کپی کنید. راهنمای کامل ساخت: `docs/BUILDING.md`.

## ۶. TODO — پیش از انتشار عمومی

این مخزن فعلاً خصوصی است. `LICENSE` موقتاً Apache-2.0 است و `NOTICE` و `THIRD-PARTY-NOTICES.md` اضافه شده‌اند. اگر بعداً خواستید آن را منتشر کنید:

- [ ] تأیید نهایی مجوز (`LICENSE` فعلاً Apache-2.0؛ قابل تغییر پیش از انتشار).
- [ ] تأیید تعهدات GPL-2.0 (proot) و LGPL-3.0 (talloc): لینک سورس و متن کامل مجوز در Release.
- [ ] تکمیل `THIRD-PARTY-NOTICES.md` و `docs/licenses/` با متن کامل مجوز هر جزء:
  - [ ] **llama.cpp** — MIT (موتور مدل آفلاین؛ باینری‌ها در زمان اجرا بارگیری می‌شوند).
  - [ ] **OpenCode** — MIT (سرور داخل لینوکس؛ مستندات و API در `docs/`).
  - [ ] **Vazirmatn** — SIL Open Font License 1.1 (`docs/fonts/OFL-Vazirmatn.txt`).
  - [ ] **Lucide** — ISC (`docs/licenses/Lucide-ISC.txt`).
  - [ ] Termux terminal-emulator / terminal-view — Apache 2.0 (`docs/licenses/Apache-2.0.txt`، `docs/licenses/THIRD-PARTY-2.4.md`).
  - [ ] بررسی بقیهٔ وابستگی‌های Gradle (AndroidX، Kotlin و…) و مدل‌ها (Qwen، Gemma، EmbeddingGemma) که مجوز جدا دارند.
- [ ] بازبینی تاریخچهٔ git برای هر رمز، توکن یا اطلاعات شخصی (مثلاً با `git log -p | grep -i password`).
- [ ] تصمیم دربارهٔ اسناد OpenCode که در `docs/` کپی شده‌اند.
- [ ] ساخت Release با برچسب `v3.5.1` و گذاشتن `Armanx-3.5.1.apk` + SHA-256 (APKها در خود مخزن commit نمی‌شوند).
