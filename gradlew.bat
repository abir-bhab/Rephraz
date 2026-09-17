@if "%DEBUG%" == "" @echo off
set "GRADLE_USER_HOME=D:\gradle_cache"
if exist "D:\gradle_cache\gradle-8.7\bin\gradle.bat" (
    "D:\gradle_cache\gradle-8.7\bin\gradle.bat" %* --gradle-user-home "D:\gradle_cache"
) else if exist "D:\gradle_cache\gradle-8.7\gradle.bat" (
    "D:\gradle_cache\gradle-8.7\gradle.bat" %* --gradle-user-home "D:\gradle_cache"
) else (
    echo Gradle 8.7 binary not found in D:\gradle_cache\gradle-8.7
    exit /b 1
)
