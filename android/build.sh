#!/usr/bin/env bash
# Builds hex-walkie.apk with the local toolchain. No Gradle.
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
T=../toolchain; BT=$T/bt/android-16; JAR=$T/platform/android-36/android.jar
export JAVA_HOME=$PWD/$T/jdk; export PATH=$JAVA_HOME/bin:$PATH
rm -rf build; mkdir -p build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -I $JAR --manifest AndroidManifest.xml --java build/gen -o build/base.apk build/res.zip
javac -nowarn -Xlint:-options --release 17 -cp $JAR -d build/classes src/local/hexwalkie/*.java build/gen/local/hexwalkie/R.java
$BT/d8 --min-api 33 --lib $JAR --output build/dex $(find build/classes -name '*.class')
(cd build/dex && jar uf ../base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk
# The key only identifies updates of this personal app; it stays on this PC.
[ -f signing.jks ] || { keytool -genkeypair -keystore signing.jks -storepass hexwalkie -alias k -keyalg RSA -keysize 2048 \
  -validity 10000 -dname CN=hexwalkie 2>/dev/null; chmod 600 signing.jks; }
$BT/apksigner sign --ks signing.jks --ks-pass pass:hexwalkie --out hex-walkie.apk build/aligned.apk
echo "Built $PWD/hex-walkie.apk"
