import os
import sys
from pathlib import Path

# 1. CONFIGURACIÓN DE DRIVERS
dll_path = str(Path(__file__).parent.absolute())
if sys.platform == 'win32':
    try:
        os.add_dll_directory(dll_path)
        os.environ['PATH'] = dll_path + os.pathsep + os.environ['PATH']
    except Exception as e:
        print(f"Error configurando DLLs: {e}")

import numpy as np
from scipy import signal
from rtlsdr import RtlSdr
from rtlsdr.librtlsdr import librtlsdr
import sounddevice as sd
import soundfile as sf
import threading
import queue
import time
from datetime import datetime
from pyais import decode
from pyais.util import SixBitNibleEncoder
from db_manager import GestorBaseDatos

try:
    from websockets.sync.client import connect as websocket_connect
except ImportError:          # sin el paquete el radio funciona igual, solo sin audio en vivo
    websocket_connect = None

# --- PARÁMETROS ---
FRECUENCIA_CENTRAL  = 156_800_000
FRECUENCIA_AIS_A    = 161_975_000   # canal AIS 1 (A)
FRECUENCIA_AIS_B    = 162_025_000   # canal AIS 2 (B)
FRECUENCIA_AIS_CENTRO = (FRECUENCIA_AIS_A + FRECUENCIA_AIS_B) // 2   # 162.000 MHz: se escuchan A y B a la vez
SAMPLE_RATE         = 256_000
GANANCIA            = 15
AUDIO_RATE          = 48_000
# Para la voz, el RTL-SDR se sintoniza 64 kHz (fs/4) POR DEBAJO del canal y el canal se baja a
# 0 Hz digitalmente: la espiga DC del dongle queda fuera del canal (ver ProcesadorNaviWave).
DESPLAZAMIENTO_VOZ_HZ = SAMPLE_RATE // 4

# --- REPARTO DE TIEMPO ENTRE VOZ Y AIS (un solo receptor: se turnan) ---
BLOQUE_MUESTRAS            = 16384                          # muestras que se leen en cada vuelta
SEGUNDOS_POR_BLOQUE        = BLOQUE_MUESTRAS / SAMPLE_RATE  # 0.064 s
SEGUNDOS_SILENCIO_PARA_AIS = 11.2   # sin senal en voz durante este tiempo -> salta a escuchar barcos
SEGUNDOS_EN_AIS            = 3.2    # tiempo escuchando barcos antes de volver a voz

# Indice del RTL-SDR USB conectado a esta maquina (0 = el primero que se encuentre)
RTL_DEVICE_INDEX    = 0

# Audio en vivo: el backend corre en esta misma computadora (la puerta del emisor solo acepta
# conexiones locales). Se puede cambiar el puerto con la variable de entorno NAVIWAVE_BACKEND.
URL_EMISOR_AUDIO    = f"ws://{os.environ.get('NAVIWAVE_BACKEND', '127.0.0.1:8080')}/ws/audio-vivo/emisor"

# Tasa interna para AIS: 8 muestras exactas por bit a 9600 baud
# 256000 * 3/10 = 76800 (resampler racional dentro de ProcesadorAIS)
AIS_FS  = 76_800
AIS_SPS = 8          # muestras por símbolo = 76800/9600

def buscar_dispositivos_rtl():
    """Devuelve una lista de (indice, nombre, serial) de los RTL-SDR conectados por USB."""
    dispositivos = []
    total = librtlsdr.rtlsdr_get_device_count()
    try:
        seriales = RtlSdr.get_device_serial_addresses()
    except Exception:
        seriales = []
    for i in range(total):
        nombre = librtlsdr.rtlsdr_get_device_name(i)
        if isinstance(nombre, bytes):
            nombre = nombre.decode(errors='replace')
        serial = seriales[i] if i < len(seriales) else '?'
        dispositivos.append((i, nombre, serial))
    return dispositivos


def configurar_ganancia(sdr, valor):
    """Aplica ganancia manual (voz) o automatica + AGC del RTL2832U (AIS)."""
    if valor == 'auto':
        sdr.gain = 'auto'          # ganancia del sintonizador en automatico
        sdr.set_agc_mode(True)     # AGC interno encendido, maximiza la captura AIS
    else:
        sdr.set_agc_mode(False)    # AGC apagado, vital para que la voz no se sature
        sdr.gain = valor           # ganancia manual (dB)


def abrir_sdr():
    """Busca el RTL-SDR conectado a esta maquina, lo abre y lo configura."""
    dispositivos = buscar_dispositivos_rtl()
    if not dispositivos:
        raise RuntimeError("No se encontro ningun RTL-SDR conectado por USB")
    for i, nombre, serial in dispositivos:
        print(f"[RTL] Dispositivo {i}: {nombre} (serial {serial})")
    if RTL_DEVICE_INDEX >= len(dispositivos):
        raise RuntimeError(f"RTL_DEVICE_INDEX={RTL_DEVICE_INDEX} fuera de rango ({len(dispositivos)} encontrados)")

    sdr = RtlSdr(device_index=RTL_DEVICE_INDEX)
    sdr.sample_rate = SAMPLE_RATE
    sdr.center_freq = FRECUENCIA_CENTRAL - DESPLAZAMIENTO_VOZ_HZ
    configurar_ganancia(sdr, GANANCIA)
    print(f"[RTL] Usando dispositivo {RTL_DEVICE_INDEX}: {dispositivos[RTL_DEVICE_INDEX][1]}")
    return sdr

def _valor(barco, campo, no_disponible=None, minimo=None, maximo=None):
    """Lee un campo del mensaje AIS; devuelve None si falta o trae el codigo de 'no disponible'."""
    valor = getattr(barco, campo, None)
    if valor is None:
        return None
    try:
        valor = float(valor)
    except (TypeError, ValueError):
        return None
    if no_disponible is not None and valor >= no_disponible:
        return None
    if (minimo is not None and valor < minimo) or (maximo is not None and valor > maximo):
        return None
    return valor


