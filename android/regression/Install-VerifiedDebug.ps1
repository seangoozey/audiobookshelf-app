[CmdletBinding()]
param([switch]$Install, [string]$Serial)

$ErrorActionPreference = 'Stop'
if ($Install -and !$Serial) { throw 'Specify the target with -Serial.' }

function Invoke-CheckedCommand {
  param([string]$Program, [string[]]$Arguments)
  & $Program @Arguments
  if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

function Assert-CleanRevision {
  $current = Invoke-CheckedCommand git @('rev-parse','HEAD')
  $changes = Invoke-CheckedCommand git @('diff','--name-only','HEAD','--')
  $changes = @($changes) + @(Invoke-CheckedCommand git @('ls-files','--others','--exclude-standard'))
  if ($current -ne $revision -or $changes) { throw "Checkout changed or uncommitted files present. $changes" }
}

function Assert-HostedTests {
  $runs = Invoke-CheckedCommand gh @('run','list','-R','seangoozey/audiobookshelf-app',
    '--workflow','build-apk.yml','--commit',$revision,'--event','push','--limit','1',
    '--json','conclusion,status,url')
  $run = $runs | ConvertFrom-Json
  if ($run.status -ne 'completed' -or $run.conclusion -ne 'success') {
    throw "No successful Android run for $revision. $($run.url)"
  }
  Write-Host "Hosted tests passed $($run.url)"
}

$base = "$env:LOCALAPPDATA\ABS-baseline"
$oldPath = $env:Path
$oldJava = $env:JAVA_HOME
$oldAndroid = $env:ANDROID_HOME
Push-Location "$PSScriptRoot\..\.."
try {
  $revision = Invoke-CheckedCommand git @('rev-parse','HEAD')
  Assert-CleanRevision
  Assert-HostedTests
  $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
  $env:JAVA_HOME = "$base\jdk21"
  $env:Path = "$base\node_modules\node\bin;$base\node_modules\.bin;$env:JAVA_HOME\bin;$oldPath"
  $stamp = 'node_modules\.abs-installed'
  $lock = 'node_modules\.package-lock.json'
  $inputs = (Get-FileHash package.json,package-lock.json).Hash -join '-'
  if (!(Test-Path $stamp) -or !(Test-Path $lock) -or
      (Get-Content $stamp -Raw).Trim() -ne "$inputs-$((Get-FileHash $lock).Hash)") {
    Invoke-CheckedCommand npm.cmd @('ci','--prefer-offline','--no-audit','--no-fund')
    Set-Content $stamp "$inputs-$((Get-FileHash $lock).Hash)"
  }
  Invoke-CheckedCommand npm.cmd @('run','generate')
  Invoke-CheckedCommand .\node_modules\.bin\cap.cmd @('sync','android')
  Invoke-CheckedCommand .\android\gradlew.bat @('-p','android',
    "-Porg.gradle.java.installations.paths=$base\jdk17,$base\jdk21",'--max-workers=2',
    '-Dorg.gradle.jvmargs=-Xmx1536m -XX:ActiveProcessorCount=4 -Dfile.encoding=UTF-8',
    '-Pkotlin.compiler.execution.strategy=in-process',':app:testDebugUnitTest',':app:assembleDebug')
  Assert-CleanRevision
  $apk = 'android\app\build\outputs\apk\debug\app-debug.apk'
  $tools = "$env:ANDROID_HOME\build-tools\36.0.0"
  $info = Invoke-CheckedCommand "$tools\aapt.exe" @('dump','badging',$apk)
  if ($info[0] -notmatch "^package: name='com\.audiobookshelf\.app\.debug'") { throw 'Unexpected application ID' }
  $signer = Invoke-CheckedCommand "$tools\apksigner.bat" @('verify','--print-certs',$apk)
  if (!($signer -match '^Signer #1 certificate SHA-256 digest: bae4b914493ca3c32a9e42359a58dabb77878150eda7a4560cf71759434f23bb$')) {
    throw 'Unexpected debug signing certificate'
  }
  if (!$Install) { Write-Host "Verified $revision. Dry run completed."; return }
  Assert-HostedTests
  $adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
  $installed = Invoke-CheckedCommand $adb @('-s',$Serial,'shell','pm','path','com.audiobookshelf.app.debug')
  if (!($installed -match '^package:')) { throw 'Expected an existing debug installation' }
  Invoke-CheckedCommand $adb @('-s',$Serial,'install','-r',$apk)
} finally {
  Pop-Location
  $env:Path = $oldPath
  $env:JAVA_HOME = $oldJava
  $env:ANDROID_HOME = $oldAndroid
}
