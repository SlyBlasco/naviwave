@echo off
rem ============================================================
rem  NaviWave: arranca el backend (Spring Boot) y el radio (main.py),
rem  cada uno en su propia ventana. La pantalla (frontend) se abre aparte.
rem  Para detener todo: cierra las dos ventanas (o Ctrl+C en cada una).
rem ============================================================
setlocal
cd /d "%~dp0"
rem Los mensajes de main.py llevan emojis: sin UTF-8 Windows no los puede escribir
chcp 65001 >nul
set "PYTHONIOENCODING=utf-8"

rem Python: el del ambiente virtual si existe, si no el del sistema
if exist "%~dp0venv\Scripts\python.exe" (
    set "PY=%~dp0venv\Scripts\python.exe"
) else (
    set "PY=python"
)

echo [1/3] Preparando la base de datos...
rem Crea o actualiza las tablas ANTES de que arranque el backend (el backend no las crea).
"%PY%" -c "import db_manager; db_manager.GestorBaseDatos()"
if errorlevel 1 (
    echo No se pudo preparar la base de datos. Revisa que esten instaladas las dependencias:
    echo     "%PY%" -m pip install -r requirements.txt
    goto :fin
)

call :puerto_abierto
if not errorlevel 1 (
    echo [2/3] El backend ya estaba corriendo en el puerto 8080; no se abre otro.
) else (
    echo [2/3] Iniciando el backend...
    start "NaviWave - backend" /D "%~dp0backend" cmd /k gradlew.bat bootRun
    echo       Esperando a que responda en el puerto 8080 ^(la primera vez tarda mas^)...
    call :esperar_backend
    if errorlevel 1 (
        echo El backend no respondio en 3 minutos. Revisa su ventana.
        goto :fin
    )
)

echo [3/3] Iniciando el radio (main.py)...
start "NaviWave - radio" cmd /k ""%PY%" main.py"

echo.
echo Listo. Para ver los barcos abre la pantalla (frontend) desde IntelliJ o con:
echo     cd frontend ^&^& mvnw.cmd javafx:run
goto :fin

rem --- Devuelve 0 si algo escucha en 127.0.0.1:8080 ---
:puerto_abierto
powershell -NoProfile -Command "try { $c = New-Object Net.Sockets.TcpClient; $c.Connect('127.0.0.1', 8080); $c.Close(); exit 0 } catch { exit 1 }"
exit /b %errorlevel%

rem --- Espera hasta 3 minutos a que el backend abra el puerto ---
:esperar_backend
powershell -NoProfile -Command "$fin = (Get-Date).AddMinutes(3); while ((Get-Date) -lt $fin) { try { $c = New-Object Net.Sockets.TcpClient; $c.Connect('127.0.0.1', 8080); $c.Close(); exit 0 } catch { Start-Sleep -Seconds 2 } }; exit 1"
exit /b %errorlevel%

:fin
endlocal
pause
