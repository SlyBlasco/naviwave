package com.slyblasco.frontend.models;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.sql.Timestamp;

// ignoreUnknown: si el backend agrega datos nuevos, la pantalla vieja no se rompe
@JsonIgnoreProperties(ignoreUnknown = true)
public class BarcoModel {

    private Integer mmsi;

    // Tipo del ultimo MENSAJE AIS (1, 5, 18, ...), no el tipo de barco (ese es tipoBarco)
    private String tipo;

    private String nombre;

    private Double lat;

    private Double lon;

    private Double velocidad;   // nudos

    private Double rumbo;       // grados sobre el fondo

    private Integer heading;    // grados hacia donde apunta la proa

    private Integer tipoBarco;  // codigo ITU (ver TiposBarco)

    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd HH:mm:ss")
    private Timestamp fechaCreacion;

    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd HH:mm:ss")
    private Timestamp fechaActualizada;

    //Constructor vacio
    public BarcoModel() {}

    //Getters y Setters
    public Integer getMmsi() {return mmsi;}
    public void setMmsi(Integer mmsi) {this.mmsi = mmsi;}

    public String getTipo() {return tipo;}
    public void setTipo(String tipo) {this.tipo = tipo;}

    public String getNombre() {return nombre;}
    public void setNombre(String nombre) {this.nombre = nombre;}

    public Double getLat() {return lat;}
    public void setLat(Double lat) {this.lat = lat;}

    public Double getLon() {return lon;}
    public void setLon(Double lon) {this.lon = lon;}

    public Double getVelocidad() {return velocidad;}
    public void setVelocidad(Double velocidad) {this.velocidad = velocidad;}

    public Double getRumbo() {return rumbo;}
    public void setRumbo(Double rumbo) {this.rumbo = rumbo;}

    public Integer getHeading() {return heading;}
    public void setHeading(Integer heading) {this.heading = heading;}

    public Integer getTipoBarco() {return tipoBarco;}
    public void setTipoBarco(Integer tipoBarco) {this.tipoBarco = tipoBarco;}

    public Timestamp getFechaCreacion() {return fechaCreacion;}
    public void setFechaCreacion(Timestamp fechaCreacion) {this.fechaCreacion = fechaCreacion;}

    public Timestamp getFechaActualizada() { return fechaActualizada; }
    public void setFechaActualizada(Timestamp fechaActualizada) { this.fechaActualizada = fechaActualizada; }
}
