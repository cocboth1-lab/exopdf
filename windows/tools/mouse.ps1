# Real mouse input on the ExoPdf window (SendInput), then puts the cursor back where it was.
#   mouse.ps1 -At "x,y" [-Double]      click at window-relative pixels
#   mouse.ps1 -Drag "x1,y1,x2,y2"      press, move in steps, release
param([string]$Process = "ExoPdf", [string]$At, [string]$Drag, [switch]$Double)
Add-Type @"
using System; using System.Runtime.InteropServices;
public static class M {
  [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("user32.dll")] public static extern bool SetCursorPos(int x, int y);
  [DllImport("user32.dll")] public static extern bool GetCursorPos(out POINT p);
  [DllImport("user32.dll")] public static extern void mouse_event(uint f, int dx, int dy, uint d, IntPtr e);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern int GetSystemMetrics(int i);
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int L, T, R, B; }
  [StructLayout(LayoutKind.Sequential)] public struct POINT { public int X, Y; }
}
"@
$p = Get-Process -Name $Process | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$h = $p.MainWindowHandle
[M]::SetForegroundWindow($h) | Out-Null
$r = New-Object M+RECT; [M]::GetWindowRect($h, [ref]$r) | Out-Null
$old = New-Object M+POINT; [M]::GetCursorPos([ref]$old) | Out-Null
$sw = [M]::GetSystemMetrics(0); $sh = [M]::GetSystemMetrics(1)
function Go($x, $y) {
  $ax = [int](([double]$x + $r.L) * 65535 / ($sw - 1)); $ay = [int](([double]$y + $r.T) * 65535 / ($sh - 1))
  [M]::mouse_event(0x8001, $ax, $ay, 0, [IntPtr]::Zero); Start-Sleep -Milliseconds 30
}
if ($At) {
  $x, $y = $At.Split(',')
  Go $x $y
  [M]::mouse_event(2, 0, 0, 0, [IntPtr]::Zero); Start-Sleep -Milliseconds 40; [M]::mouse_event(4, 0, 0, 0, [IntPtr]::Zero)
  if ($Double) { Start-Sleep -Milliseconds 60; [M]::mouse_event(2, 0, 0, 0, [IntPtr]::Zero); Start-Sleep -Milliseconds 40; [M]::mouse_event(4, 0, 0, 0, [IntPtr]::Zero) }
  "clicked $At"
}
if ($Drag) {
  $a = $Drag.Split(',') | ForEach-Object { [double]$_ }
  Go $a[0] $a[1]
  [M]::mouse_event(2, 0, 0, 0, [IntPtr]::Zero); Start-Sleep -Milliseconds 60
  for ($i = 1; $i -le 15; $i++) { Go ($a[0] + ($a[2]-$a[0])*$i/15) ($a[1] + ($a[3]-$a[1])*$i/15) }
  Start-Sleep -Milliseconds 60
  [M]::mouse_event(4, 0, 0, 0, [IntPtr]::Zero)
  "dragged $Drag"
}
Start-Sleep -Milliseconds 50
[M]::SetCursorPos($old.X, $old.Y) | Out-Null
