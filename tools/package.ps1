[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Project,
    [switch]$Release,
    [switch]$RequireSigning,
    [switch]$Online,
    [switch]$CheckOnly
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false
$root = Split-Path -Parent $PSScriptRoot
$projectPath = (Resolve-Path -LiteralPath $Project).Path
$key = [guid]::NewGuid().ToString('N')
$snapshot = Join-Path $root "build\packaging\$key"
$oldJava = $env:JAVA_HOME
$oldSdk = $env:ANDROID_HOME
$mutex = $null
$locked = $false

function Test-ProjectSources {
    $images = @(Get-ChildItem -LiteralPath $snapshot -Filter '*.png' -Recurse -File)
    if ($images.Count) { Add-Type -AssemblyName System.Drawing }
    foreach ($png in $images) {
        $stream = $png.OpenRead()
        try {
            $image = [Drawing.Image]::FromStream($stream, $false, $true)
            $image.Dispose()
        } catch {
            throw "PNG decode failed: $($png.Name)"
        } finally {
            $stream.Dispose()
        }
    }
    $install = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
    $vs = if (Test-Path -LiteralPath $install) {
        & $install -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    }
    if (!$vs) {
        $vs = @($env:ProgramFiles, ${env:ProgramFiles(x86)}) | ForEach-Object {
            Get-ChildItem -Path "$_\Microsoft Visual Studio\*\*\VC\Auxiliary\Build\vcvars64.bat" -File -ErrorAction SilentlyContinue
        } | Sort-Object FullName -Descending | Select-Object -First 1 | ForEach-Object {
            $_.Directory.Parent.Parent.Parent.FullName
        }
    }
    $work = New-Item -ItemType Directory -Path "$snapshot\compiler"
    Push-Location -LiteralPath $work.FullName
    try {
        if ($vs) {
            $build = & "$PSScriptRoot\compile-luac.cmd" "$vs\VC\Auxiliary\Build\vcvars64.bat"
            if ($LASTEXITCODE -ne 0) { throw "Cannot compile the bundled Lua parser. $build" }
            $compiler = Join-Path $work.FullName 'luac.exe'
        } else {
            $compiler = Get-Command luac.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source
            if (!$compiler -or (& $compiler -v) -notmatch '^Lua 5\.4\.') {
                Write-Warning 'Lua syntax check skipped. Install MSVC Build Tools or put Lua 5.4 luac.exe on PATH.'
                return
            }
        }
        foreach ($lua in Get-ChildItem -LiteralPath "$snapshot\assets\project\scripts" -File) {
            # An ASCII filename works with luac even on Windows systems with a legacy code page.
            Copy-Item -LiteralPath $lua.FullName -Destination 'check.lua' -Force
            & $compiler -p check.lua
            if ($LASTEXITCODE -ne 0) { throw "Lua syntax error in $($lua.Name)." }
        }
        Write-Output 'Lua 5.4 syntax passed for entry point and modules.'
    } finally {
        Pop-Location
    }
}

function Test-ProjectArchive([string]$file, [string]$prefix) {
    $zip = [IO.Compression.ZipFile]::OpenRead($file)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $expected = @{}
        $source = Join-Path $snapshot 'assets\project'
        foreach ($item in Get-ChildItem -LiteralPath $source -File -Recurse) {
            $path = $item.FullName.Substring($source.Length + 1).Replace('\','/')
            $expected[$path] = (Get-FileHash -LiteralPath $item.FullName -Algorithm SHA256).Hash
        }
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName.StartsWith("$($prefix)assets/samples/")) { throw 'Unexpected IDE samples in app.' }
            $folder = "$($prefix)assets/project/"
            if (!$entry.FullName.StartsWith($folder) -or !$entry.Name) { continue }
            $path = $entry.FullName.Substring($folder.Length)
            $stream = $entry.Open()
            try { $hash = [BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-', '') }
            finally { $stream.Dispose() }
            if ($expected[$path] -cne $hash) { throw "Unexpected or modified project asset: $path" }
            $expected.Remove($path)
        }
        if ($expected.Count) { throw "Missing project assets in $file" }
    } finally {
        $zip.Dispose()
        $sha.Dispose()
    }
}

Push-Location -LiteralPath $root
try {
    $id = & node "$PSScriptRoot\package-project.mjs" $projectPath $key
    if ($LASTEXITCODE -ne 0 -or $id -cnotmatch '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$') {
        throw 'Invalid standalone project.'
    }
    $config = Get-Content -LiteralPath "$snapshot\config.json" -Raw -Encoding UTF8 | ConvertFrom-Json
    Test-ProjectSources
    Write-Output "Project validated: $id ($($config.versionName), code $($config.versionCode))"
    if ($CheckOnly) { return }
    if ($RequireSigning) { $Release = $true }
    $signed = $Release -and [bool]$env:SPY_KEYSTORE
    if ($signed -or $RequireSigning) {
        foreach ($var in @('SPY_KEYSTORE','SPY_STORE_PASSWORD','SPY_KEY_ALIAS','SPY_KEY_PASSWORD')) {
            if (![Environment]::GetEnvironmentVariable($var)) { throw "Missing signing variable: $var" }
        }
        if (![IO.Path]::IsPathRooted($env:SPY_KEYSTORE) -or !(Test-Path -LiteralPath $env:SPY_KEYSTORE -PathType Leaf)) {
            throw 'SPY_KEYSTORE must be an absolute path to a keystore.'
        }
    }
    if (!$env:JAVA_HOME) {
        $env:JAVA_HOME = @("$env:ProgramFiles\Android\Android Studio\jbr", 'E:\application\Andriod Studio\jbr') |
            Where-Object { Test-Path -LiteralPath "$_\bin\java.exe" } | Select-Object -First 1
    }
    if (!$env:ANDROID_HOME) {
        $env:ANDROID_HOME = @($env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", 'E:\application\AndriodSDK') |
            Where-Object { $_ -and (Test-Path -LiteralPath "$_\platforms\android-36\android.jar") } | Select-Object -First 1
    }
    $tools = Get-ChildItem -LiteralPath "$env:ANDROID_HOME\build-tools" -Directory |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and [version]$_.Name -ge [version]'35.0.0' } |
        Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (!$tools) { throw 'Android Build Tools 35.0.0 or newer required.' }
    $mutex = [Threading.Mutex]::new($false, "Local\SpyLua.Package.$id")
    try { $locked = $mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $locked = $true }
    if (!$locked) { throw "Another build of $id is active." }
    $options = @('--console=plain', "-PspyStandalone=$key")
    if (!$Online -and (Test-Path -LiteralPath '.local\m2\com\android\tools\build\gradle')) {
        $options += @('--offline', '-PspyOfflineRepo')
    }
    $out = Join-Path $root "build\standalone\$id\outputs"
    if ($Release) {
        $options += @('app:assembleRelease', 'app:bundleRelease')
        $package = $id
        $label = if ($signed) { "$id.release-signed" } else { "$id.release-unsigned" }
        $apk = if ($signed) { "$out\apk\release\app-release.apk" } else { "$out\apk\release\app-release-unsigned.apk" }
    } else {
        $options += 'app:assemblePreview'
        $package = "$id.preview"
        $label = $package
        $apk = "$out\apk\preview\app-preview.apk"
    }
    & .\gradlew.bat @options
    if ($LASTEXITCODE -ne 0) { throw 'Standalone build failed.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    Test-ProjectArchive $apk ''
    & "$tools\zipalign.exe" -c -P 16 4 $apk
    if ($LASTEXITCODE -ne 0) { throw 'APK alignment verification failed.' }
    $badging = & "$tools\aapt2.exe" dump badging $apk
    $version = if ($Release) { $config.versionName } else { "$($config.versionName)-preview" }
    if ($LASTEXITCODE -ne 0 -or !$badging[0].StartsWith("package: name='$package' versionCode='$($config.versionCode)' versionName='$version'") -or
        ($badging -match '^application-debuggable')) { throw 'APK package or version mismatch.' }
    $internet = [bool]($badging -match "^uses-permission.*name='android\.permission\.INTERNET'")
    if ($internet -ne $config.network) { throw 'APK network permission mismatch.' }
    if (!$Release -or $signed) {
        $signature = & "$tools\apksigner.bat" verify --print-certs $apk
        if ($LASTEXITCODE -ne 0 -or ($Release -and ($signature -match 'CN=Android Debug|Signer #2 certificate'))) {
            throw 'APK signature verification failed.'
        }
    }
    $artifacts = [ordered]@{ "$label.apk" = $apk }
    if ($Release) {
        $aab = Join-Path $out 'bundle\release\app-release.aab'
        Test-ProjectArchive $aab 'base/'
        if ($signed) {
            $result = & "$env:JAVA_HOME\bin\jarsigner.exe" -J-Duser.language=en -verify $aab
            if ($LASTEXITCODE -ne 0 -or !($result -match 'jar verified\.')) { throw 'AAB signature verification failed.' }
        }
        $artifacts["$label.aab"] = $aab
    }
    $dist = New-Item -Path 'dist\standalone' -ItemType Directory -Force
    $hashes = foreach ($name in $artifacts.Keys) {
        $hash = (Get-FileHash -LiteralPath $artifacts[$name] -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $name"
    }
    $hashes | Set-Content -LiteralPath "$snapshot\$label.sha256" -Encoding ascii
    foreach ($name in $artifacts.Keys) {
        Copy-Item -LiteralPath $artifacts[$name] -Destination "$snapshot\$name"
    }
    foreach ($name in @($artifacts.Keys) + "$label.sha256") {
        $target = Join-Path $dist.FullName $name
        Move-Item -LiteralPath "$snapshot\$name" -Destination $target -Force
        Write-Output $target
    }
} finally {
    if ($locked) { $mutex.ReleaseMutex() }
    if ($mutex) { $mutex.Dispose() }
    $env:JAVA_HOME = $oldJava
    $env:ANDROID_HOME = $oldSdk
    Pop-Location
    if (Test-Path -LiteralPath $snapshot) {
        $resolved = (Resolve-Path -LiteralPath $snapshot).Path
        if ($resolved -ne (Join-Path $root "build\packaging\$key") -or
            ((Get-Item -LiteralPath $snapshot).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
            (Get-ChildItem -LiteralPath $snapshot -Recurse -Force -Attributes ReparsePoint)) {
            throw 'Unexpected staging directory.'
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
