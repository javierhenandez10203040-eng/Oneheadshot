package com.ayuda.botones;

// Servicio que corre con permisos de ADB (lo arranca Shizuku) y manda los toques virtuales.
interface IInputService {
    // Reservado por Shizuku: cerrar el servicio
    void destroy() = 16777114;
    // Cerrar el servicio (lo usa la app)
    void exit() = 1;
    // Un solo dedo virtual. action: 0 = abajo, 2 = mover, 1 = arriba
    oneway void touch(int action, float x, float y, int deviceId) = 2;
    // Toques seguidos: encender o apagar el ciclo (periodMs = tiempo entre toques)
    oneway void taps(boolean on, float x, float y, int periodMs, int deviceId) = 3;
    // Cambia hacia donde apuntan los toques seguidos
    oneway void setTarget(float x, float y) = 4;
    // Aviso de que la app sigue viva (si deja de llegar, el dedo virtual se suelta solo)
    oneway void ping() = 5;
    // Datos para el diagnostico
    String info() = 6;
    // Motor nativo: rotación de la pantalla (0 a 3) y su ancho y alto actuales en píxeles
    oneway void evConfig(int rot, int w, int h) = 7;
    // Informe de la pantalla táctil para el diagnóstico del motor nativo
    String evReport() = 8;
}
