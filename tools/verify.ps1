[CmdletBinding()]
param(
    [switch]$RequireSigning,
    [switch]$ArchiveOnly
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$root = Split-Path -Parent $PSScriptRoot
$dist = Join-Path $root 'dist'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Use the four explicit filenames only. Never open a path supplied by a checksum file.
$sums = @(Get-Content -LiteralPath "$dist\SHA256SUMS.txt" -Encoding ASCII)
$signed = [bool]($sums -cmatch '  SpyLua-release-signed\.apk$')
if ($RequireSigning -and !$signed) { throw 'A signed release was required.' }
$label = if ($signed) { 'signed' } else { 'unsigned' }
$apk = "SpyLua-release-$label.apk"
$bundle = "SpyLua-release-$label.aab"
$preview = 'SpyLua-preview.apk'
$studio = 'SpyStudio.zip'
if ($sums.Count -ne 4) { throw 'Expected exactly four checksums.' }
foreach ($file in @($apk,$bundle,$preview,$studio)) {
    $hash = (Get-FileHash -LiteralPath "$dist\$file" -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($sums -cnotcontains "$hash  $file") { throw "Missing or incorrect SHA-256 for $file" }
}
Write-Output 'SHA-256 verified for all four artifacts.'

$sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", 'E:\application\AndriodSDK') |
    Where-Object { $_ -and (Test-Path -LiteralPath "$_\build-tools") } | Select-Object -First 1
if (!$sdk) { throw 'Set ANDROID_HOME to an installed Android SDK.' }
$tools = Get-ChildItem -LiteralPath "$sdk\build-tools" -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and [version]$_.Name -ge [version]'35.0.0' } |
    Sort-Object { [version]$_.Name } -Descending | Where-Object {
        (Test-Path -LiteralPath "$($_.FullName)\aapt2.exe") -and
        (Test-Path -LiteralPath "$($_.FullName)\apksigner.bat") -and
        (Test-Path -LiteralPath "$($_.FullName)\zipalign.exe")
    } | Select-Object -First 1 -ExpandProperty FullName
if (!$tools) { throw 'Install stable Android Build Tools 35.0.0 or later for 16 KiB alignment checks.' }
if (!$env:JAVA_HOME) {
    $env:JAVA_HOME = @("$env:ProgramFiles\Android\Android Studio\jbr", 'E:\application\Andriod Studio\jbr') |
        Where-Object { Test-Path -LiteralPath "$_\bin\java.exe" } | Select-Object -First 1
}
if (!$env:JAVA_HOME) { throw 'Set JAVA_HOME to a JDK installation.' }

function Read-ApkInfo([string]$file, [string]$package, [bool]$verifySignature) {
    $path = "$dist\$file"
    & "$tools\zipalign.exe" -c -P 16 4 $path
    if ($LASTEXITCODE -ne 0) { throw "APK alignment failed for $file" }
    $info = & "$tools\aapt2.exe" dump badging $path
    if ($LASTEXITCODE -ne 0) { throw "Cannot read manifest for $file" }
    if ($info[0] -cnotmatch "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'") {
        throw "Missing package or version in $file"
    }
    $name, $code, $version = $Matches[1], $Matches[2], $Matches[3]
    if ($name -cne $package -or [long]$code -lt 1 -or ($info -match '^application-debuggable')) {
        throw "Invalid package, version or debuggable flag in $file"
    }
    if (!($info -match "^(minSdkVersion|sdkVersion):'30'") -or !($info -match "^targetSdkVersion:'36'")) {
        throw "Unexpected SDK range in $file"
    }
    $allowed = @('INTERNET','POST_NOTIFICATIONS','RECEIVE_BOOT_COMPLETED','ACCESS_NETWORK_STATE','ACCESS_WIFI_STATE',
        'CHANGE_WIFI_STATE','ACCESS_COARSE_LOCATION','ACCESS_FINE_LOCATION','BLUETOOTH','BLUETOOTH_ADMIN',
        'BLUETOOTH_SCAN','BLUETOOTH_CONNECT','CAMERA','VIBRATE','MODIFY_AUDIO_SETTINGS')
    $permissions = @($info -match '^uses-permission')
    if (!$permissions.Count) { throw "Cannot check permissions in $file" }
    if (!($permissions -match "name='android\.permission\.INTERNET'")) { throw "Missing network permission in $file" }
    foreach ($line in $permissions) {
        if ($line -notmatch "name='([^']+)'") { throw "Unknown permission format in $file" }
        $permission = $Matches[1]
        if ($permission -ceq "$package.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") { continue }
        if (!$permission.StartsWith('android.permission.') -or $allowed -cnotcontains $permission.Substring(19)) {
            throw "Unexpected permission in $file - $permission"
        }
    }
    # Native stderr is expected for an unsigned APK, including under Windows PowerShell 5.1.
    $ErrorActionPreference = 'Continue'
    $output = (& "$tools\apksigner.bat" verify --print-certs $path 2>&1) -join "`n"
    $exitCode = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    $cert = ''
    if ($verifySignature) {
        if ($exitCode -ne 0 -or $output -notmatch 'Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})') {
            throw "APK signature verification failed for $file"
        }
        $cert = $Matches[1]
        if ($file -ne $preview -and ($output -match 'CN=Android Debug|Signer #2 certificate')) {
            throw 'Release APK has an Android debug certificate or multiple signers.'
        }
    } elseif ($exitCode -ne 1 -or $output -notmatch 'Missing META-INF/MANIFEST.MF') {
        throw 'Expected an unsigned release APK.'
    }
    Write-Host "Checked $file ($name $version, code $code)"
    return @{version=$version; code=$code; cert=$cert}
}

$testInfo = Read-ApkInfo $preview 'dev.spy.lua.preview' $true
$release = Read-ApkInfo $apk 'dev.spy.lua' $signed
if ($testInfo.version -cne "$($release.version)-preview" -or $testInfo.code -cne $release.code) {
    throw 'Preview and release APK versions differ.'
}
if ($signed) {
    if ($testInfo.cert -eq $release.cert) { throw 'Release and preview signing keys must differ.' }
    $result = (& "$env:JAVA_HOME\bin\jarsigner.exe" '-J-Duser.language=en' '-J-Duser.country=US' -verify "$dist\$bundle") -join "`n"
    if ($LASTEXITCODE -ne 0 -or $result -notmatch 'jar verified\.' -or $result -match 'unsigned entries|jar is unsigned') {
        throw 'AAB signature verification failed.'
    }
    $certs = (& "$env:JAVA_HOME\bin\keytool.exe" '-J-Duser.language=en' -printcert -jarfile "$dist\$bundle") -join "`n"
    if ($LASTEXITCODE -ne 0 -or $certs -notmatch 'SHA256:\s*([0-9a-f:]+)' -or ($Matches[1] -replace ':','') -ne $release.cert) {
        throw 'APK and AAB signer certificates must match.'
    }
    Write-Output "Release signing certificate SHA-256 $($release.cert)"
}

function Test-ArchiveContents([string]$file) {
    $zip = [IO.Compression.ZipFile]::Open("$dist\$file", [IO.Compression.ZipArchiveMode]::Read, [Text.Encoding]::UTF8)
    try {
        $entries = [Collections.Generic.Dictionary[string,object]]::new([StringComparer]::Ordinal)
        foreach ($item in $zip.Entries) {
            $path = $item.FullName.Replace('\','/')
            if ($path -match '(^/|:|(^|/)\.\.(/|$)|\.(jks|keystore|p12|pem|key)$|(^|/)\.env($|\.))') {
                throw "Unsafe path or private file in $file"
            }
            $entries.Add($path,$item)
        }
        if ($file -eq $studio) {
            $required = @('studio/package.json','studio/start.cmd','studio/server.mjs','studio/lib/bridge.mjs',
                'studio/public/index.html','studio/public/app.js','studio/public/api/advanced.json','studio/public/theme.css')
        } else {
            $prefix = ''
            $required = @('AndroidManifest.xml','classes.dex','resources.arsc')
            if ($file -eq $bundle) {
                $prefix = 'base/'
                $required = @('BundleConfig.pb','base/manifest/AndroidManifest.xml','base/dex/classes.dex','base/resources.pb')
                $signatures = @($entries.Keys -match '^META-INF/[^/]+\.(RSA|DSA|EC|SF)$')
                if (($signed -and $signatures.Count -ne 2) -or (!$signed -and $signatures.Count)) {
                    throw 'Unexpected AAB signature metadata.'
                }
            }
            foreach ($abi in @('arm64-v8a','armeabi-v7a','x86','x86_64')) {
                $required += $prefix + "lib/$abi/libspylua.so"
                $required += $prefix + "lib/$abi/libmlkit_google_ocr_pipeline.so"
            }
            foreach ($asset in @('runtime.lua','NOTICE.txt','advanced.json')) { $required += $prefix + "assets/$asset" }
            if (!($entries.Keys -match '/Hani_ctc/optical/conv_model\.fb$') -or !($entries.Keys -match '/samples/.+\.lua$')) {
                throw "Missing Chinese OCR model or examples in $file"
            }
        }
        foreach ($path in $required) {
            if (!$entries[$path] -or !$entries[$path].Length) { throw "Missing or empty $path in $file" }
        }
        if (!$ArchiveOnly) {
            $sources = if ($file -eq $studio) { @{'studio'='studio/'} } else {
                @{'app/src/main/assets'=($prefix+'assets/'); 'studio/public/api'=($prefix+'assets/')}
            }
            foreach ($folder in $sources.Keys) {
                $dir = Get-Item -LiteralPath "$root\$folder"
                foreach ($source in (Get-ChildItem -LiteralPath $dir.FullName -File -Recurse)) {
                    $path = $sources[$folder] + $source.FullName.Substring($dir.FullName.Length+1).Replace('\','/')
                    if (!$entries[$path]) { throw "Missing $path in $file" }
                    $stream = $entries[$path].Open()
                    try { $digest = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
                    finally { $stream.Dispose() }
                    if ($digest -ne (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256).Hash) {
                        throw "Stale $path in $file"
                    }
                }
            }
        }
    } finally { $zip.Dispose() }
}
foreach ($file in @($apk,$preview,$bundle,$studio)) { Test-ArchiveContents $file }
if (!$ArchiveOnly) {
    $config = Get-Content -LiteralPath "$root\app\build.gradle" -Raw
    if ($config -notmatch "(?m)^\s*versionName\s+'([^']+)'" -or $Matches[1] -cne $release.version -or
        $config -notmatch '(?m)^\s*versionCode\s+(\d+)' -or $Matches[1] -cne $release.code) {
        throw 'APK version does not match app/build.gradle.'
    }
}
Write-Output "Preflight passed ($label release, archive-only: $ArchiveOnly)."
exit 0
