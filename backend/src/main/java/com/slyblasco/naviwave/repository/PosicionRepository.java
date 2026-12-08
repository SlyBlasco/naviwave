package com.slyblasco.naviwave.repository;

import com.slyblasco.naviwave.models.PosicionModel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PosicionRepository extends JpaRepository<PosicionModel, Integer> {
    // Las fechas se guardan como texto "yyyy-MM-dd HH:mm:ss" (igual que en barcos), asi que se comparan como texto.
    @Query("SELECT p FROM PosicionModel p WHERE p.mmsi = :mmsi "
            + "AND strftime('%Y-%m-%d %H:%M:%S', p.fecha) > :desdeTexto ORDER BY p.fecha ASC")
    List<PosicionModel> findTrayectoria(@Param("mmsi") Integer mmsi, @Param("desdeTexto") String desdeTexto);
}
