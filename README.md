# NaviWave

Receptor de radio marina con un RTL-SDR:

- **Voz (canal 16, 156.800 MHz):** cuando alguien habla, se escucha, se graba en `grabaciones/` y se transmite en vivo a la pantalla.
- **AIS (161.975 y 162.025 MHz, canales A y B a la vez):** decodifica los mensajes de los barcos y guarda su nombre, posicion, velocidad, rumbo, tipo y trayectoria.

Un solo receptor se turna entre los dos: escucha voz y, despues de 11.2 s de silencio, escucha barcos durante 3.2 s.

## Partes

| Carpeta / archivo | Que es | Tecnologia |
|---|---|---|
| `main.py`, `db_manager.py` | El radio: lee el RTL-SDR, demodula voz y AIS, graba y guarda en la base | Python 3.14 |
| `backend/` | API REST y reparto del audio en vivo (WebSocket) | Spring Boot 4, Java 21 |
| `frontend/` | La pantalla: mapa y lista de barcos, grabaciones, escucha en vivo | JavaFX, Java 21 |
| `naviwave.db` | Base de datos SQLite compartida (la crea Python) | SQLite |

```
RTL-SDR (USB) --> main.py --> naviwave.db <-- backend <-- pantalla (frontend)
                     \--- audio en vivo (WebSocket) --> backend --> pantalla
```

## Requisitos

- Windows 10/11.
- **RTL-SDR** conectado por USB con el driver **WinUSB**. La primera vez: abre [Zadig](https://zadig.akeo.ie/), elige *Bulk-In, Interface (Interface 0)* y pulsa *Install/Replace Driver*.
- **Python 3.14**.
- **Java 21** (JDK).
- Una antena para VHF marino (156-162 MHz). Con la antenita que trae el dongle, adentro de casa, casi no se reciben barcos.

## Instalacion (una sola vez)

```bat
python -m venv venv
venv\Scripts\python.exe -m pip install -r requirements.txt
```

Las DLL del RTL-SDR (`rtlsdr.dll`, `libusb-1.0.dll`, ...) ya vienen en la raiz del repo.

## Uso

1. Doble click en **`iniciar_naviwave.bat`**. Abre dos ventanas:
   - **NaviWave - backend**: el servidor (la primera vez descarga dependencias y tarda un poco).
   - **NaviWave - radio**: `main.py` (arranca cuando el backend ya responde).
2. Abre la pantalla: desde IntelliJ, o con
   ```bat
   cd frontend
   mvnw.cmd javafx:run
   ```
3. Para detener: cierra las ventanas (o `Ctrl+C` en cada una).

## Configuracion

| Que | Donde | Por defecto |
|---|---|---|
| Direccion del backend que usa la pantalla | Boton **Conexion...** (arriba a la derecha de la pantalla); se guarda en `frontend/naviwave.properties` (`servidor=`) | `localhost:8080` |
| Token para usar la pantalla desde **otra** computadora | Variable de entorno `NAVIWAVE_TOKEN` en la maquina del backend **y** el mismo valor en el boton **Conexion...** de la pantalla (`token=` en `naviwave.properties`) | sin token: solo conexiones locales |
| Ruta de la base de datos | Variable de entorno `NAVIWAVE_DB` (Python y backend) | `naviwave.db` en la raiz |
| Puerto del backend para el audio en vivo de `main.py` | Variable de entorno `NAVIWAVE_BACKEND` | `127.0.0.1:8080` |
| Frecuencias, ganancia, tiempos de voz/AIS | Constantes al inicio de `main.py` | |

### Seguridad

- Desde la misma computadora del backend todo funciona sin configurar nada.
- Desde otra computadora, el backend solo responde si la pantalla manda el token (`NAVIWAVE_TOKEN`). Sin token configurado, rechaza todo lo que venga de fuera.
- Genera un token largo, por ejemplo en PowerShell:
  ```powershell
  -join ((48..57)+(65..90)+(97..122) | Get-Random -Count 32 | ForEach-Object {[char]$_})
  ```
  y guardalo como variable de entorno del usuario: `setx NAVIWAVE_TOKEN "el-token"` (abre una terminal nueva despues).
- El token viaja sin cifrar (HTTP): sirve para una red de casa, no para exponer el backend a internet.
- La puerta por donde `main.py` manda el audio solo acepta conexiones de la misma computadora.

## API del backend

| Ruta | Devuelve |
|---|---|
| `GET /api/barcos` | Todos los barcos |
| `GET /api/barcos/24hours` | Barcos vistos en las ultimas 24 h |
| `GET /api/barcos/{mmsi}/trayectoria?horas=24` | Posiciones de un barco (maximo 7 dias) |
| `GET /api/audios` | Grabaciones de voz |
| `GET /api/audios/{id}/archivo` | El `.wav` de una grabacion |
| `WS /ws/audio-vivo/oyente` | Audio en vivo (PCM 16 bits, mono, 48 kHz) |
| `WS /ws/audio-vivo/emisor` | Entrada del audio en vivo (solo `main.py`, solo local) |

## Problemas comunes

| Sintoma | Causa y solucion |
|---|---|
| `function 'rtlsdr_set_dithering' not found` | Esta instalado `pyrtlsdr` 0.3 o mas nuevo; el `rtlsdr.dll` del repo necesita la 0.2.93: `pip install -r requirements.txt` |
| `No module named 'pkg_resources'` | `setuptools` 81 o mas nuevo; `pip install -r requirements.txt` instala la 69.5.1 |
| `No time zone found with key America/Hermosillo` | Falta `tzdata` (Windows no trae zonas horarias): `pip install -r requirements.txt` |
| `No se encontro ningun RTL-SDR` | El dongle no esta conectado o no tiene el driver WinUSB (ver Requisitos) |
| `'charmap' codec can't encode character` | La salida de `main.py` se redirigio a un archivo; define `PYTHONIOENCODING=utf-8` (el `.bat` ya lo hace) |
| La pantalla no muestra barcos y dice codigo 401 | La pantalla esta en otra computadora: falta el token o no coincide con `NAVIWAVE_TOKEN` (boton **Conexion...** > *Probar conexion*) |
| La pantalla dice *HTTP connect timed out* o *Sin conexion con el backend* | La direccion apunta a una IP que no es la del backend: corrigela con el boton **Conexion...** |
| "Escuchar en vivo" se queda en *Esperando audio* | Normal mientras nadie habla en el canal 16; el audio solo se manda cuando hay voz |
