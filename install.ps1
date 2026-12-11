# Installs InkLayer on a USB-connected phone and grants its one-time system permission.
# Phone: Settings > Developer options > USB debugging ON, then plug in and accept the prompt.

$ErrorActionPreference = "Stop"
$adb = "D:\Android\sdk\platform-tools\adb.exe"
$apk = Join-Path $PSScriptRoot "app\build\outputs\apk\release\app-release.apk"
$pkg = "com.inklayer.app"

if (-not (Test-Path $apk)) { throw "APK not found at $apk - build it first (see SETUP.md)." }

& $adb wait-for-device
Write-Host "Installing $apk ..."
& $adb install -r $apk

Write-Host "Granting WRITE_SECURE_SETTINGS (grayscale, 60 Hz, no animations, auto re-enable) ..."
& $adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS

Write-Host "Allowing wallpaper read (so home-screen labels have a background) ..."
& $adb shell appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow

Write-Host "Exempting from battery optimisation so Samsung doesn't kill it ..."
& $adb shell dumpsys deviceidle whitelist +$pkg | Out-Null
& $adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow

Write-Host "Allowing screen time (usage stats) ..."
& $adb shell appops set $pkg GET_USAGE_STATS allow

Write-Host "Turning on the notification filter ..."
& $adb shell cmd notification allow_listener "$pkg/$pkg.NotifyService"

Write-Host "Making InkLayer the home screen ..."
& $adb shell cmd package set-home-activity "$pkg/.HomeActivity"

Write-Host "Opening InkLayer (it switches its own accessibility service on) ..."
& $adb shell am start -n "$pkg/.MainActivity" | Out-Null

Write-Host ""
Write-Host "Done. If the status at the top of the app still says the service is OFF:"
Write-Host "Settings > Accessibility > Installed apps > InkLayer e-ink display > On"
