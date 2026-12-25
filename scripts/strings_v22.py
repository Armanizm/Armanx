#!/usr/bin/env python3
"""Armanx 2.2: add the offline-model / simpler-UI strings (fa = values, en = values-en) and relabel technical ones.
Idempotent: existing names are replaced in place, new ones appended."""
import re, os, html
RES = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'res')

def esc(s):
    s = s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    s = s.replace("'", "\\'").replace('"', '\\"')
    return s

S = {
 # ---- generic ----
 'advanced': ('پیشرفته', 'Advanced'),
 'more': ('بیشتر', 'More'),
 'agent_label': ('حالت عامل', 'Agent'),
 'never': ('هرگز', 'Never'),
 'minutes_n': ('%1$d دقیقه', '%1$d min'),
 'menu_tools': ('ابزارها', 'Tools'),
 'tools_title': ('ابزارها', 'Tools'),
 'tools_intro': ('همهٔ امکانات جانبی در یک جا.', 'Everything beyond chat, in one place.'),
 'tools_linux_sub': ('روشن و خاموش کردن، گزارش، به‌روزرسانی', 'Start / stop, log, updates'),
 'tools_term_sub': ('اجرای دستور در لینوکس داخلی', 'Run commands in the built-in Linux'),
 'tools_auto_sub': ('کارهایی که عامل در زمان مشخص انجام می‌دهد', 'Tasks the agent runs on a schedule'),
 'tools_tc_sub': ('تا عامل روی گوشی اپ اندروید بسازد', 'So the agent can build Android apps here'),
 'tools_apk_sub': ('نصب یا اشتراک اپ‌هایی که عامل ساخته', 'Install or share the apps the agent built'),
 'tools_llm_sub': ('مدل کوچک روی خود گوشی، بدون اینترنت', 'A small model on the phone, no internet needed'),
 'tools_connect_sub': ('اتصال به سرور OpenCode خودتان', 'Connect to your own OpenCode server'),
 # ---- notification ----
 'llm_notif_download': ('دانلود مدل آفلاین', 'Downloading the offline model'),
 'llm_notif_running': ('مدل آفلاین روشن است', 'Offline model is on'),
 # ---- offline chat ----
 'llm_chat_title': ('گفتگوی آفلاین', 'Offline chat'),
 'llm_chat_open': ('گفتگوی آفلاین', 'Offline chat'),
 'llm_chat_intro': ('گفتگوی ساده با مدل روی گوشی؛ بدون اینترنت و بدون سرور. به فایل‌ها دسترسی ندارد و فقط جواب می‌دهد. گفتگو با بستن این صفحه پاک می‌شود.',
                    'Plain chat with the on-phone model: no internet, no server. It cannot touch files, it only answers. The chat is cleared when you close this screen.'),
 'llm_chat_need_model': ('اول یک مدل آفلاین دانلود کنید.', 'Download an offline model first.'),
 'llm_chat_state_on': ('روشن: %1$s', 'On: %1$s'),
 'llm_chat_state_off': ('%1$s · با اولین پیام روشن می‌شود', '%1$s · starts with your first message'),
 'llm_starting': ('در حال روشن کردن %1$s… (چند ثانیه تا یک دقیقه)', 'Starting %1$s… (a few seconds to a minute)'),
 'llm_speed': ('سرعت: %1$d توکن در ثانیه (خواندن %2$d)', 'Speed: %1$d tokens/s (reading %2$d)'),
 'llm_chat_error': ('جواب نیامد: %1$s', 'No answer: %1$s'),
 'llm_chat_system': ('You are a helpful assistant running offline on the user\'s phone. Answer briefly and clearly, in the user\'s language. Use Markdown for code.',
                     'You are a helpful assistant running offline on the user\'s phone. Answer briefly and clearly, in the user\'s language. Use Markdown for code.'),
 # ---- start failures ----
 'llm_fail_memory': ('حافظهٔ گوشی کافی نبود. چند برنامه را ببندید یا مدل کوچک‌تر یا «اندازهٔ حافظهٔ گفتگو» کمتری انتخاب کنید.',
                     'Not enough memory. Close some apps or pick a smaller model or a smaller conversation memory.'),
 'llm_fail_port': ('پورت مدل آفلاین را برنامهٔ دیگری گرفته است. برنامه را کامل ببندید و دوباره باز کنید.', 'Another program uses the offline model\'s port. Close the app completely and open it again.'),
 'llm_fail_exec': ('اجرای مدل ممکن نشد. «لینوکس داخلی» را از «ابزارها» بررسی کنید.', 'Could not run the model. Check the built-in Linux under Tools.'),
 'llm_fail_timeout': ('مدل در زمان مقرر آماده نشد. دوباره امتحان کنید؛ اگر تکرار شد مدل کوچک‌تری انتخاب کنید.', 'The model did not get ready in time. Try again; if it repeats, pick a smaller model.'),
 'llm_fail_missing': ('مدل یا موتور آن هنوز دانلود نشده است.', 'The model or its engine is not downloaded yet.'),
 'llm_fail_crash': ('مدل آفلاین متوقف شد. گزارش را در «پیشرفته» ببینید.', 'The offline model stopped. See the log under Advanced.'),
 # ---- offline model screen ----
 'llm_title': ('مدل آفلاین', 'Offline model'),
 'llm_intro': ('یک مدل کوچک روی خود گوشی؛ وقتی سهمیهٔ مدل آنلاین تمام شد یا اینترنت قطع است، باز هم جواب می‌گیرید.',
               'A small model on the phone itself, so you still get answers when the online model hits its limit or the internet is down.'),
 'llm_warning': ('⚠️ مدل آفلاین از مدل‌های آنلاین ضعیف‌تر و کندتر است. هنگام کار گوشی گرم می‌شود و باتری زودتر تمام می‌شود؛ وقتی لازمش ندارید خاموشش کنید (خودش هم بعد از مدتی بی‌کاری خاموش می‌شود).',
                 '⚠️ The offline model is weaker and slower than online models. The phone gets warm and the battery drains faster while it works; turn it off when you do not need it (it also stops by itself when idle).'),
 'llm_pick': ('انتخاب مدل', 'Choose a model'),
 'llm_fallback': ('اگر مدل آنلاین جواب نداد، با آفلاین ادامه بده', 'If the online model fails, continue offline'),
 'llm_fallback_hint': ('وقتی سهمیه تمام شد یا شبکه قطع بود، همان پیام با مدل آفلاین فرستاده می‌شود و در چت اطلاع داده می‌شود.',
                       'When the quota runs out or the network is down, the same message is resent to the offline model, with a note in the chat.'),
 'llm_short_prompt': ('دستورالعمل کوتاه برای آفلاین', 'Short instructions for offline'),
 'llm_short_prompt_hint': ('متن راهنمای عامل و ابزارها کوتاه می‌شود (حدود ۲٬۷۰۰ به جای ۷٬۲۰۰ توکن) تا جواب اول چند برابر زودتر بیاید.',
                           'The agent\'s instructions and tool list are trimmed (about 2,700 instead of 7,200 tokens) so the first answer comes several times sooner.'),
 'llm_threads': ('تعداد هسته‌های پردازنده', 'CPU threads'),
 'llm_threads_hint': ('۴ = هسته‌های پرقدرت گوشی (پیشنهادی). بیشتر لزوماً سریع‌تر نیست و گوشی را گرم‌تر می‌کند.', '4 = the phone\'s performance cores (recommended). More is not always faster and runs hotter.'),
 'llm_context': ('اندازهٔ حافظهٔ گفتگو', 'Conversation memory (context)'),
 'llm_context_hint': ('۸K پیشنهادی است. بزرگ‌تر = رم بیشتر و کندتر.', '8K is recommended. Larger = more RAM and slower.'),
 'llm_idle': ('خاموش شدن خودکار بعد از بی‌کاری', 'Turn off after being idle'),
 'llm_mirror': ('منبع دانلود مدل (Hugging Face)', 'Model download source (Hugging Face)'),
 'llm_engine_mirror': ('منبع دانلود موتور (GitHub)', 'Engine download source (GitHub)'),
 'llm_mirror_hint': ('خالی = منبع اصلی. اگر huggingface.co یا github.com باز نمی‌شود، آینه را بزنید یا «پراکسی» را در تنظیمات › پیشرفته پر کنید. فایل‌ها همیشه با چک‌سام SHA-256 بررسی می‌شوند.',
                     'Empty = the original source. If huggingface.co or github.com do not open, use a mirror or set the proxy in Settings › Advanced. Files are always checked with SHA-256.'),
 'llm_sources': ('موتور: llama.cpp %1$s (نسخهٔ رسمی ubuntu-arm64) · مدل‌ها: فایل‌های GGUF Q4_K_M از Hugging Face', 'Engine: llama.cpp %1$s (official ubuntu-arm64 build) · Models: GGUF Q4_K_M files from Hugging Face'),
 'llm_delete_all': ('حذف همهٔ مدل‌ها و موتور', 'Remove all models and the engine'),
 'llm_delete_all_confirm': ('همهٔ مدل‌های آفلاین و موتور llama.cpp حذف شوند؟', 'Remove every offline model and the llama.cpp engine?'),
 'llm_applies_next_start': ('از روشن شدن بعدی اعمال می‌شود.', 'Applies from the next start.'),
 'llm_ram': ('رم ~%1$s', 'RAM ~%1$s'),
 'llm_speed_est': ('~%1$d–%2$d توکن/ثانیه (تخمین)', '~%1$d–%2$d tokens/s (estimate)'),
 'llm_badge_default': ('پیشنهادی', 'Default'),
 'llm_badge_tools': ('با فایل‌ها کار می‌کند', 'Works with files (tools)'),
 'llm_badge_chat': ('بیشتر برای پرسش و جواب', 'Mostly for Q&amp;A'),
 'llm_badge_slow': ('کند', 'Slow'),
 'llm_badge_ram_big': ('برای رم این گوشی زیاد است', 'Too big for this phone\'s RAM'),
 'llm_badge_ram_tight': ('رم را پر می‌کند', 'Uses most of the RAM'),
 'llm_mark_on': ('روشن', 'On'),
 'llm_step_check': ('بررسی فضا…', 'Checking space…'),
 'llm_step_apt': ('نصب کتابخانهٔ لازم (OpenMP)…', 'Installing a required library (OpenMP)…'),
 'llm_step_engine': ('دانلود موتور llama.cpp…', 'Downloading the llama.cpp engine…'),
 'llm_step_engine_install': ('نصب موتور…', 'Installing the engine…'),
 'llm_step_model': ('دانلود مدل…', 'Downloading the model…'),
 'llm_step_configure': ('ثبت در OpenCode…', 'Registering in OpenCode…'),
 'llm_need_linux': ('مدل آفلاین داخل «لینوکس داخلی» اجرا می‌شود؛ اول آن را نصب و روشن کنید.', 'The offline model runs inside the built-in Linux; install and select it first.'),
 'llm_try_mirror': ('اگر اینترنت وصل است، در «پیشرفته» منبع دانلود را روی آینه بگذارید (hf-mirror.com و ghfast.top) و دوباره بزنید؛ دانلود از همان‌جا ادامه پیدا می‌کند.',
                    'If you are online, set a mirror under Advanced (hf-mirror.com, ghfast.top) and try again; the download resumes where it stopped.'),
 'llm_on': ('🟢 روشن: %1$s', '🟢 On: %1$s'),
 'llm_off': ('⚪ خاموش (آماده)', '⚪ Off (ready)'),
 'llm_partial': ('دانلود نیمه‌کاره است', 'Download not finished'),
 'llm_not_downloaded': ('هنوز دانلود نشده', 'Not downloaded yet'),
 'llm_on_detail': ('%1$d هسته · حافظهٔ گفتگو %2$dK · در فهرست مدل‌ها: «آفلاین (روی گوشی)»', '%1$d threads · %2$dK context · in the model list as “Offline (on phone)”'),
 'llm_space': ('فضای لازم: %1$s · فضای خالی: %2$s', 'Space needed: %1$s · free: %2$s'),
 'llm_stop': ('خاموش کردن مدل', 'Turn the model off'),
 'llm_start': ('روشن کردن مدل', 'Turn the model on'),
 'llm_resume': ('ادامهٔ دانلود (%1$s)', 'Resume download (%1$s)'),
 'llm_download': ('دانلود (%1$s)', 'Download (%1$s)'),
 'llm_download_short': ('دانلود', 'Download'),
 'llm_delete': ('حذف این مدل', 'Delete this model'),
 'llm_download_body': ('%1$s (%2$s) دانلود شود؟ بهتر است با Wi-Fi باشد. اگر قطع شد، از همان‌جا ادامه پیدا می‌کند.', 'Download %1$s (%2$s)? Wi-Fi is best. If it stops, it resumes where it left off.'),
 'llm_slow_warning': ('این مدل روی گوشی کند است (چند کلمه در ثانیه) و گوشی را داغ می‌کند.', 'This model is slow on a phone (a few words per second) and heats it up.'),
 'llm_ram_warning': ('این مدل حدود %1$s رم می‌خواهد؛ ممکن است اندروید برنامه‌های دیگر را ببندد یا مدل روشن نشود.', 'This model needs about %1$s of RAM; Android may close other apps or the model may not start.'),
 'llm_delete_confirm': ('%1$s (%2$s) از گوشی حذف شود؟', 'Delete %1$s (%2$s) from the phone?'),
 'llm_on_phone': ('روی گوشی · بدون اینترنت', 'on the phone · no internet'),
 'fallback_quota': ('سهمیهٔ مدل آنلاین تمام شده؛ همین پیام با مدل آفلاین فرستاده شد (ضعیف‌تر و کندتر).', 'The online model is out of quota; this message was resent to the offline model (weaker and slower).'),
 'fallback_network': ('مدل آنلاین در دسترس نبود (شبکه)؛ همین پیام با مدل آفلاین فرستاده شد (ضعیف‌تر و کندتر).', 'The online model could not be reached; this message was resent to the offline model (weaker and slower).'),
 # ---- onboarding (2–3 short steps) ----
 'onb_step': ('مرحلهٔ %1$d از ۳', 'Step %1$d of 3'),
 'onb_start': ('شروع', 'Start'),
 'onb_simple_intro': ('Armanx یک دستیار برنامه‌نویسی است که روی همین گوشی کار می‌کند. با «شروع» همه‌چیز خودکار نصب می‌شود (حدود %1$s دانلود).',
                      'Armanx is a coding assistant that runs on this phone. Tap Start and everything installs by itself (about %1$s to download).'),
 'onb_have_server': ('سرور OpenCode خودم را دارم', 'I have my own OpenCode server'),
 'onb_ready_title': ('آماده است', 'All set'),
 'onb_ready_body': ('حالا هر چه می‌خواهید بنویسید. برای جواب گرفتن بدون اینترنت، بعداً از «ابزارها › مدل آفلاین» یک مدل کوچک بگیرید.',
                    'Now just type what you need. For answers without internet, get a small model later from Tools › Offline model.'),
 'onb_go_chat': ('رفتن به گفتگو', 'Go to chat'),
 # ---- settings ----
 'pref_general': ('عمومی', 'General'),
 'pref_language': ('زبان برنامه', 'App language'),
 'pref_connection': ('محل اجرای عامل', 'Where the agent runs'),
 'pref_downloads': ('منبع دانلود و پراکسی', 'Download sources and proxy'),
 'pref_storage': ('فضای ذخیره', 'Storage'),
 'tc_intro_simple': ('با نصب این ابزارها، عامل می‌تواند روی همین گوشی اپ اندروید (APK) بسازد. یک بار نصب می‌شود و حدود ۱ گیگابایت جا می‌گیرد.',
                     'With these tools the agent can build Android apps (APK) right on this phone. Installed once; takes about 1 GB.'),
}

