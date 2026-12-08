package com.slyblasco.naviwave.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.sql.Timestamp;

/** Una posicion de la trayectoria de un barco. La tabla la crea y llena Python (db_manager.py). */
@Entity
@Table(name = "posiciones")
public class PosicionModel {
    @Id
    @Column(name = "id")
    private Integer id;

    @Column(name = "mmsi")
    private Integer mmsi;

    @Column(name = "lat")
    private Double lat;

    @Column(name = "lon")
    private Double lon;

    @Column(name = "velocidad")
    private Double velocidad;

    @Column(name = "rumbo")
    private Double rumbo;

    @Column(name = "fecha")
    private Timestamp fecha;

    public PosicionModel() {}

    public Integer getId() {return id;}
    public Integer getMmsi() {return mmsi;}
    public Double getLat() {return lat;}
    public Double getLon() {return lon;}
    public Double getVelocidad() {return velocidad;}
    public Double getRumbo() {return rumbo;}
    public Timestamp getFecha() {return fecha;}
}
