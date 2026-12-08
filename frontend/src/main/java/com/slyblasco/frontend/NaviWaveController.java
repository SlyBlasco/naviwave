package com.slyblasco.frontend;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slyblasco.frontend.api.ApiCalls;
import com.slyblasco.frontend.api.ConfiguracionServidor;
import com.slyblasco.frontend.audiovivo.AudioVivoCliente;
import com.slyblasco.frontend.models.AudioModel;
import com.slyblasco.frontend.models.BarcoModel;
import com.slyblasco.frontend.models.TiposBarco;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.Tab;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableRow;
import javafx.scene.control.TreeTableView;
import javafx.scene.layout.VBox;
import javafx.scene.media.Media;
import javafx.scene.media.MediaPlayer;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.util.Duration;
import netscape.javascript.JSObject;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

public class NaviWaveController {

    private static final int REFRESCO_SEGUNDOS = 10;
    private static final int HORAS_TRAYECTORIA = 24;   // cuanto historial se dibuja del barco seleccionado
    // Las fechas de la base son hora de Hermosillo, en texto y sin zona ("2026-12-05 17:00:00").
    // Jackson, si no se le dice la zona, las lee como UTC y en pantalla salian 7 horas antes.
    // Se leen y se muestran en esta zona para que coincidan con la base en cualquier computadora.
    private static final ZoneId ZONA = ZoneId.of("America/Hermosillo");
    private static final DateTimeFormatter FORMATO_FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").withZone(ZONA);

    private static final String ESTILO_BLOQUE =
            "-fx-background-color: white; -fx-border-color: #b0b0b0; -fx-border-radius: 4; "
            + "-fx-background-radius: 4; -fx-padding: 8; -fx-cursor: hand;";
    private static final String ESTILO_BLOQUE_SELECCIONADO =
            "-fx-background-color: #ffe9e9; -fx-border-color: #e53935; -fx-border-width: 2; "
            + "-fx-border-radius: 4; -fx-background-radius: 4; -fx-padding: 7; -fx-cursor: hand;";

    private final ApiCalls api = new ApiCalls();
    private final ObjectMapper mapper = new ObjectMapper().setTimeZone(TimeZone.getTimeZone(ZONA));

    @FXML private ScrollPane scrollLista;
    @FXML private VBox listaBarcos;
    @FXML private WebView webMapa;
    // Palomita = solo barcos vistos en las ultimas 24 h; sin palomita = todos (activada por defecto en el FXML)
    @FXML private CheckBox chkUltimas24h;

    private final Map<Integer, VBox> bloques = new HashMap<>();
    private Integer mmsiSeleccionado = null;
    private String ultimoJson = "[]";
    private boolean mapaListo = false;
    private boolean cargando = false;
    // Sube cada vez que cambia el filtro; la respuesta de una carga con el filtro anterior se descarta.
    private int versionFiltro = 0;
    // Sube con cada pedido de trayectoria; las respuestas de pedidos viejos se descartan.
    private int contadorTrayectoria = 0;

    // Se guarda en un campo a proposito: si solo vive dentro de un metodo, el recolector de basura
    // puede eliminarlo y el JavaScript dejaria de poder llamarlo.
    private final PuenteMapa puente = new PuenteMapa();

    // ---- Pestana de grabaciones ----
    @FXML private Tab tab_grabaciones;
    // Las grabaciones se agrupan por dia: cada dia es una fila que se abre y adentro van sus grabaciones.
    @FXML private TreeTableView<FilaAudio> tablaAudios;
    @FXML private TreeTableColumn<FilaAudio, String> colFecha;
    @FXML private TreeTableColumn<FilaAudio, String> colNombre;
    // Dias que el usuario dejo abiertos; se respetan al actualizar la lista.
    private final Set<LocalDate> diasAbiertos = new HashSet<>();
    private boolean primeraCargaAudios = true;
    @FXML private Label lblEstadoAudios;   // junto al boton "Actualizar": cuando se cargo la lista o por que fallo
    @FXML private Label lblAudioActual;
    @FXML private Label lblTiempo;
    @FXML private Button btnPlayPausa;
    @FXML private Slider sliderProgreso;

