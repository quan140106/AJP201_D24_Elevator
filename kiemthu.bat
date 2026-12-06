@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul
pushd "%~dp0"

if not exist docs mkdir docs
set "REPORT=docs\ket-qua-kiem-thu.txt"
set "STEP_LOG=out\_step.tmp"
set "FAILED=0"

echo ============================================================================ > "%REPORT%"
echo   KET QUA KIEM THU TU DONG - AJP201_D24_ELEVATOR >> "%REPORT%"
echo ============================================================================ >> "%REPORT%"

echo ============================================================================
echo   BAT DAU KIEM THU TU DONG - AJP201_D24_ELEVATOR
echo ============================================================================

if exist out (
    rmdir /s /q out
)
mkdir out

echo [BUILD] Dang bien dich toan bo src\ va test\ ...
echo [BUILD] Dang bien dich toan bo src\ va test\ ... >> "%REPORT%"

set "ALL_LIST=out\all_sources.txt"
if exist "%ALL_LIST%" del /q "%ALL_LIST%"

for /r src %%f in (*.java) do (
    set "rel=%%f"
    set "rel=!rel:%CD%\=!"
    set "rel=!rel:\=/!"
    echo "!rel!" >> "%ALL_LIST%"
)
for /r test %%f in (*.java) do (
    set "rel=%%f"
    set "rel=!rel:%CD%\=!"
    set "rel=!rel:\=/!"
    echo "!rel!" >> "%ALL_LIST%"
)

javac -encoding UTF-8 -d out @"%ALL_LIST%" > "%STEP_LOG%" 2>&1
set "RC=%ERRORLEVEL%"
type "%STEP_LOG%" >> "%REPORT%"
if not "%RC%"=="0" (
    type "%STEP_LOG%"
    echo [LOI] Bien dich src\ + test\ that bai!
    echo [LOI] Bien dich src\ + test\ that bai! >> "%REPORT%"
    echo HONG
    echo HONG >> "%REPORT%"
    del /q "%ALL_LIST%" "%STEP_LOG%" 2>nul
    popd
    exit /b 1
)
del /q "%ALL_LIST%" 2>nul
echo [BUILD] Bien dich thanh cong!
echo [BUILD] Bien dich thanh cong! >> "%REPORT%"

call :RUN_TEST Step1Test "Step1Test"
call :RUN_TEST Step2Test "Step2Test"
call :RUN_TEST Step4Test "Step4Test"

for %%i in (1 2 3) do (
    call :RUN_TEST Step5Test "Step5Test (lan %%i/3)"
)

for %%i in (1 2 3) do (
    call :RUN_TEST Step6Test "Step6Test (lan %%i/3)"
)

call :RUN_TEST BenchmarkExperiment "BenchmarkExperiment"

del /q "%STEP_LOG%" 2>nul

echo. >> "%REPORT%"
echo ============================================================================ >> "%REPORT%"
echo.
echo ============================================================================
if "%FAILED%"=="0" (
    echo TONG KET KIEM THU: DAT >> "%REPORT%"
    echo DAT >> "%REPORT%"
    echo TONG KET KIEM THU: DAT
    echo DAT
    echo Chi tiet da luu tai: %CD%\%REPORT%
    popd
    exit /b 0
) else (
    echo TONG KET KIEM THU: HONG ^(so luot loi: %FAILED%^) >> "%REPORT%"
    echo HONG >> "%REPORT%"
    echo TONG KET KIEM THU: HONG ^(so luot loi: %FAILED%^)
    echo HONG
    echo Chi tiet da luu tai: %CD%\%REPORT%
    popd
    exit /b 1
)

:RUN_TEST
set "TEST_CLASS=%~1"
set "TEST_LABEL=%~2"
echo.
echo [RUN] !TEST_LABEL! ...
echo. >> "%REPORT%"
echo ---------------------------------------------------------------------------- >> "%REPORT%"
echo [RUN] !TEST_LABEL! >> "%REPORT%"
echo ---------------------------------------------------------------------------- >> "%REPORT%"

java -cp out !TEST_CLASS! > "%STEP_LOG%" 2>&1
set "RC=%ERRORLEVEL%"
type "%STEP_LOG%" >> "%REPORT%"

set "STEP_FAIL=0"
if not "!RC!"=="0" set "STEP_FAIL=1"
findstr /C:"[FAIL]" /C:"CO TEST CASE FAIL" /C:"BENCHMARK FAIL" "%STEP_LOG%" >nul 2>&1
if "!ERRORLEVEL!"=="0" set "STEP_FAIL=1"

if "!STEP_FAIL!"=="0" (
    echo [PASS] !TEST_LABEL!
    echo [RESULT] PASS - !TEST_LABEL! >> "%REPORT%"
) else (
    echo [FAIL] !TEST_LABEL! ^(exit=!RC!^)
    echo [RESULT] FAIL - !TEST_LABEL! ^(exit=!RC!^) >> "%REPORT%"
    set /a FAILED+=1
)
exit /b 0
