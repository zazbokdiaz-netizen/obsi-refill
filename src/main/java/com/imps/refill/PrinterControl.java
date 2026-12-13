package com.imps.refill;

import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;

import java.util.HashSet;
import java.util.Set;

/**
 * Apaga y prende el printer de forma compartida entre ObsiRefill y ObsiDefensa.
 * El printer se apaga cuando el PRIMERO lo pide y se vuelve a prender cuando el
 * ULTIMO lo suelta (solo si estaba prendido antes, o si se pide forzarlo).
 */
public final class PrinterControl {
    private static final Set<Object> duenos = new HashSet<>();
    private static boolean estabaOn = false;
    private static boolean forzarPrender = false;
    private static String nombre = "";
    private static boolean pendienteRestaurar = false;

    private PrinterControl() {}

    /** true si algun modulo nuestro tiene apagado el printer (o esta por volver a prenderlo). */
    public static boolean enUso() {
        return !duenos.isEmpty() || pendienteRestaurar;
    }

    public static void pausar(Object dueno, String nombreModulo) {
        if (nombreModulo == null || nombreModulo.isEmpty()) return;
        if (duenos.contains(dueno)) return;

        Module m = Modules.get().get(nombreModulo);
        if (m == null) return;

        if (duenos.isEmpty()) {
            nombre = nombreModulo;
            estabaOn = m.isActive();
            forzarPrender = false;
            if (estabaOn) m.toggle();
        }
        duenos.add(dueno);
    }

    /**
     * Se perdio la conexion o el mundo (kick, cola de 2b2t, cambio de servidor): ese dueno ya no esta.
     * No toca ningun modulo (no hay mundo), solo recuerda que hay que volver a prender el printer.
     * Sin esto el printer quedaba apagado para siempre y los bots se quedaban parados.
     */
    public static void alDesconectar(Object dueno) {
        if (!duenos.remove(dueno)) return;
        if (!duenos.isEmpty()) return;
        pendienteRestaurar = pendienteRestaurar || estabaOn || forzarPrender;
        estabaOn = false;
        forzarPrender = false;
    }

    /** Llamar en cada tick con mundo: si quedo pendiente prender el printer, lo prende. */
    public static void restaurarPendiente() {
        if (!pendienteRestaurar || !duenos.isEmpty()) return;
        pendienteRestaurar = false;
        Module m = Modules.get().get(nombre);
        if (m != null && !m.isActive()) m.toggle();
    }

    public static void liberar(Object dueno, boolean forzar) {
        if (!duenos.remove(dueno)) return;
        if (forzar) forzarPrender = true;
        if (!duenos.isEmpty()) return;

        Module m = Modules.get().get(nombre);
        if (m != null && (estabaOn || forzarPrender) && !m.isActive()) m.toggle();
        estabaOn = false;
        forzarPrender = false;
    }
}