def extraer_datos_barco(barco) -> dict:
    """
    Saca de un mensaje AIS decodificado los datos que se guardan, ya limpios.
    AIS usa valores especiales para 'no disponible' (lat 91, lon 181, velocidad 102.3,
    rumbo 360, proa 511); esos se convierten en None para no guardarlos como reales.
    """
    lat = _valor(barco, 'lat', minimo=-90, maximo=90)
    lon = _valor(barco, 'lon', minimo=-180, maximo=180)
    # Sin GPS algunos equipos mandan 0,0 (un punto en el Atlantico frente a Africa)
    if lat is None or lon is None or (lat == 0 and lon == 0):
        lat = lon = None

    heading = _valor(barco, 'heading', no_disponible=360)   # 511 = no disponible
    nombre = getattr(barco, 'shipname', None)
    nombre = nombre.strip() if isinstance(nombre, str) and nombre.strip() else None
    tipo_barco = _valor(barco, 'ship_type', minimo=1, maximo=99)   # 0 = no disponible

    return {
        "tipo": getattr(barco, 'msg_type', None),      # tipo de MENSAJE AIS (1, 5, 18, ...)
        "mmsi": getattr(barco, 'mmsi', None),
        "nombre": nombre,
        "lat": lat,
        "lon": lon,
        "velocidad": _valor(barco, 'speed', no_disponible=102.3),   # nudos
        "rumbo": _valor(barco, 'course', no_disponible=360),        # grados
        "heading": int(heading) if heading is not None else None,
        "tipo_barco": int(tipo_barco) if tipo_barco is not None else None,
    }


class EmisorAudioVivo:
    """
    Manda al backend el audio que se esta escuchando, para el boton "Escuchar en vivo" de la pantalla.

    Formato (el que espera AudioVivoHub del backend): PCM 16 bits con signo, mono, 48 kHz,
    little-endian, un mensaje binario por bloque de 64 ms (3072 muestras).

    Corre en su propio hilo: si el backend no esta prendido o se cae, el radio sigue funcionando
    igual, el audio de ese momento se descarta y se reintenta la conexion cada pocos segundos.
    """

    _REINTENTO_SEGUNDOS = 3

    def __init__(self, url):
        self.url = url
        self.cola = queue.Queue(maxsize=32)   # ~2 s; si se llena se descarta audio, nunca se atrasa
        self.conectado = False
        self._activo = websocket_connect is not None
        if not self._activo:
            print("[VIVO] Falta el paquete 'websockets': el audio en vivo queda desactivado.")
            return
        self.hilo = threading.Thread(target=self._trabajador, name="emisor-audio-vivo", daemon=True)
        self.hilo.start()

    def enviar(self, audio):
        """Recibe el audio en float (-1..1) tal como se reproduce. Nunca bloquea."""
        if not self._activo or not self.conectado:
            return
        pcm = (np.clip(audio, -1.0, 1.0) * 32767).astype('<i2').tobytes()
        try:
            self.cola.put_nowait(pcm)
        except queue.Full:
            pass

    def cerrar(self):
        self._activo = False
        try:
            self.cola.put_nowait(None)
        except queue.Full:
            pass

    def _trabajador(self):
        avisado = False
        while self._activo:
            try:
                with websocket_connect(self.url, open_timeout=3, close_timeout=1) as ws:
                    self.conectado = True
                    avisado = False
                    print(f"\n[VIVO] Conectado al backend: {self.url}")
                    while self._activo:
                        pcm = self.cola.get()
                        if pcm is None:
                            break
                        ws.send(pcm)
            except Exception as e:
                if not avisado:
                    print(f"\n[VIVO] Sin conexion al backend ({type(e).__name__}); se reintenta cada "
                          f"{self._REINTENTO_SEGUNDOS} s sin detener el radio.")
                    avisado = True
            finally:
                if self.conectado:
                    print("\n[VIVO] Desconectado del backend")
                self.conectado = False
                # Lo que quedo en la cola ya es viejo
                while not self.cola.empty():
                    try:
                        self.cola.get_nowait()
                    except queue.Empty:
                        break
            if self._activo:
                time.sleep(self._REINTENTO_SEGUNDOS)


class SDRPerdido(Exception):
    """El RTL-SDR dejo de entregar muestras (se desconecto o fallo el USB)."""


class LectorSDR:
    """
    Lee el RTL-SDR en su propio hilo, con lectura asincrona de librtlsdr (varios buffers USB
    en vuelo), y entrega los bloques por una cola.

    Antes se leia con read_samples() dentro del ciclo principal: mientras se procesaba el
    bloque o se esperaba a la bocina, nadie leia el USB y esas muestras se perdian. El audio
    salia con huecos y la bocina se quedaba sin datos (entrecortado).
    """

    _MAX_BLOQUES_EN_COLA = 64     # ~4 s; si el ciclo principal se atrasa mas, se tira lo mas viejo
    _BLOQUES_TRAS_SINTONIZAR = 2  # bloques que se descartan mientras el sintonizador se asienta

    def __init__(self, sdr, bloque):
        self.sdr = sdr
        self.bloque = bloque
        self.cola = queue.Queue(maxsize=self._MAX_BLOQUES_EN_COLA)
        self.perdidos = 0             # bloques tirados por cola llena
        self._error = None
        self._descartar = 0
        self._cerrando = False
        self._candado = threading.Lock()
        self.hilo = threading.Thread(target=self._trabajador, name="lector-sdr", daemon=True)
        self.hilo.start()

    def _trabajador(self):
        try:
            self.sdr.read_samples_async(self._al_recibir, self.bloque)
            if not self._cerrando:
                self._error = SDRPerdido("la lectura del RTL-SDR termino sola")
        except Exception as e:
            self._error = SDRPerdido(str(e))
        self._poner(None)   # despierta a leer()

    def _al_recibir(self, muestras, _contexto):
        # Con el candado: un bloque de la frecuencia anterior no se puede colar despues de
        # que sintonizar() vacio la cola.
        with self._candado:
            if self._descartar > 0:
                self._descartar -= 1
                return
            self._poner(np.asarray(muestras, dtype=np.complex64))

    def _poner(self, elemento):
        try:
            self.cola.put_nowait(elemento)
        except queue.Full:
            try:
                self.cola.get_nowait()
                self.perdidos += 1
            except queue.Empty:
                pass
            self.cola.put_nowait(elemento)

    def leer(self, timeout=3.0):
        """Siguiente bloque de muestras IQ. Lanza SDRPerdido si el dongle ya no responde."""
        try:
            bloque = self.cola.get(timeout=timeout)
        except queue.Empty:
            raise SDRPerdido(f"el RTL-SDR no entrego muestras en {timeout:.0f} s")
        if bloque is None:
            raise self._error or SDRPerdido("lector cerrado")
        return bloque

    def sintonizar(self, frecuencia, ganancia):
        """Cambia frecuencia y ganancia sin parar la lectura y descarta lo que ya estaba en cola."""
        self.sdr.center_freq = frecuencia
        configurar_ganancia(self.sdr, ganancia)
        with self._candado:
            while True:
                try:
                    self.cola.get_nowait()
                except queue.Empty:
                    break
            self._descartar = self._BLOQUES_TRAS_SINTONIZAR

    def cerrar(self):
        self._cerrando = True
        try:
            self.sdr.cancel_read_async()
        except Exception:
            pass
        self.hilo.join(timeout=3)


