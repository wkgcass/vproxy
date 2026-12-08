<#
.SYNOPSIS
    Windows build script for vproxy (replaces Makefile on Windows; MSVC-based).

.EXAMPLE
    .\make.ps1
    .\make.ps1 quic
    .\make.ps1 clean quiche-probe vfdwindows
    .\make.ps1 jar-with-lib
    .\make.ps1 -Help
#>
[CmdletBinding()]
param(
    [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
    [string[]]$Targets,

    [switch]$Help
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$script:Root = $PSScriptRoot
$script:CBaseDir = Join-Path $script:Root 'base\src\main\c'
$script:MsvcInitialized = $false
$script:QuicheRustVersion = '1.88.0'
$script:CompletedTargets = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

# ---------------------------------------------------------------------------
# Usage & command echo helpers
# ---------------------------------------------------------------------------

function Show-Usage {
    @'
Usage: .\make.ps1 [target ...]

Default target: jar

Targets:
  clean-jar                 Run gradlew clean
  clean-quiche              Clean build/quiche artifacts and base/src/main/c/vpquiche.dll
  clean                     Clean jars, Windows native outputs, quiche/fubuki build artifacts
  init                      Initialize/update git submodules recursively
  graal-bindings            Generate PNI and Graal PNI bindings
  generate-module-info      Generate module-info.class (runs graal-bindings if Graal mode)
  jar                       Build shadowJar and pack module-info.class into build/libs/vproxy.jar
  libpni                    Build base/src/main/c/pni.dll with MSVC
  vfdwindows                Build base/src/main/c/vfdwindows.dll with MSVC (depends on libpni)
  quiche                    Build quiche static library (quiche.lib) with Cargo + MSVC
  quiche-interop            Build quiche interoperability binaries (quiche-client/server/vproxy-h3-interop)
  vpquiche                  Build quiche, regenerate PNI bindings, and build base/src/main/c/vpquiche.dll
  quic                      Alias for vpquiche
  quiche-probe              Build and run vpquiche-probe.exe against vpquiche.dll
  fubuki                    Build base/src/main/c/vpfubuki.dll and submodules/fubuki (depends on libpni)
  native                    Build all Windows native libraries (libpni, vfdwindows, vpquiche, fubuki)
  jar-with-lib              Clean, build jar + native, and pack Windows DLLs into vproxy.jar
  jar-with-lib-skip-native  Build jar and pack existing Windows DLLs into vproxy.jar
  jar-no-dep                Build jar-with-lib and create build/libs/vproxy-no-dep.jar without bundled deps
  jlink                     Build jar-with-lib and create jlink runtime image in build/image
  image                     Build GraalVM native-image executable (vproxy.exe)
  all                       Run clean, image, and jlink
  generate-command-doc      Build jar and run GenerateCommandDoc

Environment variables:
  VPROXY_BUILD_GRAAL_NATIVE_IMAGE=true  Build Graal PNI/native variants
  QUICHE_TARGET=<rust-triple>           Override Rust target triple for quiche
  QUICHE_PROBE_CERT / QUICHE_PROBE_KEY  Fallback cert/key for quiche-probe if openssl is unavailable
'@ | Write-Host
}

function Format-CmdArg {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Value
    )

    if ($Value -match '[\s"]') {
        return '"' + ($Value -replace '"', '\"') + '"'
    }
    return $Value
}

function Write-CommandEcho {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Command
    )

    Write-Host $Command
}

function Invoke-External {
    param(
        [Parameter(Mandatory = $true)]
        [string]$FilePath,

        [string[]]$Arguments = @(),

        [string]$WorkingDirectory = $script:Root
    )

    $parts = @((Format-CmdArg $FilePath)) + @($Arguments | ForEach-Object { Format-CmdArg $_ })
    $cmdLine = $parts -join ' '
    $display = if ($WorkingDirectory -ine $script:Root) {
        "cd $(Format-CmdArg $WorkingDirectory) && $cmdLine"
    } else {
        $cmdLine
    }
    Write-CommandEcho $display

    Push-Location $WorkingDirectory
    try {
        & $FilePath @Arguments
        $exitCode = $LASTEXITCODE
        if ($exitCode -ne 0) {
            throw "Command failed with exit code ${exitCode}: $display"
        }
    } finally {
        Pop-Location
    }
}

function Invoke-Gradle {
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$Arguments
    )

    $gradlew = Join-Path $script:Root 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $gradlew)) {
        throw "gradlew.bat not found at $gradlew"
    }
    $allArgs = @('--no-daemon') + $Arguments
    Invoke-External -FilePath $gradlew -Arguments $allArgs -WorkingDirectory $script:Root
}

