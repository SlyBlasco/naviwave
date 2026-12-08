# NaviWave — contexto para Claude

Receptor de radio marina con un RTL-SDR (USB). Escucha voz del canal 16 y mensajes AIS de barcos, los guarda en SQLite y los muestra en una pantalla JavaFX con mapa.

- **Idioma:** el usuario escribe en español (México). Responde en español. El código, los comentarios y los mensajes de la interfaz van en español **sin acentos** (por ejemplo "Conexion", "direccion"), salvo algunos que ya existen.
- **Usuario:** SlyBlasco. El repo es `github.com/SlyBlasco/naviwave` y la rama principal es `main`.
- **Detalle por parte:** [backend/CLAUDE.md](backend/CLAUDE.md) y [frontend/CLAUDE.md](frontend/CLAUDE.md). El radio (`main.py`, `db_manager.py`) se describe aquí abajo. El README explica el uso para personas.

## Arquitectura

```
RTL-SDR (USB) --> main.py --> naviwave.db <-- backend (Spring Boot :8080) <-- frontend (JavaFX)
                     \--- audio en vivo (WebSocket /ws/audio-vivo/emisor) --> backend --> /oyente --> frontend
```

- **Base de datos:** la crea y migra **Python** (`db_manager.py`). El backend solo lee, con JPA y `ddl-auto=none`.
- **Ruta de la base:** variable de entorno `NAVIWAVE_DB`, por defecto `naviwave.db` en la raíz. El backend usa `../naviwave.db` porque corre desde `backend/`.
- **Arranque:** `iniciar_naviwave.bat` hace tres cosas:
  1. Prepara la DB con Python.
  2. Lanza `gradlew bootRun` solo si el puerto 8080 está libre y espera hasta 3 min.
  3. Abre `main.py` en la ventana "NaviWave - radio".

  No arranca el frontend. El `.bat` debe tener saltos de línea **CRLF** (`.gitattributes` lo fuerza).
- **Cómo trabaja el usuario:** normalmente tiene el backend corriendo desde IntelliJ (puerto 8080) y `main.py` en el venv. **No los detengas ni los reinicies.** Para probar el backend, levanta otra instancia en otro puerto (por ejemplo `--server.port=8090`) con una copia de la DB.

## Entorno (Windows 11)

- **Python 3.14:** con el venv en `venv\` (`venv\Scripts\python.exe`).
- **Versiones fijas en `requirements.txt`:**

  | Paquete | Versión | Por qué |
  |---|---|---|
  | `pyrtlsdr` | 0.2.93 | La 0.3 pide `rtlsdr_set_dithering`, que no existe en el `rtlsdr.dll` del repo |
  | `setuptools` | 69.5.1 | pyrtlsdr necesita `pkg_resources`, que se quitó en la 81 |
  | `tzdata` | — | Windows no trae zonas horarias |
  | `websockets` | 17.2 | |

- **DLLs del RTL-SDR** en la raíz: `rtlsdr.dll`, `libusb-1.0.dll`, `msvcr100.dll`, `pthreadVC2.dll`. El dongle necesita el driver WinUSB (Zadig).
- **Java:** JDK 21 en `C:\Program Files\Java\jdk-21.0.10`. `JAVA_HOME` **no** está definida en la terminal: ponla antes de usar `mvnw` o `gradlew`:
  `$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.10'`
- **Zona horaria:** `America/Hermosillo` (Python, Jackson).
- **Salida de `main.py`:** si se redirige a un archivo, hace falta `PYTHONIOENCODING=utf-8` porque imprime emojis.
- **`gh`** (GitHub CLI) **no está instalado.**
- **Red de casa:** esta PC es `192.168.1.82`.

## Radio: `main.py`

- **Dispositivo:** RTL-SDR local por USB.
  - `buscar_dispositivos_rtl()`, `abrir_sdr()` y `RTL_DEVICE_INDEX=0`.
  - Si hay un error de USB, se reconecta en un bucle.
  - Ya **no** se usa `rtl_tcp`.
- **Ganancia:** `configurar_ganancia(sdr, valor)`.
  - `'auto'` → `sdr.gain='auto'` + `set_agc_mode(True)`.
  - Un número → `set_agc_mode(False)` + `sdr.gain`.
  - `GANANCIA=12`.
- **Máquina de estados VOZ / TAIL / AIS:**
  - Escucha voz en 156.800 MHz con `SAMPLE_RATE=256k` y bloques de 16384 muestras.
  - Tras `SEGUNDOS_SILENCIO_PARA_AIS=11.2` s sin señal, salta a AIS durante `SEGUNDOS_EN_AIS=3.2` s.
  - **Demodulador de voz (`ProcesadorNaviWave`):** el dongle se sintoniza `DESPLAZAMIENTO_VOZ_HZ` (64 kHz = fs/4) **por debajo** del canal y se mezcla digitalmente, para que la espiga DC quede fuera. Filtro de canal ±8 kHz, ÷4 a 64 kHz, discriminador, ×3/4 a 48 kHz, de-énfasis de 750 µs, pasabanda de 300 a 3000 Hz y **ganancia fija**. Todo guarda estado entre bloques. `procesar()` devuelve `(audio, potencia_del_canal_dB)`. Antes se restaba el promedio de cada bloque y se normalizaba al máximo, y la voz salía entrecortada.
  - El squelch es adaptativo (`SquelchAdaptativo`), con la potencia **dentro del canal** y con histéresis: abre a piso+8 dB y cierra a piso+4. En la cola (TAIL) se manda silencio, no ruido.
  - **`LectorSDR`:** lee el USB en su propio hilo (`read_samples_async`) y pasa los bloques por una cola. `sintonizar(frec, ganancia)` cambia la frecuencia sin detener la lectura. Si se pierde el USB lanza `SDRPerdido`, y `main()` vuelve a abrir el dongle.
  - `GrabadorFondo` guarda los WAV en `grabaciones/`.
