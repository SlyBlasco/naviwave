package com.slyblasco.naviwave.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.sql.Timestamp;

/** Ultimo estado conocido de cada barco. La tabla la crea y llena Python (db_manager.py). */
@Entity
@Table(name = "barcos")
public class BarcoModel {
    @Id
    @Column(name = "mmsi")
    private Integer mmsi;

    // Tipo del ULTIMO MENSAJE AIS recibido (1, 5, 18, ...). El tipo de barco esta en tipoBarco.
    @Column(name = "tipo")
    private String tipo;

    @Column(name = "nombre")
    private String nombre;

    @Column(name = "lat")
    private Double lat;

    @Column(name = "lon")
    private Double lon;

    // Velocidad sobre el fondo, en nudos
    @Column(name = "velocidad")
    private Double velocidad;

    // Rumbo sobre el fondo, en grados (0 = norte)
    @Column(name = "rumbo")
    private Double rumbo;

    // Hacia donde apunta la proa, en grados
    @Column(name = "heading")
    private Integer heading;

    // Codigo ITU del tipo de barco (30 = pesca, 70-79 = carga, 80-89 = tanquero, ...)
    @Column(name = "tipo_barco")
    private Integer tipoBarco;

    @Column(name = "fecha_creacion")
    private Timestamp fechaCreacion;

    @Column(name = "fecha_actualizada")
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
