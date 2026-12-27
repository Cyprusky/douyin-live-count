# Windows PowerShell 5.1+; JDK 17; Android SDK platform 35 and build-tools 35.0.0.
# Run from any directory. The only distributable output is bin\LiveCount.apk.
$ErrorActionPreference = 'Stop'

function Invoke-LiveCountBuildTool {
    param([string] $Tool, [string[]] $Options)
    & $Tool @Options
    if ($LASTEXITCODE -ne 0) {
        throw ("{0} failed with exit code {1}" -f [IO.Path]::GetFileName($Tool), $LASTEXITCODE)
    }
}

if (-not $env:JAVA_HOME -or -not $env:ANDROID_HOME) {
    throw 'Set JAVA_HOME and ANDROID_HOME before building.'
}
$jdk = Join-Path $env:JAVA_HOME 'bin'
$java = Join-Path $jdk 'java.exe'
$javac = Join-Path $jdk 'javac.exe'
$jar = Join-Path $jdk 'jar.exe'
$keytool = Join-Path $jdk 'keytool.exe'
$tools = Join-Path $env:ANDROID_HOME 'build-tools\35.0.0'
$android = Join-Path $env:ANDROID_HOME 'platforms\android-35\android.jar'
$aapt = Join-Path $tools 'aapt2.exe'
$align = Join-Path $tools 'zipalign.exe'
# Invoke the exact JDK and tool jars used by the SDK launchers, without cmd.exe.
$d8 = Join-Path $tools 'lib\d8.jar'
$signer = Join-Path $tools 'lib\apksigner.jar'
foreach ($required in @($java, $javac, $jar, $keytool, $android, $aapt, $align, $d8, $signer)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw ("Missing JDK or Android SDK component: " + [IO.Path]::GetFileName($required))
    }
}

$release = -not [string]::IsNullOrWhiteSpace($env:LIVECOUNT_KEYSTORE)
if ($release -ne (-not [string]::IsNullOrEmpty($env:LIVECOUNT_STORE_PASS))) {
    throw 'Set both LIVECOUNT_KEYSTORE and LIVECOUNT_STORE_PASS for release signing, or neither for local debug signing.'
}
if ($release) {
    if (-not (Test-Path -LiteralPath $env:LIVECOUNT_KEYSTORE -PathType Leaf)) {
        throw 'LIVECOUNT_KEYSTORE must point to an existing keystore.'
    }
    $store = (Resolve-Path -LiteralPath $env:LIVECOUNT_KEYSTORE).Path
    $password = 'LIVECOUNT_STORE_PASS'
}