    // ---- Escucha en vivo ----
    @FXML private Button btnEscuchar;
    @FXML private Label lblEstadoVivo;
    @FXML private ProgressBar barraNivel;
    @FXML private Slider sliderVolumen;

    private AudioVivoCliente audioVivo;
    @FXML private Button btnConexion;

    private MediaPlayer reproductor;
    private Integer idCargado = null;
    private boolean arrastrandoSlider = false;
    private int contadorSolicitudes = 0;
    private Path carpetaTemporal;
    private final Map<Integer, Path> audiosDescargados = new HashMap<>();

    @FXML
    public void initialize() {
        scrollLista.setFitToWidth(true);
        configurarMapa();
        cargarBarcos();
        configurarGrabaciones();
        configurarAudioVivo();

        Timeline refresco = new Timeline(new KeyFrame(Duration.seconds(REFRESCO_SEGUNDOS), e -> cargarBarcos()));
        refresco.setCycleCount(Animation.INDEFINITE);
        refresco.play();
    }

    // ---------- Mapa (WebView) ----------

    private void configurarMapa() {
        WebEngine engine = webMapa.getEngine();
        // OpenStreetMap pide que quien descarga sus tiles se identifique.
        engine.setUserAgent("NaviWave/1.0 (proyecto personal)");

        engine.getLoadWorker().stateProperty().addListener((obs, anterior, estado) -> {
            if (estado == Worker.State.SUCCEEDED) {
                // JavaScript -> Java: se le entrega al mapa el objeto "javaBridge"
                ventanaMapa().setMember("javaBridge", puente);
                mapaListo = true;
                enviarBarcosAlMapa();
                Platform.runLater(this::ajustarTamanoMapa);
            }
        });
        // Si la ventana o la pestana cambia de tamano, el mapa recalcula el suyo.
        webMapa.widthProperty().addListener((obs, anterior, nuevo) -> ajustarTamanoMapa());
        webMapa.heightProperty().addListener((obs, anterior, nuevo) -> ajustarTamanoMapa());
        engine.load(getClass().getResource("map.html").toExternalForm());
    }

    private JSObject ventanaMapa() {
        return (JSObject) webMapa.getEngine().executeScript("window");
    }

    private void ajustarTamanoMapa() {
        if (mapaListo) ventanaMapa().call("ajustarTamano");
    }

    private void enviarBarcosAlMapa() {
        if (!mapaListo) return;
        // Java -> JavaScript: se pasa el JSON como argumento (texto), no pegado dentro de codigo,
        // para que ningun nombre de barco pueda colarse como codigo JavaScript.
        ventanaMapa().call("setBarcos", ultimoJson);
    }

    /** Puente que el JavaScript del mapa puede llamar. Debe ser publico. */
    public class PuenteMapa {
        public void log(String mensaje) {
            System.out.println("[mapa] " + mensaje);
        }

        public void barcoSeleccionado(int mmsi) {
            Platform.runLater(() -> seleccionarBarco(mmsi, false));
        }
    }

    // ---------- Carga de datos (sin congelar la ventana) ----------

    /** Recarga periodica: si ya hay una carga en curso, se salta esta vuelta. */
    private void cargarBarcos() {
        if (cargando) return;
        iniciarCargaBarcos();
    }

    /** Al poner o quitar la palomita se recarga en ese momento, sin esperar al siguiente refresco. */
    @FXML
    private void cambiarFiltro24h() {
        versionFiltro++;
        iniciarCargaBarcos();
    }

    private void iniciarCargaBarcos() {
        cargando = true;
        // Se lee aqui, en el hilo de la interfaz: los controles no se deben tocar desde el hilo de fondo.
        final boolean solo24h = chkUltimas24h.isSelected();
        final int version = versionFiltro;

        Task<String> tarea = new Task<>() {
            @Override
            protected String call() {
                // Corre en un hilo aparte: la llamada HTTP puede tardar sin bloquear la interfaz.
                return solo24h ? api.getJSONBarcos24Horas() : api.getJSONTodosBarcos();
            }
        };
        // Estos dos corren de vuelta en el hilo de la interfaz, donde si se pueden tocar los controles.
        tarea.setOnSucceeded(e -> {
            cargando = false;
            if (version == versionFiltro) mostrarBarcos(tarea.getValue());
        });
        tarea.setOnFailed(e -> {
            cargando = false;
            System.err.println("No se pudo cargar los barcos: " + tarea.getException());
        });

        Thread hilo = new Thread(tarea, "carga-barcos");
        hilo.setDaemon(true);
        hilo.start();
    }

