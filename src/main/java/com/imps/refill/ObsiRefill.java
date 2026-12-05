package com.imps.refill;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.ShulkerBoxMenu;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Obsi Refill 0.2.0
 *
 * Cuando te queda poco material, agarra una shulker del inventario, la pone
 * (por defecto boca abajo, colgando del logo), saca todo lo que pueda y LA DEJA
 * PUESTA. La proxima vez que falte material vuelve a esa misma shulker si
 * todavia tiene. No rompe ni recoge nada.
 */
public class ObsiRefill extends Module {

    public enum Orientacion { ABAJO, ARRIBA }

    private enum Estado { VIGILAR, DECIDIR, IR, PONER, ABRIR, SACAR, CERRAR }

    /** Una shulker que dejamos puesta en el mundo. */
    private static class Caja {
        final BlockPos pos;
        final Map<Item, Integer> contenido = new HashMap<>();
        boolean lejos = false; // no pudimos llegar hasta ella con el path manager

        Caja(BlockPos pos) { this.pos = pos; }
    }

    // ------------------------------------------------------------------ ajustes
    private final SettingGroup sg = settings.getDefaultGroup();

    private final Setting<List<Item>> items = sg.add(new ItemListSetting.Builder()
        .name("items")
        .description("Materiales a rellenar (cada uno por separado).")
        .defaultValue(Items.OBSIDIAN, Items.CRYING_OBSIDIAN)
        .build());

