package com.slyblasco.naviwave.controllers;

import com.slyblasco.naviwave.models.BarcoModel;
import com.slyblasco.naviwave.models.PosicionModel;
import com.slyblasco.naviwave.repository.BarcoRepository;
import com.slyblasco.naviwave.repository.PosicionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@RestController
@RequestMapping("/api/barcos")
public class BarcoController {
    private static final ZoneId ZONA = ZoneId.of("America/Hermosillo");
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    // La trayectoria se guarda 7 dias (DIAS_HISTORIAL en db_manager.py)
    private static final int MAX_HORAS_TRAYECTORIA = 7 * 24;

    @Autowired
    private BarcoRepository barcoRepository;

    @Autowired
    private PosicionRepository posicionRepository;

    @GetMapping
    public List<BarcoModel> obtenerTodosBarcos() {
        return barcoRepository.findAll();
    }


    @GetMapping("/24hours")
    public List<BarcoModel> obtenerBarcos24Horas() {
        LocalDateTime hace24horas = LocalDateTime.now(ZONA).minusHours(24);

        DateTimeFormatter formato = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        String fechaTexto = hace24horas.format(formato);

        System.out.println("=== DEPURACIÓN SQLITE ===");
        System.out.println("Texto enviado a BD: " + fechaTexto);

        return barcoRepository.findRecientesSQLite(fechaTexto);
    }

    // GET /api/barcos/345070123/trayectoria?horas=24 -> posiciones de ese barco, de la mas vieja a la mas nueva
    @GetMapping("/{mmsi}/trayectoria")
    public List<PosicionModel> obtenerTrayectoria(@PathVariable Integer mmsi,
                                                  @RequestParam(defaultValue = "24") int horas) {
        int horasValidas = Math.max(1, Math.min(horas, MAX_HORAS_TRAYECTORIA));
        String desde = LocalDateTime.now(ZONA).minusHours(horasValidas).format(FORMATO);
        return posicionRepository.findTrayectoria(mmsi, desde);
    }

}
