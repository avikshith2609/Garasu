set -e
mkdir -p out work
gh release download "$(cat .github/emu/tag)" -R "$GITHUB_REPOSITORY" -p '*universal.apk' -O work/old.apk; ls -la work/old.apk
if [ "$APK" = new ]; then gh run download "$(cat .github/emu/run_id)" -R "$GITHUB_REPOSITORY" -D work/art; cp "$(find work/art -name '*universal*.apk' | head -1)" work/garasu.apk
else gh release download "$(cat .github/emu/tag)" -R "$GITHUB_REPOSITORY" -p '*universal.apk' -O work/garasu.apk; fi
ls -la work/garasu.apk
B=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1); P=$(ls -d $ANDROID_HOME/platforms/android-3[56]* | sort -V | tail -1)/android.jar
echo "$B $P"
H=.github/emu/host
mkdir -p work/cls work/dex
javac -source 17 -target 17 -cp $P -d work/cls $H/java/app/test/host/*.java
$B/d8 --min-api 31 --lib $P --output work/dex $(find work/cls -name '*.class')
$B/aapt2 link -I $P --manifest $H/AndroidManifest.xml --min-sdk-version 31 --target-sdk-version 35 -o work/host0.apk
(cd work/dex && zip -q ../host0.apk classes.dex)
$B/zipalign -f 4 work/host0.apk work/host.apk
keytool -genkeypair -keystore work/k.jks -storepass android -alias a -dname CN=t -keyalg RSA -validity 99 2>/dev/null
$B/apksigner sign --ks work/k.jks --ks-pass pass:android work/host.apk
python3 .github/emu/pages.py work/store
./gradlew -q :fakeext:assembleDebug
cp $(find fakeext/build/outputs/apk -name '*.apk' | head -1) work/ext.apk
unzip -l work/ext.apk | grep -v res/ | tail -12
$B/apksigner verify --print-certs work/ext.apk | grep -m1 'SHA-256' | grep -oE '[0-9a-f]{64}' > work/exthash; cat work/exthash
python3 - <<'PY'
import sys,hashlib; sys.path.insert(0,'.github/emu')
import importlib.util
src=open('.github/emu/pages.py').read().split('root=')[0]; g={}; exec(src,g)
for p in range(1,7): open(f'work/p{p}.png','wb').write(g['png'](720,1100,(40,60+30*p,200),p))
sid=lambda n: int.from_bytes(hashlib.md5(f'{n}/en/1'.encode()).digest()[:8],'big')&(2**63-1)
sql=[]
for i,n in ((6,'fake0'),(7,'fake39')):
    sql.append(f"INSERT INTO mangas(_id,source,url,title,status,thumbnail_url,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added) VALUES ({i},{sid(n)},'/m{i}','Online {i}',1,NULL,1,1,0,0,0,1);")
    for j in (1,2): sql.append(f"INSERT INTO chapters(_id,manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload) VALUES ({i}{j},{i},'/p1.png','Chapter {j}',{int(j==1)},0,0,{j},{2-j},1,1);")
    sql.append(f"INSERT INTO history(chapter_id,last_read,time_read) VALUES ({i}1,strftime('%s','now')*1000+{i}000,5);")
open('work/ext.sql','w').write('\n'.join(sql))
PY
