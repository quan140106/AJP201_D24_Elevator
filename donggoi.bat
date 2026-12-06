@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul
pushd "%~dp0"

echo ============================================================
echo   DONG GOI DU AN AJP201_D24_ELEVATOR
echo ============================================================

if exist out (
    rmdir /s /q out
)
mkdir out

echo [1/3] Dang bien dich toan bo ma nguon trong src\ ...
set "SRC_LIST=out\sources.txt"
if exist "%SRC_LIST%" del /q "%SRC_LIST%"

for /r src %%f in (*.java) do (
    set "rel=%%f"
    set "rel=!rel:%CD%\=!"
    set "rel=!rel:\=/!"
    echo "!rel!" >> "%SRC_LIST%"
)

javac -encoding UTF-8 -d out @"%SRC_LIST%"
if errorlevel 1 (
    echo [LOI] Bien dich src\ that bai!
    del /q "%SRC_LIST%" 2>nul
    popd
    exit /b 1
)
del /q "%SRC_LIST%" 2>nul

set "JAR_CMD="
where jar >nul 2>&1
if not errorlevel 1 set "JAR_CMD=jar"
if not defined JAR_CMD if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jar.exe" set "JAR_CMD=%JAVA_HOME%\bin\jar.exe"
if not defined JAR_CMD (
    for /d %%d in ("C:\Program Files\Java\*") do (
        if exist "%%d\bin\jar.exe" set "JAR_CMD=%%d\bin\jar.exe"
    )
)
if not defined JAR_CMD set "JAR_CMD=jar"

echo [2/3] Dang dong goi elevator-server.jar ...
"%JAR_CMD%" cfe elevator-server.jar network.ElevatorServer -C out .
if errorlevel 1 (
    echo [LOI] Dong goi elevator-server.jar that bai!
    popd
    exit /b 1
)

echo [3/3] Dang dong goi elevator-client.jar ...
"%JAR_CMD%" cfe elevator-client.jar network.PassengerClient -C out .
if errorlevel 1 (
    echo [LOI] Dong goi elevator-client.jar that bai!
    popd
    exit /b 1
)

echo ============================================================
echo   DONG GOI THANH CONG:
echo   - elevator-server.jar (main: network.ElevatorServer)
echo   - elevator-client.jar (main: network.PassengerClient)
echo ============================================================

popd
exit /b 0