    private void mostrarBarcos(String json) {
        if (json == null || json.isBlank()) {
            System.err.println("Sin respuesta del backend; se conserva lo que ya se mostraba.");
            if (bloques.isEmpty()) {
                listaBarcos.getChildren().setAll(etiqueta("Sin conexion con el backend ("
                        + ConfiguracionServidor.servidor() + "). Revisa la direccion con el boton \"Conexion...\"."));
            }
            return;
        }
        List<BarcoModel> barcos;
        try {
            barcos = mapper.readValue(json, new TypeReference<List<BarcoModel>>() {});
        } catch (JsonProcessingException ex) {
            System.err.println("JSON invalido: " + ex.getMessage());
            return;
        }
        ultimoJson = json;
        reconstruirLista(barcos);
        enviarBarcosAlMapa();
        // La trayectoria del barco seleccionado tambien se actualiza en cada refresco
        if (mmsiSeleccionado != null) cargarTrayectoria(mmsiSeleccionado);
        else limpiarTrayectoria();
    }

    // ---------- Trayectoria del barco seleccionado ----------

    private void cargarTrayectoria(int mmsi) {
        final int solicitud = ++contadorTrayectoria;
        Task<String> tarea = new Task<>() {
            @Override
            protected String call() {
                return api.getJSONTrayectoria(mmsi, HORAS_TRAYECTORIA);
            }
        };
        tarea.setOnSucceeded(e -> {
            // Si mientras tanto se eligio otro barco, esta respuesta ya no sirve
            if (solicitud != contadorTrayectoria || !Integer.valueOf(mmsi).equals(mmsiSeleccionado)) return;
            String json = tarea.getValue();
            if (mapaListo && json != null && !json.isBlank()) ventanaMapa().call("setTrayectoria", json);
        });
        tarea.setOnFailed(e -> System.err.println("No se pudo cargar la trayectoria: " + tarea.getException()));
        iniciarHilo(tarea, "carga-trayectoria");
    }

    private void limpiarTrayectoria() {
        contadorTrayectoria++;
        if (mapaListo) ventanaMapa().call("setTrayectoria", "[]");
    }

    // ---------- Lista de bloques ----------

    private void reconstruirLista(List<BarcoModel> barcos) {
        listaBarcos.getChildren().clear();
        bloques.clear();
        for (BarcoModel barco : barcos) {
            VBox bloque = crearBloque(barco);
            bloques.put(barco.getMmsi(), bloque);
            listaBarcos.getChildren().add(bloque);
        }
        if (barcos.isEmpty()) {
            listaBarcos.getChildren().add(etiqueta(chkUltimas24h.isSelected()
                    ? "No se han visto barcos en las ultimas 24 h."
                    : "No hay barcos registrados."));
        }
        if (mmsiSeleccionado != null && bloques.containsKey(mmsiSeleccionado)) {
            marcarBloque(mmsiSeleccionado);
        } else {
            mmsiSeleccionado = null;
        }
    }

