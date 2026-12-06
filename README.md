# OTG Flasher

[![Android CI](https://github.com/iNexunx/OTG-Flasher/actions/workflows/android-build.yml/badge.svg)](https://github.com/iNexunx/OTG-Flasher/actions/workflows/android-build.yml)

Aplicación Android para trabajar con dispositivos **Fastboot** y **ADB** conectados por **USB OTG**, sin PC ni ADB remoto. Incluye detección automática, flasheo de imágenes raw/sparse, shell ADB, reinicios y consola en vivo.

## Características

- Detección automática de dispositivos USB con interfaces:
  - Fastboot: `class=255`, `subclass=66`, `protocol=3`
  - ADB: `class=255`, `subclass=66`, `protocol=1`
- Permisos USB gestionados con `PendingIntent` compatible con Android 12+.
- Fastboot nativo por endpoints Bulk:
  - `getvar` de producto, slot y `max-download-size`
  - `download:` por chunks de 16 KB
  - `flash:` de imágenes raw y sparse
  - División automática de imágenes sparse grandes
  - Reinicio a sistema, bootloader, recovery y fastbootd
- ADB nativo por USB:
  - Autenticación RSA con clave persistente en almacenamiento privado
  - Espera de autorización en pantalla del teléfono
  - Shell con `shell:<comando>` y control de flujo `A_OKAY`/`A_CLSE`
  - Reinicios ADB
- Selector de imágenes integrado con navegación por carpetas.
- Acceso total a archivos mediante `MANAGE_EXTERNAL_STORAGE` en Android 11+.
- Interfaz Material 3 con consola de logs fija, estado de conexión y botones de cancelación.
- CI en GitHub Actions que compila APK debug y release en cada push.

## Requisitos

- Android 8.0 (API 26) o superior.
- Teléfono o tablet con soporte **USB host/OTG**.
- Cable OTG compatible.
- Para ADB: depuración USB activada en el dispositivo destino.
- Para Fastboot: dispositivo iniciado en bootloader/fastboot.

## Compilar

El proyecto usa Gradle Wrapper, AGP 8.7.3, Kotlin 2.0.21 y JDK 17+.

```bash
./gradlew assembleDebug
```

APK generado:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Para release:

```bash
./gradlew assembleRelease
```

La firma release es opcional. Define las variables de entorno antes de compilar para firmar:

```bash
export KEYSTORE_FILE=/ruta/release.keystore
export KEYSTORE_PASSWORD=...
export KEY_ALIAS=...
export KEY_PASSWORD=...
./gradlew assembleRelease
```

Sin esas variables se genera un APK release sin firmar.

## Uso

1. Conecta el dispositivo por OTG.
2. Concede permiso USB cuando Android lo solicite.
3. Concede **Acceso total a archivos** (Android 11+).
4. Elige el modo:
   - **Fastboot** para flashear o reiniciar desde bootloader.
   - **ADB** para shell o reinicios con depuración USB.
5. En Fastboot:
   - Selecciona la partición (`boot`, `recovery`, `system`, etc.) o escribe una personalizada.
   - Pulsa **Seleccionar imagen** y elige un `.img`, `.bin` o `.raw`.
   - Pulsa **Flashear**.
6. En ADB:
   - Escribe un comando sin `adb shell`, por ejemplo `getprop ro.product.model`.
   - La primera vez acepta la clave RSA en el teléfono.

## Estructura

```text
app/src/main/java/com/inexunx/otgflasher/
├── MainActivity.kt
├── MainViewModel.kt
├── adb/
│   ├── AdbKeys.kt
│   ├── AdbOtgClient.kt
│   └── AdbProtocol.kt
├── fastboot/
│   ├── FastbootOtgEngine.kt
│   └── SparseImage.kt
├── model/
│   └── Models.kt
├── ui/
│   ├── FileBrowserSheet.kt
│   ├── LogConsole.kt
│   ├── MainScreen.kt
│   └── theme/
│       └── Theme.kt
└── usb/
    ├── UsbInterfaceMatcher.kt
    └── UsbOtgManager.kt
```

## Seguridad

- No se incluyen claves privadas de terceros.
- La identidad ADB se genera localmente y queda en el almacenamiento privado de la app.
- Verifica siempre la partición y la imagen antes de flashear. Un archivo incorrecto puede dejar el dispositivo sin arranque.
- El acceso total a archivos se usa únicamente para leer las imágenes elegidas por el usuario.

## Limitaciones

- No implementa `adb sideload`, `push/pull` ni transferencia de APK.
- El shell ADB usa el protocolo legacy `shell:<comando>`; algunos comandos interactivos o que requieren PTY pueden no comportarse igual que en un PC.
- El flasheo Fastboot requiere una imagen raw o sparse válida; los ZIP de fábrica no se extraen automáticamente.
- La energía del puerto OTG depende del dispositivo anfitrión.
- No se soportan APK split ni instalación de paquetes.

## CI

El workflow `.github/workflows/android-build.yml` compila en Ubuntu con JDK 21 y publica:

- `otg-flasher-debug`
- `otg-flasher-release`

Los artefactos quedan disponibles en la pestaña **Actions** de cada ejecución.
