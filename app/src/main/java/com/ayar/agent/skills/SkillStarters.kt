package com.ayar.agent.skills

/** 3.4: the starter skills (added once; the user may edit or delete them). 5.17 adds project-work. */
object SkillStarters {
    val SORT_DOWNLOADS = Skill(
        name = "sort-downloads",
        title = "مرتب‌سازی Download",
        description = "فایل‌های پوشهٔ Download گوشی را بر اساس نوع در پوشه‌های جدا (عکس، ویدیو، سند، صدا، فشرده، APK) مرتب می‌کند؛ اول برنامه را نشان می‌دهد.",
        trigger = "مرتب کردن دانلود download پوشه شلوغ فایل‌ها دسته‌بندی organize sort downloads",
        steps = """1. با `list_dir` پوشهٔ `/sdcard/Download` را ببین (فقط سطح اول؛ پوشهٔ `Armanx` و پوشه‌های موجود را دست نزن).
2. اول بدون جابه‌جایی برنامه بساز: `python3 ~/.armanx/skills/sort-downloads/scripts/plan.py` (فقط خواندن؛ نشان می‌دهد هر فایل به کدام پوشه می‌رود).
3. برنامه را کوتاه به کاربر بگو (چند فایل به هر پوشه).
4. اگر کاربر خواسته بود همین حالا مرتب شود: `python3 ~/.armanx/skills/sort-downloads/scripts/organize.py --apply` (جابه‌جایی است، پس اجازه می‌خواهد).
5. با `list_dir` نتیجه را بررسی کن و در پایان بگو چند فایل به کجا رفت. هیچ فایلی را پاک نکن.""",
        scripts = mapOf("plan.py" to """#!/usr/bin/env python3
# Nova starter skill: read-only plan for sorting /sdcard/Download by file type (moves nothing).
import os, sys
SRC = sys.argv[sys.argv.index('--dir') + 1] if '--dir' in sys.argv else '/sdcard/Download'
GROUPS = {
    'Images': {'jpg', 'jpeg', 'png', 'gif', 'webp', 'heic', 'bmp'},
    'Videos': {'mp4', 'mkv', 'mov', 'avi', 'webm', '3gp'},
    'Documents': {'pdf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'txt', 'md', 'csv', 'epub'},
    'Music': {'mp3', 'm4a', 'ogg', 'wav', 'flac', 'opus', 'aac'},
    'Archives': {'zip', 'rar', '7z', 'tar', 'gz', 'xz'},
    'APKs': {'apk', 'apks', 'xapk'},
}
counts = {}
for f in sorted(os.listdir(SRC)):
    if f.startswith('.') or not os.path.isfile(os.path.join(SRC, f)):
        continue
    ext = f.rsplit('.', 1)[-1].lower() if '.' in f else ''
    for g, exts in GROUPS.items():
        if ext in exts:
            counts.setdefault(g, []).append(f)
            break
for g, files in counts.items():
    print('%s/ <- %d file(s): %s' % (g, len(files), ', '.join(files[:5]) + (' ...' if len(files) > 5 else '')))
print('nothing to sort' if not counts else 'plan only, nothing moved')
""", "organize.py" to """#!/usr/bin/env python3
# Nova starter skill: sort /sdcard/Download by file type. Dry run by default; --apply moves files (never deletes).
import os, shutil, sys
SRC = sys.argv[sys.argv.index('--dir') + 1] if '--dir' in sys.argv else '/sdcard/Download'
APPLY = '--apply' in sys.argv
GROUPS = {
    'Images': {'jpg', 'jpeg', 'png', 'gif', 'webp', 'heic', 'bmp'},
    'Videos': {'mp4', 'mkv', 'mov', 'avi', 'webm', '3gp'},
    'Documents': {'pdf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'txt', 'md', 'csv', 'epub'},
    'Music': {'mp3', 'm4a', 'ogg', 'wav', 'flac', 'opus', 'aac'},
    'Archives': {'zip', 'rar', '7z', 'tar', 'gz', 'xz'},
    'APKs': {'apk', 'apks', 'xapk'},
}
def group(name):
    ext = name.rsplit('.', 1)[-1].lower() if '.' in name else ''
    for g, exts in GROUPS.items():
        if ext in exts:
            return g
    return None
plan = {}
for f in sorted(os.listdir(SRC)):
    p = os.path.join(SRC, f)
    if not os.path.isfile(p) or f.startswith('.'):
        continue
    g = group(f)
    if g:
        plan.setdefault(g, []).append(f)
for g, files in plan.items():
    print('%s: %d file(s)' % (g, len(files)))
    for f in files:
        dest_dir = os.path.join(SRC, g)
        dest = os.path.join(dest_dir, f)
        if APPLY:
            os.makedirs(dest_dir, exist_ok=True)
            if os.path.exists(dest):
                base, dot, ext = f.rpartition('.')
                dest = os.path.join(dest_dir, '%s-1.%s' % (base, ext) if dot else f + '-1')
            shutil.move(os.path.join(SRC, f), dest)
if not plan:
    print('nothing to sort')
print('moved' if APPLY else 'dry run (add --apply to move)')
"""),
    )

