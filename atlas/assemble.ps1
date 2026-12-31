param(
    [Parameter(Mandatory)][string]$WireTurnApk,
    [Parameter(Mandatory)][string]$AmneziaApk,
    [Parameter(Mandatory)][string]$Apktool,
    [Parameter(Mandatory)][string]$KeyStore,
    [Parameter(Mandatory)][string]$KeyAlias,
    [Parameter(Mandatory)][string]$OutputApk
)
$ErrorActionPreference="Stop"
$PSNativeCommandUseErrorActionPreference=$true
Set-Location $PSScriptRoot
$d=Join-Path $env:TEMP ("atlas-build-"+[guid]::NewGuid())
New-Item -ItemType Directory -Path $d | Out-Null
$jdk=Join-Path $env:JAVA_HOME "bin"
if(!$env:ATLAS_SIGNING_PASSWORD){throw "Set ATLAS_SIGNING_PASSWORD for your signing keystore"}
$sdk="$env:LOCALAPPDATA/Android/Sdk"
$tools="$sdk/build-tools/36.1.0"
$jar="$sdk/platforms/android-36/android.jar"
$work="$d/wt"
foreach($pair in @(
    @($WireTurnApk,'31b2ec7c86f9ac2c6fb0f998cb3b5d74c84473c2987b9f75403fe9961c40ed57'),
    @($AmneziaApk,'74f109a948f012e8b90b4055e98bb9bee77bbb8e5d0fe7d5a057dd9698009697'),
    @($Apktool,'dbf930b076c6b9be08d57c449cacefc3bdd6b71ebd59b3066fc0e1f5b14f9423')
)){if((Get-FileHash $pair[0]).Hash -ne $pair[1]){throw "Input checksum mismatch"}}
if(!(Test-Path $work)){& "$jdk/java.exe" -jar $Apktool d -s -p "$d/fw" -o $work $WireTurnApk}
if(!(Test-Path "$d/original.xml")){Copy-Item "$work/AndroidManifest.xml" "$d/original.xml"}
$xml=Get-Content "$d/original.xml" -Raw
$xml=$xml.Replace('package="com.wireturn.app"','package="dev.ilya.one"').Replace('android:authorities="com.wireturn.app.','android:authorities="dev.ilya.one.').Replace('com.wireturn.app.DYNAMIC_','dev.ilya.one.DYNAMIC_').Replace('android:allowBackup="true"','android:allowBackup="false"').Replace('android:label="WireTurn"','android:label="Atlas VPN"')
$xml=$xml -replace '(?s)<intent-filter>\s*<action android:name="android.intent.action.MAIN"/>.*?</intent-filter>',''
$xml=$xml -replace '<uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>',''
$xml=$xml.Replace('android:exported="true" android:name="com.wireturn.app.CoreReceiver"','android:exported="false" android:name="com.wireturn.app.CoreReceiver"')
$xml=$xml.Replace('</application>',@'
<activity android:name="dev.ilya.one.Main" android:exported="true" android:theme="@android:style/Theme.Material.NoActionBar" android:windowSoftInputMode="adjustResize">
<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
</activity>
<service android:name="dev.ilya.one.Tunnel" android:exported="false" android:permission="android.permission.BIND_VPN_SERVICE" android:foregroundServiceType="specialUse">
<intent-filter><action android:name="android.net.VpnService"/></intent-filter>
<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="User initiated AmneziaWG tunnel"/>
</service>
</application>
'@)
$xml | Set-Content "$work/AndroidManifest.xml" -Encoding utf8
(Get-Content "$work/apktool.yml" -Raw).Replace("targetSdkVersion: 37","targetSdkVersion: 35") -replace 'versionName: .*','versionName: 1.0-atlas-test' | Set-Content "$work/apktool.yml" -Encoding utf8
$z=[IO.Compression.ZipFile]::OpenRead((Resolve-Path $AmneziaApk))
try{[IO.Compression.ZipFileExtensions]::ExtractToFile($z.GetEntry("lib/arm64-v8a/libwg-go.so"),"$work/lib/arm64-v8a/libwg-go.so",$true)}finally{$z.Dispose()}
$classes="$d/oneclasses"
New-Item -Type Directory -Force $classes | Out-Null
& "$jdk/javac.exe" -encoding UTF-8 --release 8 -classpath $jar -d $classes Main.java Profile.java Relay.java Tunnel.java GoBackend.java
& "$jdk/jar.exe" cf "$d/one.jar" -C $classes .
& "$jdk/java.exe" -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --lib $jar --min-api 26 --output $d "$d/one.jar"
Copy-Item "$d/classes.dex" "$work/classes3.dex" -Force
& "$jdk/java.exe" -jar $Apktool b -p "$d/fw" -o "$d/atlas.apk" $work
& "$tools/zipalign.exe" -f -P 16 4 "$d/atlas.apk" "$d/atlas-aligned.apk"
& "$jdk/java.exe" -jar "$tools/lib/apksigner.jar" sign --ks $KeyStore -ks-key-alias $KeyAlias --ks-pass env:ATLAS_SIGNING_PASSWORD --v4-signing-enabled false --out $OutputApk "$d/atlas-aligned.apk"
& "$jdk/java.exe" -jar "$tools/lib/apksigner.jar" verify --verbose $OutputApk
& "$tools/aapt.exe" dump badging $OutputApk | Select-String 'package:|launchable-activity|native-code|sdkVersion'
Get-FileHash $OutputApk
