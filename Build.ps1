$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    $fx = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
    $compiler = Join-Path $fx 'csc.exe'
    if (-not (Test-Path -LiteralPath $compiler)) { throw 'Requires .NET Framework 4.8 on Windows x64.' }
    $options = @('/nologo','/optimize+','/debug-','/codepage:65001',"/r:$fx\WPF\UIAutomationClient.dll",
                 "/r:$fx\WPF\UIAutomationTypes.dll","/r:$fx\WPF\WindowsBase.dll",
                 '/r:System.Web.Extensions.dll','/r:System.Drawing.dll','/r:System.Windows.Forms.dll')
    $sources = @('LiveCount.cs','Room.cs','CountParser.cs','Startup.cs')
    New-Item -ItemType Directory -Path bin -Force | Out-Null
    & $compiler @options /target:exe /out:bin\ParserTests.exe ParserTests.cs CountParser.cs Room.cs
    if ($LASTEXITCODE -ne 0) { throw 'Test build failed.' }
    & .\bin\ParserTests.exe
    if ($LASTEXITCODE -ne 0) { throw 'Tests failed.' }
    & $compiler @options /target:exe /main:IconBuilder /out:bin\IconBuilder.exe IconBuilder.cs @sources
    if ($LASTEXITCODE -ne 0) { throw 'Icon build failed.' }
    Push-Location -LiteralPath bin
    try {
        & .\IconBuilder.exe
        if ($LASTEXITCODE -ne 0) { throw 'Icon generation failed.' }
    } finally { Pop-Location }
    & $compiler @options /target:winexe /resource:LICENSE,LiveCount.LICENSE /win32manifest:LiveCount.manifest /win32icon:bin\LiveCount.ico /out:bin\LiveCount.exe @sources
    if ($LASTEXITCODE -ne 0) { throw 'Build failed.' }
    Copy-Item -LiteralPath LICENSE -Destination bin\LICENSE -Force
    Write-Output 'Built bin\LiveCount.exe'
} finally { Pop-Location }
