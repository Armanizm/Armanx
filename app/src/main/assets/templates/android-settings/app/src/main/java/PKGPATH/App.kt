package {{PACKAGE}}

import android.app.Application

/** پیش از باز شدن هر صفحه، تم ذخیره‌شده را اعمال می‌کند (وگرنه اپ یک لحظه با تم اشتباه باز می‌شود). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.applyTheme(Prefs.theme(this))
    }
}
