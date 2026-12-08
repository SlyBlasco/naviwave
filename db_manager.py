import sqlite3
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
from pathlib import Path
import os

# Ruta de la base de datos. Se define en UN solo lugar: la variable de entorno NAVIWAVE_DB.
# Si no existe, usa naviwave.db en la carpeta desde donde se ejecuta (la raiz del proyecto).
DB_PATH = os.environ.get("NAVIWAVE_DB", "naviwave.db")

ZONA_HORARIA = ZoneInfo("America/Hermosillo")
DIAS_HISTORIAL = 7   # dias que se guardan las posiciones de cada barco (trayectoria)

# Columnas de "barcos" agregadas despues de la version original
COLUMNAS_NUEVAS_BARCOS = [
    ("velocidad", "REAL"),     # nudos (SOG)
    ("rumbo", "REAL"),         # grados sobre el fondo (COG)
    ("heading", "INTEGER"),    # grados hacia donde apunta la proa
    ("tipo_barco", "INTEGER"), # codigo ITU del tipo de barco (pesca, carga, ...); "tipo" es el tipo de MENSAJE AIS
]


def ahora_local():
    return datetime.now(ZONA_HORARIA)


def _corregir_fechas_audios_utc(cursor):
    """Las primeras grabaciones guardaron fecha_creacion en UTC (DEFAULT CURRENT_TIMESTAMP),
    7 h adelantada. El nombre del archivo trae la hora local real en que empezo
    ("NaviWave_156.800MHz_20260717_230922.wav"): si la fecha guardada esta ~7 h despues
    de esa hora, se pasa de UTC a hora local. Las que ya estan bien no se tocan."""
    filas = cursor.execute("SELECT id, nombre, fecha_creacion FROM audios").fetchall()
    corregidas = 0
    for id_audio, nombre, fecha in filas:
        try:
            partes = nombre.split("_")
            inicio = datetime.strptime(partes[2] + "_" + partes[3][:6], "%Y%m%d_%H%M%S")
            guardada = datetime.strptime(str(fecha)[:19], "%Y-%m-%d %H:%M:%S")
        except (IndexError, ValueError):
            continue   # nombre o fecha con otro formato: se deja como esta
        desfase_horas = (guardada - inicio).total_seconds() / 3600
        if 6.5 <= desfase_horas <= 7.5:
            local = guardada.replace(tzinfo=ZoneInfo("UTC")).astimezone(ZONA_HORARIA)
            cursor.execute("UPDATE audios SET fecha_creacion = ? WHERE id = ?",
                           (local.strftime("%Y-%m-%d %H:%M:%S"), id_audio))
            corregidas += 1
    if corregidas:
        print(f"[DB] {corregidas} grabaciones con fecha en UTC pasadas a hora local.")

