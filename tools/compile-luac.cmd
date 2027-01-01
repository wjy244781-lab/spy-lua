@echo off
setlocal
rem Invoked in a temporary build folder by package.ps1, with the VS tools path from vswhere.
call "%~1" >nul
if errorlevel 1 exit /b 1
set "LUA=%~dp0..\third_party\lua"
cl.exe /nologo /MP4 /std:c11 /utf-8 /MT /D_CRT_SECURE_NO_WARNINGS /Fe:luac.exe ^
  "%LUA%\luac.c" "%LUA%\lauxlib.c" "%LUA%\lapi.c" "%LUA%\lcode.c" ^
  "%LUA%\lctype.c" "%LUA%\ldebug.c" "%LUA%\ldo.c" "%LUA%\ldump.c" ^
  "%LUA%\lfunc.c" "%LUA%\lgc.c" "%LUA%\llex.c" "%LUA%\lmem.c" ^
  "%LUA%\lobject.c" "%LUA%\lopcodes.c" "%LUA%\lparser.c" "%LUA%\lstate.c" ^
  "%LUA%\lstring.c" "%LUA%\ltable.c" "%LUA%\ltm.c" "%LUA%\lundump.c" ^
  "%LUA%\lvm.c" "%LUA%\lzio.c"
exit /b %errorlevel%
