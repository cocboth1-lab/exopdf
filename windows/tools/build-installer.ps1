# Builds the release: the app folder, the portable zip and the setup exe, all in windows/dist.
#   powershell -ExecutionPolicy Bypass -File windows/tools/build-installer.ps1
# The version comes from ExoPdf.Win.csproj (InformationalVersion); the installer is stamped to match.
$ErrorActionPreference = 'Stop'
$win = Split-Path $PSScriptRoot -Parent
$appProj = Join-Path $win 'ExoPdf.Win\ExoPdf.Win.csproj'
$setupProj = Join-Path $win 'Installer\ExoPdf.Setup.csproj'
$version = ([xml](Get-Content $appProj)).Project.PropertyGroup.InformationalVersion | Where-Object { $_ } | Select-Object -First 1
$numeric = ($version -replace '[^0-9.]', '')
$dist = Join-Path $win 'dist'
$app = Join-Path $dist "ExoPdf-$version"
$work = Join-Path $win 'Installer\obj\pack'

Write-Host "ExoPdf $version"
if (Test-Path $app) { Remove-Item $app -Recurse -Force }
if (Test-Path $work) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force $work | Out-Null

Write-Host '1/4 Publishing the app'
dotnet publish $appProj -c Release -r win-x64 --self-contained true -o $app --nologo -v q
if ($LASTEXITCODE) { throw 'publish failed' }
Get-ChildItem $app -Recurse -Filter *.pdb | Remove-Item -Force

Write-Host '2/4 Building the uninstaller'
$stamp = "-p:Version=$numeric", "-p:InformationalVersion=$version"
dotnet build $setupProj -c Release --no-incremental -o (Join-Path $work 'uninstall') --nologo -v q @stamp
if ($LASTEXITCODE) { throw 'uninstaller build failed' }
Copy-Item (Join-Path $work 'uninstall\ExoPdf.Setup.exe') (Join-Path $app 'Uninstall ExoPdf.exe')

Write-Host '3/4 Packing the app'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$payload = Join-Path $work 'payload.zip'
[IO.Compression.ZipFile]::CreateFromDirectory($app, $payload, [IO.Compression.CompressionLevel]::Optimal, $false)
$portable = Join-Path $dist "ExoPdf-Windows-v$version-portable.zip"
if (Test-Path $portable) { Remove-Item $portable -Force }
Copy-Item $payload $portable

Write-Host '4/4 Building the setup'
dotnet build $setupProj -c Release --no-incremental -o (Join-Path $work 'setup') --nologo -v q "-p:Payload=$payload" @stamp
if ($LASTEXITCODE) { throw 'setup build failed' }
$setup = Join-Path $dist "ExoPdf-Setup-v$version.exe"
Copy-Item (Join-Path $work 'setup\ExoPdf.Setup.exe') $setup -Force

'{0}  {1:N1} MB' -f $setup, ((Get-Item $setup).Length / 1MB)
'{0}  {1:N1} MB' -f $portable, ((Get-Item $portable).Length / 1MB)
