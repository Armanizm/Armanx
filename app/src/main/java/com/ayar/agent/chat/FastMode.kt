package com.ayar.agent.chat

/**
 * 5.3 «پاسخ سریع»: most messages in the main chat are conversation — a question, an opinion, a comparison — yet they
 * used to go to OpenCode's full `build` agent: ~7–10K tokens of system prompt and tool schemas, a web search the
 * question never needed, and one extra model round-trip per tool step. On a free model with a big context that is
 * minutes. [route] sends plain chat to the light `armanx-fast` agent (short prompt, web tools only; written into the
 * OpenCode config by GuestSetup) and keeps real agent work — files, code, terminal, projects, phone actions,
 * schedules — on the full agent. Pure and conservative: anything that smells like a task stays full, and a user who
 * picked an agent themselves is never overridden.
 */
object FastMode {
    const val AGENT_ID = "armanx-fast"

    /** 5.5: the lean agent for real work in the main chat (GuestSetup.applyLeanMainAgent). */
    const val MAIN_AGENT_ID = "armanx-main"

    enum class Route { FAST, FULL }

    /** Longer than this is rarely plain chat (a pasted text to work on, a spec, a log). */
    const val MAX_FAST_CHARS = 800

    /**
     * Where one message goes. [userPickedAgent] = the user chose an agent in the picker (their choice always wins);
     * [inProject] = a project chat (its folder is the point); [hasAttachments] = files/pictures ride along.
     */
    fun route(text: String, hasAttachments: Boolean = false, inProject: Boolean = false, userPickedAgent: Boolean = false): Route {
        val t = text.trim()
        if (t.isEmpty() || hasAttachments || inProject || userPickedAgent) return Route.FULL
        if (t.length > MAX_FAST_CHARS) return Route.FULL
        val low = t.lowercase()
        if (TASK_MARKERS.any { it in low }) return Route.FULL
        if (PATH_OR_URL.containsMatchIn(t)) return Route.FULL
        return Route.FAST
    }

    /**
     * 5.5: true when a main-chat request needs a tool the lean main agent hides (schedule / media MCP tools), so
     * it must go to the full `build` agent instead. Conservative like [route]: a false positive only costs the
     * lean saving for one turn, a false negative would lose the capability.
     */
    fun needsFullTools(text: String): Boolean {
        val low = text.lowercase()
        return FULL_TOOL_MARKERS.any { it in low }
    }

    private val FULL_TOOL_MARKERS = listOf(
        // schedule / reminders
        "زمان‌بندی", "زمان بندی", "یادآوری", "هر روز", "هر شب", "هر صبح", "schedule", "remind",
        // media: OCR / speech to text / text to speech
        "ocr", "متن عکس", "متن تصویر", "اسکن", "رونویسی", "پیاده کن", "به متن تبدیل", "متن صوت", "فایل صوتی رو",
        "بخونش", "با صدا بگو", "صدا بساز", "transcribe", "speech to text", "text to speech", "read it aloud",
    )

    /** True when [id] is the fast agent (so the picker/settings never treat it as a user-picked full agent). */
    fun isFastAgent(id: String?): Boolean = id == AGENT_ID

    private val PATH_OR_URL = Regex("""https?://|/root/|~/|\.(kt|java|py|js|ts|json|xml|gradle|md|sh|apk|zip|pdf|docx?|xlsx?)\b""")

    /**
     * Words that mean "do something on the phone / in the Linux system", Persian and English. Deliberately broad:
     * a false FULL only costs speed, a false FAST costs capability. Opinion/comparison words are absent on purpose —
     * «مقایسه کن و نمره بده» is exactly the message that used to take three minutes.
     */
    private val TASK_MARKERS = listOf(
        // Persian: build / change / run things
        "بساز", "ساخته", "درست کن", "درستش کن", "اصلاح", "تغییر بده", "ویرایش", "حذف", "پاک کن", "نصب", "اجرا کن",
        "دانلود", "آپلود", "فایل", "پروژه", "ترمینال", "اسکریپت", "کد بزن", "کد بنویس", "برنامه‌نویسی", "برنامه نویسی",
        "تست کن", "بیلد", "کامپایل", "دیباگ", "باگ", "خطای کد", "گیت", "کامیت", "پوش کن", "مرج", "دیپلوی",
        "زمان‌بندی", "زمان بندی", "یادآوری بذار", "یادآوری بگذار", "هر روز صبح", "هر شب",
        "تماس بگیر", "زنگ بزن", "پیام بفرست", "پیامک", "عکس بگیر", "اسکرین‌شات", "اسکرین شات", "ضبط کن",
        "باز کن", "ببندش", "روشن کن", "خاموش کن", "تنظیمات رو", "تنظیمات را",
        "پوشه", "دایرکتوری", "سرور رو", "سرور را", "لینوکس", "اوبونتو", "پکیج", "کتابخونه نصب", "کتابخانه نصب",
        "آپدیت کن", "به‌روزرسانی کن", "به روزرسانی کن", "ارتقا بده",
        // English
        "build ", "create a", "create the", "make a file", "make an app", "write code", "fix ", "edit ", "delete",
        "install", "run ", "execute", "download", "upload", "terminal", "script", "debug", "compile", "refactor",
        "commit", "push ", "deploy", "schedule", "remind me", "call ", "send a message", "take a photo",
        "screenshot", "open the", "update everything", "apk", "gradle", "git ",
    )
}
