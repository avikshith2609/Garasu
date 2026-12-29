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
adb root; sleep 5; adb wait-for-device; sleep 45
for i in $(seq 30); do sh pm path android >/dev/null 2>&1 && sh service check activity | grep -q ': found' && break; sleep 5; done
sh getprop ro.build.version.release
(cd work && exec python3 -m http.server 8000) >/dev/null 2>&1 </dev/null &
SERVER=$!
for a in garasu ext host; do for i in 1 2 3 4 5 6; do adb install --no-incremental -g work/$a.apk 2>&1 | tail -1; sleep 3; case $a in garasu) q=$P;; ext) q=eu.kanade.tachiyomi.extension.en.fake;; *) q=app.test.host;; esac; sh pm path $q | grep -q package: && break; adb wait-for-device; sleep 20; done; done
sh am start -W -n $P/eu.kanade.tachiyomi.ui.main.MainActivity; sleep 12; shot 00_first
sh am force-stop $P; sleep 1
U=$(sh stat -c %u /data/data/$P); D=/data/data/$P
for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/$f 2>/dev/null; done
cat .github/emu/data.sql work/ext.sql | sqlite3 work/tachiyomi.db && sqlite3 work/tachiyomi.db "PRAGMA wal_checkpoint(TRUNCATE); select mangaId,title,chapterId,read from historyView;"
sh rm -f $D/databases/tachiyomi.db-wal $D/databases/tachiyomi.db-shm; adb push -q work/tachiyomi.db $D/databases/tachiyomi.db
adb push -q work/store $D/files/ >/dev/null
sh ls $D/shared_prefs
adb pull -q $D/shared_prefs/${P}_preferences.xml work/p.xml
python3 - <<PY
s=open('work/p.xml').read()
import re
s=re.sub(r'\s*<string name="(__APP_STATE_)?storage_dir">.*?</string>','',s)
s=re.sub(r'\s*<boolean name="__APP_STATE_onboarding_complete"[^>]*/>','',s)
s=s.replace('</map>','    <set name="__APP_STATE_trusted_extensions"><string>eu.kanade.tachiyomi.extension.en.fake:1:$(cat work/exthash)</string></set>\n    <boolean name="__APP_STATE_onboarding_complete" value="true" />\n    <string name="__APP_STATE_storage_dir">file://$D/files/store</string>\n</map>')
open('work/p.xml','w').write(s)
PY
adb push -q work/p.xml $D/shared_prefs/${P}_preferences.xml
sh chown -R $U:$U $D/databases $D/shared_prefs $D/files; sh restorecon -R $D
adb logcat -c
sh settings put global hide_error_dialogs 1
sh settings put secure immersive_mode_confirmations confirmed
sh appwidget grantbind --package app.test.host --user 0
home; sleep 12; shot 01_home; texts
main() { sh am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $P/eu.kanade.tachiyomi.ui.main.MainActivity >/dev/null; sleep ${1:-4}; }
fresh() { sh am kill $P; sh am stack list 2>/dev/null | grep -B0 $P | grep -oE 'taskId=[0-9]+' | cut -d= -f2 | sort -u | while read t; do adb shell -n am task remove $t 2>/dev/null; adb shell -n am stack remove $t 2>/dev/null; done; sleep 1; }
db() { for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do rm -f work/x-$f; adb pull -q $D/databases/$f work/x-$f 2>/dev/null; mv work/x-$f work/y-$f 2>/dev/null; done; mkdir -p work/q; rm -f work/q/*; for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do [ -f work/y-$f ] && cp work/y-$f work/q/$f; done
  echo "   database: $(sqlite3 work/q/tachiyomi.db "select title||' (read '||readCount||'/'||totalCount||')' from historyView where chapterId=maxReadAtChapterId and readAt>0 order by readAt desc;" | tr '\n' ';')"; }
echo "### 1 at the start"; db
for t in "Reading 1" "Reading 2" "Reading 3"; do
  echo "### 2 read the latest chapter of $t to its end, then leave"; tap "$t"; sleep 8
  for i in 1 2 3 4 5; do sh input tap 80 1200; sleep 1.3; done; shot "2_end_${t#Reading }"; home; sleep 6; texts; db
done
shot 3_widget_after
echo "### 4 the History tab"; sh am start -W -a eu.kanade.tachiyomi.SHOW_RECENTLY_READ -n $P/eu.kanade.tachiyomi.ui.main.MainActivity >/dev/null; sleep 6; shot 4_history; texts
echo "### 5 tap a title that's up to date"; home; sleep 2; tap "Reading 2"; sleep 6; shot 5_tap_done; texts
echo "### 6 tap one with chapters left"; home; tap "Reading 4"; sleep 7; shot 6_tap_unread; texts; home; sleep 5; texts; shot 7_last
adb logcat -d > work/log; grep -E "FATAL|E AndroidRuntime|ActivityTaskManager.*(START|Abort|block|Background)|Background activity|HOST|not installed|IllegalState|Extension" work/log | cut -c1-420 | tail -80 | tee $O/log.txt
kill $SERVER; pkill -f http.server
exit 0
