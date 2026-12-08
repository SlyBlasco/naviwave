package com.slyblasco.frontend.models;

/** Convierte el codigo AIS del tipo de barco (ITU-R M.1371, mensajes 5, 19 y 24) en texto. */
public final class TiposBarco {

    private TiposBarco() {
    }

    public static String describir(Integer codigo) {
        if (codigo == null || codigo <= 0) return null;
        int c = codigo;
        if (c >= 20 && c <= 29) return "Ala en efecto suelo (WIG)";
        if (c >= 40 && c <= 49) return "Alta velocidad";
        if (c >= 60 && c <= 69) return "Pasajeros";
        if (c >= 70 && c <= 79) return "Carga";
        if (c >= 80 && c <= 89) return "Tanquero";
        if (c >= 90 && c <= 99) return "Otro";
        return switch (c) {
            case 30 -> "Pesca";
            case 31, 32 -> "Remolcando";
            case 33 -> "Dragado";
            case 34 -> "Buceo";
            case 35 -> "Militar";
            case 36 -> "Velero";
            case 37 -> "Recreo";
            case 50 -> "Practico";
            case 51 -> "Busqueda y rescate";
            case 52 -> "Remolcador";
            case 53 -> "Servicio de puerto";
            case 54 -> "Anticontaminacion";
            case 55 -> "Autoridad";
            case 58 -> "Medico";
            default -> "Codigo " + c;
        };
    }
}
