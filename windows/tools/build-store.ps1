# Builds the Microsoft Store package (MSIX, unsigned: the Store signs it) into windows/dist/store.
#   powershell -ExecutionPolicy Bypass -File windows/tools/build-store.ps1
# Upload the .msixupload file in Partner Center > ExoPdf: PDF Editor > Packages.
# The version comes from Package.appxmanifest (Identity Version); keep it in step with ExoPdf.Win.csproj.
$ErrorActionPreference = 'Stop'
$win = Split-Path $PSScriptRoot -Parent
$proj = Join-Path $win 'ExoPdf.Win\ExoPdf.Win.csproj'
$out = Join-Path $win 'dist\store\'
if (Test-Path $out) { Remove-Item $out -Recurse -Force }

# A backslash right before the closing quote would swallow the next arguments, so end the folder with a forward slash.
$dir = $out.TrimEnd('\') + '/'
dotnet publish $proj -c Release -r win-x64 -p:Platform=x64 -p:StoreBuild=true "-p:AppxPackageDir=$dir" --nologo -v q
if ($LASTEXITCODE) { throw 'Store build failed' }

Get-ChildItem $out -Recurse -Include *.msixupload, *.msix | ForEach-Object { '{0}  {1:N1} MB' -f $_.FullName, ($_.Length / 1MB) }
