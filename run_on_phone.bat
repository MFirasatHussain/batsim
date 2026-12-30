@echo off
rem Builds the app, puts it on whatever is connected (your Pixel by USB, or a running emulator), plays the test clip and prints the results.
rem   run_on_phone.bat          3-shot clip, about 8 seconds
rem   run_on_phone.bat full     the whole 36-shot reel (needs reel1080.mp4 in the folder above this one)
setlocal
cd /d "%~dp0"
if not defined ANDROID_HOME set "ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk"
if not defined JAVA_HOME if exist "%ProgramFiles%\Android\Android Studio\jbr" set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"
set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not exist "%ADB%" (echo Couldn't find the Android tools in %ANDROID_HOME%. Open Android Studio once so it can install them. & goto end)
"%ADB%" get-state >nul 2>&1
if errorlevel 1 (echo Nothing is connected. Plug in the phone with USB debugging on, or start an emulator in Android Studio. If both are connected, close one. & goto end)
call gradlew.bat :app:assembleFast
if errorlevel 1 goto end
set "PKG=com.mfirasat.netshot"
set "DIR=/sdcard/Android/data/%PKG%/files"
set "CLIP=testdata\reel1080_short.mp4"
set "NAME=reel1080_short.mp4"
set /a TRIES=30
if "%1"=="full" (set "CLIP=..\reel1080.mp4" & set "NAME=reel1080.mp4" & set /a TRIES=100)
if not exist "%CLIP%" (echo Couldn't find %CLIP%. & goto end)
"%ADB%" install -r app\build\outputs\apk\fast\app-fast.apk
if errorlevel 1 goto end
"%ADB%" shell am start -W -n %PKG%/nets.app.MainActivity >nul
timeout /t 3 /nobreak >nul
"%ADB%" push "%CLIP%" %DIR%/%NAME%
if errorlevel 1 goto end
"%ADB%" shell rm -f %DIR%/result.txt
"%ADB%" shell am force-stop %PKG%
"%ADB%" shell am start -W -n %PKG%/nets.app.MainActivity --es clip %NAME% >nul
echo Playing the clip...
:wait
timeout /t 3 /nobreak >nul
"%ADB%" shell cat %DIR%/result.txt 2>nul | findstr /b "shot," >nul && goto got
set /a TRIES-=1
if %TRIES% gtr 0 goto wait
echo It never finished. The app's own messages:
"%ADB%" logcat -d -s NetShot AndroidRuntime
goto end
:got
echo.
"%ADB%" shell cat %DIR%/result.txt
"%ADB%" pull %DIR%/result.txt result.txt >nul
echo.
echo Saved as result.txt
:end
pause