class GrabadorFondo:
    def __init__(self, sample_rate):
        self.sr = sample_rate
        self.cola = queue.Queue()
        self.archivo_actual = None
        self.grabaciones_dir = Path(__file__).parent / "grabaciones"
        self.grabaciones_dir.mkdir(parents=True, exist_ok=True)
        self.hilo = threading.Thread(target=self._trabajador, daemon=True)
        self.hilo.start()

    def iniciar(self, frecuencia):
        timestamp = datetime.now().strftime("%Y%m%d_%H%M%S")
        self.nombre = f"NaviWave_{frecuencia/1e6:.3f}MHz_{timestamp}.wav"
        self.cola.put(("INICIAR", self.nombre))

    def grabar(self, audio):
        self.cola.put(("AUDIO", audio))

    def detener(self):
        self.cola.put(("DETENER", None))

    def _trabajador(self):
        # Instancia global de gestor de BD
        db_gestor = GestorBaseDatos()
        while True:
            comando, payload = self.cola.get()
            if comando == "INICIAR":
                if self.archivo_actual is None:
                    self.ruta = str(self.grabaciones_dir / payload)
                    self.archivo_actual = sf.SoundFile(
                        self.ruta, mode='w', samplerate=self.sr, channels=1
                    )
                    print(f"\n[REC 🔴] Grabando en: {payload}")
            elif comando == "AUDIO":
                if self.archivo_actual is not None:
                    self.archivo_actual.write(payload)
            elif comando == "DETENER":
                if self.archivo_actual is not None:
                    self.archivo_actual.close()
                    self.archivo_actual = None
                    db_gestor.guardarVoz(nombre=self.nombre, ruta=self.grabaciones_dir)
                    print("\n[REC ⏹️] Archivo guardado correctamente.")
            self.cola.task_done()


class SquelchAdaptativo:
    """Squelch con piso de ruido que se adapta y con histeresis: abre a piso + margen_db y,
    ya abierto, solo cierra si baja de piso + margen_cierre_db. Sin histeresis, una senal
    que ronda el umbral abre y cierra cada bloque (64 ms) y la voz sale entrecortada.
    La potencia es la de DENTRO del canal (ProcesadorNaviWave), no la de toda la banda."""

    def __init__(self, margen_db, margen_cierre_db=None, piso_inicial=None):
        self.piso_ruido = piso_inicial
        self.margen = margen_db
        self.margen_cierre = margen_db / 2 if margen_cierre_db is None else margen_cierre_db
        self.abierto = False
        self.alpha_bajada = 0.1
        self.alpha_subida = 0.01
        self.alpha_bloqueo = 0.001

    def evaluar(self, pwr_actual):
        if self.piso_ruido is None:          # primer bloque: se toma como piso
            self.piso_ruido = pwr_actual
        margen = self.margen_cierre if self.abierto else self.margen
        umbral_disparo = self.piso_ruido + margen
        senal_activa = pwr_actual > umbral_disparo
        self.abierto = senal_activa

        if not senal_activa:
            if pwr_actual < self.piso_ruido:
                self.piso_ruido = (1 - self.alpha_bajada) * self.piso_ruido + self.alpha_bajada * pwr_actual
            else:
                self.piso_ruido = (1 - self.alpha_subida) * self.piso_ruido + self.alpha_subida * pwr_actual
        else:
            self.piso_ruido = (1 - self.alpha_bloqueo) * self.piso_ruido + self.alpha_bloqueo * pwr_actual

        return senal_activa, self.piso_ruido, umbral_disparo


