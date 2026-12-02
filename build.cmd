@echo off
setlocal
if not defined CC (
    where /q gcc.exe && set "CC=gcc"
    if not defined CC if exist "C:\msys64\ucrt64\bin\gcc.exe" (
        set "CC=C:\msys64\ucrt64\bin\gcc.exe"
        set "PATH=C:\msys64\ucrt64\bin;%PATH%"
    )
    if not defined CC where /q clang.exe && set "CC=clang"
    if not defined CC where /q tcc.exe && set "CC=tcc"
    if not defined CC if exist "%TEMP%\caproject-cache-tcc\tcc\tcc.exe" set "CC=%TEMP%\caproject-cache-tcc\tcc\tcc.exe"
)
if not defined CC (
    echo C compiler not found. Install GCC or Clang, or set CC to the compiler executable. 1>&2
    exit /b 1
)

pushd "%~dp0" || exit /b 1
if not exist build mkdir build
"%CC%" -std=c11 -Wall cache_trace.c -o build\cache_trace.exe
if errorlevel 1 goto failed
if /i "%~1"=="c" goto done

if not defined JAVA_HOME (
    where /q javac.exe
    if errorlevel 1 (
        for /d %%D in ("%TEMP%\caproject-cache-jdk\jdk-*") do if exist "%%~fD\bin\javac.exe" set "JAVA_HOME=%%~fD"
    )
)
set "JAVAC=javac"
set "JAVA=java"
if defined JAVA_HOME (
    if not exist "%JAVA_HOME%\bin\javac.exe" (
        echo JAVA_HOME must point to a JDK 17 or newer. 1>&2
        goto failed
    )
    set "JAVAC=%JAVA_HOME%\bin\javac.exe"
    set "JAVA=%JAVA_HOME%\bin\java.exe"
) else (
    where /q javac.exe
    if errorlevel 1 (
        echo javac not found. Install JDK 17 or newer, or set JAVA_HOME. 1>&2
        goto failed
    )
)

if not exist build\classes mkdir build\classes
"%JAVAC%" --release 17 -encoding UTF-8 -d build\classes CacheSimulator.java CacheTrace.java
if errorlevel 1 goto failed
if /i "%~1"=="run" "%JAVA%" -cp build\classes CacheSimulator
if errorlevel 1 goto failed

:done
popd
exit /b 0

:failed
popd
exit /b 1
