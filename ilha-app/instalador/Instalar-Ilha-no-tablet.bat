@echo off
setlocal EnableDelayedExpansion
chcp 65001 >nul
title Instalar Ilha no tablet
cd /d "%~dp0"
echo.
echo  ==== Instalador da Ilha (via cabo USB / ADB) ====
echo.
echo  ANTES DE COMECAR, no tablet:
echo   1. Desative o BLOQUEADOR AUTOMATICO da Samsung
echo      ^(Configuracoes ^> Seguranca e privacidade ^> Bloqueador automatico^).
echo      Ele impede o PC de reconhecer o tablet pelo cabo e pode ligar sozinho de novo.
echo   2. Deixe a Depuracao USB ligada ^(Opcoes do desenvolvedor^).
echo   3. Desbloqueie a tela e conecte o cabo.
echo.

set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if exist "%~dp0platform-tools\adb.exe" set "ADB=%~dp0platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"

if not defined ADB (
  echo  Baixando o ADB oficial do Google ^(platform-tools^)...
  curl -L -o platform-tools.zip https://dl.google.com/android/repository/platform-tools-latest-windows.zip
  if errorlevel 1 goto erro_download
  tar -xf platform-tools.zip
  del platform-tools.zip
  set "ADB=%~dp0platform-tools\adb.exe"
)

echo.
echo  Usando: %ADB%
echo  Procurando o tablet...
"%ADB%" start-server >nul 2>nul
set /a TENT=0

:espera
set "ST="
for /f "skip=1 tokens=2" %%S in ('"%ADB%" devices 2^>nul') do if not defined ST set "ST=%%S"
if /i "!ST!"=="device" goto achou
set /a TENT+=1
if /i "!ST!"=="unauthorized" (
  echo  [!TENT!] Tablet ENCONTRADO, mas NAO AUTORIZADO. Desbloqueie a tela do tablet e toque em Permitir.
  echo       Se o aviso nao aparecer: Opcoes do desenvolvedor ^> Revogar autorizacoes de depuracao USB, e reconecte o cabo.
) else if /i "!ST!"=="offline" (
  echo  [!TENT!] Tablet aparece OFFLINE. Reiniciando o ADB...
  "%ADB%" kill-server >nul 2>nul
  "%ADB%" start-server >nul 2>nul
) else (
  echo  [!TENT!] Nenhum tablet visivel. Confira: BLOQUEADOR AUTOMATICO desativado, cabo conectado, tela desbloqueada e Depuracao USB ligada.
  if !TENT! EQU 5 (
    echo       Reiniciando o ADB...
    "%ADB%" kill-server >nul 2>nul
    "%ADB%" start-server >nul 2>nul
  )
)
timeout /t 3 /nobreak >nul
goto espera

:achou
echo  Tablet conectado!
"%ADB%" devices -l
echo.

set "APK=Ilha-completo.apk"
if not exist "%APK%" set "APK=Ilha.apk"
echo  Instalando %APK% ...
"%ADB%" install -r "%APK%"
if errorlevel 1 (
  echo.
  echo  Nao deu certo. Se o erro falar de assinatura ^(INSTALL_FAILED_UPDATE_INCOMPATIBLE^),
  echo  desinstale a Ilha do tablet e rode este arquivo de novo.
  goto fim
)

set "PKG=com.kadu.ilha"
echo.
echo  Liberando as permissoes...
"%ADB%" shell pm grant %PKG% android.permission.POST_NOTIFICATIONS >nul 2>nul
"%ADB%" shell pm grant %PKG% android.permission.RECORD_AUDIO >nul 2>nul
"%ADB%" shell appops set %PKG% SYSTEM_ALERT_WINDOW allow
"%ADB%" shell appops set %PKG% WRITE_SETTINGS allow
"%ADB%" shell cmd notification allow_dnd %PKG%
"%ADB%" shell dumpsys deviceidle whitelist +%PKG% >nul
"%ADB%" shell cmd appops set %PKG% RUN_ANY_IN_BACKGROUND allow >nul 2>nul

if /i "%APK%"=="Ilha-completo.apk" (
  "%ADB%" shell cmd notification allow_listener %PKG%/%PKG%.NotifListener
  rem liga o modo "por cima da barra de status" sem apagar outros servicos de acessibilidade
  set "SVC=%PKG%/%PKG%.IslandA11yService"
  set "CUR="
  for /f "delims=" %%A in ('"%ADB%" shell settings get secure enabled_accessibility_services') do set "CUR=%%A"
  if /i "!CUR!"=="null" set "CUR="
  echo !CUR! | find /i "%PKG%/" >nul
  if errorlevel 1 (
    if defined CUR (set "NEW=!CUR!:!SVC!") else (set "NEW=!SVC!")
    "%ADB%" shell settings put secure enabled_accessibility_services "!NEW!"
  )
  "%ADB%" shell settings put secure accessibility_enabled 1
)

echo.
echo  Ligando a Ilha...
"%ADB%" shell am start-foreground-service -n %PKG%/.IslandService >nul 2>nul
"%ADB%" shell monkey -p %PKG% -c android.intent.category.LAUNCHER 1 >nul 2>nul
echo.
echo  PRONTO! A Ilha foi instalada, com as permissoes liberadas e ligada.
goto fim

:erro_download
echo  Nao consegui baixar o ADB. Verifique a internet e tente de novo.

:fim
echo.
pause
