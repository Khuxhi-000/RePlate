@echo off
if not exist bin mkdir bin
javac -cp "lib\*" -d bin src\model\*.java src\util\*.java src\service\*.java src\manager\*.java src\main\*.java src\test\*.java
if %errorlevel% neq 0 (
    echo Compilation failed!
    exit /b %errorlevel%
)
echo Compilation successful! All classes compiled to bin\ with lib\* on classpath.
