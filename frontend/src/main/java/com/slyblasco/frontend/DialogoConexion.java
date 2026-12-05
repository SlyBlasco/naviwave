package com.slyblasco.frontend;

import com.slyblasco.frontend.api.ConfiguracionServidor;
import com.slyblasco.frontend.api.HttpSync;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.stage.Window;

import java.io.IOException;

/**
 * Ventana para escribir la direccion del backend y el token, probarlos y guardarlos
 * (se guardan en naviwave.properties, asi que se recuerdan para la siguiente vez).
 */
public final class DialogoConexion {

    private static final String ESTILO_OK = "-fx-text-fill: #2e7d32;";
    private static final String ESTILO_ERROR = "-fx-text-fill: #c62828;";
    private static final String ESTILO_NEUTRO = "-fx-text-fill: #555555;";

    private DialogoConexion() {
    }

    /** Muestra el dialogo y espera. Devuelve true si se guardo una configuracion nueva. */
    public static boolean mostrar(Window dueno) {
        Dialog<ButtonType> dialogo = new Dialog<>();
        dialogo.initOwner(dueno);
        dialogo.setTitle("Conexion con el backend");
        dialogo.setHeaderText("Donde esta el backend de NaviWave");

        ButtonType guardar = new ButtonType("Guardar", ButtonBar.ButtonData.OK_DONE);
        dialogo.getDialogPane().getButtonTypes().addAll(guardar, ButtonType.CANCEL);

        // ---- Campos ----
        TextField campoServidor = new TextField(ConfiguracionServidor.servidor());
        campoServidor.setPromptText("192.168.1.50:8080");

        // El token se escribe oculto; con "Mostrar" se ve. Los dos campos comparten el mismo texto.
        PasswordField tokenOculto = new PasswordField();
        TextField tokenVisible = new TextField();
        tokenVisible.textProperty().bindBidirectional(tokenOculto.textProperty());
        tokenOculto.setText(ConfiguracionServidor.token());
        tokenOculto.setPromptText("(vacio si el backend esta en esta computadora)");
        tokenVisible.setPromptText(tokenOculto.getPromptText());
        CheckBox mostrarToken = new CheckBox("Mostrar");
        tokenVisible.visibleProperty().bind(mostrarToken.selectedProperty());
        tokenVisible.managedProperty().bind(mostrarToken.selectedProperty());
        tokenOculto.visibleProperty().bind(mostrarToken.selectedProperty().not());
        tokenOculto.managedProperty().bind(mostrarToken.selectedProperty().not());
        StackPane campoToken = new StackPane(tokenOculto, tokenVisible);

        Hyperlink usarLocal = new Hyperlink("Usar esta computadora (" + ConfiguracionServidor.POR_DEFECTO + ")");
        usarLocal.setPadding(Insets.EMPTY);
        usarLocal.setOnAction(e -> campoServidor.setText(ConfiguracionServidor.POR_DEFECTO));

        Label ayuda = new Label("El token solo hace falta si el backend esta en otra computadora: "
                + "es el mismo valor que la variable NAVIWAVE_TOKEN de esa computadora.");
        ayuda.setWrapText(true);
        ayuda.setStyle(ESTILO_NEUTRO);

        Label resultado = new Label();
        resultado.setWrapText(true);
        Button probar = new Button("Probar conexion");
        probar.setOnAction(e -> probar(campoServidor.getText(), tokenOculto.getText(), probar, resultado));
        HBox filaProbar = new HBox(10, probar, resultado);
        HBox.setHgrow(resultado, Priority.ALWAYS);

        GridPane rejilla = new GridPane();
        rejilla.setHgap(10);
        rejilla.setVgap(10);
        rejilla.setPadding(new Insets(16));
        ColumnConstraints etiquetas = new ColumnConstraints();
        ColumnConstraints campos = new ColumnConstraints(320);
        campos.setHgrow(Priority.ALWAYS);
        rejilla.getColumnConstraints().addAll(etiquetas, campos, new ColumnConstraints());
        rejilla.addRow(0, new Label("Servidor (IP:puerto)"), campoServidor);
        rejilla.add(usarLocal, 1, 1);
        rejilla.addRow(2, new Label("Token"), campoToken, mostrarToken);
        rejilla.add(ayuda, 0, 3, 3, 1);
        rejilla.add(filaProbar, 0, 4, 3, 1);
        dialogo.getDialogPane().setContent(rejilla);
        dialogo.getDialogPane().setPrefWidth(560);

        // ---- Guardar: se valida antes de cerrar; si algo falla el dialogo sigue abierto ----
        Node botonGuardar = dialogo.getDialogPane().lookupButton(guardar);
        botonGuardar.addEventFilter(ActionEvent.ACTION, evento -> {
            String error = ConfiguracionServidor.validarServidor(campoServidor.getText());
            if (error != null) {
                mostrarResultado(resultado, error, false);
                evento.consume();
                return;
            }
            try {
                ConfiguracionServidor.guardar(campoServidor.getText(), tokenOculto.getText());
            } catch (IOException | IllegalArgumentException ex) {
                mostrarResultado(resultado, "No se pudo guardar: " + ex.getMessage(), false);
                evento.consume();
            }
        });

        campoServidor.requestFocus();
        return dialogo.showAndWait().filter(boton -> boton == guardar).isPresent();
    }

    /** Prueba la direccion y el token escritos (sin guardarlos) en un hilo aparte. */
    private static void probar(String servidor, String token, Button probar, Label resultado) {
        String error = ConfiguracionServidor.validarServidor(servidor);
        if (error != null) {
            mostrarResultado(resultado, error, false);
            return;
        }
        String limpio = ConfiguracionServidor.limpiar(servidor);
        probar.setDisable(true);
        mostrarResultado(resultado, "Probando " + limpio + " ...", null);

        Task<String> tarea = new Task<>() {
            @Override
            protected String call() {
                return HttpSync.probarConexion(limpio, token);
            }
        };
        tarea.setOnSucceeded(e -> {
            probar.setDisable(false);
            String texto = tarea.getValue();
            mostrarResultado(resultado, texto, texto.startsWith("Conexion correcta"));
        });
        tarea.setOnFailed(e -> {
            probar.setDisable(false);
            mostrarResultado(resultado, "Error al probar: " + tarea.getException().getMessage(), false);
        });
        Thread hilo = new Thread(tarea, "probar-conexion");
        hilo.setDaemon(true);
        hilo.start();
    }

    /** ok: true = verde, false = rojo, null = gris. */
    private static void mostrarResultado(Label etiqueta, String texto, Boolean ok) {
        etiqueta.setText(texto);
        etiqueta.setStyle(ok == null ? ESTILO_NEUTRO : (ok ? ESTILO_OK : ESTILO_ERROR));
    }
}
