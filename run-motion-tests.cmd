@echo off
setlocal
if not defined JAVA_HOME set "JAVA_HOME=%ProgramFiles%\Unity\Hub\Editor\6000.5.3f1\Editor\Data\PlaybackEngines\AndroidPlayer\OpenJDK"
if not defined ANDROID_HOME if defined ANDROID_SDK_ROOT set "ANDROID_HOME=%ANDROID_SDK_ROOT%"
if not defined ANDROID_HOME set "ANDROID_HOME=%~dp0..\app-nest-integration\.tmp\android-sdk"
call "%~dp0gradlew.bat" --project-dir "%~dp0." --offline --no-daemon --console=plain :app:testDebugUnitTest --rerun --tests com.safeloop.app.MotionScenarioTest
exit /b %errorlevel%