function Ensure-Directory {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path
    )

    if (-not (Test-Path -LiteralPath $Path -PathType Container)) {
        Write-CommandEcho "mkdir -p $(Format-CmdArg $Path)"
        New-Item -ItemType Directory -Force -Path $Path | Out-Null
    }
}

function Copy-FileLogged {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Source,

        [Parameter(Mandatory = $true)]
        [string]$Destination
    )

    Write-CommandEcho "cp $(Format-CmdArg $Source) $(Format-CmdArg $Destination)"
    Copy-Item -LiteralPath $Source -Destination $Destination -Force
}

function Remove-IfExists {
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$Paths
    )

    foreach ($p in $Paths) {
        Write-CommandEcho "rm -rf $(Format-CmdArg $p)"
        $items = @(Get-Item -Path $p -ErrorAction SilentlyContinue)
        foreach ($item in $items) {
            Remove-Item -LiteralPath $item.FullName -Recurse -Force
        }
    }
}

# ---------------------------------------------------------------------------
# Visual Studio / MSVC discovery & environment helpers
# ---------------------------------------------------------------------------

function Get-HostArch {
    $raw = $env:PROCESSOR_ARCHITECTURE
    if ($env:PROCESSOR_ARCHITEW6432) {
        $raw = $env:PROCESSOR_ARCHITEW6432
    }
    switch -Regex ($raw) {
        '^(AMD64|x86_64|x64)$' { return 'x86_64' }
        '^(ARM64|aarch64)$'    { return 'aarch64' }
        default                { return $raw.ToLowerInvariant() }
    }
}

function Get-VcvarsScriptName {
    if ((Get-HostArch) -eq 'aarch64') {
        return 'vcvarsarm64.bat'
    }
    return 'vcvars64.bat'
}

