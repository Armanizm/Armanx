#!/usr/bin/env python3
"""Armanx 3.5: strings for the new Home «گفتگوها», the step timeline, the composer, branched menus and the settings
categories (fa = values, en = values-en). Idempotent: existing names replaced, new ones appended before </resources>."""
import re, os
RES = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'res')

def esc(s):
    s = s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    return s.replace("'", "\\'").replace('"', '\\"').replace('\n', '\\n')

S = {
 # ---------------------------------------------------------------- Home «گفتگوها»
 'h_title': ('گفتگوها', 'Conversations'),
 'h_search_hint': ('جست‌وجو در گفتگوها', 'Search conversations'),
 'h_search': ('جست‌وجو', 'Search'),
 'h_place_all': ('همه‌جا', 'Everywhere'),
 'h_place_online': ('آنلاین', 'Online'),
 'h_place_offline': ('آفلاین · این گوشی', 'Offline · this phone'),
 'h_place_title': ('مدل / محل', 'Model / place'),
 'h_projects_all': ('همهٔ پروژه‌ها', 'All projects'),
 'h_projects_none': ('هنوز پروژه‌ای در گفتگوها نیست. «پروژه‌های من» را باز کنید.', 'No project in your chats yet. Open «My projects».'),
 'h_running': ('در حال اجرا (%1$s)', 'Running · %1$s'),
 'h_now': ('همین حالا', 'Right now'),
 'h_recent': ('اخیر', 'Recent'),
 'h_all': ('همهٔ گفتگوها', 'All conversations'),
 'h_needs_you': ('منتظر شما', 'Needs you'),
 'h_working': ('در حال کار', 'Working'),
 'h_allow_once': ('اجازهٔ یک‌بار', 'Allow once'),
 'h_deny': ('رد', 'Deny'),
 'h_asks': ('می‌خواهد اجرا کند: %1$s', 'Asks to run: %1$s'),
 'h_answered': ('پاسخ داده شد', 'Answered'),
 'h_empty': ('هنوز گفتگویی نیست. با ＋ یکی را شروع کنید.', 'No conversations yet. Start one with ＋.'),
 'h_empty_filter': ('با این فیلترها چیزی پیدا نشد.', 'Nothing matches these filters.'),
 'h_new': ('گفتگوی تازه', 'New conversation'),
 'h_new_online': ('گفتگوی آنلاین', 'Online chat'),
 'h_new_online_sub': ('مدل‌های OpenCode روی لینوکس داخلی', 'OpenCode models in the built-in Linux'),
 'h_new_offline': ('گفتگوی آفلاین', 'Offline chat'),
 'h_new_offline_sub': ('مدل خود گوشی، بدون اینترنت', 'The phone\'s own model, no internet'),
 'h_new_project': ('در یک پروژه', 'In a project'),
 'h_new_project_sub': ('پروژه‌های من، قالب‌ها و زیپ سورس', 'My projects, templates and source zips'),
 'h_new_goal': ('هدف تازه', 'New goal'),
 'h_new_goal_sub': ('کار طولانی در پس‌زمینه، در چند جلسه', 'Long work in the background, in sessions'),
 'h_kind_online': ('گفتگوی آنلاین', 'Online chat'),
 'h_kind_offline': ('گفتگوی آفلاین', 'Offline chat'),
 'h_kind_goal': ('هدف', 'Goal'),
 'h_kind_project': ('گفتگوی پروژه', 'Project chat'),
 'h_untitled_offline': ('گفتگوی آفلاین', 'Offline chat'),
 'h_online_status': ('آنلاین: %1$s', 'Online: %1$s'),
 'h_manage_online': ('گفتگوهای آنلاین و پوشه', 'Online chats and folder'),
 'h_open': ('باز کردن', 'Open'),
 'h_delete_q': ('«%1$s» حذف شود؟', 'Delete «%1$s»?'),
 'h_goal_open': ('باز کردن اهداف', 'Open goals'),
 'h_settings': ('تنظیمات', 'Settings'),
 'h_filter_desc': ('فیلتر: %1$s', 'Filter: %1$s'),
 # ---------------------------------------------------------------- settings categories
 'set_models': ('مدل‌ها', 'Models'),
 'set_models_sub': ('مدل آفلاین، اتصال آنلاین، گفتار', 'Offline model, online connection, voice'),
 'set_agent': ('ایجنت و تأییدها', 'Agent & approvals'),
 'set_agent_sub': ('حالت تأیید، گام‌ها، ابزارها', 'Approval mode, steps, tools'),
 'set_goals_sub': ('کارهای پس‌زمینه و نتایج', 'Background work and results'),
 'set_memory_sub': ('آنچه همهٔ مدل‌ها دربارهٔ شما می‌دانند', 'What every model knows about you'),
 'set_files': ('فایل‌ها و لینوکس', 'Files & Linux'),
 'set_files_sub': ('پوشهٔ مشترک، لینوکس داخلی، جعبه‌ابزار، فضا', 'Shared folder, built-in Linux, toolkit, storage'),
 'set_look': ('ظاهر', 'Appearance'),
 'set_look_sub': ('روشن و تیره، اندازهٔ متن، زبان، اعلان‌ها', 'Light & dark, text size, language, notifications'),
 'set_diag': ('خودآزمایی و گزارش خطاها', 'Self-test & crash reports'),
 'set_diag_sub': ('بررسی همه‌چیز روی همین گوشی', 'Check everything on this phone'),
 'set_about': ('درباره', 'About'),
 'set_about_sub': ('نسخهٔ %1$s', 'Version %1$s'),
 'set_online': ('اتصال آنلاین (OpenCode)', 'Online connection (OpenCode)'),
 'set_offline_agent': ('ایجنت آفلاین', 'Offline agent'),
 'set_offline_agent_sub': ('حالت تأیید، تعداد گام و مهلت هر گام', 'Approval mode, steps and step time limit'),
 'set_online_agent': ('ایجنت آنلاین', 'Online agent'),
 'set_linux': ('لینوکس داخلی', 'Built-in Linux'),
 'set_storage': ('فضا و باتری', 'Storage & battery'),
 'set_pages': ('صفحه‌ها', 'Screens'),
 'set_about_text': ('آرمانکس — یک ذهن با حافظهٔ مشترک و یک رایانهٔ کوچک (لینوکس) روی خود گوشی؛ مدل آفلاین یا آنلاین را هر وقت خواستید عوض کنید.', 'Armanx: one mind with a shared memory and a small computer (Linux) on the phone itself; switch between the offline and online models whenever you like.'),
 'set_whatsnew': ('تازه‌های نسخهٔ ۳.۵', 'What\'s new in 3.5'),
 'set_whatsnew_text': ('صفحهٔ اصلی «گفتگوها» با «همین حالا» و «اخیر»، مراحل ایجنت به شکل خط زمانی جمع‌شونده، جعبهٔ نوشتن تازه، و تنظیمات و منوهای شاخه‌ای.', 'The «Conversations» home with «Right now» and «Recent», agent steps as a folding timeline, a new composer, and branched settings and menus.'),
 'set_credits': ('ظاهر ۳.۵ با الهام از opencode-mobile-next (مجوز MIT)؛ فقط ایده گرفته شد و کد از خود آرمانکس است. آیکون‌ها: Lucide (ISC).', 'The 3.5 look is inspired by opencode-mobile-next (MIT); only ideas were taken, the code is Armanx\'s own. Icons: Lucide (ISC).'),
 # ---------------------------------------------------------------- timeline
 'tl_jump': ('پرش به آخرین', 'Jump to latest'),
 'tl_toggle': ('باز و بسته کردن مراحل', 'Show or hide the steps'),
 'tl_working': ('در حال کار…', 'Working…'),
 # ---------------------------------------------------------------- composer
 'cp_hint': ('از آرمانکس بپرس…', 'Ask Armanx…'),
 'cp_attach': ('پیوست', 'Attach'),
 'cp_mode_title': ('حالت تأیید', 'Approval mode'),
 'cp_mode_desc': ('حالت تأیید: %1$s', 'Approval mode: %1$s'),
 'cp_mode_ask': ('همیشه بپرس', 'Always ask'),
 'cp_mode_sensitive': ('فقط حساس', 'Only sensitive'),
 'cp_mode_auto': ('خودکار', 'Automatic'),
 'cp_mode_online_hint': ('برای مدل‌های آنلاین: «خودکار» یعنی OpenCode بدون پرسیدن ابزارها را اجرا می‌کند.', 'For online models: «Automatic» means OpenCode runs tools without asking.'),
 # ---------------------------------------------------------------- branched ⋮ menus
 'mn_more': ('بیشتر', 'More'),
 'mn_desc': ('گزینه‌ها', 'Options'),
 'mn_back': ('بازگشت', 'Back'),
 'mn_chat': ('گفتگو', 'Chat'),
 'mn_agent': ('ایجنت', 'Agent'),
 'mn_memory': ('حافظه و حریم خصوصی', 'Memory & privacy'),
 'mn_model': ('مدل و پاسخ', 'Model & answers'),
 'mn_pages': ('صفحه‌های دیگر', 'Other screens'),
 'mn_project': ('پروژه و فایل‌ها', 'Project & files'),
 'mn_session': ('این گفتگو', 'This chat'),
 # ---------------------------------------------------------------- self-test
 'st_home': ('ظاهر تازه (صفحهٔ اصلی)', 'New look (home screen)'),
}

def apply(path, idx):
    with open(path, encoding='utf-8') as f: x = f.read()
    for k, v in S.items():
        line = f'    <string name="{k}">{esc(v[idx])}</string>'
        pat = re.compile(r'    <string name="' + re.escape(k) + r'">.*?</string>', re.S)
        if pat.search(x): x = pat.sub(lambda m: line, x)
        else: x = x.replace('</resources>', line + '\n</resources>')
    with open(path, 'w', encoding='utf-8') as f: f.write(x)

apply(os.path.join(RES, 'values', 'strings.xml'), 0)
apply(os.path.join(RES, 'values-en', 'strings.xml'), 1)
print('ok', len(S))