# plainer labels for existing strings (fa, en)
RELABEL = {
 'app_settings': ('تنظیمات', 'Settings'),
 'settings': ('اتصال به سرور خودم', 'My own server'),
 'onb_mirrors': ('منبع دانلود و پراکسی', 'Download sources and proxy'),
 'pref_l2s': ('سازگاری فایل‌ها (لینک سخت)', 'File compatibility (hard links)'),
 'auto_title': ('کارهای زمان‌دار', 'Scheduled tasks'),
 'tc_open': ('ساخت اپ اندروید', 'Build Android apps'),
 'tc_title': ('ابزار ساخت اپ اندروید', 'Android app build tools'),
 'tc_install': ('نصب ابزار ساخت', 'Install build tools'),
 'apk_title': ('اپ‌های ساخته‌شده', 'Built apps'),
 'srv_title': ('لینوکس داخلی', 'Built-in Linux'),
 'mode_builtin_short': ('روی گوشی', 'on phone'),
 'mode_external': ('سرور خودم', 'My own server'),
 'pref_autostart': ('روشن شدن خودکار', 'Start automatically'),
 'pref_autostart_hint': ('با باز شدن برنامه، عامل آماده شود.', 'Get the agent ready when the app opens.'),
 'pref_wakelock': ('کار با صفحهٔ خاموش', 'Keep working with the screen off'),
 'pref_auto_approve': ('اجرای کارها بدون پرسیدن', 'Run actions without asking'),
 'srv_log': ('گزارش (۵۰۰ خط آخر)', 'Log (last 500 lines)'),
 'srv_update': ('به‌روزرسانی عامل (OpenCode)', 'Update the agent (OpenCode)'),
 'srv_reset': ('شروع دوباره از صفر', 'Start over from scratch'),
 'env_free': ('آزاد کردن فضا', 'Free up space'),
 'sessions': ('گفتگوها', 'Chats'),
 'new_session': ('گفتگوی تازه', 'New chat'),
 'project_dir': ('پوشه', 'Folder'),
 'model_sheet_title': ('انتخاب مدل', 'Choose a model'),
}

