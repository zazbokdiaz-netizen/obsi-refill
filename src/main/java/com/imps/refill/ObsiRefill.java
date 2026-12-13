package com.imps.refill;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.AbstractChestBlock;
import net.minecraft.block.BarrelBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.ShapeContext;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ContainerComponent;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Obsi Refill 0.6.0
 *
 * - Cuando te queda poco material, agarra una shulker del inventario, la pone
 *   (por defecto boca abajo), saca todo lo que pueda y LA DEJA PUESTA.
 * - Si no le quedan shulkers (ni puestas con material), viaja a los COFRES
 *   (coordenadas que le pasas, o los que encuentre cerca), saca shulkers/obsidiana
 *   y VUELVE al punto donde estaba para que el printer siga construyendo.
 * - Se pausa solo cuando ObsiDefensa esta peleando o comiendo.
 * - En la lista de cofres se puede poner un codigo de material entre llaves al lado de las
 *   coords, ej: 100 64 200 {obsi}  (ver codigos_materiales_cofres.txt). Asi cuando falta ese
 *   material el bot va a ESE cofre primero.
 */
public class ObsiRefill extends Module {

    public enum Orientacion { ABAJO, ARRIBA }

    private enum Estado {
        VIGILAR, DECIDIR, IR, PONER, ABRIR, SACAR, CERRAR,
        C_IR, C_ABRIR, C_SACAR, C_CERRAR, REGRESAR
    }

    /** Una shulker que dejamos puesta en el mundo. */
    private static class Caja {
        final BlockPos pos;
        final Map<Item, Integer> contenido = new HashMap<>();
        boolean lejos = false;

        Caja(BlockPos pos) { this.pos = pos; }
    }

    /** Lo que sabemos de un cofre. */
    private static class Cofre {
        boolean fallo = false;
        long visita = -1;                                // cuando fallo (no se pudo abrir / no estaba)
        long muertoHasta = 0;                            // el cofre no existe: no volver a ir hasta ese tick
        final Map<Item, Long> sinItem = new HashMap<>(); // cuando se vio sin ese material
        final Map<Item, Integer> sinVeces = new HashMap<>(); // cuantas veces seguidas estuvo sin ese material (espera creciente)
    }

    /** Codigos cortos para los cofres: {obsi}, {obsi.cry}, ... (ver codigos_materiales_cofres.txt). */
    private static final Map<String, String> ALIAS = Map.ofEntries(
        Map.entry("obsi", "obsidian"), Map.entry("obsi.cry", "crying_obsidian"),
        Map.entry("vidrio", "glass"), Map.entry("piedra", "stone"), Map.entry("adoquin", "cobblestone"),
        Map.entry("tierra", "dirt"), Map.entry("arena", "sand"), Map.entry("grava", "gravel"),
        Map.entry("glow", "glowstone"), Map.entry("linterna.mar", "sea_lantern"),
        Map.entry("amatista", "amethyst_block"), Map.entry("tnt", "tnt"),
        Map.entry("hierro", "iron_block"), Map.entry("oro", "gold_block"),
        Map.entry("diamante", "diamond_block"), Map.entry("esmeralda", "emerald_block"),
        Map.entry("netherita", "netherite_block"), Map.entry("lapis", "lapis_block"),
        Map.entry("redstone", "redstone_block"), Map.entry("carbon", "coal_block"),
        Map.entry("cobre", "copper_block"), Map.entry("ladrillo", "bricks"),
        Map.entry("nether", "netherrack"), Map.entry("bedrock", "bedrock"),
        Map.entry("concreto.negro", "black_concrete"), Map.entry("concreto.blanco", "white_concrete"),
        Map.entry("concreto.rojo", "red_concrete"), Map.entry("lana.blanca", "white_wool"),
        Map.entry("lana.negra", "black_wool"), Map.entry("lana.roja", "red_wool"),
        Map.entry("cuarzo", "quartz_block"), Map.entry("prismarina", "prismarine"),
        Map.entry("end", "end_stone"), Map.entry("basalto", "smooth_basalt"),
        Map.entry("deepslate", "deepslate"), Map.entry("roble", "oak_planks"),
        Map.entry("tronco", "oak_log"), Map.entry("cristal.negro", "black_stained_glass"),
        Map.entry("cristal.rojo", "red_stained_glass")
    );

    private static final Pattern LLAVES = Pattern.compile("\\{([^}]*)\\}");

    // ------------------------------------------------------------------ ajustes
    private final SettingGroup sg = settings.getDefaultGroup();
    private final SettingGroup sgC = settings.createGroup("Cofres");

    private final Setting<List<Item>> items = sg.add(new ItemListSetting.Builder()
        .name("items")
        .description("Materiales a rellenar (cada uno por separado).")
        .defaultValue(Items.OBSIDIAN, Items.CRYING_OBSIDIAN)
        .build());

    private final Setting<Integer> minimo = sg.add(new IntSetting.Builder()
        .name("minimo")
        .description("Rellena cuando te queda esta cantidad de ese material o menos. Si el printer pone muy rapido, subilo.")
        .defaultValue(256)
        .range(0, 2304)
        .sliderRange(0, 1024)
        .build());

    private final Setting<Integer> stacks = sg.add(new IntSetting.Builder()
        .name("stacks")
        .description("Maximo de stacks que saca por recarga (27 = todo lo que entre).")
        .defaultValue(27)
        .range(1, 27)
        .sliderRange(1, 27)
        .build());