    val PDF_SUMMARY = Skill(
        name = "pdf-summary",
        title = "خلاصهٔ فایل PDF",
        description = "متن یک فایل PDF را بیرون می‌کشد (برای PDF اسکن‌شده با OCR) و خلاصهٔ فارسی کوتاهی با نکته‌های اصلی می‌نویسد و ذخیره می‌کند.",
        trigger = "خلاصه pdf پی‌دی‌اف سند مقاله کتاب summarize summary",
        steps = """1. مسیر PDF را از کاربر بگیر یا با `search_files` (mode=name، پوشهٔ `/sdcard/Download`) پیدا کن.
2. متن را بگیر: `pdftotext -layout "<pdf>" - | head -c 20000` با `run_shell`. اگر `pdftotext` نبود، `read_file` روی PDF را امتحان نکن؛ بگو بستهٔ «اسناد» جعبه‌ابزار لازم است.
3. اگر متن تقریباً خالی بود (PDF اسکن‌شده)، ابزار `ocr` را روی همان فایل اجرا کن.
4. اگر متن بلند است، بخش‌به‌بخش بخوان (حداکثر حدود ۲۰ هزار نویسه) و برای هر بخش چند نکته یادداشت کن.
5. خلاصه: یک بند کوتاه + ۵ تا ۸ نکتهٔ مهم، به فارسی؛ عددها و نام‌ها را دقیق از متن بیاور.
6. خلاصه را با `write_file` در `summary-<نام فایل>.md` (در پوشهٔ کار) ذخیره کن و مسیرش را بگو.""",
    )

    val PHONE_STATUS = Skill(
        name = "phone-status-report",
        title = "گزارش وضعیت گوشی",
        description = "گزارش کوتاهی از باتری، فضای ذخیره‌سازی، حافظهٔ لینوکس و بزرگ‌ترین پوشه‌های گوشی می‌سازد (فقط خواندن؛ چیزی تغییر نمی‌کند).",
        trigger = "وضعیت گوشی باتری فضا حافظه پر شده گزارش phone status storage battery",
        steps = """1. اگر ابزار `device_status` هست، آن را صدا بزن (باتری، شارژ، فضا، شبکه).
2. با `run_shell` اسکریپت را اجرا کن: `bash ~/.armanx/skills/phone-status-report/scripts/status.sh` (فقط خواندن است).
3. گزارش فارسی بنویس: باتری، فضای آزاد گوشی، پنج پوشهٔ بزرگ در `/sdcard`، فضای لینوکس، و یک پیشنهاد کوتاه اگر فضا کم است (چیزی را پاک نکن).
4. گزارش را با `write_file` در `phone-status.md` (در پوشهٔ کار) ذخیره کن و مسیرش را بگو.""",
        scripts = mapOf("status.sh" to """#!/bin/sh
# Nova starter skill: read-only phone/Linux status (no changes).
echo "== date"; date
echo "== phone storage"; df -h /sdcard 2>/dev/null | tail -1
echo "== largest folders in /sdcard (MB)"; du -sm /sdcard/* 2>/dev/null | sort -rn | head -5
echo "== Linux disk"; df -h / | tail -1
echo "== memory (MB)"; free -m 2>/dev/null | head -2
echo "== uptime"; uptime 2>/dev/null
"""),
    )

