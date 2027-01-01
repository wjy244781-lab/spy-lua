[CmdletBinding()]
param(
    [switch]$Online,
    [switch]$RequireSigning
)
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    if (-not $env:JAVA_HOME) {
        $jdk = @("$env:ProgramFiles\Android\Android Studio\jbr", 'E:\application\Andriod Studio\jbr') |
            Where-Object { Test-Path -LiteralPath "$_\bin\java.exe" } | Select-Object -First 1
        if ($jdk) { $env:JAVA_HOME = $jdk }
    }
    if (!$env:ANDROID_HOME -and !$env:ANDROID_SDK_ROOT) {
        $env:ANDROID_HOME = @("$env:LOCALAPPDATA\Android\Sdk", 'E:\application\AndriodSDK') |
            Where-Object { Test-Path -LiteralPath "$_\platforms\android-36\android.jar" } | Select-Object -First 1
    }
    $credentials = @('SPY_KEYSTORE','SPY_STORE_PASSWORD','SPY_KEY_ALIAS','SPY_KEY_PASSWORD')
    if ($RequireSigning -or $env:SPY_KEYSTORE) {
        foreach ($key in $credentials) {
            if (![Environment]::GetEnvironmentVariable($key)) { throw "Missing signing variable: $key" }
        }
        if (![IO.Path]::IsPathRooted($env:SPY_KEYSTORE) -or !(Test-Path -LiteralPath $env:SPY_KEYSTORE -PathType Leaf)) {
            throw 'SPY_KEYSTORE must be an absolute path to your keystore.'
        }
    }
    $options = @('--console=plain')
    if (!$Online -and (Test-Path -LiteralPath '.local\m2\com\android\tools\build\gradle')) {
        $options += @('--offline','-PspyOfflineRepo')
    }
    & .\gradlew.bat @options app:assemblePreview app:assembleDebug app:assembleDebugAndroidTest app:testDebugUnitTest app:lintDebug app:assembleRelease app:bundleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed. Use -Online for missing dependencies.' }
    & node --test 'studio/test/*.test.mjs' 'tools/package-project.test.mjs'
    if ($LASTEXITCODE -ne 0) { throw 'Studio tests failed' }
    $release = if ($env:SPY_KEYSTORE) { 'app-release.apk' } else { 'app-release-unsigned.apk' }
    $label = if ($env:SPY_KEYSTORE) { 'signed' } else { 'unsigned' }
    $dist = New-Item -ItemType Directory -Path 'dist' -Force
    Copy-Item -LiteralPath 'app/build/outputs/apk/preview/app-preview.apk' -Destination "$dist\SpyLua-preview.apk" -Force
    Copy-Item -LiteralPath "app/build/outputs/apk/release/$release" -Destination "$dist\SpyLua-release-$label.apk" -Force
    Copy-Item -LiteralPath 'app/build/outputs/bundle/release/app-release.aab' -Destination "$dist\SpyLua-release-$label.aab" -Force
    Compress-Archive -LiteralPath 'studio' -DestinationPath "$dist\SpyStudio.zip" -Force
    $files = @('SpyLua-preview.apk', "SpyLua-release-$label.apk", "SpyLua-release-$label.aab", 'SpyStudio.zip')
    $files | ForEach-Object {
        $hash = (Get-FileHash -LiteralPath "$dist\$_" -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $_"
    } | Set-Content -LiteralPath "$dist\SHA256SUMS.txt" -Encoding ascii
    & "$PSScriptRoot\verify.ps1" -RequireSigning:([bool]$env:SPY_KEYSTORE)
    if ($LASTEXITCODE -ne 0) { throw 'Release preflight failed.' }
    Write-Output "Output: $dist (release: $label). Preview uses the local Android test key."
} finally {
    Pop-Location
}
