@echo off
setlocal
chcp 65001 >nul
set "NODE="
for %%p in (node.exe) do set "NODE=%%~$PATH:p"
if not defined NODE goto :noNode
"%NODE%" -e "process.exit(Number(process.versions.node.split('.')[0])>=22?0:1)"
if errorlevel 1 goto :noNode
"%NODE%" "%~dp0server.mjs" --open
if errorlevel 1 (
  echo 启动失败，请查看上方错误信息。
  pause
  exit /b 1
)
exit /b 0
:noNode
echo 请安装 Node.js 22 或更新版本并添加至 PATH，再重新打开 Spy Studio。
echo https://nodejs.org/
pause
exit /b 1
