package com.imps.refill;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Obsi Avance 0.6.0
 *
 * Problema que resuelve: el printer solo ve/coloca dentro de su radio. Cuando completa esa zona se queda
 * sin nada que hacer (o se apaga solo) aunque mas adelante falten miles de bloques.
 *
 * Que hace: vos le das una lista de PUNTOS (x y z) en el orden en que queres avanzar por el logo.
 * Cuando el printer lleva un rato APAGADO (y no fue ObsiRefill / ObsiDefensa quien lo apago), camina
 * hasta el siguiente punto con el path manager (Baritone) y vuelve a prender el printer ahi.
 *
 * Importante: el path manager solo camina por bloques que ya existen. Los puntos tienen que estar sobre
 * la parte ya construida (o pegados a ella) para que pueda llegar.
 */
public class ObsiAvance extends Module {
    private static final Pattern NUM = Pattern.compile("-?\\d+");

    private final SettingGroup sg = settings.getDefaultGroup();

    private final Setting<List<String>> puntosCfg = sg.add(new StringListSetting.Builder()
        .name("puntos")
        .description("Puntos de avance en orden, uno por linea: x y z. Ej: 4800 318 -8500. Pone cada punto sobre la parte ya construida, a un radio de printer del anterior.")
        .defaultValue(new ArrayList<>())
        .build());

    private final Setting<String> printer = sg.add(new StringSetting.Builder()
        .name("nombre-printer")
        .description("Nombre interno del modulo printer.")
        .defaultValue("kek-printer")
        .build());

    private final Setting<Integer> espera = sg.add(new IntSetting.Builder()
        .name("espera-inactivo")
        .description("Segundos con el printer apagado (por si solo) antes de avanzar al siguiente punto.")
        .defaultValue(15)
        .range(3, 600)
        .sliderRange(3, 60)
        .build());

    private final Setting<Integer> radioLlegada = sg.add(new IntSetting.Builder()
        .name("radio-llegada")
        .description("A cuantos bloques del punto (en horizontal) se considera que llego.")
        .defaultValue(3)
        .range(1, 16)
        .sliderRange(1, 8)
        .build());

    private final Setting<Integer> timeoutPunto = sg.add(new IntSetting.Builder()
        .name("timeout-punto")
        .description("Segundos maximos para llegar a un punto. Si no llega, lo salta y sigue con el siguiente.")
        .defaultValue(90)
        .range(10, 900)
        .sliderRange(30, 300)
        .build());

