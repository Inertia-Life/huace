param(
    [string]$SdkRoot = $env:ANDROID_HOME,
    [string]$JavaHome = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
$cache = Join-Path $env:LOCALAPPDATA 'HuaCeBuild'
if (!$SdkRoot) { $SdkRoot = $env:ANDROID_SDK_ROOT }
if (!$SdkRoot) {
    $installedSdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk'
    $SdkRoot = if (Test-Path -LiteralPath $installedSdk) { $installedSdk } else { Join-Path $cache 'sdk' }
}
if (!$JavaHome) {
    $cachedJdk = Get-ChildItem -Path (Join-Path $cache 'jdk-*') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cachedJdk) { $JavaHome = $cachedJdk.FullName }
    else {
        $javac = Get-Command javac.exe -ErrorAction SilentlyContinue
        if ($javac) { $JavaHome = Split-Path (Split-Path $javac.Source) }
    }
}

if (!$JavaHome) { throw 'Set JAVA_HOME to a JDK 17 installation.' }
$java = Join-Path $JavaHome 'bin/java.exe'
$javac = Join-Path $JavaHome 'bin/javac.exe'
$keytool = Join-Path $JavaHome 'bin/keytool.exe'
$jar = Join-Path $JavaHome 'bin/jar.exe'
$android = Join-Path $SdkRoot 'platforms/android-35/android.jar'
$tools = Join-Path $SdkRoot 'build-tools/35.0.1'
$aapt = Join-Path $tools 'aapt2.exe'
$zipalign = Join-Path $tools 'zipalign.exe'
$d8 = Join-Path $tools 'lib/d8.jar'
$apksigner = Join-Path $tools 'lib/apksigner.jar'
foreach ($binary in @($java, $javac, $keytool, $jar, $android, $aapt, $zipalign, $d8, $apksigner)) {
    if (!(Test-Path -LiteralPath $binary)) { throw "Missing build dependency: $binary" }
}

function Invoke-Native([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable exited with code $LASTEXITCODE" }
}

$tempRoot = [IO.Path]::GetTempPath()
# AAPT2 for Windows can fail to open files whose paths contain non-ASCII characters.
if ($tempRoot -match '[^\x00-\x7F]') { $tempRoot = Join-Path $env:PUBLIC 'Documents' }
$scratch = Join-Path $tempRoot ('huace-build-' + [Guid]::NewGuid().ToString('N'))
$source = Join-Path $PSScriptRoot 'app/src/main'
$stagedSource = Join-Path $scratch 'source'
$stagedAndroid = Join-Path $scratch 'android.jar'
$classes = Join-Path $scratch 'classes'
$generated = Join-Path $scratch 'generated'
$output = Join-Path $PSScriptRoot 'dist'
$keystore = Join-Path $cache 'huace-local-signing.p12'
$archive = Join-Path $scratch 'resources.zip'
$unsigned = Join-Path $scratch 'unsigned.apk'
$aligned = Join-Path $scratch 'aligned.apk'
$signed = Join-Path $scratch 'signed.apk'
$classJar = Join-Path $scratch 'classes.jar'
[xml]$manifest = Get-Content -Raw -LiteralPath (Join-Path $source 'AndroidManifest.xml')
$version = $manifest.DocumentElement.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
$finalApk = Join-Path $output "HuaCe-$version.apk"

New-Item -ItemType Directory -Force -Path $cache, $classes, $generated, $output | Out-Null
try {
    Copy-Item -LiteralPath $source -Destination $stagedSource -Recurse
    Copy-Item -LiteralPath $android -Destination $stagedAndroid
    Invoke-Native $aapt @('compile', '--dir', (Join-Path $stagedSource 'res'), '-o', $archive)
    Invoke-Native $aapt @('link', '-o', $unsigned, '-I', $stagedAndroid, '--manifest', (Join-Path $stagedSource 'AndroidManifest.xml'),
        '--java', $generated, $archive)
    $sources = @(Get-ChildItem -Path (Join-Path $stagedSource 'java'), $generated -Recurse -Filter '*.java' | ForEach-Object FullName)
    Invoke-Native $javac (@('--release', '17', '-encoding', 'UTF-8', '-classpath', $stagedAndroid, '-d', $classes) + $sources)
    Invoke-Native $jar @('--create', '--file', $classJar, '-C', $classes, '.')
    Invoke-Native $java @('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '30', '--lib', $stagedAndroid,
        '--output', $scratch, $classJar)
    Push-Location -LiteralPath $scratch
    try { Invoke-Native $jar @('--update', '--file', $unsigned, 'classes.dex') }
    finally { Pop-Location }
    Invoke-Native $zipalign @('-f', '4', $unsigned, $aligned)
    if (!(Test-Path -LiteralPath $keystore)) {
        Invoke-Native $keytool @('-genkeypair', '-keystore', $keystore, '-storetype', 'PKCS12', '-storepass', 'android',
            '-keypass', 'android', '-alias', 'huace', '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
            '-dname', 'CN=HuaCe Local Builds')
    }
    Invoke-Native $java @('-jar', $apksigner, 'sign', '--ks', $keystore, '--ks-pass', 'pass:android', '--ks-key-alias',
        'huace', '--out', $signed, $aligned)
    Invoke-Native $java @('-jar', $apksigner, 'verify', '--verbose', $signed)
    Copy-Item -LiteralPath $signed -Destination $finalApk -Force
    Get-FileHash -LiteralPath $finalApk -Algorithm SHA256
} finally {
    $resolvedScratch = (Resolve-Path -LiteralPath $scratch).Path
    $resolvedTemp = (Resolve-Path -LiteralPath $tempRoot).Path.TrimEnd([IO.Path]::DirectorySeparatorChar)
    if ((Split-Path $resolvedScratch -Parent) -eq $resolvedTemp -and (Split-Path $resolvedScratch -Leaf) -like 'huace-build-*') {
        Remove-Item -LiteralPath $resolvedScratch -Recurse -Force
    }
}