$oldDebugPassword = $env:LIVECOUNT_LOCAL_DEBUG_PASS
Push-Location -LiteralPath $PSScriptRoot
try {
    $bin = (New-Item -ItemType Directory -Force -Path 'bin').FullName
    # A fresh staging area prevents stale classes or old APK entries from being packaged.
    $stageName = 'stage-' + [Guid]::NewGuid().ToString('N')
    $stage = Join-Path 'bin' $stageName
    $null = New-Item -ItemType Directory -Path $stage
    foreach ($name in @('tests', 'assets', 'gen', 'classes', 'dex')) {
        $null = New-Item -ItemType Directory -Path (Join-Path $stage $name)
    }
    $package = 'org.livecount.overlay'
    $src = 'src\org\livecount\overlay'
    $test = 'test\org\livecount\overlay'
    $compile = @('--release', '8', '-encoding', 'UTF-8', '-g:none', '-proc:none')
    Invoke-LiveCountBuildTool $javac ($compile + @('-d', "$stage\tests",
        "$src\CountParser.java", "$src\RoomLink.java", "$test\CountParserTest.java", "$test\RoomLinkTest.java"))
    foreach ($suite in @('CountParserTest', 'RoomLinkTest')) {
        Invoke-LiveCountBuildTool $java @('-ea', '-cp', "$stage\tests", "$package.$suite")
    }

    Copy-Item -LiteralPath '..\LICENSE' -Destination "$stage\assets\LICENSE"
    Invoke-LiveCountBuildTool $aapt @('compile', '--dir', 'res', '-o', "$stage\resources.zip")
    Invoke-LiveCountBuildTool $aapt @('link', '-I', $android, '--manifest', 'AndroidManifest.xml',
        '-A', "$stage\assets", '--java', "$stage\gen", '-o', "$stage\unsigned.apk", "$stage\resources.zip")
    $sources = @(Get-ChildItem -LiteralPath $src -Filter '*.java' -File |
        Sort-Object Name | ForEach-Object { Join-Path $src $_.Name })
    $sources += "$stage\gen\org\livecount\overlay\R.java"
    Invoke-LiveCountBuildTool $javac ($compile + @('-classpath', $android, '-d', "$stage\classes") + $sources)
    Invoke-LiveCountBuildTool $jar @('--create', '--file', "$stage\classes.jar", '--no-manifest',
        '-C', "$stage\classes", '.')
    Invoke-LiveCountBuildTool $java @('-cp', $d8, 'com.android.tools.r8.D8', '--release',
        '--min-api', '26', '--lib', $android, '--output', "$stage\dex", "$stage\classes.jar")
    if (-not (Test-Path -LiteralPath "$stage\dex\classes.dex" -PathType Leaf)) { throw 'Missing classes.dex' }
    Invoke-LiveCountBuildTool $jar @('--update', '--file', "$stage\unsigned.apk", '-C', "$stage\dex", '.')
    Invoke-LiveCountBuildTool $align @('-f', '4', "$stage\unsigned.apk", "$stage\aligned.apk")

    if (-not $release) {
        Write-Warning 'Local debug signing only. Never distribute this build or its debug keystore.'
        $null = New-Item -ItemType Directory -Path 'bin\debug' -Force
        $store = 'bin\debug\livecount-debug.p12'
        $password = 'LIVECOUNT_LOCAL_DEBUG_PASS'
        # Conventional, non-secret debug password. No release key is created by this script.
        $env:LIVECOUNT_LOCAL_DEBUG_PASS = 'android'
        if (-not (Test-Path -LiteralPath $store -PathType Leaf)) {
            Invoke-LiveCountBuildTool $keytool @('-genkeypair', '-noprompt', '-keystore', $store,
                '-storetype', 'PKCS12', '-alias', 'livecount', '-keyalg', 'RSA', '-keysize', '2048',
                '-validity', '10000', '-dname', 'CN=LiveCount Debug,O=Local Debug',
                '-storepass:env', $password, '-keypass:env', $password)
        }
    }
    Invoke-LiveCountBuildTool $java @('-jar', $signer, 'sign', '--ks', $store, '--ks-key-alias', 'livecount',
        '--ks-pass', "env:$password", '--key-pass', "env:$password", '--v4-signing-enabled', 'false',
        '--out', "$stage\LiveCount.apk", "$stage\aligned.apk")
    Invoke-LiveCountBuildTool $java @('-jar', $signer, 'verify', '--verbose', "$stage\LiveCount.apk")
    Invoke-LiveCountBuildTool $align @('-c', '4', "$stage\LiveCount.apk")
    Copy-Item -LiteralPath "$stage\LiveCount.apk" -Destination 'bin\LiveCount.apk' -Force
    if ($release) { Write-Output 'Built bin\LiveCount.apk (release)' }
    else { Write-Output 'Built bin\LiveCount.apk (local debug)' }
} finally {
    $env:LIVECOUNT_LOCAL_DEBUG_PASS = $oldDebugPassword
    try {
        if ($stage -and (Test-Path -LiteralPath $stage -PathType Container)) {
            $actual = (Resolve-Path -LiteralPath $stage).Path
            if ([IO.Path]::GetDirectoryName($actual) -eq $bin -and
                [IO.Path]::GetFileName($actual) -eq $stageName -and $stageName -match '^stage-[a-f0-9]{32}$') {
                Remove-Item -LiteralPath $actual -Force -Recurse
            }
        }
    } finally { Pop-Location }
}
