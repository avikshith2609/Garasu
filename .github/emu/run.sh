P=app.garasu.beta; O=out
sh() { adb shell "$@"; }
top() { sh dumpsys activity activities | grep -m1 -E "topResumedActivity=" | tr -s ' '; }
shot() { adb exec-out screencap -p > $O/$1.png; echo "== $1: $(top)"; }
home() { sh am start -W -n app.test.host/.HostActivity >/dev/null; sleep 2; }
tap() { # text, index
  sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null
  xy=$(python3 - "$1" <<'PY'
import sys,re
s=open('work/u.xml').read()
m=re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'%re.escape(sys.argv[1]),s)
if m: a=list(map(int,m.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2)
PY
); echo "tap '$1' at $xy"; [ -n "$xy" ] && sh input tap $xy; }
texts() { sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null; python3 -c "
import re;print('   on screen:',[t for t in re.findall(r'text=\"([^\"]+)\"',open('work/u.xml').read())][:24])"; }
adb root; sleep 3; adb wait-for-device
sh getprop ro.build.version.release
adb install -g work/garasu.apk; adb install -g work/host.apk
sh am start -W -n $P/eu.kanade.tachiyomi.ui.main.MainActivity; sleep 12; shot 00_first
sh am force-stop $P; sleep 1
U=$(sh stat -c %u /data/data/$P); D=/data/data/$P
for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/$f 2>/dev/null; done
sqlite3 work/tachiyomi.db < .github/emu/data.sql && sqlite3 work/tachiyomi.db "PRAGMA wal_checkpoint(TRUNCATE); select mangaId,title,chapterId,read from historyView;"
sh rm -f $D/databases/tachiyomi.db-wal $D/databases/tachiyomi.db-shm; adb push -q work/tachiyomi.db $D/databases/tachiyomi.db
adb push -q work/store $D/files/ >/dev/null
sh ls $D/shared_prefs
adb pull -q $D/shared_prefs/${P}_preferences.xml work/p.xml
python3 - <<PY
s=open('work/p.xml').read()
import re
s=re.sub(r'\s*<string name="(__APP_STATE_)?storage_dir">.*?</string>','',s)
s=re.sub(r'\s*<boolean name="__APP_STATE_onboarding_complete"[^>]*/>','',s)
s=s.replace('</map>','    <boolean name="__APP_STATE_onboarding_complete" value="true" />\n    <string name="__APP_STATE_storage_dir">file://$D/files/store</string>\n</map>')
open('work/p.xml','w').write(s)
PY
adb push -q work/p.xml $D/shared_prefs/${P}_preferences.xml
sh chown -R $U:$U $D/databases $D/shared_prefs $D/files; sh restorecon -R $D
adb logcat -c
sh appwidget grantbind --package app.test.host --user 0
home; sleep 12; shot 01_home; texts
echo "### closed app (process killed)"; sh am kill $P; sleep 2; echo "pid: $(sh pidof $P)"
tap "Reading 2"; sleep 9; shot 02_closed; texts
echo "### reader open on 2, other title tapped"; home; tap "Reading 3"; sleep 7; shot 03_reader_other; texts
echo "### reader open on 3, same title tapped"; home; tap "Reading 3"; sleep 5; shot 04_reader_same; texts
echo "### app open on its main screen"; sh input keyevent BACK; sleep 2; shot 05_after_back
sh am start -W -n $P/eu.kanade.tachiyomi.ui.main.MainActivity >/dev/null; sleep 4; shot 06_main
home; tap "Reading 1"; sleep 7; shot 07_main_open; texts
echo "### back from there"; sh input keyevent BACK; sleep 3; shot 08_back
echo "### main under the reader, other title"; home; tap "Reading 1"; sleep 5; home; tap "Reading 4"; sleep 6; shot 09_main_reader_other; texts
echo "### read on, then home: does the widget follow?"
for i in 1 2 3; do sh input tap 1000 1200; sleep 1; done; shot 10_read_on; home; sleep 6; shot 11_home_after; texts
echo "### new chapters"; tap "New 5"; sleep 6; shot 12_new
adb logcat -d > work/log; grep -E "AndroidRuntime|FATAL|ActivityTaskManager.*(START|Abort|block|Background)|BAL|HOST|ReaderAct" work/log | tail -60 | tee $O/log.txt
exit 0
