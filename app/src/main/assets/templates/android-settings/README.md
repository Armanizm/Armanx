# {{APP_NAME}}

اپ اندروید با صفحهٔ تنظیمات و تم تاریک با Kotlin: انتخاب تم (روشن / تاریک / پیروی از سیستم) که ذخیره می‌شود، نام شما و اندازهٔ متن؛ فارسی و راست‌به‌چپ. ساخته‌شده با قالب آمادهٔ آرمانکس.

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

- `app/src/main/java/…/App.kt` — تم ذخیره‌شده را پیش از باز شدن هر صفحه اعمال می‌کند
- `Prefs.kt` — کلیدهای تنظیمات و اعمال تم با `AppCompatDelegate`
- `MainActivity.kt` — صفحهٔ اصلی (خوشامد با نام و اندازهٔ متن انتخابی)
- `SettingsActivity.kt` — صفحهٔ تنظیمات (AndroidX Preference)
- `app/src/main/res/xml/preferences.xml` — فهرست تنظیمات
- `app/src/main/res/values/themes.xml` — تم DayNight (روشن و تاریک)

همهٔ چیدمان‌ها راست‌به‌چپ‌اند (`android:layoutDirection="rtl"` روی ریشه، و فقط start/end).

## آزمون

```sh
./gradlew testDebugUnitTest --console=plain
```

اگر Gradle بسته شد («Daemon disappeared» یا کمبود حافظه): `./gradlew --stop` و دوباره.
