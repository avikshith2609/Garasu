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
mkdir -p work/repo
cat > work/repo/repo.json <<J
{"meta":{"name":"Fake store","shortName":"FAKE","website":"http://10.0.2.2:8000","signingKeyFingerprint":"$(cat work/exthash)"}}
J
cat > work/repo/index.min.json <<J
[{"name":"Tachiyomi: Fake","pkg":"eu.kanade.tachiyomi.extension.en.fake","apk":"fake.apk","lang":"en","code":5,"version":"1.4.5","nsfw":0,"sources":[]}]
J
echo "INSERT INTO extension_store(index_url,name,badge_label,signing_key,contact_website,contact_discord,is_legacy,extension_list_url) VALUES ('http://10.0.2.2:8000/repo/repo.json','Fake store','FAKE','$(cat work/exthash)','http://10.0.2.2:8000',NULL,1,NULL);" >> work/ext.sql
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
s=re.sub(r'\s*<set name="library_update_manga_restriction".*?(</set>|/>)','',s,flags=re.S)
s=s.replace('</map>','    <set name="library_update_manga_restriction" />\n</map>')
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
notes() { # what's in the notification bar from the app; Android's own group headers are left out
  raw=$(sh cmd notification list | tr -d '\r' | grep "|$P|" | cut -d'|' -f3,4); l=$(echo "$raw" | grep -v "Aggregate\|ranker_group" | cut -d'|' -f1 | sort -n | tr '\n' ' ')
  c=0; for i in $l; do case $i in -301) c=$((c+1));; -*) ;; *) c=$((c+1));; esac; done
  echo "RESULT $APK $1: new chapters $c, failed updates $(echo " $l" | grep -c -- ' -102 '), extensions $(echo " $l" | grep -c -- ' -401 ')   [$(echo $raw)]"; }
add() { for t in 1 2 3; do adb push -q "work/store/local/Reading $t/ch3.cbz" "$D/files/store/local/Reading $t/ch$1.cbz" >/dev/null; done; sh chown -R $U:$U $D/files; sh restorecon -R $D/files; }
xy() { ui; python3 - "$1" <<'PY'
import sys,re
for n in re.findall(r'<node [^>]*>',open('work/u.xml').read()):
    if sys.argv[1] in re.findall(r' (?:text|content-desc)="([^"]*)"',n):
        a=list(map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
}
main() { sh am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n $P/eu.kanade.tachiyomi.ui.main.MainActivity | grep TotalTime; sleep ${1:-6}; }
drawer() { sh input keyevent 3; sleep 3; sh input swipe 540 2000 540 500 300; sleep 4; shot $1_drawer; sh input keyevent 3; sleep 1; sh cmd statusbar expand-notifications; sleep 4; shot $1_bar; sh cmd statusbar collapse; sleep 2; }
db() { rm -rf work/q; mkdir work/q; for f in tachiyomi.db tachiyomi.db-wal tachiyomi.db-shm; do adb pull -q $D/databases/$f work/q/$f 2>/dev/null; done; echo "   chapters of Reading 1-3: $(sqlite3 work/q/tachiyomi.db "select group_concat(n) from (select count(*) n from chapters where manga_id in (1,2,3) group by manga_id)")"; }
sh cmd uimode night yes
echo "### start: an extension has an update"
main 25; hit "Got it"; notes "after the start"
hit Updates; sleep 5; hit "Got it"; all; notes "Updates opened"; shot 1_updates; db
echo "### update, app left at once"
add 4; UP=$(xy "Update library"); echo "update button at $UP"
sh "input tap $UP; sleep 0.4; input keyevent 3"; sleep 45; db; notes "found while away"; drawer 2
main; shot 3_back; notes "back on Updates"; drawer 3
echo "### update from another page of the app"
main; hit Updates; sleep 3; add 5; LIB=$(xy Library); UP=$(xy "Update library"); sh "input tap $UP; sleep 0.4; input tap $LIB"; sleep 45; db; notes "found while on Library"; shot 4_library; hit Updates; sleep 5; notes "Updates opened"; shot 4_updates
echo "### update while looking at Updates"
add 6; hit "Update library"; for i in 1 2 3 4 5 6; do sleep 6; notes "Updates stays open"; done; db; shot 5_updates; hit Library; sleep 4; notes "left Updates"
echo "### the page of failed updates"
add 7; LIB=$(xy Library); hit Updates; sleep 4; UP=$(xy "Update library"); sh "input tap $UP; sleep 0.4; input tap $LIB"; sleep 40; notes "found while on Library"
sh am start -W -a eu.kanade.tachiyomi.SHOW_LIBRARY_UPDATE_ERRORS -n $P/eu.kanade.tachiyomi.ui.main.MainActivity >/dev/null; sleep 8; shot 6_errors; notes "failed updates opened"; sh input keyevent 4; sleep 3
echo "### extensions"
hit Library; sleep 2; sh am force-stop $P; sleep 2; main 25; notes "started again"
sed -i 's/"code":5,"version":"1.4.5"/"code":6,"version":"1.4.6"/' work/repo/index.min.json; touch -d '+1 minute' work/repo/index.min.json
sh am force-stop $P; sh "rm -rf $D/cache/network_cache*"; sleep 2; main 25; notes "a newer version is out"
hit Browse; sleep 5; notes "Browse opened"; hit Extensions; sleep 6; shot 7_extensions; notes "Extensions opened"
hit Library; sleep 2; sh am force-stop $P; sleep 2; main 25; notes "started again"; drawer 8
adb logcat -d > work/log; echo "crashes: $(grep -c 'FATAL EXCEPTION' work/log)"; grep -iE "extension store|ExtensionApi" work/log | cut -c1-260 | head
kill $SERVER; pkill -f http.server
exit 0
