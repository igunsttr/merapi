#!/usr/bin/env bash
set -euo pipefail
npm ci || npm install
npm run build
npx cap add android || npx cap sync android

PKG_DIR="android/app/src/main/java/id/merapi/watch"
rm -f "$PKG_DIR/MainActivity.java"
cp android-native/MainActivity.kt "$PKG_DIR/MainActivity.kt"

mkdir -p "$PKG_DIR"
cp android-native/*.kt "$PKG_DIR/"
python3 - <<'PY'
from pathlib import Path
p=Path('android/app/src/main/AndroidManifest.xml')
s=p.read_text()
perms='''    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />\n'''
if 'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' not in s:
    s=s.replace('<manifest', '<manifest', 1)
    pos=s.find('>', s.find('<manifest'))+1
    s=s[:pos]+'\n'+perms+s[pos:]
service='''
        <service
            android:name="id.merapi.watch.MonitoringService"
            android:enabled="true"
            android:exported="false"
            android:stopWithTask="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="User-started continuous monitoring of public earthquake catalogues with a visible ongoing notification." />
        </service>
        <receiver
            android:name="id.merapi.watch.BootReceiver"
            android:enabled="true"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
            </intent-filter>
        </receiver>
'''
if 'id.merapi.watch.MonitoringService' not in s:
    s=s.replace('</application>', service+'    </application>')
p.write_text(s)
# Add AndroidX Core dependency to either Gradle DSL.
for name in ('android/app/build.gradle','android/app/build.gradle.kts'):
    p=Path(name)
    if p.exists():
        s=p.read_text()
        if 'androidx.core:core' not in s:
            s=s.replace('dependencies {', 'dependencies {\n    implementation "androidx.core:core:1.16.0"' if name.endswith('.gradle') else 'dependencies {\n    implementation("androidx.core:core:1.16.0")')
            p.write_text(s)
PY
cd android
./gradlew assembleDebug
mkdir -p ../artifacts
cp app/build/outputs/apk/debug/app-debug.apk ../artifacts/MerapiWatch.apk