    private final Setting<Boolean> prenderPrinter = sg.add(new BoolSetting.Builder()
        .name("prender-printer")
        .description("Al llegar al punto, vuelve a prender el printer.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> repetir = sg.add(new BoolSetting.Builder()
        .name("repetir")
        .description("Cuando termina la lista de puntos, vuelve al primero.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> mensajes = sg.add(new BoolSetting.Builder()
        .name("mensajes")
        .description("Avisa en el chat lo que hace.")
        .defaultValue(true)
        .build());

    private int idx = 0;
    private boolean viajando = false;
    private boolean vistoActivo = false; // el printer estuvo prendido: recien ahi tiene sentido esperar a que se apague
    private int inactivo = 0;
    private int ticksViaje = 0;
    private int pausaLlegada = 0;
    private boolean avisadoFin = false;
    private boolean avisadoSinPrinter = false;

    public ObsiAvance() {
        super(Categories.World, "obsi-avance", "Cuando el printer termina su zona y se apaga, camina al siguiente punto de tu lista y lo vuelve a prender.");
    }

    @Override
    public void onActivate() {
        reiniciar();
        idx = 0;
    }

    @Override
    public void onDeactivate() {
        if (viajando) PathManagers.get().stop();
        reiniciar();
    }

    private void reiniciar() {
        viajando = false;
        vistoActivo = false;
        inactivo = 0;
        ticksViaje = 0;
        pausaLlegada = 0;
        avisadoFin = false;
        avisadoSinPrinter = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) {
            viajando = false;
            inactivo = 0;
            return;
        }

        Module m = Modules.get().get(printer.get());
        if (m == null) {
            if (!avisadoSinPrinter) {
                avisadoSinPrinter = true;
                warning("No encuentro el modulo '" + printer.get() + "'. Revisa nombre-printer.");
            }
            return;
        }
        avisadoSinPrinter = false;

        // ObsiRefill esta recargando / viajando a los cofres, u ObsiDefensa esta peleando: ellos mandan.
        if (PrinterControl.enUso() || ObsiDefensa.ocupado) {
            viajando = false;
            inactivo = 0;
            return;
        }

        if (pausaLlegada > 0) {
            pausaLlegada--;
            return;
        }

        if (m.isActive()) {
            vistoActivo = true;
            inactivo = 0;
            if (viajando) {
                // alguien prendio el printer a mano en medio del viaje: se cancela
                viajando = false;
                PathManagers.get().stop();
            }
            return;
        }

        if (!viajando) {
            if (!vistoActivo) return; // si lo tenias apagado desde el principio no me muevo
            if (++inactivo < espera.get() * 20) return;
            iniciarViaje();
            return;
        }

        viaje(m);
    }

    private void iniciarViaje() {
        List<BlockPos> pts = puntos();
        if (pts.isEmpty()) {
            if (!avisadoFin) {
                avisadoFin = true;
                warning("La lista 'puntos' esta vacia o no tiene coordenadas validas (x y z).");
            }
            inactivo = 0;
            return;
        }
        if (idx >= pts.size()) {
            if (repetir.get()) {
                idx = 0;
            } else {
                if (!avisadoFin) {
                    avisadoFin = true;
                    msg("Termine todos los puntos de avance. El printer queda apagado: no hay mas zonas en la lista.");
                }
                inactivo = 0;
                return;
            }
        }
        avisadoFin = false;
        viajando = true;
        ticksViaje = 0;
        msg("El printer no tiene mas que colocar aca: avanzo al punto " + (idx + 1) + "/" + pts.size() + " (" + fmt(pts.get(idx)) + ").");
    }

    private void viaje(Module m) {
        List<BlockPos> pts = puntos();
        if (idx >= pts.size()) {
            viajando = false;
            return;
        }
        BlockPos p = pts.get(idx);
        ticksViaje++;

        double dx = mc.player.getX() - (p.getX() + 0.5);
        double dz = mc.player.getZ() - (p.getZ() + 0.5);
        double dy = mc.player.getY() - p.getY();

        if (Math.sqrt(dx * dx + dz * dz) <= radioLlegada.get() && Math.abs(dy) <= 4.0) {
            PathManagers.get().stop();
            viajando = false;
            inactivo = 0;
            idx++;
            pausaLlegada = 20;
            if (prenderPrinter.get() && !m.isActive()) m.toggle();
            msg("Llegue al punto " + idx + "/" + pts.size() + (prenderPrinter.get() ? ". Prendo el printer." : "."));
            return;
        }

        if (ticksViaje > timeoutPunto.get() * 20) {
            PathManagers.get().stop();
            warning("No pude llegar al punto " + (idx + 1) + " (" + fmt(p) + ") en " + timeoutPunto.get() + " s. Lo salto.");
            viajando = false;
            inactivo = 0;
            idx++;
            return;
        }

        if (ticksViaje % 20 == 1) PathManagers.get().moveTo(p, false);
    }

    private List<BlockPos> puntos() {
        List<BlockPos> r = new ArrayList<>();
        for (String s : puntosCfg.get()) {
            if (s == null) continue;
            try {
                Matcher mt = NUM.matcher(s);
                int[] v = new int[3];
                int n = 0;
                while (n < 3 && mt.find()) v[n++] = Integer.parseInt(mt.group());
                if (n == 3) r.add(new BlockPos(v[0], v[1], v[2]));
            } catch (NumberFormatException ignorado) {
                // linea con un numero enorme o mal escrito: se ignora
            }
        }
        return r;
    }

    private String fmt(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private void msg(String s) {
        if (mensajes.get()) info(s);
    }
}