class GestorBaseDatos:
    def __init__(self):
        self.connection = sqlite3.connect(DB_PATH)
        try:
            # WAL: permite que Spring Boot lea mientras Python escribe.
            # Se guarda en el archivo .db, asi que basta ejecutarlo aqui, donde se crea la base.
            self.connection.execute("PRAGMA journal_mode=WAL;")

            with self.connection:
                cursor = self.connection.cursor()

                cursor.execute("""    
                        CREATE TABLE IF NOT EXISTS audios (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            nombre TEXT NOT NULL,
                            ruta_archivo TEXT NOT NULL,
                            fecha_creacion TIMESTAMP DEFAULT CURRENT_TIMESTAMP          
                        )               
                """)
                #cursor.execute("DROP TABLE IF EXISTS barcos")
                cursor.execute("""
                    CREATE TABLE IF NOT EXISTS barcos (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        tipo INT,
                        mmsi TEXT UNIQUE,
                        nombre TEXT,
                        lat REAL,
                        lon REAL,
                        fecha_creacion TIMESTAMP,
                        fecha_actualizada TIMESTAMP
                    )
                """)

                # Columnas que se agregaron despues: en una base vieja se crean sin perder datos.
                existentes = {fila[1] for fila in cursor.execute("PRAGMA table_info(barcos)")}
                for columna, tipo_sql in COLUMNAS_NUEVAS_BARCOS:
                    if columna not in existentes:
                        cursor.execute(f"ALTER TABLE barcos ADD COLUMN {columna} {tipo_sql}")

                # Historial de posiciones (la trayectoria de cada barco)
                cursor.execute("""
                    CREATE TABLE IF NOT EXISTS posiciones (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        mmsi INTEGER NOT NULL,
                        lat REAL NOT NULL,
                        lon REAL NOT NULL,
                        velocidad REAL,
                        rumbo REAL,
                        fecha TIMESTAMP NOT NULL
                    )
                """)
                cursor.execute("CREATE INDEX IF NOT EXISTS idx_posiciones_mmsi_fecha ON posiciones (mmsi, fecha)")

                # AIS usa lat 91 / lon 181 para "no disponible" y algunos equipos sin GPS mandan 0,0.
                # Se limpian las que se hayan guardado antes como si fueran reales.
                cursor.execute("""
                    UPDATE barcos SET lat = NULL, lon = NULL
                    WHERE lat IS NOT NULL AND (lat > 90 OR lat < -90 OR lon > 180 OR lon < -180 OR (lat = 0 AND lon = 0))
                """)

                _corregir_fechas_audios_utc(cursor)

                # El historial se conserva DIAS_HISTORIAL dias
                limite = (ahora_local() - timedelta(days=DIAS_HISTORIAL)).strftime("%Y-%m-%d %H:%M:%S")
                cursor.execute("DELETE FROM posiciones WHERE fecha < ?", (limite,))

                self.connection.commit()
        except sqlite3.Error as e:
            print(f"[SQL ERR] {e}")
        finally:
            self.connection.close()

    # ----- VOZ ------
    def guardarVoz(self, nombre, ruta):
        """Guarda el nombre y ruta de cada audio en la tabla audios."""

        self.ruta = str(ruta / nombre)
        # Misma hora local que usa saveBarcos
        hora_local = datetime.now(ZoneInfo("America/Hermosillo")).strftime("%Y-%m-%d %H:%M:%S")
        self.connection = sqlite3.connect(DB_PATH)
        try:
            with self.connection:
                cursor = self.connection.cursor()

                cursor.execute('''
                    INSERT INTO audios (nombre, ruta_archivo, fecha_creacion) VALUES (?,?,?)
                ''', (nombre, self.ruta, hora_local))

                self.connection.commit()

        except sqlite3.Error as e:
            print(f"[SQL ERR] {e}")
        finally:
            self.connection.close()

    def listarAudios(self):
        """Devuelve y muestra todos los registros de la tabla audios."""
        try:
            conn = sqlite3.connect(DB_PATH)
            cursor = conn.cursor()
            
            cursor.execute('SELECT id, nombre, fecha_creacion FROM audios ORDER BY fecha_creacion DESC')
            filas = cursor.fetchall()
            
            print(f"\n{'ID':<5} {'Nombre':<40} {'Fecha':<19}")
            print("─" * 65)
            for fila in filas:
                print(f"{fila[0]:<5} {fila[1]:<40} {fila[2]:<19}")
            
            conn.close()
            return filas
        except sqlite3.Error as e:
            print(f"[SQL ERR] {e}")
            return None
        
    # ----- AIS / BARCOS ------

    def saveBarcos(self, barco):
        """Registra un barco por primera vez o actualiza sus datos y su fecha de movimiento"""
        
        hora_local = ahora_local().strftime("%Y-%m-%d %H:%M:%S")

        if isinstance(barco, dict):
            tipo = barco.get('tipo')
            mmsi = barco.get('mmsi')
            nombre = barco.get('nombre')
            lat = barco.get('lat')
            lon = barco.get('lon')
            velocidad = barco.get('velocidad')
            rumbo = barco.get('rumbo')
            heading = barco.get('heading')
            tipo_barco = barco.get('tipo_barco')
        else:
            tipo, mmsi, nombre, lat, lon = barco
            velocidad = rumbo = heading = tipo_barco = None

        # Un nombre vacio no debe borrar el que ya se conocia
        if nombre is not None and not str(nombre).strip():
            nombre = None

        try:
            conn = sqlite3.connect(DB_PATH)
            cursor = conn.cursor()

            # Se busca si el barco ya fue registrado antes
            cursor.execute("SELECT id FROM barcos WHERE mmsi = ?", (mmsi,))
            registro_existente = cursor.fetchone()

            if registro_existente:
                # SI YA EXISTE: Se actualiza datos y SOLO la fecha_actualizada.
                # Cada dato solo se reemplaza si el mensaje lo trae (COALESCE): un mensaje de nombre
                # no borra la posicion, ni uno de posicion borra el nombre.
                cursor.execute('''
                    UPDATE barcos
                    SET tipo = ?,
                        nombre = COALESCE(?, nombre),
                        lat = COALESCE(?, lat),
                        lon = COALESCE(?, lon),
                        velocidad = COALESCE(?, velocidad),
                        rumbo = COALESCE(?, rumbo),
                        heading = COALESCE(?, heading),
                        tipo_barco = COALESCE(?, tipo_barco),
                        fecha_actualizada = ?
                    WHERE mmsi = ?
                ''', (tipo, nombre, lat, lon, velocidad, rumbo, heading, tipo_barco, hora_local, mmsi))
            else:
                # SI ES NUEVO: Se inserta la fila y se asigna la misma hora a ambos campos
                cursor.execute('''
                    INSERT INTO barcos (tipo, mmsi, nombre, lat, lon, velocidad, rumbo, heading, tipo_barco,
                                        fecha_creacion, fecha_actualizada)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ''', (tipo, mmsi, nombre, lat, lon, velocidad, rumbo, heading, tipo_barco, hora_local, hora_local))

            # Cada posicion valida se agrega al historial (trayectoria)
            if lat is not None and lon is not None:
                cursor.execute('''
                    INSERT INTO posiciones (mmsi, lat, lon, velocidad, rumbo, fecha) VALUES (?, ?, ?, ?, ?, ?)
                ''', (int(mmsi), lat, lon, velocidad, rumbo, hora_local))

            conn.commit()
            
        except sqlite3.Error as e:
            print(f"[SQL ERR] {e}")
        finally:
            conn.close()

    def listarBarcos(self):
        """Devuelve y muestra todos los registros de la tabla barcos."""
        try:
            conn = sqlite3.connect(DB_PATH)
            cursor = conn.cursor()
            
            cursor.execute('SELECT id, mmsi, nombre, lat, lon FROM barcos ORDER BY fecha_creacion DESC')
            filas = cursor.fetchall()
            
            print(f"\n{'ID':<5} {'MMSI':<19} {'Lat':<30} {'Lon':<30}")
            print("─" * 65)
            for fila in filas:
                print(f"{fila[0]:<5} {fila[1]:<19} {fila[3]:<30} {fila[4]:<30}")

            conn.close()
            return filas
        except sqlite3.Error as e:
            print(f"[SQL ERR] {e}")
            return None
        
    def eliminarBarcos(self):
        try:
            conn = sqlite3.connect(DB_PATH)
            cursor = conn.cursor()

            # Elimina todos los registros
            cursor.execute('DELETE FROM barcos;')
            
            # Reinicia el contador de autoincremento
            cursor.execute("DELETE FROM sqlite_sequence WHERE name='barcos';")

            conn.commit()

            conn.close()
        except sqlite3.Error as e:
            print(f"[SQL ERROR] {e}")