    private final Setting<Integer> minimo = sg.add(new IntSetting.Builder()
        .name("minimo")
        .description("Rellena cuando te queda esta cantidad de ese material o menos.")
        .defaultValue(64)
        .range(0, 2304)
        .sliderRange(0, 512)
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

    // ------------------------------------------------------------------- estado
    private Estado estado = Estado.VIGILAR;
    private int espera, ticksEstado, paso, intentos, cooldown, fallos;

    private Item itemActual;
    private Caja cajaActual;
    private final List<Caja> cajas = new ArrayList<>();
    private final Set<Item> avisados = new HashSet<>();

    // colocacion
    private BlockPos soporte, destino;
    private Direction caraSoporte;
    private int hotbarSlot = -1;
    private boolean manoLista;

    // sacar
    private int sacadosRecarga;

    // printer
    private boolean printerPausado, printerEstabaOn;

    public ObsiRefill() {
        super(Categories.Player, "obsi-refill", "Saca obsidiana de shulkers puestas bajo el logo cuando se te acaba.");
    }

    // --------------------------------------------------------------- ciclo vida
    @Override
    public void onActivate() {
        cajas.clear();
        avisados.clear();
        printerPausado = false;
        fallos = 0;
        cooldown = 0;
        cambiar(Estado.VIGILAR);
        if (modulo() == null) {
            warning("No encontre el modulo '" + printer.get() + "'. Revisa el nombre.");
        }
    }

    @Override
    public void onDeactivate() {
        limpiar();
        restaurarPrinter();
    }

    // --------------------------------------------------------------------- tick
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        if (!mc.player.isAlive()) {
            if (estado != Estado.VIGILAR) fallar("moriste");
            return;
        }

        if (cerrarEsc.get()) {
            Screen pantalla = pantallaActual();
            if (pantalla instanceof PauseScreen) pantalla.onClose();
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
        }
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
        };
    }

    // ------------------------------------------------------------------ estados
    private void vigilar() {
        if (cooldown > 0) { cooldown--; return; }
        if (hayMenuAbierto()) return;
        if (mc.player.tickCount % 5 != 0) return;

        Item peor = null;
        int menor = Integer.MAX_VALUE;
        for (Item it : items.get()) {
            int n = contar(it);
            if (n > minimo.get()) avisados.remove(it);
            if (n <= minimo.get() && n < menor) { menor = n; peor = it; }
        }
        if (peor == null) return;

        itemActual = peor;
        cambiar(Estado.DECIDIR);
    }

    private void decidir() {
        if (!hayLugarPara(itemActual)) {
            avisar(itemActual, "Inventario lleno: deja slots libres.");
            terminar(100);
            return;
        }

        // 1) una shulker que ya dejamos puesta y todavia tiene material
        cajas.removeIf(c -> !(mc.level.getBlockState(c.pos).getBlock() instanceof ShulkerBoxBlock));

        Caja mejor = null;
        double mejorD = Double.MAX_VALUE;
        for (Caja c : cajas) {
            if (c.contenido.getOrDefault(itemActual, 0) <= 0) continue;
            boolean cerca = alcanza(c.pos);
            if (!cerca && (!volver.get() || c.lejos)) continue;
            double d = mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(c.pos));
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

        avisar(itemActual, "No quedan shulkers con " + itemActual.getDefaultInstance().getHoverName().getString() + ".");
        terminar(200);
    }

    private void ir() {
        if (cajaActual == null) { cambiar(Estado.DECIDIR); return; }
        if (!(mc.level.getBlockState(cajaActual.pos).getBlock() instanceof ShulkerBoxBlock)) {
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
                if (!esShulkerCon(mc.player.getInventory().getItem(hotbarSlot), itemActual)) {
                    fallar("la shulker no llego a la hotbar");
                    return;
                }
                InvUtils.swap(hotbarSlot, true);
                paso = 2;
                espera = 1;
            }
            case 2 -> {
                if (!lugarSigueValido()) {
                    if (!buscarLugar()) { fallar("se ocupo el lugar y no encuentro otro"); return; }
                }
                Vec3 hit = puntoSoporte();
                BlockPos b = soporte;
                Direction f = caraSoporte;
                Rotations.rotate(Rotations.getYaw(hit), Rotations.getPitch(hit), () -> interactuar(hit, f, b));
                paso = 3;
                espera = delay.get();
            }
            case 3 -> {
                if (mc.level.getBlockState(destino).getBlock() instanceof ShulkerBoxBlock) {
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

        if (!(mc.level.getBlockState(cajaActual.pos).getBlock() instanceof ShulkerBoxBlock)) {
            cajas.remove(cajaActual);
            cambiar(Estado.DECIDIR);
            return;
        }

        if (mc.player.containerMenu instanceof ShulkerBoxMenu) {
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
            Vec3 ojos = mc.player.getEyePosition();
            Vec3 c = Vec3.atCenterOf(cajaActual.pos);
            Direction cara = Direction.getApproximateNearest(ojos.x - c.x, ojos.y - c.y, ojos.z - c.z);
            Vec3 hit = c.add(cara.getStepX() * 0.49, cara.getStepY() * 0.49, cara.getStepZ() * 0.49);
            BlockPos p = cajaActual.pos;
            Rotations.rotate(Rotations.getYaw(hit), Rotations.getPitch(hit), () -> interactuar(hit, cara, p));
        }
    }

    private void sacar() {
        // si el menu se cerro (por ejemplo con ESC), volver a abrir
        if (!(mc.player.containerMenu instanceof ShulkerBoxMenu h)) {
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
            ItemStack s = h.getSlot(i).getItem();
            if (s.isEmpty() || !s.is(itemActual)) continue;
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
            // dejar que el servidor termine de actualizar los slots antes de contar
            paso = 1;
            espera = 3;
            return;
        }
        if (mc.player.containerMenu instanceof ShulkerBoxMenu h) {
            anotarContenido(h);
            mc.player.closeContainer();
            espera = 2;
            return;
        }
        InvUtils.swapBack();
        terminar(cooldown > 0 ? cooldown : 5);
    }

    // ------------------------------------------------------------------ helpers
    private void cambiar(Estado e) {
        estado = e;
        ticksEstado = 0;
        paso = 0;
        intentos = 0;
        espera = 0;
        if (e == Estado.PONER || e == Estado.ABRIR) manoLista = false;
    }

    /** Termina el ciclo con exito (o sin nada que hacer): devuelve el printer y vuelve a vigilar. */
    private void terminar(int cooldownTicks) {
        fallos = 0;
        cooldown = cooldownTicks;
        cajaActual = null;
        restaurarPrinter();
        cambiar(Estado.VIGILAR);
    }

    /** Algo salio mal: limpia todo, avisa, espera un poco y reintenta. NO apaga el modulo. */
    private void fallar(String motivo) {
        if (estado == Estado.IR && cajaActual != null) cajaActual.lejos = true;
        warning(motivo);
        limpiar();
        fallos++;
        cooldown = Math.min(40 * fallos, 400);
        cajaActual = null;
        restaurarPrinter();
        cambiar(Estado.VIGILAR);
    }

    private void limpiar() {
        PathManagers.get().stop();
        if (mc.player != null) {
            if (mc.player.containerMenu instanceof ShulkerBoxMenu) mc.player.closeContainer();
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
        if (!pausar.get() || printerPausado) return;
        Module m = modulo();
        if (m == null) return;
        printerEstabaOn = m.isActive();
        if (printerEstabaOn) m.toggle();
        printerPausado = true;
    }

    private void restaurarPrinter() {
        if (!printerPausado) return;
        printerPausado = false;
        Module m = modulo();
        if (m == null) return;
        if ((prender.get() || printerEstabaOn) && !m.isActive()) m.toggle();
    }

    private static Field campoPantalla;
    private static boolean campoBuscado;

    /** Pantalla actual (buscada por tipo para no depender del nombre del campo). */
    private Screen pantallaActual() {
        try {
            if (!campoBuscado) {
                campoBuscado = true;
                for (Field f : Minecraft.class.getDeclaredFields()) {
                    if (f.getType() == Screen.class && !Modifier.isStatic(f.getModifiers())) {
                        f.setAccessible(true);
                        campoPantalla = f;
                        break;
                    }
                }
            }
            return campoPantalla == null ? null : (Screen) campoPantalla.get(mc);
        } catch (Throwable t) {
            return null;
        }
    }

    /** true si hay un contenedor (cofre, shulker, etc.) abierto. */
    private boolean hayMenuAbierto() {
        return mc.player.containerMenu != mc.player.inventoryMenu;
    }

    private boolean alcanza(BlockPos p) {
        return mc.player.getEyePosition().distanceTo(Vec3.atCenterOf(p)) <= 4.2;
    }

    // ---- inventario
    private int contar(Item it) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.is(it)) total += s.getCount();
        }
        ItemStack off = mc.player.getOffhandItem();
        if (off.is(it)) total += off.getCount();
        return total;
    }

    private boolean hayLugarPara(Item it) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.isEmpty()) return true;
            if (s.is(it) && s.getCount() < s.getMaxStackSize()) return true;
        }
        return false;
    }

    private boolean hayLugarPara(ItemStack stack) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.isEmpty()) return true;
            if (ItemStack.isSameItemSameComponents(s, stack) && s.getCount() < s.getMaxStackSize()) return true;
        }
        return false;
    }

    private static boolean esShulker(ItemStack s) {
        return !s.isEmpty() && s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock;
    }

    private static boolean esShulkerCon(ItemStack s, Item it) {
        if (!esShulker(s)) return false;
        ItemContainerContents c = s.get(DataComponents.CONTAINER);
        if (c == null) return false;
        for (Object x : c.nonEmptyItems()) {
            if (esDelItem(x, it)) return true;
        }
        return false;
    }

    /**
     * Dice si un elemento del contenido de la shulker es el item buscado.
     * Busca por tipo (ItemStack, Item o Holder) para no depender de como se llame cada metodo.
     */
    private static boolean esDelItem(Object e, Item it) {
        if (e instanceof ItemStack st) return st.is(it);
        for (java.lang.reflect.Method m : e.getClass().getMethods()) {
            if (m.getParameterCount() != 0 || m.getReturnType() == void.class) continue;
            if (m.getDeclaringClass() == Object.class) continue;
            try {
                m.setAccessible(true);
                Object r = m.invoke(e);
                if (r instanceof ItemStack st2 && st2.is(it)) return true;
                if (r instanceof Item i && i == it) return true;
                if (r instanceof Holder<?> h && h.value() == it) return true;
            } catch (Throwable ignored) {
                // seguimos con el siguiente metodo
            }
        }
        return false;
    }

    private int buscarShulkerInv(Item it) {
        for (int i = 0; i < 36; i++) {
            if (esShulkerCon(mc.player.getInventory().getItem(i), it)) return i;
        }
        return -1;
    }

    private int slotHotbarLibre() {
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getItem(i).isEmpty()) return i;
        for (int i = 0; i < 9; i++) if (!(mc.player.getInventory().getItem(i).getItem() instanceof BlockItem)) return i;
        return 8;
    }

    private int slotManoSegura() {
        for (int i = 0; i < 9; i++) {
            ItemStack s = mc.player.getInventory().getItem(i);
            if (s.isEmpty() || !(s.getItem() instanceof BlockItem)) return i;
        }
        return -1;
    }

    private void anotarContenido(ShulkerBoxMenu h) {
        if (cajaActual == null) return;
        cajaActual.contenido.clear();
        for (int i = 0; i < 27; i++) {
            ItemStack s = h.getSlot(i).getItem();
            if (!s.isEmpty()) cajaActual.contenido.merge(s.getItem(), s.getCount(), Integer::sum);
        }
    }

    // ---- colocacion
    private boolean libre(BlockPos p) {
        BlockState st = mc.level.getBlockState(p);
        return (st.isAir() || st.canBeReplaced()) && st.getFluidState().isEmpty();
    }

    private boolean buscarLugar() {
        boolean abajo = orientacion.get() == Orientacion.ABAJO;
        Direction cara = abajo ? Direction.DOWN : Direction.UP;
        BlockPos base = mc.player.blockPosition();
        Vec3 ojos = mc.player.getEyePosition();
        BlockState estadoCaja = Blocks.SHULKER_BOX.defaultBlockState();

        double mejor = Double.MAX_VALUE;
        BlockPos mejorB = null;

        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -4; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    BlockPos b = base.offset(dx, dy, dz);
                    BlockState sb = mc.level.getBlockState(b);
                    if (sb.isAir() || sb.hasBlockEntity() || sb.getBlock() instanceof ShulkerBoxBlock) continue;
                    if (!sb.isFaceSturdy(mc.level, b, cara)) continue;

                    BlockPos s = b.relative(cara);
                    BlockPos tapa = s.relative(cara);
                    if (!libre(s) || !libre(tapa)) continue;
                    if (s.equals(base) || s.equals(base.above())) continue;
                    if (!mc.level.isUnobstructed(estadoCaja, s, CollisionContext.empty())) continue;

                    double d = ojos.distanceTo(Vec3.atCenterOf(s));
                    if (d > 4.0) continue;
                    if (d < mejor) { mejor = d; mejorB = b; }
                }
            }
        }

        if (mejorB == null) return false;
        soporte = mejorB;
        caraSoporte = cara;
        destino = mejorB.relative(cara);
        return true;
    }

    private boolean lugarSigueValido() {
        return soporte != null && destino != null
            && libre(destino)
            && mc.level.isUnobstructed(Blocks.SHULKER_BOX.defaultBlockState(), destino, CollisionContext.empty())
            && alcanza(destino);
    }

    private Vec3 puntoSoporte() {
        Vec3 c = Vec3.atCenterOf(soporte);
        return c.add(caraSoporte.getStepX() * 0.5, caraSoporte.getStepY() * 0.5, caraSoporte.getStepZ() * 0.5);
    }

    private void interactuar(Vec3 hit, Direction cara, BlockPos pos) {
        if (mc.player == null || mc.gameMode == null) return;
        mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, cara, pos, false));
    }
}