    val ANALYZE_SOURCE = Skill(
        name = "analyze-source-project",
        title = "تحلیل سورس پروژه",
        description = "سورس یک برنامه (پروژهٔ باز‌شده از زیپ) را بررسی می‌کند: ساختار، زبان‌ها، فایل‌های ساخت، نقطه‌های شروع و بخش‌های اصلی، و گزارش فارسی کوتاهی می‌نویسد؛ چیزی را تغییر نمی‌دهد.",
        trigger = "تحلیل سورس کد پروژه برنامه ساختار معماری بررسی کد zip زیپ analyze source code project structure architecture review",
        steps = """1. فهرست پروژه در پیام سیستم است (PROJECT …)؛ اول همان را بخوان: زبان‌ها، فایل‌های ساخت، نقطه‌های شروع، پوشه‌ها.
2. README و فایل‌های ساخت (build.gradle / package.json / pyproject.toml …) را با `read_file` بخوان (فقط بخش‌های لازم، با offset).
3. با `search_code` و `symbols=true` کلاس‌ها و تابع‌های اصلی را پیدا کن؛ برای هر بخش مهم فقط چند خط اطرافش را با `read_file` (offset و end_line) بخوان، نه کل فایل.
4. گزارش فارسی: این برنامه چه می‌کند، ساختار پوشه‌ها، جریان اصلی (از نقطهٔ شروع تا صفحه‌ها/سرویس‌ها)، وابستگی‌ها، و ۳ تا ۵ مشکل یا پیشنهاد مشخص با نام فایل و شمارهٔ خط.
5. گزارش را با `write_file` در `.armanx/analysis.md` داخل پروژه ذخیره کن (فقط اگر کاربر گزارش فایل خواسته) و در پایان خلاصه را بگو. هیچ فایل کدی را تغییر نده.""",
    )

    val APPLY_CODE_CHANGE = Skill(
        name = "apply-code-change",
        title = "اعمال تغییر در کد",
        description = "یک تغییر مشخص در سورس پروژه (رفع باگ، افزودن قابلیت، تغییر متن) را با ویرایش‌های کوچک edit_file انجام می‌دهد، هر گام قابل بازگرداندن است و در پایان تغییرها را توضیح می‌دهد.",
        trigger = "تغییر کد اصلاح باگ رفع خطا اضافه کردن قابلیت ویرایش سورس refactor fix bug change code edit feature",
        steps = """1. خواستهٔ کاربر را در یک جمله بازگو کن و فایل‌های مربوط را با `search_code` پیدا کن (متن خطا، نام کلاس/تابع، متن روی صفحه).
2. پیش از هر تغییر، بخش مربوط را با `read_file` (offset و end_line) بخوان تا متن دقیق را ببینی.
3. تغییر را با `edit_file` بده: `find` = متن دقیق فعلی (بدون شمارهٔ خط، یکتا، چند خط اطراف برای یکتا شدن)، `replace` = متن تازه. برای چند تغییر نزدیک هم می‌شود `patch` (diff یکپارچه) داد. هر بار یک تغییر کوچک.
4. اگر `edit_file` خطا داد (پیدا نشد / چندبار پیدا شد)، دوباره بخوان و متن را دقیق‌تر کن؛ هرگز کل فایل را با `write_file` بازنویسی نکن.
5. بعد از تغییرها با `search_code` بررسی کن جای دیگری هم نیاز به تغییر دارد (نام‌های تغییرکرده، importها).
6. فقط اگر کاربر خواسته: ساخت یا آزمون با `run_shell` (مثلاً `./gradlew assembleDebug` یا `pytest -q`) و خلاصهٔ خطاها.
7. پایان: به فارسی بگو کدام فایل‌ها و چرا تغییر کرد، و یادآوری کن که «بازگرداندن» هر گام را برمی‌گرداند و «خروجی زیپ» پروژهٔ تغییرکرده را با پچ می‌سازد.""",
    )