    private final Setting<Integer> delay = sg.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks de espera entre acciones.")
        .defaultValue(3)
        .range(1, 20)
        .sliderRange(1, 10)
        .build());

    private final Setting<Orientacion> orientacion = sg.add(new EnumSetting.Builder<Orientacion>()
        .name("orientacion")
        .description("ABAJO: la shulker cuelga debajo de un bloque (boca abajo). ARRIBA: encima de un bloque, normal.")
        .defaultValue(Orientacion.ABAJO)
        .build());

    private final Setting<Boolean> volver = sg.add(new BoolSetting.Builder()
        .name("volver-a-la-caja")
        .description("Si la shulker puesta quedo lejos, usa el path manager (Baritone) para volver a ella.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> pausar = sg.add(new BoolSetting.Builder()
        .name("pausar-printer")
        .description("Apaga el printer mientras recarga para que no pelee por el inventario.")
        .defaultValue(true)
        .build());

    private final Setting<String> printer = sg.add(new StringSetting.Builder()
        .name("nombre-printer")
        .description("Nombre interno del modulo printer.")
        .defaultValue("kek-printer")
        .build());

    private final Setting<Boolean> prender = sg.add(new BoolSetting.Builder()
        .name("prender-printer")
        .description("Prende el printer despues de recargar, aunque se haya apagado solo.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> cerrarEsc = sg.add(new BoolSetting.Builder()
        .name("cerrar-menu-esc")
        .description("Si se abre el menu de pausa (ESC) mientras el modulo esta activo, lo cierra.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> sinPausaFoco = sg.add(new BoolSetting.Builder()
        .name("sin-pausa-al-perder-foco")
        .description("Mientras el modulo esta activo, desactiva la pausa automatica de Minecraft cuando la ventana pierde el foco (varias cuentas / alt-tab). Al apagar el modulo vuelve a como estaba.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> soloLoQueTengo = sg.add(new BoolSetting.Builder()
        .name("solo-lo-que-tengo")
        .description("Solo rellena materiales que alguna vez tuviste (suelto o en una shulker). Si tu logo es solo de llorona, no busca obsidiana comun.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> mensajes = sg.add(new BoolSetting.Builder()
        .name("mensajes")
        .description("Avisa en el chat lo que hace (viajes, cofres, regreso) para que puedas ver que pasa.")
        .defaultValue(true)
        .build());

    // --- cofres
    private final Setting<Boolean> usarCofres = sgC.add(new BoolSetting.Builder()
        .name("usar-cofres")
        .description("Cuando no quedan shulkers, ir a buscar a los cofres y volver.")
        .defaultValue(true)
        .build());

    private final Setting<List<String>> cofresCfg = sgC.add(new StringListSetting.Builder()
        .name("cofres")
        .description("Cofres/barriles/shulkers con material. Una por linea: x y z {codigo}. Ej: 100 64 200 {obsi} o 105 64 200 {obsi+obsi.cry}. Sin codigo = sirve para todo. Codigos en codigos_materiales_cofres.txt")
        .defaultValue(new ArrayList<>())
        .build());

    private final Setting<Boolean> cofresOtros = sgC.add(new BoolSetting.Builder()
        .name("usar-cofres-de-otro-material")
        .description("Si no encuentra el material en los cofres marcados para el, prueba tambien los marcados para otro material (por si hay de sobra).")
        .defaultValue(true)
        .build());

    private final Setting<Integer> buscarRadio = sgC.add(new IntSetting.Builder()
        .name("buscar-radio")
        .description("Ademas de los de la lista, revisa cofres y barriles en este radio (0 = no buscar).")
        .defaultValue(24)
        .range(0, 64)
        .sliderRange(0, 64)
        .build());

    private final Setting<String> puntoRegresoCfg = sgC.add(new StringSetting.Builder()
        .name("punto-regreso")
        .description("x y z adonde volver despues de buscar material. Vacio = donde estaba al salir.")
        .defaultValue("")
        .build());

    private final Setting<Integer> reserva = sgC.add(new IntSetting.Builder()
        .name("slots-reserva")
        .description("Slots libres que deja en el inventario al sacar del cofre (los necesita para sacar de las shulkers).")
        .defaultValue(8)
        .range(0, 20)
        .sliderRange(0, 12)
        .build());

    private final Setting<Integer> maxShulkers = sgC.add(new IntSetting.Builder()
        .name("shulkers-por-material")
        .description("Maximo de shulkers de cada material que lleva encima (asi no se llena el inventario).")
        .defaultValue(12)
        .range(1, 27)
        .sliderRange(1, 24)
        .build());

    private final Setting<Integer> reintento = sgC.add(new IntSetting.Builder()
        .name("reintento-cofre")
        .description("Segundos que espera antes de volver a un cofre donde no habia el material (o que fallo).")
        .defaultValue(60)
        .range(10, 900)
        .sliderRange(10, 300)
        .build());

    private final Setting<Integer> timeoutViaje = sgC.add(new IntSetting.Builder()
        .name("timeout-viaje")
        .description("Segundos maximos para llegar a un cofre o para volver antes de rendirse.")
        .defaultValue(120)
        .range(20, 600)
        .sliderRange(30, 300)
        .build());

    // ------------------------------------------------------------------- estado
    private Estado estado = Estado.VIGILAR;
    private int espera, ticksEstado, paso, intentos, cooldown, fallos;

    private Item itemActual;
    private Caja cajaActual;
    private final List<Caja> cajas = new ArrayList<>();
    private final Set<Item> avisados = new HashSet<>();
    private final Set<String> codigosMalos = new HashSet<>();
    private boolean pausaOriginal, pausaCambiada;
    private int menuTicks;

    // colocacion
    private BlockPos soporte, destino;
    private Direction caraSoporte;
    private int hotbarSlot = -1;
    private boolean manoLista;

    // sacar
    private int sacadosRecarga;

    // cofres
    private final Map<BlockPos, Cofre> cofres = new HashMap<>();
    private final Set<BlockPos> visitadosViaje = new HashSet<>();
    private BlockPos cofreActual;
    private BlockPos regreso;
    private boolean volviendo;
    private int sacadosCofre;
    private final Set<Item> vistos = new HashSet<>();                  // materiales que alguna vez tuvimos
    private final Map<Item, Long> bloqueadoHasta = new HashMap<>();   // material sin fuente: no insistir hasta este tick
    private final Map<Item, Integer> fallosViaje = new HashMap<>();
    private Item itemViaje;
    private List<BlockPos> escaneoCache = new ArrayList<>();
    private long escaneoTick = -100000;

    // defensa
    private boolean pausadoPorDefensa;

    public ObsiRefill() {
        super(Categories.Player, "obsi-refill", "Saca obsidiana de shulkers puestas bajo el logo y va a buscar mas a los cofres cuando se te acaba.");
    }

    // --------------------------------------------------------------- ciclo vida
    @Override
    public void onActivate() {
        cajas.clear();
        avisados.clear();
        codigosMalos.clear();
        cofres.clear();
        bloqueadoHasta.clear();
        fallosViaje.clear();
        vistos.clear();
        itemViaje = null;
        visitadosViaje.clear();
        cofreActual = null;
        regreso = null;
        volviendo = false;
        pausadoPorDefensa = false;
        escaneoTick = -100000;
        fallos = 0;
        cooldown = 0;
        cambiar(Estado.VIGILAR);
        if (sinPausaFoco.get() && mc.options != null) {
            pausaOriginal = mc.options.pauseOnLostFocus;
            mc.options.pauseOnLostFocus = false;
            pausaCambiada = true;
        }
        if (modulo() == null) {
            warning("No encontre el modulo '" + printer.get() + "'. Revisa el nombre.");
        }
    }

    @Override
    public void onDeactivate() {
        if (pausaCambiada && mc.options != null) {
            mc.options.pauseOnLostFocus = pausaOriginal;
            pausaCambiada = false;
        }
        limpiar();
        regreso = null;
        volviendo = false;
        liberarPrinter();
    }

    // --------------------------------------------------------------------- tick
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            // desconexion / cambio de servidor: se olvida de todo lo que estaba haciendo
            if (estado != Estado.VIGILAR || regreso != null || pausadoPorDefensa) reiniciarPorDesconexion();
            return;
        }
        PrinterControl.restaurarPendiente();

        // ObsiDefensa esta peleando o comiendo: nos frenamos del todo
        if (ObsiDefensa.ocupado) {
            if (!pausadoPorDefensa) {
                pausadoPorDefensa = true;
                limpiar();
                cajaActual = null;
                cambiar(Estado.VIGILAR);
                cooldown = Math.max(cooldown, 10);
                liberarPrinter();
            }
            return;
        }
        pausadoPorDefensa = false;

        if (!mc.player.isAlive()) {
            if (estado != Estado.VIGILAR) fallar("moriste");
            return;
        }

        if (cerrarEsc.get() && mc.currentScreen instanceof GameMenuScreen) {
            mc.currentScreen.close();
        }

        if (espera > 0) { espera--; return; }

        ticksEstado++;
        int max = limite(estado);
        if (max > 0 && ticksEstado > max) {
            fallar("Me trabe en el paso " + estado);
            return;
        }

        switch (estado) {
            case VIGILAR -> vigilar();
            case DECIDIR -> decidir();
            case IR -> ir();
            case PONER -> poner();
            case ABRIR -> abrir();
            case SACAR -> sacar();
            case CERRAR -> cerrar();
            case C_IR -> cIr();
            case C_ABRIR -> cAbrir();
            case C_SACAR -> cSacar();
            case C_CERRAR -> cCerrar();
            case REGRESAR -> regresar();
        }
    }

    private void reiniciarPorDesconexion() {
        PrinterControl.alDesconectar(this);
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
        cajaActual = null;
        cofreActual = null;
        regreso = null;
        volviendo = false;
        visitadosViaje.clear();
        pausadoPorDefensa = false;
        manoLista = false;
        fallos = 0;
        cooldown = 100;
        cambiar(Estado.VIGILAR);
    }

    private int limite(Estado e) {
        return switch (e) {
            case VIGILAR -> 0;
            case DECIDIR -> 40;
            case IR -> 700;
            case PONER -> 160;
            case ABRIR -> 120;
            case SACAR -> 500;
            case CERRAR -> 60;
            case C_IR, REGRESAR -> Math.max(200, timeoutViaje.get() * 20);
            case C_ABRIR -> 160;
            case C_SACAR -> 900;
            case C_CERRAR -> 60;
        };
    }

    // ------------------------------------------------------------------ estados
    private void vigilar() {
        if (cooldown > 0) { cooldown--; return; }
        if (hayMenuAbierto()) {
            // menu "fantasma" (no hay pantalla pero el cliente cree que hay un cofre abierto): lo cierra
            if (mc.currentScreen == null && ++menuTicks > 40) {
                mc.player.closeHandledScreen();
                menuTicks = 0;
            }
            return;
        }
        menuTicks = 0;

        // en un viaje: si ya no hace falta nada, volver al punto de partida
        if (regreso != null && !volviendo && !algunoNecesitaRellenar()) volviendo = true;
        if (volviendo) { cambiar(Estado.REGRESAR); return; }

        if (mc.player.age % 5 != 0) return;

        Item peor = null;
        int menor = Integer.MAX_VALUE;
        for (Item it : items.get()) {
            int n = contar(it);
            if (n > 0 || contarShulkers(it) > 0) vistos.add(it);
            if (n > minimo.get()) { avisados.remove(it); bloqueadoHasta.remove(it); fallosViaje.remove(it); }
            if (!relevante(it)) continue;
            if (n <= minimo.get() && n < menor) { menor = n; peor = it; }
        }
        if (peor == null) return;

        itemActual = peor;
        cambiar(Estado.DECIDIR);
    }

    private boolean algunoNecesitaRellenar() {
        for (Item it : items.get()) if (relevante(it) && contar(it) <= minimo.get()) return true;
        return false;
    }

    /** Un material cuenta si no esta bloqueado y (si esta activado) alguna vez lo tuvimos. */
    private boolean relevante(Item it) {
        if (bloqueado(it)) return false;
        if (!soloLoQueTengo.get() || vistos.isEmpty()) return true;
        return vistos.contains(it);
    }

    private void msg(String s) {
        if (mensajes.get()) info(s);
    }

    /** true si ese material no tiene fuente y estamos esperando para reintentar (asi no hay bucles). */
    private boolean bloqueado(Item it) {
        Long hasta = bloqueadoHasta.get(it);
        return hasta != null && mc.world != null && mc.world.getTime() < hasta;
    }

    private void bloquear(Item it, int ticks, String motivo) {
        bloqueadoHasta.put(it, mc.world.getTime() + ticks);
        String nombre = it.getDefaultStack().getName().getString();
        if (avisados.add(it)) warning(motivo.replace("{item}", nombre) + " Sigo con lo demas y reintento en " + Math.max(1, ticks / 1200) + " min.");
    }

    private void decidir() {
        if (!hayLugarPara(itemActual)) {
            avisar(itemActual, "Inventario lleno: deja slots libres.");
            terminar(100);
            return;
        }

        // 1) una shulker que ya dejamos puesta y todavia tiene material
        cajas.removeIf(c -> !(mc.world.getBlockState(c.pos).getBlock() instanceof ShulkerBoxBlock));

        Caja mejor = null;
        double mejorD = Double.MAX_VALUE;
        for (Caja c : cajas) {
            if (c.contenido.getOrDefault(itemActual, 0) <= 0) continue;
            boolean cerca = alcanza(c.pos);
            if (!cerca && (!volver.get() || c.lejos)) continue;
            double d = mc.player.getEyePos().distanceTo(Vec3d.ofCenter(c.pos));
            if (d < mejorD) { mejorD = d; mejor = c; }
        }
        if (mejor != null) {
            pausarPrinter();
            cajaActual = mejor;
            cambiar(alcanza(mejor.pos) ? Estado.ABRIR : Estado.IR);
            return;
        }

        // 2) sacar una shulker del inventario y ponerla
        if (buscarShulkerInv(itemActual) >= 0) {
            pausarPrinter();
            cambiar(Estado.PONER);
            return;
        }

        // 3) ir a buscar a los cofres
        if (prepararViaje()) {
            pausarPrinter();
            cambiar(Estado.C_IR);
            return;
        }

        // 4) en un viaje y no quedan mas cofres: volver igual
        if (regreso != null) {
            pausarPrinter();
            volviendo = true;
            cambiar(Estado.REGRESAR);
            return;
        }

        bloquear(itemActual, 1200, "No encontre {item} en shulkers ni en cofres.");
        terminar(40);
    }

    private void ir() {
        if (cajaActual == null) { cambiar(Estado.DECIDIR); return; }
        if (!(mc.world.getBlockState(cajaActual.pos).getBlock() instanceof ShulkerBoxBlock)) {
            cajas.remove(cajaActual);
            cambiar(Estado.DECIDIR);
            return;
        }
        if (alcanza(cajaActual.pos)) {
            PathManagers.get().stop();
            cambiar(Estado.ABRIR);
            return;
        }
        if (ticksEstado % 20 == 1) PathManagers.get().moveTo(cajaActual.pos, true);
    }

    private void poner() {
        switch (paso) {
            case 0 -> {
                int s = buscarShulkerInv(itemActual);
                if (s < 0) { fallar("se acabaron las shulkers"); return; }
                if (!buscarLugar()) {
                    avisar(itemActual, "No encuentro lugar para la shulker (necesito un bloque firme con 2 espacios libres al lado).");
                    terminar(200);
                    return;
                }
                if (s >= 9) {
                    hotbarSlot = slotHotbarLibre();
                    InvUtils.move().from(s).toHotbar(hotbarSlot);
                } else {
                    hotbarSlot = s;
                }
                paso = 1;
                espera = delay.get();
            }
            case 1 -> {
                if (!esShulkerCon(mc.player.getInventory().getStack(hotbarSlot), itemActual)) {
                    fallar("la shulker no llego a la hotbar");
                    return;
                }
                InvUtils.swap(hotbarSlot, true);
                mc.options.sneakKey.setPressed(true); // agachado: el click derecho coloca en vez de abrir cosas
                paso = 2;
                espera = 2;
            }
            case 2 -> {
                if (!lugarSigueValido()) {
                    if (!buscarLugar()) { fallar("se ocupo el lugar y no encuentro otro"); return; }
                }
                Vec3d hit = puntoSoporte();
                BlockPos b = soporte;
                Direction f = caraSoporte;
                Rotations.rotate(Rotations.getYaw(hit), Rotations.getPitch(hit), () -> interactuar(hit, f, b));
                paso = 3;
                espera = delay.get();
            }
            case 3 -> {
                if (mc.world.getBlockState(destino).getBlock() instanceof ShulkerBoxBlock) {
                    mc.options.sneakKey.setPressed(false);
                    InvUtils.swapBack();
                    cajaActual = new Caja(destino);
                    cajas.add(cajaActual);
                    manoLista = false;
                    cambiar(Estado.ABRIR);
                } else if (++intentos > 3) {
                    fallar("no pude poner la shulker");
                } else {
                    paso = 2;
                }
            }
        }
    }

    private void abrir() {
        if (cajaActual == null) { cambiar(Estado.DECIDIR); return; }

        if (!(mc.world.getBlockState(cajaActual.pos).getBlock() instanceof ShulkerBoxBlock)) {
            cajas.remove(cajaActual);
            cambiar(Estado.DECIDIR);
            return;
        }

        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) {
            cambiar(Estado.SACAR);
            return;
        }

        if (!alcanza(cajaActual.pos)) {
            cambiar(volver.get() && !cajaActual.lejos ? Estado.IR : Estado.DECIDIR);
            return;
        }

        // mano segura: que un click fallido no ponga obsidiana por error
        if (!manoLista) {
            int seguro = slotManoSegura();
            if (seguro >= 0) InvUtils.swap(seguro, true);
            manoLista = true;
            espera = 1;
            return;
        }

        if (ticksEstado % 10 == 1) {
            if (++intentos > 5) { fallar("no pude abrir la shulker"); return; }
            abrirBloque(cajaActual.pos);
        }
    }

    private void sacar() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler h)) {
            cambiar(Estado.ABRIR);
            return;
        }

        if (paso == 0) {
            anotarContenido(h);
            sacadosRecarga = 0;
            paso = 1;
            espera = delay.get();
            return;
        }

        if (sacadosRecarga >= stacks.get()) { cambiar(Estado.CERRAR); return; }

        int slot = -1;
        boolean habiaDelItem = false;
        for (int i = 0; i < 27; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.isEmpty() || !s.isOf(itemActual)) continue;
            habiaDelItem = true;
            if (hayLugarPara(s)) { slot = i; break; }
        }

        if (slot < 0) {
            if (habiaDelItem && sacadosRecarga == 0) {
                avisar(itemActual, "Inventario lleno: deja slots libres.");
                cooldown = 100;
            }
            cambiar(Estado.CERRAR);
            return;
        }

        InvUtils.shiftClick().slotId(slot);
        sacadosRecarga++;
        espera = delay.get();
    }

    private void cerrar() {
        if (paso == 0) {
            paso = 1;
            espera = 3;
            return;
        }
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler h) {
            anotarContenido(h);
            mc.player.closeHandledScreen();
            espera = 2;
            return;
        }
        InvUtils.swapBack();
        // la shulker vacia queda puesta en el mundo, pero la sacamos de la lista para que no crezca sin limite
        if (cajaActual != null && cajaActual.contenido.isEmpty()) cajas.remove(cajaActual);
        terminar(cooldown > 0 ? cooldown : 5);
    }

    // ------------------------------------------------------------ viaje a cofres
    private boolean prepararViaje() {
        if (!usarCofres.get()) return false;
        BlockPos c = elegirCofre(itemActual);
        if (c == null) return false;
        if (regreso == null) {
            regreso = puntoRegreso();
            visitadosViaje.clear();
            volviendo = false;
            itemViaje = itemActual;
            msg("Sin shulkers de " + itemActual.getDefaultStack().getName().getString() + ": salgo a buscar a los cofres.");
        }
        cofreActual = c;
        return true;
    }

    private void cIr() {
        if (cofreActual == null) { cambiar(Estado.DECIDIR); return; }

        if (alcanza(cofreActual)) {
            PathManagers.get().stop();
            if (!esContenedor(cofreActual)) {
                BlockPos cerca = contenedorCerca(cofreActual);
                if (cerca != null) {
                    if (codigosMalos.add("cerca:" + fmt(cofreActual))) {
                        warning("En " + fmt(cofreActual) + " no hay cofre, pero encontre uno en " + fmt(cerca) + ". Uso ese (revisa las coords de la lista).");
                    }
                    cofreActual = cerca;
                } else if (++intentos < 40) {
                    return; // espera 2 segundos: puede ser lag y que el bloque todavia no llego al cliente
                } else {
                    marcarFallo(cofreActual, "No hay ningun cofre en " + fmt(cofreActual) + " (ahi hay: " + nombreBloque(cofreActual) + "). No vuelvo a ir ahi por 10 min; revisa la lista 'cofres'.");
                    info(cofreActual).muertoHasta = mc.world.getTime() + 12000;
                    cofreActual = null;
                    cambiar(Estado.DECIDIR);
                    return;
                }
            }
            cambiar(Estado.C_ABRIR);
            return;
        }

        if (ticksEstado % 20 == 1) moverACofre(cofreActual);
    }

    private void cAbrir() {
        if (cofreActual == null) { cambiar(Estado.DECIDIR); return; }

        if (hayContenedorAbierto()) { cambiar(Estado.C_SACAR); return; }

        if (!esContenedor(cofreActual)) {
            marcarFallo(cofreActual, "El cofre en " + fmt(cofreActual) + " ya no esta. No vuelvo a ir ahi por 10 min.");
            info(cofreActual).muertoHasta = mc.world.getTime() + 12000;
            cofreActual = null;
            cambiar(Estado.DECIDIR);
            return;
        }

        if (!alcanza(cofreActual)) { cambiar(Estado.C_IR); return; }

        if (!manoLista) {
            int seguro = slotManoSegura();
            if (seguro >= 0) InvUtils.swap(seguro, true);
            manoLista = true;
            espera = 1;
            return;
        }

        if (ticksEstado % 10 == 1) {
            if (++intentos > 5) {
                marcarFallo(cofreActual, "No pude abrir el cofre en " + fmt(cofreActual) + " (tiene un bloque encima?).");
                InvUtils.swapBack();
                cofreActual = null;
                cambiar(Estado.DECIDIR);
                return;
            }
            abrirBloque(cofreActual);
        }
    }

    /** Si el cofre esta a otra altura no ignora la Y (si no, nunca llegaba): apunta al bloque de arriba del cofre. */
    private void moverACofre(BlockPos p) {
        boolean parecida = Math.abs(mc.player.getBlockY() - p.getY()) <= 3;
        PathManagers.get().moveTo(parecida ? p : p.up(), parecida);
    }

    private void cSacar() {
        if (!hayContenedorAbierto()) { cambiar(Estado.C_ABRIR); return; }

        ScreenHandler h = mc.player.currentScreenHandler;
        int n = h.slots.size() - 36; // los ultimos 36 son el inventario del jugador

        Item necesito = itemActual;

        if (paso == 0) {
            info(cofreActual).visita = mc.world.getTime();
            sacadosCofre = 0;
            paso = 1;
            espera = delay.get();
            return;
        }

        // un dub lleno de shulkers pesa cientos de KB: el contenido puede tardar en llegar al cliente.
        // No decido "esta vacio" hasta que aparezca algo en algun slot (o pasen 5 segundos).
        if (sacadosCofre == 0 && !hayAlgoEnCofre(h, n) && ticksEstado < 100) return;

        // este cofre no tiene lo que falta: lo recuerdo y me voy (nada de quedarse abriendo y cerrando)
        if (sacadosCofre == 0 && !hayEnCofre(h, n, necesito)) {
            anotarSin(cofreActual, necesito, resumenCofre(h, n, necesito));
            cambiar(Estado.C_CERRAR);
            return;
        }

        // inventario sin lugar: no puedo sacar nada, asi que no insisto con este material
        if (libres() <= reserva.get()) {
            if (sacadosCofre == 0 && !necesidadCubierta()) {
                bloquear(necesito, 1200, "Inventario sin lugar para sacar {item} del cofre: libera slots (slots-reserva).");
            }
            cambiar(Estado.C_CERRAR);
            return;
        }

        int slot = -1;

        // 1) shulker con el material que FALTA (si todavia no llevo el maximo de ese material)
        if (contarShulkers(necesito) < maxShulkers.get()) {
            for (int i = 0; i < n; i++) {
                if (esShulkerCon(h.getSlot(i).getStack(), necesito)) { slot = i; break; }
            }
        }

        // 2) shulker de los otros materiales, hasta el maximo de cada uno (para llevar de los dos)
        if (slot < 0) {
            for (int i = 0; i < n && slot < 0; i++) {
                ItemStack s = h.getSlot(i).getStack();
                for (Item it : items.get()) {
                    if (it == necesito) continue;
                    if (contarShulkers(it) < maxShulkers.get() && esShulkerCon(s, it)) { slot = i; break; }
                }
            }
        }

        // 3) stacks sueltos del material que falta (solo si no tengo ninguna shulker de ese material)
        if (slot < 0 && contarShulkers(necesito) == 0) {
            for (int i = 0; i < n; i++) {
                ItemStack s = h.getSlot(i).getStack();
                if (!s.isEmpty() && s.isOf(necesito)) { slot = i; break; }
            }
        }

        if (slot < 0) {
            // si este cofre no tiene NADA del material que falta, lo recuerdo (solo para ese material)
            if (!hayEnCofre(h, n, necesito)) anotarSin(cofreActual, necesito, resumenCofre(h, n, necesito));
            cambiar(Estado.C_CERRAR);
            return;
        }

        InvUtils.shiftClick().slotId(slot);
        info(cofreActual).sinVeces.remove(necesito);
        sacadosCofre++;
        espera = delay.get();
    }

    private void cCerrar() {
        if (paso == 0) {
            paso = 1;
            espera = 3;
            return;
        }
        if (hayContenedorAbierto()) {
            mc.player.closeHandledScreen();
            espera = 2;
            return;
        }
        InvUtils.swapBack();

        if (cofreActual != null) {
            visitadosViaje.add(cofreActual);
            if (sacadosCofre > 0) msg("Saque " + sacadosCofre + " cosas del cofre " + fmt(cofreActual) + ".");
        }

        // si todavia no tengo el material que falta, probar con otro cofre
        if (!necesidadCubierta() && libres() > reserva.get() + 1) {
            BlockPos otro = elegirCofre(itemActual);
            if (otro != null) {
                cofreActual = otro;
                cambiar(Estado.C_IR);
                return;
            }
        }

        cofreActual = null;
        volviendo = true;
        cambiar(Estado.REGRESAR);
    }

    private void regresar() {
        if (regreso == null) {
            volviendo = false;
            terminar(5);
            return;
        }

        double dx = mc.player.getX() - (regreso.getX() + 0.5);
        double dz = mc.player.getZ() - (regreso.getZ() + 0.5);
        double dy = mc.player.getY() - regreso.getY();

        if (Math.sqrt(dx * dx + dz * dz) <= 2.5 && Math.abs(dy) <= 3.0) {
            PathManagers.get().stop();
            evaluarViaje();
            msg("Volvi al punto de construccion.");
            regreso = null;
            volviendo = false;
            visitadosViaje.clear();
            terminar(10);
            return;
        }

        if (ticksEstado % 20 == 1) PathManagers.get().moveTo(regreso, false);
    }

    /** Al volver de un viaje: si no trajo el material, no insistir en bucle (se bloquea ese material un rato). */
    private void evaluarViaje() {
        Item it = itemViaje;
        itemViaje = null;
        if (it == null) return;
        if (contarShulkers(it) > 0 || contar(it) > minimo.get()) {
            fallosViaje.remove(it);
            bloqueadoHasta.remove(it);
            return;
        }
        int f = fallosViaje.merge(it, 1, Integer::sum);
        bloquear(it, Math.min(1200 * f, 6000), "No pude traer {item} de los cofres.");
    }

    /**
     * Elige el cofre mas conveniente.
     * Orden: 1) cofres marcados con el codigo de ESE material, 2) cofres sin codigo (sirven para todo),
     * 3) cofres marcados para otro material (si esta activado), 4) los encontrados cerca.
     * Dentro de cada grupo, el mas cercano.
     */
    private BlockPos elegirCofre(Item necesita) {
        long ahora = mc.world.getTime();
        List<BlockPos> lista = new ArrayList<>();
        Map<BlockPos, Set<Item>> codigos = new HashMap<>();
        for (String s : cofresCfg.get()) {
            BlockPos p = parsear(s);
            if (p == null) continue;
            if (!lista.contains(p)) lista.add(p);
            Set<Item> t = etiquetas(s);
            if (!t.isEmpty()) codigos.computeIfAbsent(p, k -> new HashSet<>()).addAll(t);
        }
        int manuales = lista.size();
        if (buscarRadio.get() > 0) escanear(buscarRadio.get(), lista);

        BlockPos mejor = null;
        double mejorScore = Double.MAX_VALUE;
        Vec3d yo = mc.player.getEyePos();
        for (int i = 0; i < lista.size(); i++) {
            BlockPos p = lista.get(i);
            if (visitadosViaje.contains(p)) continue;
            if (i >= manuales && !esContenedor(p)) continue; // cofre encontrado por el escaneo que ya no esta (lo movieron): ignorarlo
            Cofre c = cofres.get(p);
            if (c != null) {
                long esperaTicks = reintento.get() * 20L;
                if (c.muertoHasta > ahora) continue;
                if (c.fallo && ahora - c.visita < esperaTicks) continue;
                Long visto = c.sinItem.get(necesita);
                if (visto != null) {
                    int veces = c.sinVeces.getOrDefault(necesita, 1);
                    long esperaSin = esperaTicks * (1L << Math.min(veces - 1, 4)); // x1, x2, x4, x8, x16
                    if (ahora - visto < esperaSin) continue;
                }
            }

            double extra;
            if (i >= manuales) {
                extra = 100000;                                   // encontrado por el escaneo
            } else {
                Set<Item> t = codigos.get(p);
                if (t == null) extra = 20000;                     // sin codigo: sirve para todo
                else if (t.contains(necesita)) extra = 0;         // marcado para este material
                else if (!cofresOtros.get()) continue;            // marcado para otro material
                else extra = 50000;
            }

            double score = yo.distanceTo(Vec3d.ofCenter(p)) + extra;
            if (score < mejorScore) { mejorScore = score; mejor = p; }
        }
        return mejor;
    }

    /** Lee los codigos {obsi}, {obsi.cry}, {obsi+obsi.cry}... de una linea de la lista de cofres. */
    private Set<Item> etiquetas(String linea) {
        Set<Item> r = new HashSet<>();
        if (linea == null) return r;
        Matcher m = LLAVES.matcher(linea);
        while (m.find()) {
            for (String parte : m.group(1).split("[,;+|]")) {
                String c = parte.trim().toLowerCase();
                if (c.isEmpty()) continue;
                Item it = resolverCodigo(c);
                if (it != null) r.add(it);
                else if (codigosMalos.add(c)) warning("No conozco el codigo {" + c + "} de la lista de cofres (mira codigos_materiales_cofres.txt).");
            }
        }
        return r;
    }

    /** Codigo corto (obsi), nombre de bloque (crying_obsidian) o con namespace (minecraft:glowstone). */
    private Item resolverCodigo(String codigo) {
        String id = ALIAS.getOrDefault(codigo, codigo);
        if (!id.contains(":")) id = "minecraft:" + id;
        Identifier ident = Identifier.tryParse(id);
        if (ident == null || !Registries.ITEM.containsId(ident)) return null;
        return Registries.ITEM.get(ident);
    }

    private void escanear(int r, List<BlockPos> lista) {
        long ahora = mc.world.getTime();
        if (ahora - escaneoTick > 300) {
            escaneoTick = ahora;
            escaneoCache = new ArrayList<>();
            BlockPos base = mc.player.getBlockPos();
            int ry = Math.min(r, 32);
            BlockPos.Mutable m = new BlockPos.Mutable();
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -ry; dy <= ry; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        m.set(base.getX() + dx, base.getY() + dy, base.getZ() + dz);
                        Block b = mc.world.getBlockState(m).getBlock();
                        if (b instanceof ChestBlock || b instanceof BarrelBlock) escaneoCache.add(m.toImmutable());
                    }
                }
            }
        }
        for (BlockPos p : escaneoCache) if (!lista.contains(p)) lista.add(p);
    }

    /** true si el cofre abierto tiene algo del material (shulker con el o stack suelto). */
    private boolean hayEnCofre(ScreenHandler h, int n, Item it) {
        for (int i = 0; i < n; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.isEmpty()) continue;
            if (s.isOf(it) || esShulkerCon(s, it)) return true;
        }
        return false;
    }

    /** Cuantas shulkers con ese material llevo en el inventario. */
    private int contarShulkers(Item it) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            if (esShulkerCon(mc.player.getInventory().getStack(i), it)) total++;
        }
        return total;
    }

    private boolean necesidadCubierta() {
        return itemActual == null || contarShulkers(itemActual) > 0 || contar(itemActual) > minimo.get();
    }

    private BlockPos parsear(String s) {
        if (s == null) return null;
        try {
            Matcher m = Pattern.compile("-?\\d+").matcher(LLAVES.matcher(s).replaceAll(" "));
            int[] v = new int[3];
            int n = 0;
            while (n < 3 && m.find()) v[n++] = Integer.parseInt(m.group());
            return n == 3 ? new BlockPos(v[0], v[1], v[2]) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private BlockPos puntoRegreso() {
        BlockPos p = parsear(puntoRegresoCfg.get());
        return p != null ? p : mc.player.getBlockPos();
    }

    private Cofre info(BlockPos p) {
        return cofres.computeIfAbsent(p, k -> new Cofre());
    }

    /** Este cofre no tiene el material: lo recuerdo y cada vez espero mas antes de volver a abrirlo (sin bucles). */
    private void anotarSin(BlockPos p, Item it, String detalle) {
        Cofre c = info(p);
        c.sinItem.put(it, mc.world.getTime());
        c.sinVeces.merge(it, 1, Integer::sum);
        msg("Cofre " + fmt(p) + ": no tiene " + it.getDefaultStack().getName().getString() + " (" + detalle + "). Lo salto un rato.");
    }

    /** true si ya llego algo al cofre abierto (cualquier slot con un item). */
    private boolean hayAlgoEnCofre(ScreenHandler h, int n) {
        for (int i = 0; i < n; i++) {
            if (!h.getSlot(i).getStack().isEmpty()) return true;
        }
        return false;
    }

    /** Lo que el bot vio en el cofre, para entender por que dice que no hay material. */
    private String resumenCofre(ScreenHandler h, int n, Item it) {
        int conAlgo = 0, shulkers = 0, conMaterial = 0, sinDatos = 0;
        for (int i = 0; i < n; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.isEmpty()) continue;
            conAlgo++;
            if (!esShulker(s)) continue;
            shulkers++;
            if (s.get(DataComponentTypes.CONTAINER) == null) sinDatos++;
            else if (esShulkerCon(s, it)) conMaterial++;
        }
        return "vi " + conAlgo + " slots con items, " + shulkers + " shulkers, " + conMaterial + " con ese material, " + sinDatos + " sin datos de contenido";
    }

    private void marcarFallo(BlockPos p, String msg) {
        Cofre c = info(p);
        c.fallo = true;
        c.visita = mc.world.getTime();
        visitadosViaje.add(p);
        warning(msg);
    }

    private String fmt(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private boolean esContenedor(BlockPos p) {
        Block b = mc.world.getBlockState(p).getBlock();
        return b instanceof AbstractChestBlock || b instanceof BarrelBlock || b instanceof ShulkerBoxBlock;
    }

    /** Busca un contenedor pegado a esas coords (por si la lista tiene la Y o una coord corrida por 1). */
    private BlockPos contenedorCerca(BlockPos p) {
        BlockPos mejor = null;
        double md = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos q = p.add(dx, dy, dz);
                    if (!esContenedor(q)) continue;
                    double d = dx * dx + dy * dy + dz * dz;
                    if (d < md) { md = d; mejor = q; }
                }
            }
        }
        return mejor;
    }

    private String nombreBloque(BlockPos p) {
        return Registries.BLOCK.getId(mc.world.getBlockState(p).getBlock()).toString();
    }

    private boolean hayContenedorAbierto() {
        ScreenHandler h = mc.player.currentScreenHandler;
        return h != mc.player.playerScreenHandler && h.slots.size() > 36;
    }

    /** Hace click derecho en un bloque (cofre/shulker) apuntando a la cara mas cercana. */
    private void abrirBloque(BlockPos pos) {
        Vec3d ojos = mc.player.getEyePos();
        Vec3d c = Vec3d.ofCenter(pos);
        Direction cara = Direction.getFacing(ojos.x - c.x, ojos.y - c.y, ojos.z - c.z);
        Vec3d hit = c.add(cara.getOffsetX() * 0.49, cara.getOffsetY() * 0.49, cara.getOffsetZ() * 0.49);
        Rotations.rotate(Rotations.getYaw(hit), Rotations.getPitch(hit), () -> interactuar(hit, cara, pos));
    }

    // ------------------------------------------------------------------ helpers
    private void cambiar(Estado e) {
        estado = e;
        ticksEstado = 0;
        paso = 0;
        intentos = 0;
        espera = 0;
        if (e == Estado.PONER || e == Estado.ABRIR || e == Estado.C_ABRIR) manoLista = false;
    }

    /** Termina el ciclo (con exito o sin nada que hacer): devuelve el printer y vuelve a vigilar. */
    private void terminar(int cooldownTicks) {
        fallos = 0;
        cooldown = cooldownTicks;
        cajaActual = null;
        cofreActual = null;
        liberarPrinter();
        cambiar(Estado.VIGILAR);
    }

    /** Algo salio mal: limpia todo, avisa, espera un poco y reintenta. NO apaga el modulo. */
    private void fallar(String motivo) {
        if (estado == Estado.IR && cajaActual != null) cajaActual.lejos = true;

        if ((estado == Estado.C_IR || estado == Estado.C_ABRIR || estado == Estado.C_SACAR) && cofreActual != null) {
            Cofre c = info(cofreActual);
            c.fallo = true;
            c.visita = mc.world.getTime();
            visitadosViaje.add(cofreActual);
        }
        if (estado == Estado.REGRESAR) {
            regreso = null;
            volviendo = false;
            visitadosViaje.clear();
        }

        warning(motivo);
        limpiar();
        fallos++;
        cooldown = Math.min(40 * fallos, 400);
        cajaActual = null;
        cofreActual = null;
        liberarPrinter();
        cambiar(Estado.VIGILAR);
    }

    private void limpiar() {
        PathManagers.get().stop();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
        if (mc.player != null) {
            if (hayContenedorAbierto()) mc.player.closeHandledScreen();
            InvUtils.swapBack();
        }
    }

    private void avisar(Item it, String msg) {
        if (avisados.add(it)) warning(msg);
    }

    private Module modulo() {
        return Modules.get().get(printer.get());
    }

    private void pausarPrinter() {
        if (!pausar.get()) return;
        PrinterControl.pausar(this, printer.get());
    }

    /** Suelta el printer, salvo que estemos en medio de un viaje (ahi sigue apagado hasta volver). */
    private void liberarPrinter() {
        if (regreso != null) return;
        PrinterControl.liberar(this, prender.get());
    }

    /** true si hay un contenedor (cofre, shulker, etc.) abierto. */
    private boolean hayMenuAbierto() {
        return mc.player.currentScreenHandler != mc.player.playerScreenHandler;
    }

    private boolean alcanza(BlockPos p) {
        return mc.player.getEyePos().distanceTo(Vec3d.ofCenter(p)) <= 4.2;
    }

    // ---- inventario
    private int contar(Item it) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isOf(it)) total += s.getCount();
        }
        ItemStack off = mc.player.getOffHandStack();
        if (off.isOf(it)) total += off.getCount();
        return total;
    }

    private int libres() {
        int n = 0;
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    private boolean hayLugarPara(Item it) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isEmpty()) return true;
            if (s.isOf(it) && s.getCount() < s.getMaxCount()) return true;
        }
        return false;
    }

    private boolean hayLugarPara(ItemStack stack) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isEmpty()) return true;
            if (ItemStack.areItemsAndComponentsEqual(s, stack) && s.getCount() < s.getMaxCount()) return true;
        }
        return false;
    }

    private static boolean esShulker(ItemStack s) {
        return !s.isEmpty() && s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock;
    }

    private static boolean esShulkerCon(ItemStack s, Item it) {
        if (!esShulker(s)) return false;
        ContainerComponent c = s.get(DataComponentTypes.CONTAINER);
        if (c == null) return false;
        for (ItemStack x : c.iterateNonEmpty()) {
            if (x.isOf(it)) return true;
        }
        return false;
    }

    private boolean esShulkerConAlguno(ItemStack s) {
        for (Item it : items.get()) if (esShulkerCon(s, it)) return true;
        return false;
    }

    private int buscarShulkerInv(Item it) {
        for (int i = 0; i < 36; i++) {
            if (esShulkerCon(mc.player.getInventory().getStack(i), it)) return i;
        }
        return -1;
    }

    private int slotHotbarLibre() {
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getStack(i).isEmpty()) return i;
        for (int i = 0; i < 9; i++) if (!(mc.player.getInventory().getStack(i).getItem() instanceof BlockItem)) return i;
        return 8;
    }

    private int slotManoSegura() {
        for (int i = 0; i < 9; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isEmpty() || !(s.getItem() instanceof BlockItem)) return i;
        }
        return -1;
    }

    private void anotarContenido(ShulkerBoxScreenHandler h) {
        if (cajaActual == null) return;
        cajaActual.contenido.clear();
        for (int i = 0; i < 27; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (!s.isEmpty()) {
                cajaActual.contenido.merge(s.getItem(), s.getCount(), Integer::sum);
                if (items.get().contains(s.getItem())) vistos.add(s.getItem());
            }
        }
    }

    // ---- colocacion
    private boolean libre(BlockPos p) {
        BlockState st = mc.world.getBlockState(p);
        return (st.isAir() || st.isReplaceable()) && st.getFluidState().isEmpty();
    }

    private boolean buscarLugar() {
        boolean abajo = orientacion.get() == Orientacion.ABAJO;
        if (buscarLugarCon(abajo ? Direction.DOWN : Direction.UP)) return true;
        // si no hay lugar con la orientacion elegida, probar con la otra
        return buscarLugarCon(abajo ? Direction.UP : Direction.DOWN);
    }

    private boolean buscarLugarCon(Direction cara) {
        BlockPos base = mc.player.getBlockPos();
        Vec3d ojos = mc.player.getEyePos();
        BlockState estadoCaja = Blocks.SHULKER_BOX.getDefaultState();

        double mejor = Double.MAX_VALUE;
        BlockPos mejorB = null;

        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -4; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos b = base.add(dx, dy, dz);
                    BlockState sb = mc.world.getBlockState(b);
                    if (sb.isAir() || sb.hasBlockEntity() || sb.getBlock() instanceof ShulkerBoxBlock) continue;
                    if (!sb.isSideSolidFullSquare(mc.world, b, cara)) continue;

                    BlockPos s = b.offset(cara);
                    BlockPos tapa = s.offset(cara);
                    if (!libre(s) || !libre(tapa)) continue;
                    if (s.equals(base) || s.equals(base.up())) continue;
                    if (!mc.world.canPlace(estadoCaja, s, ShapeContext.absent())) continue;

                    double d = ojos.distanceTo(Vec3d.ofCenter(s));
                    if (d > 4.0) continue;
                    if (d < mejor) { mejor = d; mejorB = b; }
                }
            }
        }

        if (mejorB == null) return false;
        soporte = mejorB;
        caraSoporte = cara;
        destino = mejorB.offset(cara);
        return true;
    }

    private boolean lugarSigueValido() {
        return soporte != null && destino != null
            && libre(destino)
            && mc.world.canPlace(Blocks.SHULKER_BOX.getDefaultState(), destino, ShapeContext.absent())
            && alcanza(destino);
    }

    private Vec3d puntoSoporte() {
        Vec3d c = Vec3d.ofCenter(soporte);
        return c.add(caraSoporte.getOffsetX() * 0.5, caraSoporte.getOffsetY() * 0.5, caraSoporte.getOffsetZ() * 0.5);
    }

    private void interactuar(Vec3d hit, Direction cara, BlockPos pos) {
        if (mc.player == null || mc.interactionManager == null) return;
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, new BlockHitResult(hit, cara, pos, false));
    }
}
