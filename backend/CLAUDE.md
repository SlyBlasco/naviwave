# Backend (Spring Boot 4, Java 21, Gradle)

API REST sobre la SQLite que crea Python, más el reparto del audio en vivo por WebSocket. El contexto general está en [../CLAUDE.md](../CLAUDE.md).

- **Correr:** `$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.10'; ./gradlew bootRun` (puerto 8080).
  - El usuario normalmente ya lo tiene corriendo desde IntelliJ: **no lo mates**.
  - Para probar, usa otra instancia: `./gradlew bootRun --args='--server.port=8090'`, con `NAVIWAVE_DB` apuntando a una copia de la DB.
- **Pruebas:** `./gradlew test`. `FiltroTokenTest` tiene 4 pruebas con `MockHttpServletRequest`.
- **Wrapper de Gradle:** `gradle-wrapper.jar` está en el repo (des-ignorado en `.gitignore` con `!gradle/wrapper/gradle-wrapper.jar`). Se regeneró con Gradle 9.5.1.

## Paquete `com.slyblasco.naviwave`

| Archivo | Que hace |
|---|---|
| `controllers/BarcoController` | `GET /api/barcos`, `/api/barcos/24hours`, `/api/barcos/{mmsi}/trayectoria?horas=24` (horas limitadas a 1–168) |
| `controllers/AudioController` | `GET /api/audios`, `/api/audios/{id}/archivo` (WAV desde `naviwave.audio.base-path`) |
| `models/BarcoModel` | Tabla `barcos`. `fechaActualizada` es `Timestamp`. Más velocidad, rumbo, heading y tipoBarco |
| `models/PosicionModel`, `repository/PosicionRepository` | Tabla `posiciones`. `findTrayectoria(mmsi, desdeTexto)`: compara la fecha como **texto**, porque Python la guarda así |
| `audio/*` | WebSocket del audio en vivo: `EmisorHandler` (`/ws/audio-vivo/emisor`), `OyenteHandler` (`/ws/audio-vivo/oyente`), `AudioVivoHub` (reparte a los oyentes), `SoloConexionesLocales` (el emisor solo acepta conexiones locales) |
| `seguridad/FiltroToken` | Filtro de servlet, ver abajo |

## Reglas

- **`ddl-auto=none`:** el esquema lo define `db_manager.py`. Una columna nueva se agrega **primero en Python** (migración con `ALTER TABLE`) y después en el modelo JPA.
- **Zona horaria:** Jackson serializa en `America/Hermosillo` con formato `yyyy-MM-dd HH:mm:ss`.
- **Audio en vivo:**
  - Formato: PCM16 mono a 48 kHz, 6144 bytes por mensaje.
  - El emisor es `main.py` y los oyentes son el frontend.
- **`FiltroToken`:**
  - Protege `/api/**` y `/ws/audio-vivo/oyente`.
  - Las peticiones locales siempre pasan: loopback o la IP propia de la máquina.
  - Las remotas necesitan el encabezado `X-NaviWave-Token`, igual a `naviwave.seguridad.token`, que se toma de la variable `NAVIWAVE_TOKEN`.
  - Si no hay token configurado, **se rechaza todo lo remoto** con 401.
  - No protege `/ws/audio-vivo/emisor`, que tiene su propia regla de solo local.
- **Pendiente conocido:** `naviwave.audio.base-path` en `application.properties` es una ruta absoluta fija de la PC del usuario.
