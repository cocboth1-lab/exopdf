# Drives the running ExoPdf window through UI Automation, for testing.
#   ui.ps1 -Invoke "Open PDF"        clicks the first element with that name
#   ui.ps1 -Type "halden" -Into "Search files and the text inside them"
#   ui.ps1 -Keys "{ENTER}"           sends keys to the focused element
#   ui.ps1 -List                     lists named elements
param([string]$Process = "ExoPdf", [double]$Scroll = -1,[string]$Invoke, [string]$Type, [string]$Into, [string]$Keys, [switch]$List, [int]$Index = 0)
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Windows.Forms
$p = Get-Process -Name $Process -ErrorAction Stop | Where-Object { $_.MainWindowHandle -ne 0 } | Select-Object -First 1
$root = [System.Windows.Automation.AutomationElement]::FromHandle($p.MainWindowHandle)
$all = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants, [System.Windows.Automation.Condition]::TrueCondition)

function Find($name) {
  $hits = @($all | Where-Object { $_.Current.Name -eq $name })
  if ($hits.Count -le $Index) { throw "Not found: $name" }
  return $hits[$Index]
}

if ($List) {
  $all | ForEach-Object { if ($_.Current.Name) { "{0} | {1}" -f $_.Current.ControlType.ProgrammaticName, $_.Current.Name } }
}
if ($Invoke) {
  $e = Find $Invoke
  $walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
  $probe = $e
  while ($probe -ne $null -and -not ($probe.GetSupportedPatterns() | Where-Object { $_.ProgrammaticName -match "InvokePattern|SelectionItemPattern|TogglePattern" })) { $probe = $walker.GetParent($probe) }
  if ($probe -ne $null) { $e = $probe }
  $pat = $null
  if ($e.TryGetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern, [ref]$pat)) { $pat.Invoke() }
  elseif ($e.TryGetCurrentPattern([System.Windows.Automation.SelectionItemPattern]::Pattern, [ref]$pat)) { $pat.Select() }
  elseif ($e.TryGetCurrentPattern([System.Windows.Automation.TogglePattern]::Pattern, [ref]$pat)) { $pat.Toggle() }
  else { $e.SetFocus(); [System.Windows.Forms.SendKeys]::SendWait(" ") }
  "invoked $Invoke"
}
if ($Type) {
  $e = Find $Into
  $e.SetFocus()
  $box = $e.FindFirst([System.Windows.Automation.TreeScope]::Subtree, (New-Object System.Windows.Automation.PropertyCondition([System.Windows.Automation.AutomationElement]::IsValuePatternAvailableProperty, $true)))
  $pat = $box.GetCurrentPattern([System.Windows.Automation.ValuePattern]::Pattern)
  $pat.SetValue($Type)
  "typed"
}
if ($Keys) {
  [System.Windows.Forms.SendKeys]::SendWait($Keys)
  "sent $Keys"
}
if ($Scroll -ge 0) {
  $sc = @($all | Where-Object { $_.GetSupportedPatterns() | Where-Object { $_.ProgrammaticName -match "ScrollPattern" } }) | Sort-Object { -$_.Current.BoundingRectangle.Width } | Select-Object -First 1
  $pat = $sc.GetCurrentPattern([System.Windows.Automation.ScrollPattern]::Pattern)
  $pat.SetScrollPercent(-1, $Scroll)
  "scrolled to $Scroll%"
}
