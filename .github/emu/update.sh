P=app.garasu.beta; O=out
sh() { adb shell "$@"; }
top() { sh dumpsys activity activities | grep -m1 -E "topResumedActivity=" | tr -s ' '; }
shot() { adb exec-out screencap -p > $O/$1.png; echo "== $1: $(top)"; }
home() { sh am start -W -n app.test.host/.HostActivity >/dev/null; sleep 2; }
tap() { # text, index
  sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null
  for w in 1 2 3; do grep -q 'text="Wait"' work/u.xml || break; xy=$(python3 -c "import re;a=list(map(int,re.search(r'text=\"Wait\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',open('work/u.xml').read()).groups()));print((a[0]+a[2])//2,(a[1]+a[3])//2)"); echo "(emulator busy)"; sh input tap $xy; sleep 8; sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null; done
  xy=$(python3 - "$1" <<'PY'
import sys,re
s=open('work/u.xml').read()
m=re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'%re.escape(sys.argv[1]),s)
if m: a=list(map(int,m.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2)
PY
); echo "tap '$1' at $xy"; [ -n "$xy" ] && sh input tap $xy; }
texts() { sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null; python3 -c "
import re;print('   on screen:',[t for t in re.findall(r'text=\"([^\"]+)\"',open('work/u.xml').read())][:24])"; }

# finds by text or description, any case; the last match with $2=last
ui() { sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null; }
hit() { ui; xy=$(python3 - "$1" "${2:-first}" <<'PY'
import sys,re
s=open('work/u.xml').read(); want=sys.argv[1].lower(); found=[]
for n in re.findall(r'<node [^>]*>',s):
    t=[x.lower() for x in re.findall(r' (?:text|content-desc)="([^"]*)"',n)]
    if want in t:
        a=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups())); found.append(((a[0]+a[2])//2,(a[1]+a[3])//2))
if found: print(*found[-1 if sys.argv[2]=='last' else 0])
PY
); echo "tap '$1' at $xy"; [ -n "$xy" ] && sh input tap $xy; }
all() { ui; python3 -c "
import re;s=open('work/u.xml').read();print('   on screen:',[t for t in re.findall(r' (?:text|content-desc)=\"([^\"]+)\"',s)][:${1:-40}])"; }
snap() { # name: what the library holds, as text
  mkdir -p work/s_$1; rm -f work/s_$1/*; for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/s_$1/$f 2>/dev/null; done
  sqlite3 work/s_$1/tachiyomi.db "select 'version',* from pragma_user_version; select 'check',* from pragma_integrity_check;
   select 'title',_id,source,url,title,favorite,date_added,viewer,chapter_flags,notes from mangas order by _id;
   select 'chapter',_id,manga_id,url,name,read,bookmark,last_page_read from chapters order by _id;
   select 'history',chapter_id,last_read,time_read from history order by chapter_id;
   select 'category',_id,name,sort,hidden from categories order by _id; select 'in',manga_id,category_id from mangas_categories order by 2,3;" > work/$1.txt 2>work/$1.err
  sqlite3 work/s_$1/tachiyomi.db "select 'modified',_id,favorite,favorite_modified_at from mangas order by _id;" | tr '\n' ' '; echo
  head -2 work/$1.txt; wc -l < work/$1.txt; cat work/$1.err; }
files() { sh "find /sdcard/Garasu -type f | grep -v '/local/' | sort | while read f; do stat -c '%s %n' \"\$f\"; done"; }
title() { sh am start -W -f 0x14000000 -a eu.kanade.tachiyomi.SHOW_MANGA --el manga $1 -n $P/eu.kanade.tachiyomi.ui.main.MainActivity >/dev/null; sleep ${2:-6}; }
reader() { sh am start -W -f 0x14000000 -n $P/eu.kanade.tachiyomi.ui.reader.ReaderActivity --el manga $1 --el chapter $2 >/dev/null; sleep ${3:-8}; }
ins() { for i in 1 2 3 4 5 6; do adb install --no-incremental -r -g work/$1.apk 2>&1 | tail -1; sleep 3; sh pm path $2 | grep -q package: && break; adb wait-for-device; sleep 15; done; }
ver() { sh dumpsys package $P | grep -m2 -E "versionName|versionCode" | tr -s ' ' | tr '\n' ' '; echo; }
main() { sh am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $P/eu.kanade.tachiyomi.ui.main.MainActivity | grep TotalTime; sleep ${1:-5}; }
crashes() { adb logcat -d > work/log_$1; echo "crashes $1: $(grep -c 'FATAL EXCEPTION' work/log_$1) anr: $(grep -c "ANR in $P" work/log_$1)"; grep -A12 'FATAL EXCEPTION' work/log_$1 | cut -c1-260 | head -40; adb logcat -c; }

adb root; sleep 5; adb wait-for-device; sleep 45
for i in $(seq 30); do sh pm path android >/dev/null 2>&1 && sh service check activity | grep -q ': found' && break; sleep 5; done
(cd work && exec python3 -m http.server 8000) >/dev/null 2>&1 </dev/null &
SERVER=$!
sh settings put global hide_error_dialogs 1; sh settings put secure immersive_mode_confirmations confirmed
ins old $P; ins ext eu.kanade.tachiyomi.extension.en.fake; ins host app.test.host; ver
U=$(sh stat -c %u /data/data/$P); D=/data/data/$P
sh mkdir -p /sdcard/Garasu
adb logcat -c
echo "### 1 r175 set up from scratch, with a folder picked in Android's own picker"
main 12; all; hit Next; sleep 2; all; hit "Select a folder"; sleep 6; all; shot 01_picker
hit Garasu; sleep 3; all; hit "Use this folder"; sleep 3; hit Allow; sleep 4; all; shot 02_picked
for i in 1 2 3; do hit Next; sleep 2; hit "Get started"; sleep 2; done; all; shot 03_start
sh am force-stop $P; sleep 1
for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/$f 2>/dev/null; done
cat >> work/ext.sql <<'SQL'

INSERT INTO categories(_id,name,sort,flags,manga_order,hidden) VALUES (1,'Weekly',0,0,'',0),(2,'Done',1,0,'',0);
INSERT INTO mangas_categories(manga_id,category_id) VALUES (1,1),(2,1),(6,1),(7,2);
UPDATE mangas SET date_added=1700000000000+_id*1000;
INSERT INTO mangas(_id,source,url,title,status,thumbnail_url,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added) VALUES (8,0,'Seen only','Seen only',1,NULL,0,1,0,0,0,0);
UPDATE chapters SET last_page_read=3,bookmark=1 WHERE _id=43;
SQL
cat .github/emu/data.sql work/ext.sql | sqlite3 work/tachiyomi.db && sqlite3 work/tachiyomi.db "PRAGMA wal_checkpoint(TRUNCATE);"
sh rm -f $D/databases/tachiyomi.db-wal $D/databases/tachiyomi.db-shm; adb push -q work/tachiyomi.db $D/databases/tachiyomi.db
adb push -q work/store/local /sdcard/Garasu/ >/dev/null
adb pull -q $D/shared_prefs/${P}_preferences.xml work/p.xml; grep -o 'storage_dir">[^<]*' work/p.xml
python3 - <<PY
import re
s=open('work/p.xml').read()
s=s.replace('</map>','    <set name="__APP_STATE_trusted_extensions"><string>eu.kanade.tachiyomi.extension.en.fake:1:$(cat work/exthash)</string></set>\n</map>')
open('work/p.xml','w').write(s)
PY
adb push -q work/p.xml $D/shared_prefs/${P}_preferences.xml
sh chown -R $U:$U $D/databases $D/shared_prefs; sh restorecon -R $D
sh appwidget grantbind --package app.test.host --user 0
echo "### 2 r175: library, a download, reading"
main 8; shot 04_library_old; all
title 6; shot 05_title_old; all 60; hit Download; sleep 12; shot 06_downloaded_old; all 60; files
reader 4 42; for i in 1 2; do sh input tap 80 1200; sleep 1.3; done; shot 07_reader_old
home; sleep 10; shot 08_home_old; texts
crashes old
sh am force-stop $P; sleep 2; snap before; adb pull -q $D/shared_prefs/${P}_preferences.xml work/prefs_before.xml
main 5; home; sleep 5
echo "### 3 the new version over it"
ins garasu $P; ver; sleep 4
home; sleep 8; shot 10_home_after_update; texts
main 12; shot 11_library_new; hit 'Got it'; sleep 3; shot 11b_library; all
sh am force-stop $P; sleep 2; snap after; adb pull -q $D/shared_prefs/${P}_preferences.xml work/prefs_after.xml
echo "--- differences in the library (none but the version expected)"; diff work/before.txt work/after.txt
echo "--- differences in the settings"; diff <(sort work/prefs_before.xml) <(sort work/prefs_after.xml) | cut -c1-200
main 6
echo "### 4 new: the old download without a connection"
title 6; shot 12_title_new; all 60
kill $SERVER; pkill -f http.server; sleep 1
C=$(sqlite3 work/s_after/tachiyomi.db "select _id from chapters where manga_id=6 order by _id desc;" | tr '\n' ' '); echo "chapters $C"
for c in $C; do reader 6 $c 9; sh input tap 540 1200; sleep 2; shot 13_offline_$c; all 20; sh input keyevent 4; sleep 2; done
(cd work && exec python3 -m http.server 8000) >/dev/null 2>&1 </dev/null &
SERVER=$!; sleep 2
echo "### 5 new: another download, a local chapter, the extension's titles online"
title 7; all 60; hit Download; sleep 14; shot 14_download_new; all 60; files
sh dumpsys gfxinfo $P reset >/dev/null
reader 7 72 10; shot 15_online_new; for i in 1 2 3 4 5; do sh input tap 80 1200; sleep 1.5; done; shot 16_last_page
sh input tap 80 1200; sleep 4; shot 16b_past_the_end; sh input tap 80 1200; sleep 4; shot 16c_once_more
t0=$(date +%s%N); home; echo "leaving took $(( ($(date +%s%N)-t0)/1000000-2000 )) ms"; sleep 6; shot 17_home; texts
adb logcat -d | grep -E "Skipped [0-9]+ frames|Davey|ANR in" | tail -8 | cut -c1-200
reader 4 43 8; sh input tap 540 1200; sleep 2; shot 18_resumes_page; all 20; home; sleep 6; texts
echo "### 6 new: the browser inside the app, a plain page and a secure one"
S=$(sqlite3 work/s_after/tachiyomi.db "select source from mangas where _id=6")
for a in http://10.0.2.2:8000/ https://example.com/; do sh am start -W -n $P/eu.kanade.tachiyomi.ui.webview.WebViewActivity --es url_key $a --es title_key Test --el source_key $S >/dev/null; sleep 14; shot 19_web_$(echo $a | cut -d: -f1); all 20; sh input keyevent 4; sleep 3; done
echo "### 7 new: the tabs"
sh am force-stop $P; sleep 1; main 6; for t in Updates History Downloads More Browse Library; do hit $t last; sleep 4; shot 20_$t; all 40; done
echo "### 8 new: in the background for a while, then again from scratch"
home; sleep 20; sh ls -l /proc/$(sh pidof $P)/fd 2>/dev/null | grep -c Garasu
sh am kill $P; sleep 2; home; tap "Reading 1"; sleep 8; shot 21_widget_tap; all 10
crashes new; grep -E " E .*(garasu|tachiyomi|exh)" work/log_new | cut -c1-240 | sort | uniq -c | sort -rn | head -20
files | tail -12
kill $SERVER; pkill -f http.server
exit 0