    private VBox crearBloque(BarcoModel barco) {
        String nombre = (barco.getNombre() == null || barco.getNombre().isBlank()) ? "(sin nombre)" : barco.getNombre();
        Timestamp visto = barco.getFechaActualizada();
        String fecha = formatearFecha(visto);

        Label lblNombre = etiqueta("- " + nombre);
        lblNombre.setStyle("-fx-font-weight: bold;");
        Label lblMmsi = etiqueta("- MMSI " + barco.getMmsi());
        Label lblPos = etiqueta("- Lat: " + coordenada(barco.getLat()) + "  Lon: " + coordenada(barco.getLon()));
        Label lblFecha = etiqueta("- Ultima vez visto: " + fecha);

        VBox bloque = new VBox(2, lblNombre, lblMmsi);
        String tipoBarco = TiposBarco.describir(barco.getTipoBarco());
        if (tipoBarco != null) bloque.getChildren().add(etiqueta("- Tipo: " + tipoBarco));
        bloque.getChildren().add(lblPos);
        String movimiento = movimiento(barco);
        if (movimiento != null) bloque.getChildren().add(etiqueta("- " + movimiento));
        bloque.getChildren().add(lblFecha);
        bloque.setStyle(ESTILO_BLOQUE);
        bloque.setOnMouseClicked(e -> seleccionarBarco(barco.getMmsi(), true));
        return bloque;
    }

    private Label etiqueta(String texto) {
        Label label = new Label(texto);
        label.setWrapText(true);
        return label;
    }

    private String coordenada(Double valor) {
        return valor == null ? "?" : String.format(Locale.ROOT, "%.5f", valor);
    }

    /** "Velocidad: 8.5 nudos  Rumbo: 123 grados", o null si el barco no ha mandado esos datos. */
    private String movimiento(BarcoModel barco) {
        StringBuilder texto = new StringBuilder();
        if (barco.getVelocidad() != null) {
            texto.append(String.format(Locale.ROOT, "Velocidad: %.1f nudos", barco.getVelocidad()));
        }
        if (barco.getRumbo() != null) {
            if (!texto.isEmpty()) texto.append("  ");
            texto.append(String.format(Locale.ROOT, "Rumbo: %.0f°", barco.getRumbo()));   // ° = simbolo de grados
        }
        return texto.isEmpty() ? null : texto.toString();
    }

    // ---------- Seleccion en los dos sentidos ----------

    /**
     * avisarAlMapa = true  -> el click fue en la lista: se le pide al mapa que centre el barco.
     * avisarAlMapa = false -> el click fue en el mapa: el mapa ya se marco solo; falta marcar y mostrar el bloque.
     */
    private void seleccionarBarco(int mmsi, boolean avisarAlMapa) {
        mmsiSeleccionado = mmsi;
        marcarBloque(mmsi);
        cargarTrayectoria(mmsi);
        if (avisarAlMapa) {
            if (mapaListo) ventanaMapa().call("seleccionar", mmsi, false);
        } else {
            desplazarListaHasta(mmsi);
        }
    }

    private void marcarBloque(int mmsi) {
        bloques.forEach((clave, bloque) ->
                bloque.setStyle(clave == mmsi ? ESTILO_BLOQUE_SELECCIONADO : ESTILO_BLOQUE));
    }

    private void desplazarListaHasta(int mmsi) {
        VBox bloque = bloques.get(mmsi);
        if (bloque == null) return;
        // runLater: espera a que JavaFX termine de calcular tamanos antes de medir.
        Platform.runLater(() -> {
            double rango = listaBarcos.getHeight() - scrollLista.getViewportBounds().getHeight();
            if (rango <= 0) return;
            double y = bloque.getBoundsInParent().getMinY();
            scrollLista.setVvalue(Math.max(0, Math.min(1, y / rango)));
        });
    }

    // ================= Pestana de grabaciones =================

