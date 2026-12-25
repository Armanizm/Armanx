#!/usr/bin/env python3
"""Armanx 2.4: strings for the full terminal, the file manager, the editor and the review (fa = values, en = values-en).
Idempotent: existing names replaced, new appended; the 2.0 one-command terminal's strings that 2.4 no longer uses are removed."""
import re, os
RES = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'res')

def esc(s):
    s = s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    return s.replace("'", "\\'").replace('"', '\\"')

S = {
 'close': ('بستن', 'Close'),
 # ---- terminal
 'tools_term_sub': ('ترمینال کامل لینوکس با چند زبانه (vim، nano، htop)', 'Full Linux terminal with tabs (vim, nano, htop)'),
 'term_need_linux': ('ترمینال روی لینوکس داخلی کار می‌کند. از «راه‌اندازی» آن را نصب کنید.', 'The terminal runs on the built-in Linux. Install it from setup first.'),
 'term_new_tab': ('زبانهٔ تازه', 'New tab'),
 'term_close_tab': ('بستن زبانه', 'Close tab'),
 'term_close_confirm': ('برنامه‌ای که در این زبانه اجرا می‌شود بسته می‌شود.', 'Whatever runs in this tab will be stopped.'),
 'term_restart': ('شروع دوباره', 'Restart'),
 'term_session_ended': ('این جلسه تمام شد (کد خروج %1$d).', 'This session ended (exit code %1$d).'),
 'term_max_tabs': ('حداکثر ۸ زبانه باز می‌شود.', 'At most 8 tabs can be open.'),
 'term_open_in': ('زبانهٔ تازه در پوشهٔ…', 'New tab in folder…'),
 'term_paste': ('چسباندن', 'Paste'),
 'term_copy_all': ('کپی همهٔ متن', 'Copy all text'),
 'term_font_bigger': ('متن بزرگ‌تر', 'Larger text'),
 'term_font_smaller': ('متن کوچک‌تر', 'Smaller text'),
 'term_compat_keyboard': ('حالت سازگار صفحه‌کلید', 'Keyboard compatibility mode'),
 'term_notif': ('%1$d ترمینال باز', '%1$d terminal tab(s) open'),
 'term_tabs_mark': ('%1$d باز', '%1$d open'),
 # ---- file manager
 'files_title': ('فایل‌ها', 'Files'),
 'tools_files_sub': ('پوشهٔ آرمانکس و پروژه‌های لینوکس؛ ویرایش، جابه‌جایی، اشتراک', 'Armanx folder and Linux projects: edit, move, share'),
 'files_root_shared': ('آرمانکس (دانلودها)', 'Armanx (Downloads)'),
 'files_root_linux': ('پروژه‌های لینوکس', 'Linux projects'),
 'files_search_hint': ('جست‌وجوی نام فایل…', 'Search file names…'),
 'files_sort': ('مرتب‌سازی', 'Sort'),
 'files_sort_name': ('بر اساس نام', 'By name'),
 'files_sort_date': ('بر اساس تاریخ', 'By date'),
 'files_sort_size': ('بر اساس اندازه', 'By size'),
 'files_sort_type': ('بر اساس نوع', 'By type'),
 'files_sort_asc': ('ترتیب صعودی', 'Ascending'),
 'files_sort_desc': ('ترتیب نزولی', 'Descending'),
 'files_new': ('جدید', 'New'),
 'files_new_folder': ('پوشهٔ تازه', 'New folder'),
 'files_new_file': ('فایل تازه', 'New file'),
 'files_empty': ('این پوشه خالی است.', 'This folder is empty.'),
 'files_no_results': ('چیزی پیدا نشد.', 'Nothing found.'),
 'files_need_permission': ('برای دیدن پوشهٔ آرمانکس اجازه لازم است', 'Permission needed to show the Armanx folder'),
 'files_need_permission_sub': ('اندروید برای پوشهٔ «دانلودها» اجازهٔ «دسترسی به همهٔ فایل‌ها» می‌خواهد.', 'Android asks for "All files access" for the Downloads folder.'),
 'files_grant': ('دادن اجازه', 'Grant access'),
 'files_open': ('باز کردن', 'Open'),
 'files_edit': ('ویرایش', 'Edit'),
 'files_open_with': ('باز کردن با…', 'Open with…'),
 'files_install': ('نصب', 'Install'),
 'files_move': ('جابه‌جایی', 'Move'),
 'files_copy_path': ('کپی مسیر', 'Copy path'),
 'files_terminal_here': ('ترمینال اینجا', 'Terminal here'),
 'files_ask_agent': ('از عامل بپرس', 'Ask the agent'),
 'files_ask_draft': ('دربارهٔ فایل %1$s: ', 'About the file %1$s: '),
 'files_ask_draft_dir': ('دربارهٔ پوشهٔ %1$s: ', 'About the folder %1$s: '),
 'files_ask_starting': ('در حال باز کردن گفتگوی تازه…', 'Opening a new chat…'),
 'files_more': ('گزینه‌های بیشتر', 'More options'),
 'files_paste_here': ('چسباندن اینجا', 'Paste here'),
 'files_copy_pending': ('کپی «%1$s» — پوشهٔ مقصد را باز کنید', 'Copy "%1$s" — open the destination folder'),
 'files_move_pending': ('جابه‌جایی «%1$s» — پوشهٔ مقصد را باز کنید', 'Move "%1$s" — open the destination folder'),
 'files_delete_q': ('«%1$s» برای همیشه پاک شود؟', 'Delete "%1$s" for good?'),
 'files_delete_folder_q': ('پوشهٔ «%1$s» و همهٔ محتوایش برای همیشه پاک شود؟', 'Delete the folder "%1$s" and everything in it for good?'),
 'files_bad_name': ('این نام قابل استفاده نیست (خالی، «/» یا خیلی بلند).', 'This name cannot be used (empty, "/" or too long).'),
 'files_exists': ('فایل یا پوشه‌ای با این نام هست.', 'A file or folder with this name already exists.'),
 'files_into_itself': ('یک پوشه را نمی‌شود داخل خودش کپی یا جابه‌جا کرد.', 'A folder cannot be copied or moved into itself.'),
 'files_outside': ('این مسیر بیرون از پوشه‌های آرمانکس است.', 'This path is outside the Armanx folders.'),
 'files_not_found': ('فایل دیگر وجود ندارد.', 'The file no longer exists.'),
 'files_failed': ('انجام نشد: %1$s', 'Failed: %1$s'),
 'files_no_app': ('برنامه‌ای برای باز کردن این فایل نیست.', 'No app can open this file.'),
 'files_not_in_linux': ('این پوشه داخل لینوکس داخلی دیده نمی‌شود.', 'This folder is not visible inside the built-in Linux.'),
 'files_show_hidden': ('نمایش فایل‌های پنهان', 'Show hidden files'),
 # ---- editor
 'ed_save': ('ذخیره', 'Save'),
 'ed_saved': ('ذخیره شد', 'Saved'),
 'ed_unsaved': ('ذخیره نشده', 'Not saved'),
 'ed_ro_mark': ('فقط خواندنی', 'Read-only'),
 'ed_save_failed': ('ذخیره نشد. شاید اجازهٔ نوشتن نیست.', 'Could not save. Maybe no write permission.'),
 'ed_unsaved_q': ('تغییرها ذخیره شود؟', 'Save your changes?'),
 'ed_discard': ('ذخیره نکن', 'Discard'),
 'ed_undo': ('واگرد', 'Undo'),
 'ed_redo': ('ازنو', 'Redo'),
 'ed_nothing_to_undo': ('چیزی برای واگرد نیست.', 'Nothing to undo.'),
 'ed_nothing_to_redo': ('چیزی برای ازنو نیست.', 'Nothing to redo.'),
 'ed_find_replace': ('جست‌وجو و جایگزینی', 'Find and replace'),
 'ed_find': ('جست‌وجو', 'Find'),
 'ed_replace_with': ('جایگزین با', 'Replace with'),
 'ed_replace': ('جایگزینی', 'Replace'),
 'ed_replace_all': ('همه', 'All'),
 'ed_replaced_n': ('%1$d مورد جایگزین شد.', '%1$d replaced.'),
 'ed_match_case': ('حروف بزرگ و کوچک', 'Match case'),
 'ed_regex': ('عبارت باقاعده', 'Regex'),
 'ed_bad_regex': ('عبارت باقاعده درست نیست.', 'Invalid regular expression.'),
 'ed_not_found': ('پیدا نشد.', 'Not found.'),
 'ed_prev': ('قبلی', 'Previous'),
 'ed_next': ('بعدی', 'Next'),
 'ed_goto': ('رفتن به خط', 'Go to line'),
 'ed_wrap': ('شکستن خط‌های بلند', 'Wrap long lines'),
 'ed_line_col': ('خط %1$d، ستون %2$d', 'Ln %1$d, Col %2$d'),
 'ed_binary': ('این فایل متنی نیست. با برنامهٔ دیگری باز شود؟', 'This is not a text file. Open it with another app?'),
 'ed_too_large': ('این فایل برای ویرایشگر خیلی بزرگ است (بیش از ۴ مگابایت). با برنامهٔ دیگری باز شود؟', 'This file is too large for the editor (over 4 MB). Open it with another app?'),
 'ed_read_only_large': ('فایل بزرگ است (بیش از ۱ مگابایت)؛ فقط خواندنی باز شد.', 'Large file (over 1 MB): opened read-only.'),
 'ed_read_only': ('اجازهٔ نوشتن در این فایل نیست؛ فقط خواندنی باز شد.', 'No permission to write this file: opened read-only.'),
 'ed_read_failed': ('فایل خوانده نشد.', 'Could not read the file.'),
 # ---- review
 'review_title': ('بازبینی تغییرها', 'Review changes'),
 'review_open': ('بازبینی، پذیرفتن یا برگرداندن تغییرها', 'Review, accept or revert changes'),
 'review_git_mode': ('مقایسه با آخرین نسخهٔ پذیرفته‌شده در git (پذیرفتن = git add)', 'Compared with the last accepted version in git (accept = git add)'),
 'review_snapshot_mode': ('مقایسه با نسخهٔ مرجع گرفته‌شده %1$s', 'Compared with the snapshot taken %1$s'),
 'review_no_snapshot': ('این پروژه git ندارد و هنوز نسخهٔ مرجعی از آن گرفته نشده است. آرمانکس پیش از اولین پیام به عامل در هر پروژه یکی می‌گیرد؛ می‌توانید همین الان هم بگیرید.', 'This project has no git and no snapshot yet. Armanx takes one before the first message to the agent in each project; you can take one now.'),
 'review_take_snapshot': ('گرفتن نسخهٔ مرجع', 'Take snapshot'),
 'review_none': ('تغییری برای بازبینی نیست.', 'No changes to review.'),
 'review_count': ('%1$d فایل تغییر کرده است.', '%1$d file(s) changed.'),
 'review_accept': ('پذیرفتن', 'Accept'),
 'review_revert': ('برگرداندن', 'Revert'),
 'review_accept_all': ('پذیرفتن همه', 'Accept all'),
 'review_revert_all': ('برگرداندن همه', 'Revert all'),
 'review_revert_confirm': ('این فایل به نسخهٔ قبل از تغییر برمی‌گردد و تغییرهای تازه از بین می‌روند.', 'This file goes back to its earlier version; the new changes are lost.'),
 'review_revert_new_confirm': ('این فایل تازه ساخته شده است؛ برگرداندن یعنی پاک کردن آن.', 'This file is new: reverting deletes it.'),
 'review_revert_all_confirm': ('%1$d فایل به نسخهٔ قبل برمی‌گردند (فایل‌های تازه پاک می‌شوند).', '%1$d file(s) go back to their earlier version (new files are deleted).'),
 'review_all_accepted': ('همهٔ تغییرها پذیرفته شد.', 'All changes accepted.'),
 'review_action_failed': ('انجام نشد.', 'That did not work.'),
 'review_failed': ('بازبینی ممکن نشد:\\n%1$s', 'Review failed:\\n%1$s'),
 'review_no_text_diff': ('فایل متنی نیست یا خیلی بزرگ است؛ تفاوت نشان داده نمی‌شود.', 'Not a text file or too large: no diff shown.'),
 'review_renamed': ('تغییر نام', 'Renamed'),
}

# 2.0 one-command terminal strings that 2.4 no longer uses
REMOVE = ['term_hint', 'term_run', 'term_stop', 'term_clear', 'term_history', 'term_exit', 'term_stopped', 'term_no_dir', 'term_welcome']

def apply(path, idx):
    s = open(path, encoding='utf-8').read()
    for name in REMOVE:
        s = re.sub(r'    <string name="%s"( [^>]*)?>.*?</string>\n' % re.escape(name), '', s, flags=re.S)
    for name, pair in S.items():
        line = '    <string name="%s">%s</string>' % (name, esc(pair[idx]))
        pat = re.compile(r'    <string name="%s"( [^>]*)?>.*?</string>' % re.escape(name), re.S)
        if pat.search(s): s = pat.sub(lambda m: line, s, count=1)
        else: s = s.replace('</resources>', line + '\n</resources>')
    open(path, 'w', encoding='utf-8').write(s)

apply(os.path.join(RES, 'values', 'strings.xml'), 0)
apply(os.path.join(RES, 'values-en', 'strings.xml'), 1)
print('ok', len(S))