class ProcesadorNaviWave:
    """
    Demodulador FM de voz (VHF marino / radio de dos vias) con estado entre bloques.

    Cadena: mezclador fs/4 -> filtro de canal +-8 kHz -> /4 (64 kHz) -> discriminador
    -> remuestreo x3/4 (48 kHz) -> de-enfasis 750 us -> pasabanda 300-3000 Hz -> ganancia fija.

    - El RTL-SDR se sintoniza DESPLAZAMIENTO_VOZ_HZ por debajo del canal: asi la espiga DC del
      dongle queda fuera del canal. (Antes se sintonizaba encima y se restaba el promedio de
      cada bloque, lo que borraba la portadora en las pausas de la voz y salia puro ruido.)
    - Todos los filtros guardan su estado: no hay chasquidos cada 64 ms en los bordes del bloque.
    - Ganancia FIJA: antes cada bloque se normalizaba a su maximo y el volumen "bombeaba".
    - De-enfasis de 750 us (radio de dos vias), no 75 us (FM comercial).
    - El pasabanda quita el tono subaudible CTCSS (< 250 Hz) y el desvio de frecuencia del dongle.

    procesar() devuelve (audio float32 a audio_sr, potencia del canal en dB).
    """

    _DECIMACION = 4                  # 256 kHz -> 64 kHz despues del filtro de canal
    _DESVIACION_REFERENCIA_HZ = 3000 # voz tipica: esta desviacion sale con amplitud NIVEL_AUDIO
    _NIVEL_AUDIO = 0.4

    def __init__(self, sr, audio_sr):
        self.sr = sr
        self.audio_sr = audio_sr
        fs_canal = sr // self._DECIMACION                      # 64 kHz
        if fs_canal * 3 // 4 != audio_sr or DESPLAZAMIENTO_VOZ_HZ * 4 != sr:
            raise ValueError("ProcesadorNaviWave espera sr=256 kHz, audio 48 kHz y desplazamiento fs/4")

        # Mezclador de fs/4: e^{-j*pi*n/2} = 1, -j, -1, j. Con bloques multiplos de 4 la fase
        # queda continua sin llevar cuenta.
        self._mezclador = np.array([1, -1j, -1, 1j], dtype=np.complex64)

        # Filtro de canal (+-8 kHz: 5 kHz de desviacion + 3 kHz de voz) y antialias para /4
        self._b_canal = signal.firwin(129, 8000, fs=sr)
        self._zi_canal = np.zeros(len(self._b_canal) - 1, dtype=np.complex128)
        self._ultima_iq = None

        # Remuestreo 64 kHz -> 48 kHz con estado: x3, FIR a 192 kHz, /4
        self._b_rs = signal.firwin(96, 6000, fs=fs_canal * 3) * 3
        self._zi_rs = np.zeros(len(self._b_rs) - 1)
        self._fase_rs = 0

        # De-enfasis 750 us, con ganancia 1 a 1 kHz
        alpha = 1.0 / (1.0 + 750e-6 * audio_sr)
        b_de, a_de = [alpha], [1.0, -(1.0 - alpha)]
        _, h = signal.freqz(b_de, a_de, worN=[1000], fs=audio_sr)
        self._b_de, self._a_de = np.array(b_de) / abs(h[0]), a_de
        self._zi_de = np.zeros(1)

        # Pasabanda de voz 300-3000 Hz
        self._sos_voz = signal.butter(4, [300, 3000], btype='bandpass', fs=audio_sr, output='sos')
        self._zi_voz = np.zeros((self._sos_voz.shape[0], 2))

        # rad/muestra a 64 kHz -> audio
        self._ganancia = self._NIVEL_AUDIO / (2 * np.pi * self._DESVIACION_REFERENCIA_HZ / fs_canal)

    def procesar(self, muestras):
        n = len(muestras)
        if n % 4:
            raise ValueError("el bloque debe ser multiplo de 4 muestras")

        # 1. Canal a 0 Hz, filtro de canal y decimacion a 64 kHz
        canal = muestras * np.tile(self._mezclador, n // 4)
        canal, self._zi_canal = signal.lfilter(self._b_canal, [1.0], canal, zi=self._zi_canal)
        canal = canal[::self._DECIMACION]
        potencia_db = float(10 * np.log10(np.mean(np.abs(canal) ** 2) + 1e-12))

        # 2. Discriminador FM (con la ultima muestra del bloque anterior)
        if self._ultima_iq is None:
            self._ultima_iq = canal[:1]
        cont = np.concatenate([self._ultima_iq, canal])
        self._ultima_iq = canal[-1:]
        fm = np.angle(cont[1:] * np.conj(cont[:-1]))

        # 3. 64 kHz -> 48 kHz
        subido = np.zeros(len(fm) * 3)
        subido[::3] = fm
        filtrado, self._zi_rs = signal.lfilter(self._b_rs, [1.0], subido, zi=self._zi_rs)
        audio = filtrado[self._fase_rs::4]
        self._fase_rs = (self._fase_rs - len(subido)) % 4

        # 4. De-enfasis, banda de voz y ganancia fija
        audio, self._zi_de = signal.lfilter(self._b_de, self._a_de, audio, zi=self._zi_de)
        audio, self._zi_voz = signal.sosfilt(self._sos_voz, audio, zi=self._zi_voz)
        audio = np.clip(audio * self._ganancia, -1.0, 1.0)
        return audio.astype(np.float32), potencia_db


class ProcesadorAIS:
    """
    Demodulador AIS (GMSK 9600 baud) para UN canal ya centrado en 0 Hz.

    Recuperacion de reloj por banco de fases: a 76.8 kHz hay exactamente
    8 muestras por bit, asi que se decodifican las 8 fases de muestreo en
    paralelo y el CRC de HDLC decide cual trama es valida. Esto engancha
    cada rafaga desde su primer bit (un lazo de reloj lento no alcanza a
    engancharse dentro de una rafaga de 26 ms).
    """

    # Factor de resample: 256000 * 3/10 = 76800
    _UP   = 3
    _DOWN = 10

    # Filtro matchado gaussiano (BT=0.4, ±3 símbolos)
    _BT   = 0.4
    _NTAPS_MATCH = AIS_SPS * 6 + 1  # 49 taps, ventana de ±3 bits

    _FIR_TAPS = 64
    _FIR_FC   = 12500.0  # Hz  — ancho de canal AIS (ITU-R M.1084)

    _BANDERA    = b'\x00\x01\x01\x01\x01\x01\x01\x00'   # 0x7E en bits
    _ABORTO     = b'\x01' * 7                           # 7 unos: trama abortada
    _MIN_BITS   = 40 + 16          # minimo con FCS
    _MAX_CRUDO  = 1024 + 1024 // 5 # maximo con bit-stuffing
    _BLOQUES_DEDUP = 4             # una trama la ven varias fases a la vez
    _TAU_DC_RAPIDO_BITS = 24       # constante de tiempo del pasa-altas rapido

    # Longitud en bits de cada tipo de mensaje AIS, ITU-R M.1371-5:
    # (min, max) si es variable, {a, b} si solo admite esos valores exactos
    _LONGITUD_POR_TIPO = {
        1: (168, 168), 2: (168, 168), 3: (168, 168), 4: (168, 168),
        5: (424, 424), 6: (88, 1008), 7: (72, 168), 8: (56, 1008),
        9: (168, 168), 10: (72, 72), 11: (168, 168), 12: (72, 1008),
        13: (72, 168), 14: (40, 1008), 15: (88, 160), 16: {96, 144},
        17: (80, 816), 18: (168, 168), 19: (312, 312), 20: (72, 160),
        21: (272, 360), 22: (168, 168), 23: (160, 160), 24: {160, 168},
        25: (40, 168), 26: (60, 1064), 27: (96, 96),
    }
    _MIN_MUESTRAS_AFC = 3000       # ~12 ms de rafaga para medir el offset
    _MAX_AFC = 2 * np.pi * 6000 / 256_000   # ignora mediciones de mas de 6 kHz

    def __init__(self, sr: int, audio_sr: int, canal: str = 'B'):
        self.sr       = sr          # 256 000
        self.audio_sr = audio_sr    # no se usa en AIS; guardado por consistencia
        self.canal    = canal       # 'A' o 'B', se escribe en la trama NMEA

        # Filtro FIR pasabajas IQ (pre-discriminador, fs=256 kHz)
        self._b_fir = signal.firwin(
            self._FIR_TAPS,
            self._FIR_FC,
            pass_zero=True,
            fs=sr,
            window='hamming',
        )
        self._zi_fir = np.zeros(len(self._b_fir) - 1)

        # Filtro FIR pasabajas post-discriminador (fs=76 800 Hz)
        self._b_lpf = signal.firwin(
            48,
            6000.0,
            pass_zero=True,
            fs=AIS_FS,
            window='hamming',
        )
        self._zi_lpf = np.zeros(len(self._b_lpf) - 1)
        t_match  = np.arange(-(self._NTAPS_MATCH // 2), self._NTAPS_MATCH // 2 + 1)
        sigma    = np.sqrt(np.log(2)) / (2 * np.pi * self._BT / AIS_SPS)
        h_gauss  = np.exp(-t_match**2 / (2 * sigma**2))
        h_gauss /= h_gauss.sum()
        self._b_match = h_gauss.astype(np.float32)
        self._zi_match = np.zeros(len(self._b_match) - 1)

        # Quita el offset DC del discriminador (error de frecuencia del dongle).
        # Dos caminos en paralelo, cada uno con su propio banco de 8 fases:
        #   - AFC: resta el offset medido en rafagas anteriores (fijo, sin
        #     transitorio al empezar la rafaga). Ideal una vez convergido.
        #   - rapido (24 bits): filtro pasa-altas; rescata tramas mientras el
        #     AFC converge o si el error cambia con la temperatura.
        # El CRC descarta lo que salga mal; los duplicados se filtran abajo.
        a_dc = 1.0 / (self._TAU_DC_RAPIDO_BITS * AIS_SPS)
        self._dc = [None, ([a_dc], [1.0, -(1.0 - a_dc)])]
        self._zi_dc = [None, np.zeros(1)]

        # Resampler racional 256k -> 76.8k con estado (x3, FIR, /10).
        # Resamplear cada bloque por separado deja un corte cada 64 ms que
        # puede romper una trama que cruce el borde del bloque.
        self._b_rs = signal.firwin(96, 10000.0, fs=sr * self._UP) * self._UP
        self._zi_rs = np.zeros(len(self._b_rs) - 1)
        self._fase_rs = 0

        # Ultima muestra IQ del bloque anterior (discriminador continuo)
        self._ultima_iq = None

        # AFC: offset de frecuencia del dongle (rad/muestra a 256 kHz), medido
        # solo durante rafagas y recordado entre ellas.
        self._afc = 0.0
        self._b_env = np.ones(256) / 256      # envolvente de potencia (~1 ms)
        self._zi_env = np.zeros(255)

        caminos = len(self._dc)
        # Muestras sobrantes (< 8) para conservar la alineacion de fase entre bloques
        self._resto = [np.zeros(0, dtype=np.float32) for _ in range(caminos)]

        # Estado por fase y camino: nivel fisico anterior (NRZI) y bits pendientes
        self._nivel_prev = [np.zeros(AIS_SPS, dtype=np.uint8) for _ in range(caminos)]
        self._bits = [b''] * (AIS_SPS * caminos)

        self._bloque = 0
        self._recientes: dict[bytes, int] = {}

    def procesar(self, muestras: np.ndarray) -> list[bytes]:
        """
        Procesa un bloque de muestras IQ (canal centrado en 0 Hz).
        Devuelve una lista (posiblemente vacía) de tramas NMEA en bytes.
        """
        self._bloque += 1

        # 1. Filtro FIR pasabajas IQ (pre-discriminador, ±12.5 kHz canal AIS)
        muestras, self._zi_fir = signal.lfilter(
            self._b_fir, [1.0], muestras, zi=self._zi_fir
        )

        # 2. Discriminador FM diferencial (incluye la muestra del bloque anterior)
        if self._ultima_iq is None:
            self._ultima_iq = muestras[:1]
        cont = np.concatenate([self._ultima_iq, muestras])
        self._ultima_iq = muestras[-1:]
        freq_inst = np.angle(cont[1:] * np.conj(cont[:-1])).astype(np.float32)

        # 2b. AFC: donde hay rafaga (potencia muy por encima del ruido del bloque)
        #     el promedio del discriminador es el error de frecuencia del dongle.
        #     Solo se aplica si en este bloque sale una trama valida, para que
        #     interferencias que no son AIS no desvien la correccion.
        env, self._zi_env = signal.lfilter(self._b_env, [1.0], np.abs(muestras) ** 2, zi=self._zi_env)
        en_rafaga = env > 4 * np.median(env)
        medido = None
        if np.count_nonzero(en_rafaga) > self._MIN_MUESTRAS_AFC:
            medido = float(np.mean(freq_inst[en_rafaga]))
            if abs(medido) >= self._MAX_AFC:
                medido = None

        # 3. Resample a AIS_FS (76 800 Hz) — factor 3/10, continuo entre bloques
        subido = np.zeros(len(freq_inst) * self._UP, dtype=np.float64)
        subido[::self._UP] = freq_inst
        filtrado, self._zi_rs = signal.lfilter(self._b_rs, [1.0], subido, zi=self._zi_rs)
        freq_76k = filtrado[self._fase_rs::self._DOWN]
        self._fase_rs = (self._fase_rs - len(subido)) % self._DOWN

        # 4. Pasabajas post-discriminador (0–6 kHz) y filtro matchado gaussiano
        freq_76k, self._zi_lpf = signal.lfilter(self._b_lpf, [1.0], freq_76k, zi=self._zi_lpf)
        freq_76k, self._zi_match = signal.lfilter(self._b_match, [1.0], freq_76k, zi=self._zi_match)

        mensajes = []
        for camino, filtro_dc in enumerate(self._dc):
            # 5. Quitar DC (el discriminador sigue en rad/muestra a 256 kHz)
            if filtro_dc is None:
                limpio = (freq_76k - self._afc).astype(np.float32)
            else:
                dc, self._zi_dc[camino] = signal.lfilter(*filtro_dc, freq_76k, zi=self._zi_dc[camino])
                limpio = (freq_76k - dc).astype(np.float32)

            # 6. Reacomodar en matriz (bits x 8 fases)
            datos = np.concatenate([self._resto[camino], limpio])
            n_bits = len(datos) // AIS_SPS
            self._resto[camino] = datos[n_bits * AIS_SPS:]
            niveles = (datos[:n_bits * AIS_SPS].reshape(n_bits, AIS_SPS) > 0).astype(np.uint8)

            # 7. NRZI por fase: bit 1 = sin cambio de nivel, bit 0 = transicion
            previos = np.vstack([self._nivel_prev[camino], niveles[:-1]])
            bits = (niveles == previos).astype(np.uint8)
            self._nivel_prev[camino] = niveles[-1].copy()

            # 8. HDLC por fase
            for fase in range(AIS_SPS):
                carril = camino * AIS_SPS + fase
                self._bits[carril] += bits[:, fase].tobytes()
                for nmea in self._extraer_mensajes(carril):
                    if self._bloque - self._recientes.get(nmea, -999) > self._BLOQUES_DEDUP:
                        mensajes.append(nmea)
                    self._recientes[nmea] = self._bloque

        if mensajes and medido is not None:
            self._afc += 0.5 * (medido - self._afc)

        # Limpiar memoria de duplicados
        if len(self._recientes) > 64:
            self._recientes = {k: v for k, v in self._recientes.items()
                               if self._bloque - v <= self._BLOQUES_DEDUP}
        return mensajes

    def _extraer_mensajes(self, fase: int) -> list[bytes]:
        """Busca tramas entre banderas 0x7E en los bits de una fase."""
        buf = self._bits[fase]
        mensajes = []
        inicio = buf.find(self._BANDERA)
        while inicio != -1:
            fin = buf.find(self._BANDERA, inicio + 8)
            if fin == -1:
                break
            crudo = buf[inicio + 8:fin]
            if (self._MIN_BITS <= len(crudo) <= self._MAX_CRUDO
                    and self._ABORTO not in crudo):
                nmea = self._bits_a_nmea(self._quitar_stuffing(crudo))
                if nmea:
                    mensajes.append(nmea)
            inicio = fin

        # Conservar solo lo que puede ser una trama en curso
        if inicio == -1:
            self._bits[fase] = buf[-8:]
        elif len(buf) - inicio > self._MAX_CRUDO + 16:
            self._bits[fase] = buf[-8:]
        else:
            self._bits[fase] = buf[inicio:]
        return mensajes

    @staticmethod
    def _quitar_stuffing(crudo: bytes) -> list[int]:
        """Elimina el 0 que HDLC inserta despues de cinco 1 seguidos."""
        limpio = []
        unos = 0
        saltar = False
        for dato in crudo:
            if saltar:
                saltar = False
                unos = 0
                continue
            limpio.append(dato)
            if dato == 1:
                unos += 1
                if unos == 5:
                    saltar = True
                    unos = 0
            else:
                unos = 0
        return limpio

    # Tabla CRC-CCITT reflejada para verificación FCS HDLC
    # Polinomio 0x1021 reflejado = 0x8408, init=0xFFFF, xorout=0xFFFF
    _CRC_TABLE: list[int] = []

    @classmethod
    def _build_crc_table(cls):
        if cls._CRC_TABLE:
            return
        for i in range(256):
            c = i
            for _ in range(8):
                c = (c >> 1) ^ 0x8408 if (c & 1) else c >> 1
            cls._CRC_TABLE.append(c)

    @classmethod
    def _crc_hdlc(cls, data: bytes) -> int:
        """CRC-CCITT reflejado, como lo usa HDLC/AIS para el FCS."""
        cls._build_crc_table()
        crc = 0xFFFF
        for b in data:
            crc = (crc >> 8) ^ cls._CRC_TABLE[(crc ^ b) & 0xFF]
        return crc ^ 0xFFFF

    def _bits_a_nmea(self, bits: list[int]):
        """
        Convierte payload HDLC (ya sin bit-stuffing) a cadena NMEA !AIVDM.

        """

        MIN_BITS = 40 + 16   # holgura mínima
        MAX_BITS = 1024      # ningún mensaje AIS estándar supera esto

        n = len(bits)
        if n < MIN_BITS or n > MAX_BITS or n % 8 != 0:
            return None

        # Convertir bits a bytes con HDLC LSB-first:

        def bits_a_bytes_lsb(b_list):
            ba = bytearray()
            for i in range(0, len(b_list), 8):
                byte = 0
                for j in range(8):
                    if b_list[i + j]:
                        byte |= (1 << j)   # LSB first
                ba.append(byte)
            return bytes(ba)

        todos_bytes = bits_a_bytes_lsb(bits)

        # Los últimos 2 bytes son el FCS (little-endian en HDLC)
        payload_bytes = todos_bytes[:-2]
        fcs_lo, fcs_hi = todos_bytes[-2], todos_bytes[-1]
        fcs_recibido  = fcs_lo | (fcs_hi << 8)

        # Verificar CRC — el filtro real contra basura
        fcs_calculado = self._crc_hdlc(payload_bytes)
        if fcs_calculado != fcs_recibido:
            return None   # trama corrupta

        payload_bits_total = len(payload_bytes) * 8

        # Validar que la longitud corresponda al tipo de mensaje. Con tantos
        # decodificadores revisando ruido, de vez en cuando una basura pasa el
        # CRC de 16 bits por casualidad; casi nunca con la longitud correcta.
        tipo = payload_bytes[0] >> 2
        rango = self._LONGITUD_POR_TIPO.get(tipo)
        if rango is None:
            return None
        if isinstance(rango, set):
            if payload_bits_total not in {-(-n // 8) * 8 for n in rango}:
                return None
        else:
            minimo, maximo = rango
            if not (minimo <= payload_bits_total <= -(-maximo // 8) * 8):
                return None

        try:
            encoder = SixBitNibleEncoder()
            payload_ascii, fill_bits = encoder.encode(payload_bytes, payload_bits_total)
        except Exception:
            return None

        cuerpo   = f"AIVDM,1,1,,{self.canal},{payload_ascii},{fill_bits}"
        checksum = 0
        for c in cuerpo:
            checksum ^= ord(c)

        return f"!{cuerpo}*{checksum:02X}".encode('ascii')

class ProcesadorAISDual:
    """
    Escucha los dos canales AIS a la vez con una sola sintonia.

    El SDR se sintoniza en FRECUENCIA_AIS_CENTRO (162.000 MHz). Con 256 kHz de
    ancho de banda caben el canal A (161.975 MHz, -25 kHz) y el B (162.025 MHz,
    +25 kHz). Cada uno se lleva a 0 Hz con un oscilador digital y se decodifica
    con su propio ProcesadorAIS.
    """

    def __init__(self, sr: int, audio_sr: int):
        self.sr = sr
        self._canales = []
        for canal, freq in (('A', FRECUENCIA_AIS_A), ('B', FRECUENCIA_AIS_B)):
            desplaz = freq - FRECUENCIA_AIS_CENTRO
            # Periodo exacto del oscilador en muestras (25 kHz @ 256 kHz -> 256)
            periodo = sr // np.gcd(sr, abs(desplaz))
            osc = np.exp(-2j * np.pi * desplaz * np.arange(periodo) / sr)
            self._canales.append((canal, osc, ProcesadorAIS(sr, audio_sr, canal)))
        self._n = 0

    def procesar(self, muestras: np.ndarray) -> list[bytes]:
        # Quitar el pico DC del RTL antes de mezclar (si no, cae dentro de un canal)
        muestras = muestras - np.mean(muestras)
        mensajes = []
        for canal, osc, proc in self._canales:
            idx = (self._n + np.arange(len(muestras))) % len(osc)
            mensajes += proc.procesar(muestras * osc[idx])
        self._n += len(muestras)
        return mensajes


def main():
    print(f"--- NaviWave corriendo en {FRECUENCIA_CENTRAL/1e6:.3f} MHz ---")
    sdr = None
    lector = None
    try:
        sdr = abrir_sdr()
        lector = LectorSDR(sdr, BLOQUE_MUESTRAS)

        proc      = ProcesadorNaviWave(SAMPLE_RATE, AUDIO_RATE)
        squelch   = SquelchAdaptativo(margen_db=8, margen_cierre_db=4)
        grabador  = GrabadorFondo(AUDIO_RATE)
        proc_ais  = ProcesadorAISDual(SAMPLE_RATE, AUDIO_RATE)
        db_gestor = GestorBaseDatos()        # crea / actualiza las tablas una sola vez
        emisor    = EmisorAudioVivo(URL_EMISOR_AUDIO)

        silencio = np.zeros(BLOQUE_MUESTRAS * AUDIO_RATE // SAMPLE_RATE, dtype=np.float32)

        grabando             = False
        bloques_silencio     = 0
        BLOQUES_PARA_CORTAR  = 20            # 1.28 s sin senal: se cierra la grabacion
        bloques_silencio_total    = 0
        BLOQUES_PARA_CAMBIAR_AIS  = round(SEGUNDOS_SILENCIO_PARA_AIS / SEGUNDOS_POR_BLOQUE)

        bloques_arranque  = 0
        BLOQUES_ARRANQUE  = 20

        bloques_voz              = 0
        BLOQUES_PARA_CAMBIAR_VOZ = round(SEGUNDOS_EN_AIS / SEGUNDOS_POR_BLOQUE)
        perdidos_avisados        = 0

        ESTADO_ACTUAL = "VOZ"

        # latency='high': colchon de ~0.2 s en la bocina para que un retraso del ciclo no la deje sin datos
        with sd.OutputStream(samplerate=AUDIO_RATE, channels=1, dtype='float32', latency='high') as stream:
            while True:
                try:
                    # ── ESTADO VOZ ────────────────────────────────────────
                    while ESTADO_ACTUAL == "VOZ":
                        raw_samples = lector.leer()

                        # Se procesa SIEMPRE (aunque no haya senal) para que los filtros sigan
                        # continuos y para medir la potencia dentro del canal.
                        audio_output, pwr = proc.procesar(raw_samples)
                        activa, piso, umbral = squelch.evaluar(pwr)

                        if bloques_arranque < BLOQUES_ARRANQUE:
                            bloques_arranque += 1
                            activa = False

                        if activa:
                            bloques_silencio = 0
                            bloques_silencio_total = 0
                            if not grabando:
                                grabador.iniciar(FRECUENCIA_CENTRAL)
                                grabando = True
                            stream.write(audio_output.reshape(-1, 1))
                            grabador.grabar(audio_output)
                            emisor.enviar(audio_output)
                            print(f"\r[VOZ 🟢] Pwr: {pwr:>6.1f} | Piso: {piso:>6.1f} | Umbral: {umbral:>6.1f}  ", end="")
                        elif grabando:
                            # Cola: se espera un poco por si la conversacion sigue. Se manda silencio,
                            # no el ruido del canal sin portadora.
                            bloques_silencio += 1
                            stream.write(silencio.reshape(-1, 1))
                            grabador.grabar(silencio)
                            emisor.enviar(silencio)
                            print(f"\r[TAIL 🟡] Esperando... {bloques_silencio}/{BLOQUES_PARA_CORTAR}        ", end="")
                            if bloques_silencio >= BLOQUES_PARA_CORTAR:
                                grabador.detener()
                                grabando = False
                        else:
                            stream.write(silencio.reshape(-1, 1))
                            bloques_silencio_total += 1
                            print(f"\r[--- ⚪] Pwr: {pwr:>6.1f} | Piso: {piso:>6.1f} | Umbral: {umbral:>6.1f}  ", end="")

                        if lector.perdidos > perdidos_avisados:
                            print(f"\n[⚠️ WARNING] El procesamiento se atraso: {lector.perdidos - perdidos_avisados} bloques tirados")
                            perdidos_avisados = lector.perdidos

                        if bloques_silencio_total >= BLOQUES_PARA_CAMBIAR_AIS and not activa:
                            ESTADO_ACTUAL = "SALTANDO_AIS"
                            break

                    # ── TRANSICIÓN → AIS ──────────────────────────────────
                    if ESTADO_ACTUAL == "SALTANDO_AIS":
                        lector.sintonizar(FRECUENCIA_AIS_CENTRO, 'auto')
                        proc_ais = ProcesadorAISDual(SAMPLE_RATE, AUDIO_RATE)   # estado limpio
                        ESTADO_ACTUAL = "AIS"
                        print("\n[🔁 CAMBIO] AIS activo: canales A (161.975) y B (162.025)")

                    # ── ESTADO AIS ────────────────────────────────────────
                    while ESTADO_ACTUAL == "AIS":
                        raw_samples = lector.leer()
                        stream.write(silencio.reshape(-1, 1))

                        lista_mensajes = proc_ais.procesar(raw_samples)

                        for mensaje in lista_mensajes:
                            print(f"\n[RAW ] {mensaje.decode('ascii', errors='replace')}")
                            try:
                                datos = extraer_datos_barco(decode(mensaje))

                                if len(str(datos["mmsi"])) == 9:
                                    db_gestor.saveBarcos(datos)

                                partes = [f"tipo={datos['tipo']}", f"MMSI={datos['mmsi']}"]
                                if datos["lat"] is not None: partes.append(f"Lat={datos['lat']:.4f} Lon={datos['lon']:.4f}")
                                if datos["nombre"]: partes.append(f"Nombre={datos['nombre']}")
                                if datos["velocidad"] is not None: partes.append(f"SOG={datos['velocidad']}kn")
                                if datos["rumbo"] is not None: partes.append(f"COG={datos['rumbo']}")
                                if datos["tipo_barco"] is not None: partes.append(f"TipoBarco={datos['tipo_barco']}")

                                print(f"[DECO] {' | '.join(partes)}")

                            except Exception as e:
                                print(f"[ERR BARCO] {type(e).__name__}: {e}")

                        bloques_voz += 1
                        if bloques_voz >= BLOQUES_PARA_CAMBIAR_VOZ:
                            ESTADO_ACTUAL = "VOZ"
                            break

                    # Regreso a VOZ
                    lector.sintonizar(FRECUENCIA_CENTRAL - DESPLAZAMIENTO_VOZ_HZ, GANANCIA)
                    proc = ProcesadorNaviWave(SAMPLE_RATE, AUDIO_RATE)   # filtros limpios
                    print("\n[🔁 CAMBIO] Frecuencia de voz activa")

                except SDRPerdido as e:
                    # Errores del USB (dispositivo desconectado o bloqueado): se vuelve a abrir
                    print(f"\n[⚠️ WARNING] Se perdio el RTL-SDR USB. Reintentando... ({e})")
                    if grabando:
                        grabador.detener()
                        grabando = False
                    lector.cerrar()
                    try:
                        sdr.close()
                    except Exception:
                        pass
                    sdr = None
                    while sdr is None:
                        time.sleep(2)
                        try:
                            sdr = abrir_sdr()
                        except Exception as e2:
                            print(f"[⚠️ WARNING] No se pudo reabrir el RTL-SDR: {e2}")
                    lector = LectorSDR(sdr, BLOQUE_MUESTRAS)
                    proc = ProcesadorNaviWave(SAMPLE_RATE, AUDIO_RATE)
                    perdidos_avisados = 0
                    ESTADO_ACTUAL = "VOZ"

                # Reset de contadores al volver a VOZ
                bloques_arranque       = 0
                bloques_voz            = 0
                bloques_silencio       = 0
                bloques_silencio_total = 0

    except KeyboardInterrupt:
        print("\n\n[INFO] Detenido por el usuario.")
        if 'grabador' in locals() and grabando:
            grabador.detener()
    except Exception as e:
        print(f"\n[ERROR SDR] {e}")
    finally:
        if 'emisor' in locals():
            emisor.cerrar()
        if lector:
            lector.cerrar()
        if sdr:
            try:
                sdr.close()
            except Exception:
                pass
            print("[OK] SDR cerrado correctamente.")


if __name__ == "__main__":
    main()