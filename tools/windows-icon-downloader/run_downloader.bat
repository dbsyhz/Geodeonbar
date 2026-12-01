@echo off
cd /d "%~dp0"

set PY_CMD=
py -3 -c "import sys" >nul 2>nul
if %errorlevel% equ 0 set PY_CMD=py -3
if not "%PY_CMD%"=="" goto FOUND_PY

python -c "import sys" >nul 2>nul
if %errorlevel% equ 0 set PY_CMD=python
if not "%PY_CMD%"=="" goto FOUND_PY

echo [ERROR] Python 3 not found.
echo Please install Python 3 from https://www.python.org/downloads/
echo Make sure to check 'Add python.exe to PATH' during installation.
goto END

:FOUND_PY
echo Using Python: %PY_CMD%
echo [1/2] Installing playwright and pillow...
%PY_CMD% -m pip install --upgrade playwright pillow
if %errorlevel% neq 0 goto PIP_ERR

echo [2/2] Starting NamuWiki icon downloader...
%PY_CMD% download_icons.py
goto END

:PIP_ERR
echo [ERROR] Failed to install playwright/pillow.
goto END

:END
echo.
pause
