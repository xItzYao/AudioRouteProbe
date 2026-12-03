# 編譯成 classes.dex 並推到手機的 /data/local/tmp/hfptool.dex
# 需要 Android Studio（JDK）和 Android SDK（platform 37、build-tools 36）
$ErrorActionPreference = 'Stop'
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$jar = "$sdk\platforms\android-37.0\android.jar"
$here = $PSScriptRoot
$out = Join-Path $env:TEMP 'hfptool-build'
Remove-Item -Recurse -Force $out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$out\stubs", "$out\classes" | Out-Null

# 系統 API 的空殼：只拿來編譯，不放進 dex
$stubs = Get-ChildItem "$here\stubs" -Recurse -Filter *.java | ForEach-Object FullName
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -source 11 -target 11 -nowarn -cp $jar -d "$out\stubs" @stubs
if ($LASTEXITCODE) { throw 'stub compile failed' }

$src = Get-ChildItem $here -Filter *.java | ForEach-Object FullName
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -source 11 -target 11 -nowarn -Xlint:-options -cp "$jar;$out\stubs" -d "$out\classes" @src
if ($LASTEXITCODE) { throw 'compile failed' }

$classes = Get-ChildItem "$out\classes" -Filter *.class | ForEach-Object FullName
& "$sdk\build-tools\36.0.0\d8.bat" --min-api 31 --lib $jar --classpath "$out\stubs" --output $out @classes
if ($LASTEXITCODE) { throw 'd8 failed' }

& "$sdk\platform-tools\adb.exe" push "$out\classes.dex" /data/local/tmp/hfptool.dex