    private void configurarGrabaciones() {
        // Se usan lambdas para decirle a cada columna que texto mostrar de cada AudioModel.
        // Fila de dia: "viernes 05/12/2026 (12 grabaciones)". Fila de grabacion: la hora y el archivo.
        colFecha.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getValue().textoFecha()));
        colNombre.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getValue().textoNombre()));
        // La columna de nombre ocupa lo que sobre del ancho de la tabla
        colNombre.prefWidthProperty().bind(tablaAudios.widthProperty().subtract(colFecha.widthProperty()).subtract(20));
        tablaAudios.setRoot(new TreeItem<>());

        // Doble click en una grabacion = reproducirla. Los dias van en negritas.
        tablaAudios.setRowFactory(tabla -> {
            TreeTableRow<FilaAudio> fila = new TreeTableRow<>() {
                @Override
                protected void updateItem(FilaAudio item, boolean vacia) {
                    super.updateItem(item, vacia);
                    setStyle(!vacia && item != null && item.esDia() ? "-fx-font-weight: bold;" : "");
                }
            };
            fila.setOnMouseClicked(e -> {
                if (e.getClickCount() == 2 && !fila.isEmpty() && fila.getItem() != null && !fila.getItem().esDia()) {
                    reproducir(fila.getItem().audio());
                }
            });
            return fila;
        });

        // La lista se actualiza cada vez que se entra a la pestana
        tab_grabaciones.setOnSelectionChanged(e -> {
            if (tab_grabaciones.isSelected()) cargarAudios();
        });

        // Mover o hacer click en la barra de progreso = saltar a ese momento del audio.
        // Mientras el usuario la sostiene, el reproductor no la mueve (arrastrandoSlider).
        sliderProgreso.setOnMousePressed(e -> arrastrandoSlider = true);
        sliderProgreso.setOnMouseReleased(e -> {
            arrastrandoSlider = false;
            if (reproductor != null) reproductor.seek(Duration.seconds(sliderProgreso.getValue()));
        });

        cargarAudios();
    }

    @FXML
    private void actualizarAudios() {
        cargarAudios();
    }

    private void cargarAudios() {
        lblEstadoAudios.setText("Actualizando...");
        Task<String> tarea = new Task<>() {
            @Override
            protected String call() {
                return api.getJSONAudios();
            }
        };
        tarea.setOnSucceeded(e -> mostrarAudios(tarea.getValue()));
        tarea.setOnFailed(e -> {
            System.err.println("No se pudo cargar las grabaciones: " + tarea.getException());
            lblEstadoAudios.setText("No se pudo cargar la lista.");
        });
        iniciarHilo(tarea, "carga-audios");
    }

    private void mostrarAudios(String json) {
        if (json == null || json.isBlank()) {
            System.err.println("Sin respuesta del backend al pedir las grabaciones.");
            lblEstadoAudios.setText("Sin respuesta del backend (revisa \"Conexion...\").");
            return;
        }
        List<AudioModel> audios;
        try {
            audios = mapper.readValue(json, new TypeReference<List<AudioModel>>() {});
        } catch (JsonProcessingException ex) {
            System.err.println("JSON de audios invalido: " + ex.getMessage());
            lblEstadoAudios.setText("Respuesta invalida del backend.");
            return;
        }
        // Si no hay grabaciones nuevas la tabla se ve igual; este texto muestra que si se actualizo.
        lblEstadoAudios.setText(audios.size() + " grabaciones - actualizado a las "
                + LocalTime.now(ZONA).format(DateTimeFormatter.ofPattern("HH:mm:ss")));
        AudioModel previo = audioSeleccionado();
        Integer idPrevio = (previo == null) ? null : previo.getId();

        // Mas recientes primero; las que no traen fecha quedan al final, en el grupo "Sin fecha".
        audios.sort(Comparator.comparing(AudioModel::getFechaCreacion,
                Comparator.nullsLast(Comparator.<Timestamp>reverseOrder())));
        Map<LocalDate, List<AudioModel>> porDia = new LinkedHashMap<>();
        for (AudioModel audio : audios) {
            porDia.computeIfAbsent(diaDe(audio), d -> new ArrayList<>()).add(audio);
        }

        // La primera vez se abre solo el dia mas reciente; despues se respetan los que abrio el usuario.
        if (primeraCargaAudios && !porDia.isEmpty()) {
            diasAbiertos.add(porDia.keySet().iterator().next());
            primeraCargaAudios = false;
        }

        TreeItem<FilaAudio> raiz = new TreeItem<>();
        TreeItem<FilaAudio> itemPrevio = null;
        for (Map.Entry<LocalDate, List<AudioModel>> grupo : porDia.entrySet()) {
            LocalDate dia = grupo.getKey();
            TreeItem<FilaAudio> itemDia = new TreeItem<>(FilaAudio.dia(dia, grupo.getValue().size()));
            for (AudioModel audio : grupo.getValue()) {
                TreeItem<FilaAudio> item = new TreeItem<>(FilaAudio.grabacion(audio));
                itemDia.getChildren().add(item);
                if (idPrevio != null && idPrevio.equals(audio.getId())) itemPrevio = item;
            }
            itemDia.setExpanded(diasAbiertos.contains(dia));
            itemDia.expandedProperty().addListener((obs, antes, abierto) -> {
                if (abierto) diasAbiertos.add(dia);
                else diasAbiertos.remove(dia);
            });
            raiz.getChildren().add(itemDia);
        }
        tablaAudios.setRoot(raiz);

        // Se vuelve a seleccionar la misma grabacion si sigue en la lista
        if (itemPrevio != null) {
            itemPrevio.getParent().setExpanded(true);
            tablaAudios.getSelectionModel().select(itemPrevio);
        }
    }

    /** La grabacion seleccionada, o null si no hay nada seleccionado o lo seleccionado es un dia. */
    private AudioModel audioSeleccionado() {
        TreeItem<FilaAudio> item = tablaAudios.getSelectionModel().getSelectedItem();
        return (item == null || item.getValue() == null) ? null : item.getValue().audio();
    }

    /** Dia (hora de Hermosillo) en que se grabo el audio; LocalDate.MIN si no trae fecha. */
    private static LocalDate diaDe(AudioModel audio) {
        Timestamp fecha = audio.getFechaCreacion();
        return (fecha == null) ? LocalDate.MIN : fecha.toInstant().atZone(ZONA).toLocalDate();
    }

    private static final String[] DIAS_SEMANA = {"lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo"};
    private static final DateTimeFormatter FORMATO_DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter FORMATO_HORA = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZONA);

    /**
     * Una fila de la tabla de grabaciones: o es un dia (audio == null) o es una grabacion.
     */
    private record FilaAudio(LocalDate dia, int cantidad, AudioModel audio) {
        static FilaAudio dia(LocalDate dia, int cantidad) { return new FilaAudio(dia, cantidad, null); }
        static FilaAudio grabacion(AudioModel audio) { return new FilaAudio(null, 0, audio); }

        boolean esDia() { return audio == null; }

        String textoFecha() {
            if (esDia()) {
                String cuenta = " (" + cantidad + (cantidad == 1 ? " grabacion)" : " grabaciones)");
                if (dia.equals(LocalDate.MIN)) return "Sin fecha" + cuenta;
                String nombre = dia.equals(LocalDate.now(ZONA)) ? "Hoy"
                        : dia.equals(LocalDate.now(ZONA).minusDays(1)) ? "Ayer"
                        : DIAS_SEMANA[dia.getDayOfWeek().getValue() - 1];
                return nombre + " " + FORMATO_DIA.format(dia) + cuenta;
            }
            Timestamp fecha = audio.getFechaCreacion();
            return (fecha == null) ? "-" : FORMATO_HORA.format(fecha.toInstant());
        }

        String textoNombre() { return esDia() ? "" : audio.getNombre(); }
    }

    // ---------- Reproductor ----------

    @FXML
    private void alternarReproduccion() {
        AudioModel seleccionado = audioSeleccionado();
        boolean mismoAudio = seleccionado == null || seleccionado.getId().equals(idCargado);

        if (reproductor != null && mismoAudio) {
            // Ya hay un audio cargado: se alterna pausa / reproduccion
            if (reproductor.getStatus() == MediaPlayer.Status.PLAYING) reproductor.pause();
            else reproductor.play();
        } else if (seleccionado != null) {
            reproducir(seleccionado);
        }
    }

    @FXML
    private void detenerReproduccion() {
        if (reproductor != null) {
            reproductor.stop();
            sliderProgreso.setValue(0);
        }
    }

    private void reproducir(AudioModel audio) {
        liberarReproductor();
        lblAudioActual.setText("Descargando " + audio.getNombre() + " ...");

        // Si el usuario elige otra grabacion mientras esta se descarga, el resultado viejo se descarta.
        final int solicitud = ++contadorSolicitudes;

        Task<Path> tarea = new Task<>() {
            @Override
            protected Path call() throws IOException {
                return obtenerArchivo(audio.getId());
            }
        };
        tarea.setOnSucceeded(e -> {
            if (solicitud != contadorSolicitudes) return;
            Path archivo = tarea.getValue();
            if (archivo == null) {
                lblAudioActual.setText("No se pudo obtener el audio (revisa que el backend este corriendo)");
            } else {
                iniciarReproduccion(audio, archivo);
            }
        });
        tarea.setOnFailed(e -> {
            if (solicitud != contadorSolicitudes) return;
            lblAudioActual.setText("Error al descargar el audio");
            System.err.println("Error al descargar el audio: " + tarea.getException());
        });
        iniciarHilo(tarea, "descarga-audio");
    }

    /** Pide el .wav al backend y lo guarda en una carpeta temporal. Corre en un hilo aparte. */
    private synchronized Path obtenerArchivo(int id) throws IOException {
        Path guardado = audiosDescargados.get(id);
        if (guardado != null && Files.exists(guardado)) {
            return guardado;   // ya se habia descargado antes
        }
        if (carpetaTemporal == null) {
            carpetaTemporal = Files.createTempDirectory("naviwave-audios");
            carpetaTemporal.toFile().deleteOnExit();
        }
        Path destino = carpetaTemporal.resolve("audio_" + id + ".wav");
        if (!api.descargarAudio(id, destino)) {
            return null;
        }
        destino.toFile().deleteOnExit();
        audiosDescargados.put(id, destino);
        return destino;
    }

    private void iniciarReproduccion(AudioModel audio, Path archivo) {
        try {
            Media media = new Media(archivo.toUri().toString());
            reproductor = new MediaPlayer(media);
        } catch (RuntimeException ex) {
            lblAudioActual.setText("No se pudo abrir el audio: " + ex.getMessage());
            return;
        }
        idCargado = audio.getId();
        lblAudioActual.setText(audio.getNombre());

        MediaPlayer jugador = reproductor;
        jugador.setOnReady(() -> {
            sliderProgreso.setDisable(false);
            sliderProgreso.setMax(jugador.getMedia().getDuration().toSeconds());
            sliderProgreso.setValue(0);
            actualizarTiempo(Duration.ZERO);
            jugador.play();
        });
        jugador.currentTimeProperty().addListener((obs, anterior, tiempo) -> {
            if (!arrastrandoSlider) sliderProgreso.setValue(tiempo.toSeconds());
            actualizarTiempo(tiempo);
        });
        jugador.statusProperty().addListener((obs, anterior, estado) ->
                btnPlayPausa.setText(estado == MediaPlayer.Status.PLAYING ? "Pausar" : "Reproducir"));
        jugador.setOnEndOfMedia(() -> {
            jugador.stop();
            sliderProgreso.setValue(0);
        });
        jugador.setOnError(() -> lblAudioActual.setText("Error de audio: " + jugador.getError().getMessage()));
    }

    /** Detiene y libera el reproductor actual (el MediaPlayer usa recursos del sistema). */
    private void liberarReproductor() {
        if (reproductor != null) {
            reproductor.stop();
            reproductor.dispose();
            reproductor = null;
        }
        idCargado = null;
        btnPlayPausa.setText("Reproducir");
        sliderProgreso.setValue(0);
        sliderProgreso.setDisable(true);
        lblTiempo.setText("--:-- / --:--");
    }

    private void actualizarTiempo(Duration actual) {
        Duration total = (reproductor == null) ? Duration.UNKNOWN : reproductor.getTotalDuration();
        lblTiempo.setText(formatoTiempo(actual) + " / " + formatoTiempo(total));
    }

    private String formatoTiempo(Duration duracion) {
        if (duracion == null || duracion.isUnknown() || duracion.isIndefinite()) return "--:--";
        int segundos = (int) duracion.toSeconds();
        return String.format("%02d:%02d", segundos / 60, segundos % 60);
    }

    private String formatearFecha(Timestamp fecha) {
        return (fecha == null) ? "?" : FORMATO_FECHA.format(fecha.toInstant());
    }

    private void iniciarHilo(Task<?> tarea, String nombre) {
        Thread hilo = new Thread(tarea, nombre);
        hilo.setDaemon(true);
        hilo.start();
    }

    // ================= Escucha en vivo =================

    private void configurarAudioVivo() {
        audioVivo = crearClienteAudioVivo();
        sliderVolumen.valueProperty().addListener((obs, anterior, nuevo) -> audioVivo.setVolumen(nuevo.doubleValue()));
    }

    /** Cliente apuntando a la direccion actual. Se vuelve a crear cuando se cambia la conexion. */
    private AudioVivoCliente crearClienteAudioVivo() {
        // El cliente avisa desde hilos de fondo; todo lo que toque la pantalla pasa por Platform.runLater.
        // Los avisos de un cliente viejo (ya reemplazado) se ignoran para que no pisen el estado del nuevo.
        AudioVivoCliente[] este = new AudioVivoCliente[1];
        este[0] = new AudioVivoCliente(
                URI.create(ConfiguracionServidor.wsBase() + "/ws/audio-vivo/oyente"),
                estado -> Platform.runLater(() -> {
                    if (este[0] == audioVivo) mostrarEstadoVivo(estado);
                }),
                nivel -> Platform.runLater(() -> {
                    if (este[0] == audioVivo) barraNivel.setProgress(Math.min(1.0, nivel * 4));
                }),
                mensaje -> Platform.runLater(() -> {
                    if (este[0] == audioVivo) lblEstadoVivo.setText(mensaje);
                }));
        este[0].setVolumen(sliderVolumen.getValue());
        return este[0];
    }

    // ================= Conexion con el backend =================

    @FXML
    private void abrirConexion() {
        String servidorAntes = ConfiguracionServidor.servidor();
        String tokenAntes = ConfiguracionServidor.token();
        if (!DialogoConexion.mostrar(btnConexion.getScene().getWindow())) return;
        if (servidorAntes.equals(ConfiguracionServidor.servidor()) && tokenAntes.equals(ConfiguracionServidor.token())) {
            return;   // se guardo lo mismo que ya habia
        }

        // Audio en vivo: el cliente guarda su direccion, asi que se cambia por uno nuevo
        AudioVivoCliente anterior = audioVivo;
        boolean estabaEscuchando = anterior.isActivo();
        audioVivo = crearClienteAudioVivo();
        if (estabaEscuchando) anterior.desconectar();
        mostrarEstadoVivo(AudioVivoCliente.Estado.DESCONECTADO);
        if (estabaEscuchando) audioVivo.conectar();

        // Barcos y grabaciones del backend nuevo, sin esperar al siguiente refresco
        // Lo que se mostraba era del backend anterior: se limpia lista, mapa y trayectoria
        bloques.clear();
        mmsiSeleccionado = null;
        ultimoJson = "[]";
        enviarBarcosAlMapa();
        limpiarTrayectoria();
        listaBarcos.getChildren().setAll(etiqueta("Conectando con " + ConfiguracionServidor.servidor() + "..."));
        versionFiltro++;
        iniciarCargaBarcos();
        cargarAudios();
    }

    @FXML
    private void alternarEscuchaEnVivo() {
        if (audioVivo.isActivo()) {
            audioVivo.desconectar();
        } else {
            audioVivo.conectar();
        }
    }

    private void mostrarEstadoVivo(AudioVivoCliente.Estado estado) {
        switch (estado) {
            case CONECTANDO -> lblEstadoVivo.setText("Conectando...");
            case ESPERANDO_AUDIO -> lblEstadoVivo.setText("Conectado. Esperando audio...");
            case ESCUCHANDO -> lblEstadoVivo.setText("Escuchando");
            case DESCONECTADO -> lblEstadoVivo.setText("Desconectado");
            case ERROR -> { /* el mensaje del error ya se mostro */ }
        }
        boolean activo = estado == AudioVivoCliente.Estado.CONECTANDO
                || estado == AudioVivoCliente.Estado.ESPERANDO_AUDIO
                || estado == AudioVivoCliente.Estado.ESCUCHANDO;
        btnEscuchar.setText(activo ? "Dejar de escuchar" : "Escuchar en vivo");
        if (!activo) {
            barraNivel.setProgress(0);
        }
    }
}
