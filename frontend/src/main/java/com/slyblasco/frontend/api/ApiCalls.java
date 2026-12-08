package com.slyblasco.frontend.api;

import java.nio.file.Path;

public class ApiCalls {

    HttpSync api = new HttpSync();

    public String getJSONBarcos24Horas(){
        return api.apiRequest(ConfiguracionServidor.httpBase() + "/api/barcos/24hours");
    }

    public String getJSONTodosBarcos(){
        return api.apiRequest(ConfiguracionServidor.httpBase() + "/api/barcos");
    }

    /** Posiciones de las ultimas "horas" horas de un barco, de la mas vieja a la mas nueva. */
    public String getJSONTrayectoria(int mmsi, int horas){
        return api.apiRequest(ConfiguracionServidor.httpBase() + "/api/barcos/" + mmsi + "/trayectoria?horas=" + horas);
    }

    public String getJSONAudios(){
        return api.apiRequest(ConfiguracionServidor.httpBase() + "/api/audios");
    }

    /** Descarga el .wav de la grabacion con ese id a "destino". Devuelve true si salio bien. */
    public boolean descargarAudio(int id, Path destino){
        return api.apiDownload(ConfiguracionServidor.httpBase() + "/api/audios/" + id + "/archivo", destino);
    }
}
