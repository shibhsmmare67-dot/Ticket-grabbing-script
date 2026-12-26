@echo off
cd /d "%~dp0"
where py >nul 2>nul
if %errorlevel%==0 (
  py -3 -m ticket_helper
) else (
  python -m ticket_helper
)
if errorlevel 1 pause
