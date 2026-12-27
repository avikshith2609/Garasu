set -e
mkdir -p out work
if [ -f .github/emu/apk_url ]; then curl -sSfL -o work/garasu.apk "$(cat .github/emu/apk_url)"; else
gh release download "$(cat .github/emu/tag)" -R "$GITHUB_REPOSITORY" -p '*universal.apk' -O work/garasu.apk; fi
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
