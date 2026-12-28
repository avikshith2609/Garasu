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
echo "### M online titles, app cleared from memory each time"
ok=0; bad=0
for n in $(seq 30); do
  t="Online $((6 + n % 2))"; home; sh am kill $P; sleep 1.5; [ -n "$(sh pidof $P)" ] && echo "still running"
  tap "$t"; sleep 5.5; r=$(top)
  case "$r" in *ReaderActivity*) ok=$((ok+1));; *) bad=$((bad+1)); shot M_bad$n; sh logcat -d -t 400 | grep -iE "not installed|IllegalStateException" | tail -2;; esac
  [ $n -le 2 ] && shot M_after$n
done
echo "== online, from scratch: opened $ok, closed again $bad"
echo "### N online titles, app running"
ok=0; bad=0
for n in 1 2 3 4; do home; tap "Online $((6 + n % 2))"; sleep 5; case "$(top)" in *ReaderActivity*) ok=$((ok+1));; *) bad=$((bad+1));; esac; done
echo "== online, app running: opened $ok, closed again $bad"; shot N1
echo "### A main screen open in the background"; main 8; shot A0_main; home; tap "Reading 2"; sleep 7; shot A1_tap2; texts
echo "### D new chapters while the reader is open over main"; home; tap "New 5"; sleep 5; shot D1_new; texts
echo "### E continue while a title page is open"; home; tap "Reading 3"; sleep 6; shot E1_tap3; texts
echo "### F back"; sh input keyevent BACK; sleep 3; shot F1_back; texts
echo "### J read on to page 4, then home: does the widget follow?"; home; tap "Reading 4"; sleep 7
for i in 1 2 3; do sh input tap 80 1200; sleep 1.2; done; shot J1_read; home; sleep 6; shot J2_home; texts
echo "### J3 finish the chapter, leave, process killed 3 s later"; tap "Reading 4"; sleep 6; for i in 1 2 3 4; do sh input tap 80 1200; sleep 1.2; done; shot J3_end; sh am start -n app.test.host/.HostActivity >/dev/null; sleep 3; sh am kill $P; sleep 3; texts
echo "### G main open, process killed by Android, new chapters"; fresh; main 8; home; sh am kill $P; sleep 2; echo "pid: $(sh pidof $P)"; tap "New 5"; sleep 9; shot G1_new; texts
echo "### G2 same, continue"; home; sh am kill $P; sleep 2; tap "Reading 3"; sleep 9; shot G2_cont; texts
echo "### P after a chapter from the widget, the app icon"; fresh; home; tap "Reading 3"; sleep 8; home; main 4; shot P1_icon; sh input keyevent BACK; sleep 4; shot P2_icon_back; texts
echo "### K everything closed"; sh am force-stop app.test.host; fresh; sh dumpsys activity recents | grep -c $P; home; tap "Reading 3"; sleep 9; shot K1_tap3
echo "### L new chapters while the reader is alone"; home; tap "New 5"; sleep 5; shot L1_new; texts
adb logcat -d > work/log; grep -E "FATAL|E AndroidRuntime|ActivityTaskManager.*(START|Abort|block|Background)|Background activity|HOST|not installed|IllegalState|Extension" work/log | cut -c1-420 | tail -80 | tee $O/log.txt
kill $SERVER; pkill -f http.server
exit 0
