# {{APP_NAME}}

اپ اندروید یادداشت و کارها با Kotlin: فهرست با RecyclerView که در پایگاه‌دادهٔ SQLite روی گوشی ذخیره می‌شود؛ افزودن، ویرایش، انجام‌شده، حذف (کشیدن به کنار یا لمس طولانی، با تأیید)؛ فارسی و راست‌به‌چپ. ساخته‌شده با قالب آمادهٔ آرمانکس.

- شناسهٔ بسته: `{{PACKAGE}}`
- Gradle 8.11.1، افزونهٔ اندروید 8.7.3، Kotlin 2.0.21، JDK 17، compileSdk/targetSdk 35، minSdk 24

## ساخت APK

پیش‌نیاز: در آرمانکس «ابزارها › ابزار ساخت APK» یک بار نصب شده باشد.

```sh
./build-apk.sh
```

بار اول وابستگی‌ها دانلود می‌شوند و ۵ تا ۱۵ دقیقه طول می‌کشد. APK در `Download/Armanx/APKs/{{PROJECT}}-debug.apk` قرار می‌گیرد و در «ابزارها › APKهای ساخته‌شده» با دکمهٔ «نصب» دیده می‌شود.
در آرمانکس می‌توانید از منوی پوشهٔ پروژه در «فایل‌ها» گزینهٔ «اجرای سریع» را هم بزنید.

## ساختار

- `app/src/main/java/…/NotesDb.kt` — پایگاه‌داده (SQLiteOpenHelper، جدول `notes`)
- `NotesAdapter.kt` — نمایش هر ردیف فهرست
- `MainActivity.kt` — فهرست، دکمهٔ افزودن، ویرایش و حذف
- `app/src/main/res/layout/` — `activity_main.xml`، `item_note.xml`، `dialog_note.xml`
- `app/src/main/res/values/strings.xml` — متن‌های فارسی

همهٔ چیدمان‌ها راست‌به‌چپ‌اند (`android:layoutDirection="rtl"` روی ریشه، و فقط start/end).

## آزمون

```sh
./gradlew testDebugUnitTest --console=plain
```

اگر Gradle بسته شد («Daemon disappeared» یا کمبود حافظه): `./gradlew --stop` و دوباره.
