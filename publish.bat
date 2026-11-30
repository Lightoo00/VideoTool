@echo off
setlocal
 title VideoTool - GitHub Publisher
cd /d "%~dp0"

set "REPO_URL=https://github.com/Lightoo00/VideoTool.git"

echo ======================================
echo       VideoTool GitHub Publisher
echo ======================================
echo.

where git >nul 2>&1
if errorlevel 1 (
    echo ERROR: Git is not installed or not in PATH.
    echo Install Git for Windows, then run this file again.
    pause
    exit /b 1
)

if not exist ".git" (
    git init
    if errorlevel 1 goto :fail
)

git branch -M main
if errorlevel 1 goto :fail

git remote get-url origin >nul 2>&1
if errorlevel 1 (
    git remote add origin "%REPO_URL%"
) else (
    git remote set-url origin "%REPO_URL%"
)
if errorlevel 1 goto :fail

git add -A
if errorlevel 1 goto :fail

git diff --cached --quiet
if errorlevel 1 (
    git commit -m "Update VideoTool"
    if errorlevel 1 goto :fail
) else (
    echo No new changes to commit.
)

git push -u origin main
if errorlevel 1 goto :fail

echo.
echo SUCCESS: Project pushed to GitHub.
echo GitHub Actions should now build and publish the APK.
echo Check the Actions and Releases tabs in your repository.
pause
exit /b 0

:fail
echo.
echo ERROR: Publishing failed.
echo Check your internet connection, GitHub repository, and sign-in permissions.
pause
exit /b 1