    /**
     * 5.17 «کار پروژه»: the light Persian project-work skill (the principles of Superpowers and anti-slop, kept
     * short for free models). Nova picks it herself for building/fixing a page, app or code project; the trigger
     * and description say when, and the steps say when not to use it (plain chat never pays for it).
     */
    val PROJECT_WORK = Skill(
        name = "project-work",
        title = "کار پروژه",
        description = "برای ساخت یا اصلاح صفحه، اپ یا پروژهٔ کد: طراحی کوتاه، برنامهٔ چک‌لیستی، تست قبل از تحویل و بازبینی، بدون خروجی قالبی. برای گفت‌وگوی ساده نیست.",
        trigger = "ساخت بساز صفحه اپ برنامه کد پروژه طراحی تست بازبینی اصلاح قابلیت build page app code project design test review feature ui",
        steps = """این مهارت فقط برای ساخت یا اصلاح صفحه، اپ یا پروژهٔ کد است؛ برای گفت‌وگوی ساده، سؤال و جواب و ترجمه از آن استفاده نکن.
1. طراحی کوتاه: قبل از کد، در چند خط بگو چه می‌سازی، برای چه کسی و چه چیزی نمی‌سازی. اگر خواسته روشن است از کاربر سؤال اضافه نپرس؛ اگر مبهم است فقط یک سؤال کوتاه بپرس.
2. برنامهٔ چک‌لیستی: کار را به قدم‌های کوچک قابل بررسی بشکن و همان‌جا نشان بده؛ هر قدم که تمام شد تیکش بزن.
3. جهت طراحی از پروفایل سلیقهٔ کاربر و حافظه بیاید (رنگ، لحن، سادگی)، نه از قالب آماده. خروجی قالبی ممنوع: آمار و عدد ساختگی، متن تبلیغاتی توخالی، کارت و بخش بی‌دلیل، ایموجی تزئینی و کامنت‌هایی که کد را تکرار می‌کنند را حذف کن؛ هر عنصر باید دلیل داشته باشد.
4. کوچک بساز: اول کمترین نسخهٔ کارآمد، بعد اگر لازم بود گسترش بده. فایل‌های موجود را با ویرایش کوچک تغییر بده، نه بازنویسی کامل.
5. تست قبل از تحویل: تست یا بررسی موجود پروژه را اجرا کن؛ اگر تست نیست، دست‌کم مسیر اصلی را خودت بررسی کن و نتیجه را همان‌طور که هست بگو، نه «حتماً کار می‌کند».
6. بازبینی پایانی: یک بار خروجی را مثل منتقد بخوان — چیزی قالبی، اضافه یا ناتمام مانده؟ اصلاحش کن، بعد تحویل بده: چه ساخته شد، چطور بررسی شد، چه چیزی بیرون از این نسخه ماند.""",
    )

    val ALL = listOf(SORT_DOWNLOADS, PDF_SUMMARY, PHONE_STATUS, ANALYZE_SOURCE, APPLY_CODE_CHANGE, PROJECT_WORK)

    /** 4.2: English title and description of each starter (the steps stay as written: only the model reads them). */
    val EN: Map<String, Pair<String, String>> = mapOf(
        SORT_DOWNLOADS.name to ("Sort Downloads" to "Sorts the phone's Download folder into folders by type (images, videos, documents, audio, archives, APKs); shows the plan first."),
        PDF_SUMMARY.name to ("PDF summary" to "Extracts the text of a PDF (OCR for scanned PDFs), writes a short summary with the main points and saves it."),
        PHONE_STATUS.name to ("Phone status report" to "A short report of battery, storage, Linux memory and the largest folders on the phone (read only; changes nothing)."),
        ANALYZE_SOURCE.name to ("Analyze project source" to "Reviews an app's source (a project opened from a zip): structure, languages, build files, entry points and main parts, then writes a short report; changes nothing."),
        PROJECT_WORK.name to ("Project work" to "For building or fixing a page, app or code project: a short design, a checklist plan, testing before delivery and a review, with no template-shaped output. Not for plain chat."),
        APPLY_CODE_CHANGE.name to ("Apply a code change" to "Makes one specific change in the project source (fix a bug, add a feature, change a text) with small edit_file edits; every step can be undone, and the changes are explained at the end."),
    )

    /**
     * 4.2: a starter shown in the app's language. Only an unedited starter (same title and description as shipped,
     * in either language) is translated; anything the user changed is shown as they wrote it.
     */
    fun shown(s: Skill, fa: Boolean): Skill {
        val base = ALL.firstOrNull { it.name == s.name } ?: return s
        val en = EN[s.name] ?: return s
        val pristine = (s.title == base.title || s.title == en.first) && (s.description == base.description || s.description == en.second)
        if (!pristine) return s
        return if (fa) s.copy(title = base.title, description = base.description) else s.copy(title = en.first, description = en.second)
    }
}
