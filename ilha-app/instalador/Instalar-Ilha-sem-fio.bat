@echo off
setlocal
chcp 65001 >nul
title Instalar Ilha (sem fio)
cd /d "%~dp0"
echo.
echo  ==== Instalar a Ilha pelo Wi-Fi (sem cabo e sem driver) ====
echo.
echo  PC e tablet precisam estar no MESMO Wi-Fi.
echo  Desative o BLOQUEADOR AUTOMATICO da Samsung antes ^(Configuracoes ^> Seguranca e privacidade^).
echo  No tablet: Opcoes do desenvolvedor ^> Depuracao sem fio ^(ligar^)
echo             ^> toque em "Parear dispositivo com codigo de pareamento".
echo.

set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if exist "%~dp0platform-tools\adb.exe" set "ADB=%~dp0platform-tools\adb.exe"
if not defined ADB (
  echo  Baixando o ADB oficial do Google...
  curl -L -o platform-tools.zip https://dl.google.com/android/repository/platform-tools-latest-windows.zip
  tar -xf platform-tools.zip
  del platform-tools.zip
  set "ADB=%~dp0platform-tools\adb.exe"
)

echo  Na janelinha de pareamento do tablet aparecem um IP:porta e um codigo de 6 digitos.
set /p PAIR=  Digite o IP:porta da janelinha de PAREAMENTO (ex: 192.168.0.15:37123):
set /p CODE=  Digite o codigo de 6 digitos:
"%ADB%" pair %PAIR% %CODE%
if errorlevel 1 (
  echo  O pareamento falhou. Confira o IP:porta e o codigo e tente de novo.
  goto fim
)

echo.
echo  Agora feche a janelinha de pareamento. Na tela "Depuracao sem fio" aparece
echo  "Endereco IP e porta" ^(a porta e DIFERENTE da do pareamento^).
set /p CONN=  Digite esse IP:porta:
"%ADB%" connect %CONN%
"%ADB%" devices -l
echo.
echo  Conectado! Continuando com a instalacao normal...
call "%~dp0Instalar-Ilha-no-tablet.bat"
exit /b

:fim
echo.
pause
