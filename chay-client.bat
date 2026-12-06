@echo off
setlocal
chcp 65001 >nul
pushd "%~dp0"

if not exist elevator-client.jar (
    echo [INFO] Chua co elevator-client.jar, dang goi donggoi.bat ...
    call donggoi.bat
    if errorlevel 1 (
        echo [LOI] Khong the dong goi du an. Dung khoi chay Client.
        popd
        exit /b 1
    )
)

echo [INFO] Khoi chay PassengerClient (tham so: %*) ...
java -jar elevator-client.jar %*
set "EXIT_CODE=%ERRORLEVEL%"

popd
exit /b %EXIT_CODE%
