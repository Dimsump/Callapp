@echo off
echo Building CallAdminDesktop...

REM Change directory to the current script location
cd /d %~dp0

REM Install requirements
pip install -r requirements-pyside.txt
pip install pyinstaller qt-material requests

REM Aggressively kill any running instances
powershell -Command "Get-Process CallAdminDesktop* -ErrorAction SilentlyContinue | Stop-Process -Force"
taskkill /F /IM CallAdminDesktop* /T 2>nul

REM Clean previous builds
rmdir /s /q build 2>nul
rmdir /s /q dist 2>nul

REM Run PyInstaller
python -m PyInstaller --noconfirm --onedir --windowed ^
  --name "CallAdminDesktop" ^
  --paths .. ^
  --hidden-import "desktop_py.ui.pyside_main" ^
  --add-data "ui\icons;ui\icons" ^
  main.py

echo Build finished!
