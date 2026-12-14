#!/data/data/com.termux/files/usr/bin/bash
set -e
cd "$(dirname "$0")"
rm -rf build lib && mkdir -p build/classes

case "$(uname -m)" in
    aarch64|arm64) ABI="arm64-v8a" ;;
    armv7l|armv8l|arm) ABI="armeabi-v7a" ;;
    x86_64) ABI="x86_64" ;;
    i686|i386) ABI="x86" ;;
    *) ABI="arm64-v8a" ;;
esac

RAW_VER=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml | head -n 1)
[ -z "$RAW_VER" ] && RAW_VER="definitive-update"
VER_SLUG=$(echo "$RAW_VER" | tr '[:upper:] ' '[:lower:]-' | tr -cd 'a-z0-9.-')
BUILD_DATE=$(date +%Y-%m-%d)
OUT_APK="$HOME/storage/downloads/onda-${VER_SLUG}-${BUILD_DATE}.apk"

mkdir -p "lib/$ABI"
rustc --edition 2021 --crate-type=cdylib \
    -C opt-level=z -C lto=yes -C codegen-units=1 -C panic=abort -C strip=symbols \
    rust/src/lib.rs -o "lib/$ABI/libonda.so"

javac --release 11 -classpath ~/lyren/build/android.jar -d build/classes src/com/onda/player/*.java
d8 --lib ~/lyren/build/android.jar --output build build/classes/com/onda/player/*.class
aapt package -f -M AndroidManifest.xml -S res -I ~/lyren/build/android.jar -F build/unsigned.apk
(cd build && zip -uj unsigned.apk classes.dex)
zip -u -0 build/unsigned.apk "lib/$ABI/libonda.so"
apksigner sign --ks ~/onda-release.keystore --ks-key-alias onda --out "$OUT_APK" build/unsigned.apk
ls -lh "lib/$ABI/libonda.so" "$OUT_APK"
