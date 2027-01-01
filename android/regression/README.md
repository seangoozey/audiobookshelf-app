# Android regression checks on the fork

Each Android push runs the local JVM suite and then uses a fresh API 30 emulator.
The Build APK workflow uploads test reports and only publishes an APK after both
stages pass. No Audiobookshelf accounts, credentials or downloads are required.

* Run `./android/gradlew -p android :app:testDebugUnitTest` in a prepared checkout.
* PlaybackSimulationTest models a network and a local queue in memory. It uses
  production session state, progress snapshots and acknowledgement matching.
  Its 100 seeds are fixed. To debug a failure, break on the reported seed and step.
  It does not exercise HTTP, Paper storage or actual Android network transitions.
* AutoSessionTest binds the Android service, calls the Auto browser root and
  delivers player listener callbacks. Only run it on an empty disposable emulator.
  Gradle connected tests can target every connected device. Use hosted CI.
  Head unit layout, actual sound, and vehicle disconnects still need occasional
  checks in a parked car.

## Local Pixel updates

On the development workstation, run `./android/regression/Install-VerifiedDebug.ps1`
from PowerShell for a dry run. It requires gh, the local ABS-baseline Node and
JDK setup, Android SDK build tools 36.0.0 and the original debug signing key.
It refreshes node_modules when the dependency manifests or installed lock change
and rebuilds web and Android assets. Delete node_modules/.abs-installed to force
a clean dependency install. It checks the
latest Android push run for the exact commit, the clean tree, local tests,
application ID and signing certificate. Add `-Install -Serial DEVICE_SERIAL`
only for an authorized update. A direct adb command bypasses this safeguard.

## Upstream contributions

Keep the integrated branch on the fork. For each upstream fix, start from
the latest origin/master, port just its production changes and focused tests,
then review the three-dot diff against origin/master. Keep fork workflows,
simulation infrastructure and the workstation installer off those branches.
Run the focused tests again on the actual PR branch before submission.