- **AIS de doble canal:** sintoniza `FRECUENCIA_AIS_CENTRO` = 162.000 MHz y mezcla digitalmente ±25 kHz para tener los canales A (161.975) y B (162.025) a la vez. Lo hace `ProcesadorAISDual`, que usa dos `ProcesadorAIS(sr, audio_sr, canal)`.
- **Decodificador (`ProcesadorAIS`):**
  - Remuestreador racional con estado (×3 → FIR → ÷10) a 76.8 kHz, 8 muestras por símbolo.
  - Banco de 8 fases.
  - Señal: GMSK 9600 baudios, NRZI, tramas HDLC con bit stuffing, CRC-16 X.25.
  - AFC: solo aprende de ráfagas que dieron una trama válida, más una vía con pasa-altos de 24 bits.
  - Longitud de mensaje validada por tipo (`_LONGITUD_POR_TIPO`), para evitar falsos positivos del CRC.
  - Probado con AIS sintético: 95–100 % de tramas hasta ±3 kHz de desvío y 6 dB de SNR, 0 falsos positivos en 10 min de ruido.
- **`extraer_datos_barco()` + `_valor()`:** limpian los valores "no disponible" del AIS:

  | Campo | Se descarta |
  |---|---|
  | Latitud / longitud | 91 / 181, y 0,0 |
  | Velocidad | 102.3 |
  | Rumbo | 360 |
  | Heading | ≥ 360 |
  | `ship_type` | Se acepta solo 1–99 |

- **`EmisorAudioVivo`:**
  - Corre en su propio hilo, con una cola de 32.
  - Reintenta cada 3 s y **nunca bloquea el radio**.
  - Manda PCM16 mono a 48 kHz, 3072 muestras (6144 bytes) por mensaje, a `URL_EMISOR_AUDIO`. Usa la variable `NAVIWAVE_BACKEND`, por defecto `127.0.0.1:8080`.
  - Se llama `emisor.enviar()` en las ramas VOZ y TAIL, y `cerrar()` en el `finally`.

## Base de datos: `db_manager.py`

- **Tabla `barcos`:** mmsi, nombre, lat, lon y fecha, más `velocidad`, `rumbo`, `heading` y `tipo_barco`.
  - Esas cuatro columnas se agregan con `ALTER TABLE` si faltan (`COLUMNAS_NUEVAS_BARCOS`).
  - `saveBarcos` usa `COALESCE` para no borrar un dato que ya existía cuando llega un mensaje sin ese dato.
- **Tabla `posiciones`:** una fila por cada posición válida, con índice. Se borran las de más de `DIAS_HISTORIAL=7` días.
- **Al iniciar:** limpia coordenadas inválidas que ya estaban guardadas.
- **Fechas:** con `ahora_local()`, en la zona de Hermosillo, guardadas como texto.
- **`db_gestor`:** se crea una sola vez en `main.py`.

## Estado actual (diciembre 2026)

- **Rama `feat/rtl-usb-ais-dual-conexion`** (commit `8ea64a9`, subida a GitHub) tiene todo:
  - USB, AIS de doble canal, trayectorias, token, palomita del filtro de 24 h y diálogo de conexión.
  - **El PR aún no existe:** `gh` no está y el sitio de GitHub le dio error al usuario. Se crea en `https://github.com/SlyBlasco/naviwave/pull/new/feat/rtl-usb-ais-dual-conexion`.
- **`main` local** está en `b654bca`, todavía sin esos cambios.
- **`frontend/naviwave.properties`** del usuario apunta a `192.168.1.94:8080`, que no responde. Debería ser `localhost:8080`, y se puede cambiar con el botón "Conexion...".
- **Configuración del backend:** `naviwave.audio.base-path` está fijo en la ruta de esta PC.
- **Sin probar a mano:** el diálogo de conexión dentro de la app.
- **Con antena real** ya se reciben barcos.

## Reglas de trabajo

- Commit o push **solo cuando el usuario lo pida**. Si estás en `main`, crea antes una rama.
- No subas `naviwave.db`, `grabaciones/`, `venv/`, `.idea/`, `__pycache__` ni `frontend/naviwave.properties`, que puede tener el token. Ya están en `.gitignore`.
- **Compilar y probar:**
  - Frontend: `cd frontend; ./mvnw -q compile`.
  - Backend: `cd backend; ./gradlew test`.
  - Ambos necesitan `JAVA_HOME`.
