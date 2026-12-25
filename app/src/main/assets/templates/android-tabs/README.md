# {{APP_NAME}}

اپ اندروید چندصفحه‌ای با Kotlin: نوار بالا و نوار پایین با سه صفحهٔ «خانه»، «فهرست» (با جستجو) و «درباره»؛ فارسی و راست‌به‌چپ. ساخته‌شده با قالب آمادهٔ آرمانکس.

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

- `app/src/main/java/…/MainActivity.kt` — نوار بالا، نوار پایین و جابه‌جایی صفحه‌ها (Fragment)
- `HomeFragment.kt`، `ListFragment.kt`، `AboutFragment.kt` — سه صفحه
- `app/src/main/res/menu/bottom_nav.xml` — دکمه‌های نوار پایین
- `app/src/main/res/layout/` — چیدمان‌ها
- `app/src/main/res/values/strings.xml` — متن‌های فارسی

همهٔ چیدمان‌ها راست‌به‌چپ‌اند (`android:layoutDirection="rtl"` روی ریشه، و فقط start/end).

## آزمون

```sh
./gradlew testDebugUnitTest --console=plain
```

اگر Gradle بسته شد («Daemon disappeared» یا کمبود حافظه): `./gradlew --stop` و دوباره.
