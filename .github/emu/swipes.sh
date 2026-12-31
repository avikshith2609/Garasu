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
# finds by text or description, any case; the last match with $2=last
ui() { rm -f work/u.xml; for k in 1 2 3 4 5 6; do sh rm -f /sdcard/u.xml; sh uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull -q /sdcard/u.xml work/u.xml >/dev/null 2>&1; [ -s work/u.xml ] && return; sleep 2; done; echo "(no copy of the screen)"; echo '<x/>' > work/u.xml; }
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

rm -f work/verdict
open_site() { sh am force-stop $P; sleep 1; sh am start -W -a eu.kanade.tachiyomi.SHOW_CATALOGUES -n $P/eu.kanade.tachiyomi.ui.main.MainActivity | grep TotalTime; sleep ${2:-7}; hit "Got it"; hit Sources; sleep 2; hit "$1 (Fake)"; sleep ${2:-7}; }
right() { # label all any none: do the titles on screen fit
  ui; python3 - "$@" <<'PY'
import re,sys
label,al,an,no=[a for a in sys.argv[1:5]]; al,an,no=[set(filter(None,x.split(','))) for x in (al,an,no)]
s=open('work/u.xml').read(); seen=[]; wrong=[]
for t in re.findall(r' text="(\d+ [^"]+)"',s):
    n,g=t.split(' ',1); g=set(g.split('/')); seen.append(int(n))
    if not (al<=g and (not an or an&g) and not no&g): wrong.append(t)
print(f"RESULT {label}: {len(seen)} titles on screen, {len(wrong)} wrong", wrong[:3], 'in order' if seen==sorted(seen) else f'order {seen[:12]}')
PY
}
pick() { for g in "$@"; do hit "$g"; sleep 0.8; done; }
asked() { echo "   asked for:"; adb logcat -d -s SITE | grep -o 'SITE.*' | cut -c1-170 | tail -${1:-14}; adb logcat -c; }
combo() { # site shot
  open_site "$1"; shot $2_a_source; hit Filter; sleep 4; shot $2_b_filter; all 90
  pick Action Isekai; hit "Any (OR)"; sleep 1; pick Magic System; hit "None (NOT)"; sleep 1; pick Harem; sleep 1; shot $2_c_picked; all 60 | tail -1 | cut -c1-700
  adb logcat -c; hit Filter last; sleep 9; shot $2_d_results; right "$1 (Action AND Isekai AND (Magic OR System) NOT Harem)" Action,Isekai Magic,System Harem; asked; }
echo "### the same swipes on both grids"
seen() { ui; python3 - "$1" <<'PY'
import re,sys
s=open('work/u.xml').read(); n=[int(x) for x in re.findall(r' text="(\d+) [^"]*/?[^"]*"',s)]; low=[x for x in n if x<600]
print(f"RESULT {sys.argv[1]}: titles {min(low) if low else '-'}..{max(low) if low else '-'}", 'DIALOG/TITLE PAGE OPENED' if re.search('Are you sure|Unknown author|Move to|category',s) else '')
PY
}
swipes() { # name
  sh dumpsys gfxinfo $P reset >/dev/null; seen "$1 before"
  for i in 1 2 3 4 5 6; do sh input swipe 924 2300 924 1200 700; sleep 5; seen "$1 swipe $i"; grep -q "Are you sure" work/u.xml && { hit Cancel; sleep 2; }; done; shot "s_$(echo $1 | tr ' ' _)"
  sh dumpsys gfxinfo $P | grep -E "Total frames|Janky frames:|50th|90th" | tr '\n' ' '; echo; adb logcat -d -s SITE | grep -o "popular page.*" | tr '\n' ';'; echo; adb logcat -c
  echo "   in the library by accident: $(for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/z-$f 2>/dev/null; mv work/z-$f work/zz.db${f#tachiyomi.db} 2>/dev/null; done; sqlite3 work/zz.db "select count(*) from mangas where favorite=1 and url like '/t%'")"; }
sh cmd uimode night yes; sh wm size 1848x2960; sh wm density 280; sleep 6
for round in 1 2; do
  open_site "Plain Test" 9; sleep 15; swipes "source page $round"
  open_site "Plain Test" 9; sleep 8; hit Browse last; ui; sh input tap 1790 $(python3 -c "
import re
s=open('work/u.xml').read(); m=re.search(r'text=\"Browse\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',s); print((int(m[2])+int(m[4]))//2 if m else 880)"); sleep 20; shot r_open_$round; swipes "results page $round"
done
adb logcat -d > work/log; echo "crashes: $(grep -c 'FATAL EXCEPTION' work/log)"
kill $SERVER; pkill -f http.server
exit 0
