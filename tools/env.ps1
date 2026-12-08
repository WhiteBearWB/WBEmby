# Shared toolchain constants for WhiteBear Emby scripts.
$env:JAVA_HOME = 'C:\Program Files\Zulu\zulu-21'
$env:ANDROID_HOME = 'E:\AndroidToolchain\sdk'
$env:ANDROID_SDK_ROOT = 'E:\AndroidToolchain\sdk'
$env:GRADLE_USER_HOME = 'E:\AndroidToolchain\gradle-home'

$WbGradle = 'E:\AndroidToolchain\gradle-9.8.2\bin\gradle.bat'
$WbAdb = 'E:\REA\AfuseKtV\work\tools\platform-tools\adb.exe'
$WbProject = Split-Path -Parent $PSScriptRoot
$WbPackage = 'com.whitebear.emby'
$WbActivity = 'com.whitebear.emby/.MainActivity'
