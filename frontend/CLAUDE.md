# Frontend (JavaFX, Java 21, Maven)

La pantalla de NaviWave tiene dos pestañas: **Barcos (AIS)**, con la lista y el mapa Leaflet en un WebView, y **Grabaciones**, con la escucha en vivo y la reproducción de WAV. El contexto general está en [../CLAUDE.md](../CLAUDE.md).

- **Compilar:** `$env:JAVA_HOME='C:\Program Files\Java\jdk-21.0.10'; ./mvnw -q compile`.
- **Correr:** `./mvnw javafx:run`, o el usuario lo abre desde IntelliJ.
- **`naviwave.properties`:** lo lee desde el **directorio de trabajo**, que es `frontend/`.
  - Contiene `servidor=` y `token=`.
  - Está en `.gitignore`; el repo tiene `naviwave.properties.example`.
  - Para pruebas, ejecuta desde una carpeta temporal y así no tocas el del usuario.

## Archivos (`com.slyblasco.frontend`)

| Archivo | Que hace |
|---|---|
| `NaviWaveController` | Todo lo de la ventana (detalle abajo) |
| `DialogoConexion` | Diálogo del botón "Conexion...": servidor, token (oculto, con casilla "Mostrar"), "Probar conexion" en un hilo aparte, y Guardar, que valida y llama a `ConfiguracionServidor.guardar` |
| `api/ConfiguracionServidor` | `servidor` y `token` son volatile y se pueden cambiar. Métodos: `httpBase()`, `wsBase()`, `guardar()` (reescribe `naviwave.properties`), `validarServidor()` y `limpiar()` (quita `http://` y la barra final). `ENCABEZADO_TOKEN = "X-NaviWave-Token"` |
| `api/HttpSync` | `peticion(url)` agrega el token. `probarConexion(servidor, token)` tiene un timeout de 5 s y devuelve el mensaje en español |
| `api/ApiCalls` | `getJSONBarcos24Horas`, `getJSONTodosBarcos`, `getJSONTrayectoria(mmsi, horas)`, `getJSONAudios`, más la descarga de audios |
| `audiovivo/AudioVivoCliente` | Cliente WebSocket para `/ws/audio-vivo/oyente`, con el token en el encabezado. La URI es **final**: si cambia la conexión, se crea otro cliente |
| `models/BarcoModel` | Usa `@JsonIgnoreProperties(ignoreUnknown=true)` |
| `models/TiposBarco` | Pasa el código AIS del tipo de barco a texto |
| `resources/.../map.html` | Mapa Leaflet (detalle abajo) |
| `resources/.../naviwave-view.fxml` | La raíz es un `AnchorPane`; el botón `btnConexion` está encima de la fila de pestañas, a la derecha |

### `NaviWaveController`

- Refresca los barcos de forma periódica con un `Timeline`.
- Las cargas corren en un `Task` en un hilo daemon, para no congelar la interfaz.
- Palomita `chkUltimas24h` para el filtro de 24 h:
  - Al cambiarla se incrementa `versionFiltro`, y las respuestas viejas se descartan.
  - Viene activada por defecto.
- Selección en los dos sentidos, entre la lista y el mapa.
- Trayectoria del barco seleccionado, con `contadorTrayectoria` y `HORAS_TRAYECTORIA=24`.
- Escucha en vivo y reproductor de grabaciones.
- `abrirConexion()`:
  - Recrea el `AudioVivoCliente`. Los avisos del cliente viejo se ignoran.
  - Limpia la lista, el mapa y la trayectoria, y vuelve a cargar todo.

### `map.html`

- Funciones que llama Java: `setBarcos(json)`, `seleccionar`, `setTrayectoria(json)` y `ajustarTamano`.
- Puente Java ↔ JS a través de `javaBridge` (`PuenteMapa`).
- Dibuja flechas giradas según el rumbo (`iconoBarco(sel, grados)`) y la ruta en `capaRuta`.

## Reglas

- La interfaz solo se toca en el hilo de JavaFX: desde hilos de fondo, usa `Platform.runLater`.
- Pasa el JSON a JavaScript como **argumento** (`JSObject.call`), nunca pegado dentro de código, para que un nombre de barco no se pueda colar como código JavaScript.
- OpenStreetMap pide un User-Agent propio (`NaviWave/1.0`).