function Prepend-PathEntry {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Directory
    )

    if (-not (Test-Path -LiteralPath $Directory -PathType Container)) {
        return
    }
    $normalized = $Directory.TrimEnd('\')
    $parts = @($env:PATH -split ';' | Where-Object { $_ -and ($_.TrimEnd('\') -ine $normalized) })
    $env:PATH = (@($normalized) + $parts) -join ';'
}

function Find-VisualStudio {
    $vcvarsName = Get-VcvarsScriptName
    $candidatePaths = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)

    $vsRoots = @(
        (Join-Path $env:ProgramFiles 'Microsoft Visual Studio'),
        (Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio')
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Container) }

    foreach ($vsRoot in $vsRoots) {
        foreach ($verDir in (Get-ChildItem -LiteralPath $vsRoot -Directory -ErrorAction SilentlyContinue)) {
            foreach ($editionDir in (Get-ChildItem -LiteralPath $verDir.FullName -Directory -ErrorAction SilentlyContinue)) {
                [void]$candidatePaths.Add($editionDir.FullName)
            }
        }
    }

    $vswhere = if (${env:ProgramFiles(x86)}) {
        Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
    } else {
        $null
    }
    if ($vswhere -and (Test-Path -LiteralPath $vswhere -PathType Leaf)) {
        $found = & $vswhere -all -products * -property installationPath 2>$null
        if ($LASTEXITCODE -eq 0 -and $found) {
            foreach ($p in $found) {
                $trimmed = $p.Trim()
                if ($trimmed) {
                    [void]$candidatePaths.Add($trimmed)
                }
            }
        }
    }

    $usable = @()
    foreach ($installPath in $candidatePaths) {
        $vcvarsPath = Join-Path $installPath "VC\Auxiliary\Build\$vcvarsName"
        if (-not (Test-Path -LiteralPath $vcvarsPath -PathType Leaf)) {
            continue
        }
        $editionName = Split-Path -Path $installPath -Leaf
        $parentPath = Split-Path -Path $installPath -Parent
        $versionName = if ($parentPath) { Split-Path -Path $parentPath -Leaf } else { '' }
        $is2022 = ($versionName -eq '2022') -or ($installPath -match '(^|\\)2022(\\|$)')
        $sortName = if ($versionName) { "$versionName\$editionName" } else { $editionName }

        $usable += [pscustomobject]@{
            InstallPath = $installPath
            VcvarsPath  = $vcvarsPath
            VersionName = $versionName
            EditionName = $editionName
            SortName    = $sortName
            Is2022      = $is2022
        }
    }

    if ($usable.Count -eq 0) {
        throw "No usable Visual Studio installation with VC\Auxiliary\Build\$vcvarsName was found. Install Visual Studio (C++ build tools)."
    }

    $vs2022 = @($usable | Where-Object { $_.Is2022 } | Sort-Object -Property SortName, InstallPath)
    if ($vs2022.Count -gt 0) {
        return $vs2022[-1]
    }

    $sorted = @($usable | Sort-Object -Property SortName, InstallPath)
    return $sorted[-1]
}

function Initialize-MsvcEnv {
    if ($script:MsvcInitialized) {
        return
    }

    $alreadyLoaded = ($env:VCToolsInstallDir) -and (Get-Command cl.exe -ErrorAction SilentlyContinue)
    if ($alreadyLoaded) {
        Write-Host "Using existing MSVC environment: $($env:VCToolsInstallDir)"
    } else {
        $vs = Find-VisualStudio
        Write-Host "Using Visual Studio: $($vs.InstallPath) ($($vs.SortName))"
        Write-CommandEcho "call $(Format-CmdArg $vs.VcvarsPath)"

        $cmdLine = "`"$($vs.VcvarsPath)`" >nul && set"
        $envLines = & cmd.exe /d /c $cmdLine
        if ($LASTEXITCODE -ne 0) {
            throw "Failed to initialize MSVC environment via $($vs.VcvarsPath)"
        }

        foreach ($line in $envLines) {
            $eqIndex = $line.IndexOf('=')
            if ($eqIndex -le 0) {
                continue
            }
            $name = $line.Substring(0, $eqIndex)
            $value = $line.Substring($eqIndex + 1)
            [System.Environment]::SetEnvironmentVariable($name, $value, 'Process')
        }
    }

    $clCmd = Get-Command cl.exe -ErrorAction SilentlyContinue
    if (-not $clCmd) {
        throw 'cl.exe is not available after initializing MSVC environment.'
    }

    $clDir = Split-Path -Path $clCmd.Source -Parent
    Prepend-PathEntry -Directory $clDir

    if ($env:VCToolsInstallDir) {
        $arch = Get-HostArch
        if ($arch -eq 'x86_64') {
            $linker = Join-Path $env:VCToolsInstallDir 'bin\HostX64\x64\link.exe'
            if ((-not $env:CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER) -and (Test-Path -LiteralPath $linker -PathType Leaf)) {
                $env:CARGO_TARGET_X86_64_PC_WINDOWS_MSVC_LINKER = $linker
            }
        } elseif ($arch -eq 'aarch64') {
            $linker = Join-Path $env:VCToolsInstallDir 'bin\HostARM64\arm64\link.exe'
            if (-not (Test-Path -LiteralPath $linker -PathType Leaf)) {
                $linker = Join-Path $env:VCToolsInstallDir 'bin\HostX64\arm64\link.exe'
            }
            if ((-not $env:CARGO_TARGET_AARCH64_PC_WINDOWS_MSVC_LINKER) -and (Test-Path -LiteralPath $linker -PathType Leaf)) {
                $env:CARGO_TARGET_AARCH64_PC_WINDOWS_MSVC_LINKER = $linker
            }
        }
    }

    if ($env:LOCALAPPDATA) {
        Prepend-PathEntry -Directory (Join-Path $env:LOCALAPPDATA 'bin\NASM')
    }
    if ($env:VSINSTALLDIR) {
        Prepend-PathEntry -Directory (Join-Path $env:VSINSTALLDIR 'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin')
        $llvmSubdir = if ((Get-HostArch) -eq 'aarch64') { 'VC\Tools\Llvm\ARM64\bin' } else { 'VC\Tools\Llvm\x64\bin' }
        Prepend-PathEntry -Directory (Join-Path $env:VSINSTALLDIR $llvmSubdir)
    }

    # Keep cl.exe directory at the very front so MSVC link.exe always wins over Git/MSYS link.exe
    Prepend-PathEntry -Directory $clDir

    $script:MsvcInitialized = $true
}

# ---------------------------------------------------------------------------
# Build path, Cargo & ZIP helpers
# ---------------------------------------------------------------------------

function Is-GraalBuild {
    return ($env:VPROXY_BUILD_GRAAL_NATIVE_IMAGE -eq 'true')
}

function Get-GeneratedCDir {
    if (Is-GraalBuild) {
        return Join-Path $script:Root 'base\src\main\c-generated-graal'
    }
    return Join-Path $script:Root 'base\src\main\c-generated'
}

function Get-NativeBuildDir {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Subdir
    )

    $mode = if (Is-GraalBuild) { 'graal' } else { 'jvm' }
    $dir = Join-Path $script:Root "build\native\$mode\$Subdir"
    Ensure-Directory -Path $dir
    return $dir
}

function Get-QuicheTarget {
    if ($env:QUICHE_TARGET) {
        return $env:QUICHE_TARGET
    }
    Write-CommandEcho "rustc +$($script:QuicheRustVersion) -vV"
    $lines = & rustc "+$($script:QuicheRustVersion)" -vV
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to query Rust host target using rustc +$($script:QuicheRustVersion)"
    }
    foreach ($line in $lines) {
        if ($line -match '^host:\s*(\S+)') {
            return $Matches[1]
        }
    }
    throw "Unable to determine Rust host target from rustc +$($script:QuicheRustVersion) -vV"
}

function Ensure-ZipAssemblies {
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
}

function Open-ZipArchiveWithRetry {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ZipPath,

        [int]$MaxAttempts = 15,

        [int]$DelayMs = 300
    )

    Ensure-ZipAssemblies
    $fullZip = [System.IO.Path]::GetFullPath($ZipPath)
    for ($attempt = 1; $attempt -le $MaxAttempts; $attempt++) {
        try {
            return [System.IO.Compression.ZipFile]::Open($fullZip, [System.IO.Compression.ZipArchiveMode]::Update)
        } catch {
            $ex = $_.Exception
            $isIo = ($ex -is [System.IO.IOException]) -or ($null -ne $ex.InnerException -and $ex.InnerException -is [System.IO.IOException])
            if ((-not $isIo) -or ($attempt -ge $MaxAttempts)) {
                throw
            }
            Start-Sleep -Milliseconds $DelayMs
        }
    }
}

function Update-ZipEntries {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ZipPath,

        [Parameter(Mandatory = $true)]
        [hashtable]$EntryMap
    )

    $entryNames = @($EntryMap.Keys | Sort-Object | ForEach-Object { Format-CmdArg ($_.Replace('\', '/').TrimStart('/')) })
    Write-CommandEcho "zip $(Format-CmdArg $ZipPath) $($entryNames -join ' ')"

    $archive = Open-ZipArchiveWithRetry -ZipPath $ZipPath
    try {
        foreach ($entryName in $EntryMap.Keys) {
            $sourceFile = [System.IO.Path]::GetFullPath($EntryMap[$entryName])
            if (-not (Test-Path -LiteralPath $sourceFile -PathType Leaf)) {
                throw "Source file for zip entry '$entryName' not found: $sourceFile"
            }
            $normalizedEntry = $entryName.Replace('\', '/').TrimStart('/')
            $existing = $archive.GetEntry($normalizedEntry)
            if ($null -ne $existing) {
                $existing.Delete()
            }
            [void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $archive,
                $sourceFile,
                $normalizedEntry,
                [System.IO.Compression.CompressionLevel]::Optimal
            )
        }
    } finally {
        $archive.Dispose()
    }
}

function Remove-ZipEntriesByPatterns {
    param(
        [Parameter(Mandatory = $true)]
        [string]$ZipPath,

        [Parameter(Mandatory = $true)]
        [string[]]$Patterns
    )

    $patternList = @($Patterns | ForEach-Object { Format-CmdArg $_ })
    Write-CommandEcho "zip -d $(Format-CmdArg $ZipPath) $($patternList -join ' ')"

    $archive = Open-ZipArchiveWithRetry -ZipPath $ZipPath
    try {
        $toDelete = @()
        foreach ($entry in $archive.Entries) {
            $name = $entry.FullName
            foreach ($pattern in $Patterns) {
                if ($name -like $pattern) {
                    $toDelete += $entry
                    break
                }
            }
        }
        foreach ($entry in $toDelete) {
            $entry.Delete()
        }
    } finally {
        $archive.Dispose()
    }
}

function Invoke-QuicheCargo {
    param(
        [switch]$Interop
    )

    Initialize-MsvcEnv
    $target = Get-QuicheTarget
    $stageDir = Join-Path $script:Root "build\quiche\$target"
    $cargoTargetDir = Join-Path $stageDir 'target'
    $quicheDir = Join-Path $script:Root 'submodules\quiche'

    $oldCargoTargetDir = $env:CARGO_TARGET_DIR
    $oldBindgenArgs = $env:BINDGEN_EXTRA_CLANG_ARGS
    try {
        $env:CARGO_TARGET_DIR = $cargoTargetDir
        if ($target -like '*-pc-windows-msvc') {
            $targetArg = "-target $target"
            if (-not $env:BINDGEN_EXTRA_CLANG_ARGS) {
                $env:BINDGEN_EXTRA_CLANG_ARGS = $targetArg
            } elseif ($env:BINDGEN_EXTRA_CLANG_ARGS -notmatch [regex]::Escape($targetArg)) {
                $env:BINDGEN_EXTRA_CLANG_ARGS = "$($env:BINDGEN_EXTRA_CLANG_ARGS) $targetArg"
            }
        }

        if ($Interop) {
            Invoke-External -FilePath 'cargo' -Arguments @(
                "+$($script:QuicheRustVersion)", 'build', '--locked', '--release',
                '--target', $target, '-p', 'quiche_apps',
                '--no-default-features',
                '--bin', 'quiche-client',
                '--bin', 'quiche-server',
                '--bin', 'vproxy-h3-interop'
            ) -WorkingDirectory $quicheDir
            Write-Host "quiche interoperability applications: $(Join-Path $cargoTargetDir "$target\release")"
        } else {
            Invoke-External -FilePath 'cargo' -Arguments @(
                "+$($script:QuicheRustVersion)", 'build', '--locked', '--release',
                '--target', $target, '-p', 'quiche', '--features', 'ffi'
            ) -WorkingDirectory $quicheDir
            Write-Host "quiche static library: $(Join-Path $cargoTargetDir "$target\release")"
        }
    } finally {
        [System.Environment]::SetEnvironmentVariable('CARGO_TARGET_DIR', $oldCargoTargetDir, 'Process')
        [System.Environment]::SetEnvironmentVariable('BINDGEN_EXTRA_CLANG_ARGS', $oldBindgenArgs, 'Process')
    }
}

# ---------------------------------------------------------------------------
# Targets (one function per goal)
# ---------------------------------------------------------------------------

function Target-CleanJar {
    Invoke-Gradle -Arguments @('clean')
}

function Target-CleanQuiche {
    Remove-IfExists -Paths @(
        (Join-Path $script:Root 'build\quiche'),
        (Join-Path $script:CBaseDir 'vpquiche.dll')
    )
    foreach ($t in @('quiche', 'quiche-interop', 'vpquiche', 'quic', 'quiche-probe', 'native')) {
        [void]$script:CompletedTargets.Remove($t)
    }
}

function Target-Clean {
    Invoke-Target 'clean-jar' -Force
    Invoke-Target 'clean-quiche' -Force
    Remove-IfExists -Paths @(
        (Join-Path $script:CBaseDir '*.dll'),
        (Join-Path $script:CBaseDir '*.lib'),
        (Join-Path $script:CBaseDir '*.exp'),
        (Join-Path $script:CBaseDir '*.pdb'),
        (Join-Path $script:Root 'vproxy.exe'),
        (Join-Path $script:Root 'vproxy-*.exe'),
        (Join-Path $script:Root '*.build_artifacts.txt'),
        (Join-Path $script:Root 'module-info.class'),
        (Join-Path $script:Root 'io'),
        (Join-Path $script:Root '*.dll'),
        (Join-Path $script:Root 'build\native')
    )
    $fubukiDir = Join-Path $script:Root 'submodules\fubuki'
    if ((Test-Path -LiteralPath (Join-Path $fubukiDir 'Cargo.toml')) -and (Get-Command cargo -ErrorAction SilentlyContinue)) {
        Invoke-External -FilePath 'cargo' -Arguments @('clean') -WorkingDirectory $fubukiDir
    }
    $script:CompletedTargets.Clear()
}

function Target-Init {
    Invoke-External -FilePath 'git' -Arguments @('submodule', 'update', '--init', '--recursive')
}

function Target-GraalBindings {
    Invoke-Gradle -Arguments @(':pni-template:pniGenerate', ':pni-template:pniGenerateGraal')
}

function Target-GenerateModuleInfo {
    if (Is-GraalBuild) {
        Invoke-Target 'graal-bindings'
    }
    Invoke-Gradle -Arguments @('GenerateModuleInfo')
}

function Target-Jar {
    Invoke-Target 'generate-module-info'
    Invoke-Gradle -Arguments @('shadowJar')
    Update-ZipEntries -ZipPath (Join-Path $script:Root 'build\libs\vproxy.jar') -EntryMap @{
        'module-info.class' = (Join-Path $script:Root 'module-info.class')
    }
}

function Target-LibPni {
    Initialize-MsvcEnv
    $generatedDir = Get-GeneratedCDir
    $outDir = Get-NativeBuildDir -Subdir 'pni'
    $dllPath = Join-Path $script:CBaseDir 'pni.dll'
    Remove-IfExists -Paths @($dllPath)

    $clArgs = @(
        '/nologo', '/std:c11', '/O2',
        '/DWIN32', '/D_CRT_SECURE_NO_WARNINGS',
        '/LD', '/MD', '/WX',
        "/I$generatedDir",
        "/Fo$outDir\",
        "/Fd$outDir\pni.pdb"
    )
    if (Is-GraalBuild) {
        $clArgs += @('/DPNI_GRAAL=1', '/D__thread=__declspec(thread)')
    }
    $clArgs += @(
        (Join-Path $generatedDir 'pni.c'),
        "/Fe:$dllPath",
        '/link',
        "/IMPLIB:$outDir\pni.lib"
    )
    Invoke-External -FilePath 'cl.exe' -Arguments $clArgs -WorkingDirectory $script:CBaseDir
}

function Target-VfdWindows {
    Invoke-Target 'libpni'
    Initialize-MsvcEnv
    $generatedDir = Get-GeneratedCDir
    $pniOutDir = Get-NativeBuildDir -Subdir 'pni'
    $outDir = Get-NativeBuildDir -Subdir 'vfdwindows'
    $dllPath = Join-Path $script:CBaseDir 'vfdwindows.dll'
    Remove-IfExists -Paths @($dllPath)

    $clArgs = @(
        '/nologo', '/std:c11', '/O2',
        '/DWIN32', '/D_CRT_SECURE_NO_WARNINGS',
        '/LD', '/MD', '/WX',
        "/I$($script:CBaseDir)",
        "/I$generatedDir",
        "/Fo$outDir\",
        "/Fd$outDir\vfdwindows.pdb"
    )
    if (Is-GraalBuild) {
        $clArgs += @('/DPNI_GRAAL=1')
    }
    $clArgs += @(
        (Join-Path $script:CBaseDir 'io_vproxy_vfd_windows_GeneralWindows.c'),
        (Join-Path $script:CBaseDir 'io_vproxy_vfd_posix_GeneralPosix.c'),
        "/Fe:$dllPath",
        '/link',
        "/IMPLIB:$outDir\vfdwindows.lib",
        (Join-Path $pniOutDir 'pni.lib'),
        'ws2_32.lib',
        'advapi32.lib'
    )
    Invoke-External -FilePath 'cl.exe' -Arguments $clArgs -WorkingDirectory $script:CBaseDir
}

function Target-Quiche {
    Invoke-QuicheCargo
}

function Target-QuicheInterop {
    Invoke-QuicheCargo -Interop
}

function Target-VpQuiche {
    Invoke-Target 'quiche'
    Invoke-Target 'graal-bindings'
    Initialize-MsvcEnv

    $target = Get-QuicheTarget
    $libDir = Join-Path $script:Root "build\quiche\$target\target\$target\release"
    $includeDir = Join-Path $script:Root 'submodules\quiche\quiche\include'
    $shimDir = Join-Path $script:Root "build\quiche\$target\shim"
    Ensure-Directory -Path $shimDir

    $generatedDir = Get-GeneratedCDir
    $dllPath = Join-Path $script:CBaseDir 'vpquiche.dll'
    Remove-IfExists -Paths @($dllPath)

    $clArgs = @(
        '/nologo', '/std:c11', '/O2',
        '/DWIN32', '/D_CRT_SECURE_NO_WARNINGS',
        '/LD', '/MD', '/W4', '/wd4100', '/WX',
        "/I$includeDir",
        "/I$(Join-Path $script:CBaseDir 'quiche')",
        "/I$generatedDir",
        "/Fo$shimDir\",
        "/Fd$shimDir\vpquiche.pdb",
        'quiche\vpquiche.c',
        'quiche\vpquiche_pni.c',
        (Join-Path $libDir 'quiche.lib'),
        "/Fe:$dllPath",
        '/link',
        "/IMPLIB:$shimDir\vpquiche.lib",
        'ws2_32.lib', 'userenv.lib', 'ntdll.lib', 'bcrypt.lib', 'advapi32.lib', 'crypt32.lib'
    )
    Invoke-External -FilePath 'cl.exe' -Arguments $clArgs -WorkingDirectory $script:CBaseDir
}

function Target-Quic {
    Invoke-Target 'vpquiche'
}

function Target-QuicheProbe {
    Invoke-Target 'vpquiche'
    Initialize-MsvcEnv

    $target = Get-QuicheTarget
    $probeDir = Join-Path $script:Root "build\quiche\$target\probe"
    $shimDir = Join-Path $script:Root "build\quiche\$target\shim"
    $includeDir = Join-Path $script:Root 'submodules\quiche\quiche\include'
    Ensure-Directory -Path $probeDir

    $cert = Join-Path $probeDir 'cert.pem'
    $keyFile = Join-Path $probeDir 'key.pem'
    $opensslCmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($opensslCmd) {
        $hasCert = (Test-Path -LiteralPath $cert) -and ((Get-Item -LiteralPath $cert).Length -gt 0)
        $hasKey = (Test-Path -LiteralPath $keyFile) -and ((Get-Item -LiteralPath $keyFile).Length -gt 0)
        if (-not ($hasCert -and $hasKey)) {
            Invoke-External -FilePath $opensslCmd.Source -Arguments @(
                'req', '-x509', '-newkey', 'rsa:2048', '-sha256', '-nodes', '-days', '1',
                '-subj', '/CN=localhost',
                '-addext', 'subjectAltName=DNS:localhost',
                '-keyout', $keyFile, '-out', $cert
            )
        }
    } elseif ($env:QUICHE_PROBE_CERT -and $env:QUICHE_PROBE_KEY) {
        $cert = $env:QUICHE_PROBE_CERT
        $keyFile = $env:QUICHE_PROBE_KEY
    } else {
        throw 'openssl or QUICHE_PROBE_CERT/QUICHE_PROBE_KEY is required for the handshake probe'
    }

    $probeExe = Join-Path $probeDir 'vpquiche-probe.exe'
    $clArgs = @(
        '/nologo', '/std:c11', '/O2',
        '/DWIN32', '/D_CRT_SECURE_NO_WARNINGS',
        '/MD', '/W4', '/wd4100', '/WX',
        "/I$includeDir",
        "/I$(Join-Path $script:CBaseDir 'quiche')",
        (Join-Path $script:Root 'test\src\test\c\quiche\vpquiche-probe.c'),
        'vpquiche.lib',
        "/Fe:$probeExe",
        "/Fo$probeDir\",
        "/Fd$probeDir\vpquiche-probe.pdb",
        '/link',
        "/LIBPATH:$shimDir"
    )
    Invoke-External -FilePath 'cl.exe' -Arguments $clArgs -WorkingDirectory $script:CBaseDir

    $oldPath = $env:PATH
    try {
        $env:PATH = "$($script:CBaseDir);$oldPath"
        Invoke-External -FilePath $probeExe -Arguments @($cert, $keyFile) -WorkingDirectory $script:CBaseDir
    } finally {
        $env:PATH = $oldPath
    }
}

function Target-Fubuki {
    Invoke-Target 'libpni'
    Initialize-MsvcEnv

    $generatedDir = Get-GeneratedCDir
    $pniOutDir = Get-NativeBuildDir -Subdir 'pni'
    $outDir = Get-NativeBuildDir -Subdir 'vpfubuki'
    $dllPath = Join-Path $script:CBaseDir 'vpfubuki.dll'
    Remove-IfExists -Paths @($dllPath)

    $clArgs = @(
        '/nologo', '/std:c11', '/O2',
        '/DWIN32', '/D_CRT_SECURE_NO_WARNINGS',
        '/LD', '/MD', '/WX',
        "/I$generatedDir",
        "/Fo$outDir\",
        "/Fd$outDir\vpfubuki.pdb"
    )
    if (Is-GraalBuild) {
        $clArgs += @('/DPNI_GRAAL=1')
    }
    $clArgs += @(
        (Join-Path $generatedDir 'io_vproxy_fubuki_FubukiUpcall.c'),
        "/Fe:$dllPath",
        '/link',
        "/IMPLIB:$outDir\vpfubuki.lib",
        (Join-Path $pniOutDir 'pni.lib')
    )
    Invoke-External -FilePath 'cl.exe' -Arguments $clArgs -WorkingDirectory $script:CBaseDir

    $fubukiDir = Join-Path $script:Root 'submodules\fubuki'
    Invoke-External -FilePath 'cargo' -Arguments @('+nightly', 'build', '--release', '--features', 'ffi-export') -WorkingDirectory $fubukiDir
}

function Target-Native {
    Invoke-Target 'libpni'
    Invoke-Target 'vfdwindows'
    Invoke-Target 'vpquiche'
    Invoke-Target 'fubuki'
}

function Target-AddWindowsDllToZip {
    $arch = Get-HostArch
    $jarPath = Join-Path $script:Root 'build\libs\vproxy.jar'
    Update-ZipEntries -ZipPath $jarPath -EntryMap @{
        "io/vproxy/pni-$arch.dll"        = (Join-Path $script:CBaseDir 'pni.dll')
        "io/vproxy/vfdwindows-$arch.dll" = (Join-Path $script:CBaseDir 'vfdwindows.dll')
        "io/vproxy/vpquiche-$arch.dll"   = (Join-Path $script:CBaseDir 'vpquiche.dll')
    }
}

function Target-JarWithLib {
    Invoke-Target 'clean' -Force
    Invoke-Target 'jar'
    Invoke-Target 'native'
    Invoke-Target '_add-windows-dll-to-zip' -Force
}

function Target-JarWithLibSkipNative {
    Invoke-Target 'jar'
    Invoke-Target '_add-windows-dll-to-zip' -Force
}

function Target-JarNoDep {
    Invoke-Target 'jar-with-lib'
    $srcJar = Join-Path $script:Root 'build\libs\vproxy.jar'
    $dstJar = Join-Path $script:Root 'build\libs\vproxy-no-dep.jar'
    Copy-FileLogged -Source $srcJar -Destination $dstJar
    Remove-ZipEntriesByPatterns -ZipPath $dstJar -Patterns @(
        'org/*',
        'kotlin*',
        'DebugProbesKt.bin',
        '_COROUTINE/*',
        'META-INF/kotlin*',
        'META-INF/com.android.tools/*',
        'META-INF/proguard/*',
        'META-INF/versions/*',
        'META-INF/vjson.kotlin_module',
        'io/vproxy/pni/*',
        'vjson/*',
        'vpreprocessor/*'
    )
}

function Target-Jlink {
    Invoke-Target 'jar-with-lib'
    $imageDir = Join-Path $script:Root 'build\image'
    Remove-IfExists -Paths @($imageDir)
    Invoke-External -FilePath 'jlink' -Arguments @(
        '--add-modules', 'jdk.unsupported,jdk.crypto.cryptoki',
        '--output', $imageDir
    )
    Copy-FileLogged -Source (Join-Path $script:Root 'build\libs\vproxy.jar') -Destination (Join-Path $imageDir 'lib\vproxy.jar')
    Copy-FileLogged -Source (Join-Path $script:Root 'jlink-scripts\vproxy') -Destination (Join-Path $imageDir 'bin\vproxy')
    Copy-FileLogged -Source (Join-Path $script:Root 'jlink-scripts\vproxy.bat') -Destination (Join-Path $imageDir 'bin\vproxy.bat')
}

function Target-Image {
    Initialize-MsvcEnv
    $oldGraal = $env:VPROXY_BUILD_GRAAL_NATIVE_IMAGE
    try {
        Write-CommandEcho 'VPROXY_BUILD_GRAAL_NATIVE_IMAGE=true'
        $env:VPROXY_BUILD_GRAAL_NATIVE_IMAGE = 'true'
        Invoke-Target 'jar-with-lib' -Force
        Invoke-External -FilePath 'native-image' -Arguments @(
            '-H:+UnlockExperimentalVMOptions',
            '-H:+ForeignAPISupport',
            '-jar', (Join-Path $script:Root 'build\libs\vproxy.jar'),
            '-J--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED',
            '--enable-native-access=ALL-UNNAMED',
            '--features=io.vproxy.base.NativeAccessGraalFeature,io.vproxy.all.GraalFeature',
            '--enable-all-security-services',
            '--no-fallback',
            'vproxy'
        )
    } finally {
        [System.Environment]::SetEnvironmentVariable('VPROXY_BUILD_GRAAL_NATIVE_IMAGE', $oldGraal, 'Process')
    }
}

function Target-All {
    Invoke-Target 'clean' -Force
    Invoke-Target 'image' -Force
    Invoke-Target 'jlink' -Force
}

function Target-GenerateCommandDoc {
    Invoke-Target 'jar'
    Invoke-External -FilePath 'java' -Arguments @(
        '-Deploy=GenerateCommandDoc',
        '-jar', (Join-Path $script:Root 'build\libs\vproxy.jar')
    )
}

# ---------------------------------------------------------------------------
# Target dispatch & entry point
# ---------------------------------------------------------------------------

$script:TargetMap = @{
    'clean-jar'                = 'Target-CleanJar'
    'clean-quiche'             = 'Target-CleanQuiche'
    'clean'                    = 'Target-Clean'
    'init'                     = 'Target-Init'
    'graal-bindings'           = 'Target-GraalBindings'
    'generate-module-info'     = 'Target-GenerateModuleInfo'
    'jar'                      = 'Target-Jar'
    'libpni'                   = 'Target-LibPni'
    'vfdwindows'               = 'Target-VfdWindows'
    'quiche'                   = 'Target-Quiche'
    'quiche-interop'           = 'Target-QuicheInterop'
    'vpquiche'                 = 'Target-VpQuiche'
    'quic'                     = 'Target-Quic'
    'quiche-probe'             = 'Target-QuicheProbe'
    'fubuki'                   = 'Target-Fubuki'
    'native'                   = 'Target-Native'
    '_add-windows-dll-to-zip'  = 'Target-AddWindowsDllToZip'
    'jar-with-lib'             = 'Target-JarWithLib'
    'jar-with-lib-skip-native' = 'Target-JarWithLibSkipNative'
    'jar-no-dep'               = 'Target-JarNoDep'
    'jlink'                    = 'Target-Jlink'
    'image'                    = 'Target-Image'
    'all'                      = 'Target-All'
    'generate-command-doc'     = 'Target-GenerateCommandDoc'
}

function Invoke-Target {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Name,

        [switch]$Force
    )

    $key = $Name.ToLowerInvariant()
    if ((-not $Force) -and $script:CompletedTargets.Contains($key)) {
        return
    }

    if (-not $script:TargetMap.ContainsKey($key)) {
        throw "Unknown target '$Name'. Run '.\make.ps1 -Help' to see available targets."
    }

    $handler = $script:TargetMap[$key]
    & $handler

    if ($key -notin @('clean', 'clean-quiche')) {
        [void]$script:CompletedTargets.Add($key)
    }
}

if ($Help) {
    Show-Usage
    exit 0
}

if (-not $Targets -or $Targets.Count -eq 0) {
    $Targets = @('jar')
}

Push-Location $script:Root
try {
    foreach ($t in $Targets) {
        Invoke-Target -Name $t
    }
} finally {
    Pop-Location
}