# 2.1 strings no longer used by the simpler 2.2 screens
REMOVE = ['pref_behaviour', 'pref_more', 'onb_intro', 'onb_builtin', 'onb_builtin_body', 'onb_external', 'onb_external_body',
          'onb_continue', 'srv_maintenance', 'pref_linux', 'apk_refresh', 'pref_about']

def apply(path, idx):
    s = open(path, encoding='utf-8').read()
    for name, pair in list(S.items()) + list(RELABEL.items()):
        val = pair[idx]
        if name == 'llm_badge_chat' and idx == 1: val = 'Mostly for Q&A'
        line = '    <string name="%s">%s</string>' % (name, esc(val))
        pat = re.compile(r'    <string name="%s"( [^>]*)?>.*?</string>' % re.escape(name), re.S)
        if pat.search(s): s = pat.sub(lambda m: line, s, count=1)
        else: s = s.replace('</resources>', line + '\n</resources>')
    for name in REMOVE:
        s = re.sub(r'\n    <string name="%s"( [^>]*)?>.*?</string>' % re.escape(name), '', s, flags=re.S)
    open(path, 'w', encoding='utf-8').write(s)

apply(os.path.join(RES, 'values', 'strings.xml'), 0)
apply(os.path.join(RES, 'values-en', 'strings.xml'), 1)
print('ok', len(S), 'new/updated,', len(RELABEL), 'relabelled')
