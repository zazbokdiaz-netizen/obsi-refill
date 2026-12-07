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

    private PrinterControl() {}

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
