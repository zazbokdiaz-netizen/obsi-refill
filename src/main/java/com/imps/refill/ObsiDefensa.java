package com.imps.refill;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * Obsi Defensa
 *
 * 1) Si algo te pega (mob hostil o jugador) se da vuelta de a poco, se acerca y le pega
 *    con criticos (salto + golpe cayendo), como un jugador real. Solo pelea con lo que
 *    te pego, no es un kill aura.
 * 2) Cuando te queda poca vida (vida + absorcion) o poca hambre (ya no podes correr)
 *    pausa el printer y a ObsiRefill, come y despues deja todo seguir normal.
 */
public class ObsiDefensa extends Module {

    /** true mientras este modulo esta comiendo o peleando. ObsiRefill se pausa cuando esta en true. */
    public static volatile boolean ocupado = false;

    private enum Modo { LIBRE, COMER, PELEA }

    private static final Item[] ARMAS = {
        Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD,
        Items.GOLDEN_SWORD, Items.WOODEN_SWORD,
        Items.NETHERITE_AXE, Items.DIAMOND_AXE, Items.IRON_AXE, Items.STONE_AXE,
        Items.GOLDEN_AXE, Items.WOODEN_AXE
    };

    // ------------------------------------------------------------------ ajustes
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgPelea = settings.createGroup("Pelea");
    private final SettingGroup sgComer = settings.createGroup("Comer");

    private final Setting<String> printer = sgGeneral.add(new StringSetting.Builder()
        .name("nombre-printer")
        .description("Nombre interno del modulo printer.")
        .defaultValue("kek-printer")
        .build());

    private final Setting<Boolean> pausarPrinter = sgGeneral.add(new BoolSetting.Builder()
        .name("pausar-printer")
        .description("Apaga el printer (y frena el baritone) mientras pelea o come.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> pelear = sgPelea.add(new BoolSetting.Builder()
        .name("pelear")
        .description("Responder a lo que te ataca.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> mobs = sgPelea.add(new BoolSetting.Builder()
        .name("mobs")
        .description("Responder a mobs hostiles que te pegaron.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> jugadores = sgPelea.add(new BoolSetting.Builder()
        .name("jugadores")
        .description("Responder a jugadores que te pegaron (los amigos de Meteor se ignoran).")
        .defaultValue(true)
        .build());

    private final Setting<Double> alcance = sgPelea.add(new DoubleSetting.Builder()
        .name("alcance")
        .description("Distancia maxima a la que pega (vanilla es 3.0).")
        .defaultValue(2.9)
        .range(2.0, 3.4)
        .sliderRange(2.0, 3.4)
        .build());

    private final Setting<Double> radioDeteccion = sgPelea.add(new DoubleSetting.Builder()
        .name("radio-deteccion")
        .description("Cuando te bajan vida, busca al atacante dentro de este radio.")
        .defaultValue(6.0)
        .range(2.0, 12.0)
        .sliderRange(2.0, 12.0)
        .build());

    private final Setting<Double> radioPelea = sgPelea.add(new DoubleSetting.Builder()
        .name("radio-pelea")
        .description("Si el atacante se aleja mas que esto, deja de pelear (no persigue).")
        .defaultValue(9.0)
        .range(3.0, 20.0)
        .sliderRange(3.0, 20.0)
        .build());

    private final Setting<Integer> olvidar = sgPelea.add(new IntSetting.Builder()
        .name("olvidar-ticks")
        .description("Ticks sin que te pegue para dejar de considerarlo atacante.")
        .defaultValue(160)
        .range(40, 600)
        .sliderRange(40, 400)
        .build());

    private final Setting<Double> giro = sgPelea.add(new DoubleSetting.Builder()
        .name("velocidad-giro")
        .description("Grados por tick que gira la camara hacia el atacante (mas bajo = mas natural).")
        .defaultValue(28.0)
        .range(5.0, 90.0)
        .sliderRange(5.0, 90.0)
        .build());

    private final Setting<Boolean> noCaer = sgPelea.add(new BoolSetting.Builder()
        .name("no-caer-al-vacio")
        .description("No camina hacia adelante si adelante no hay piso (importante en builds en el cielo): espera a que el enemigo venga.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> criticos = sgPelea.add(new BoolSetting.Builder()
        .name("criticos")
        .description("Salta y pega cayendo para hacer golpes criticos.")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> comer = sgComer.add(new BoolSetting.Builder()
        .name("comer")
        .description("Comer gap cuando te queda poca vida.")
        .defaultValue(true)
        .build());

    private final Setting<Double> vidaComer = sgComer.add(new DoubleSetting.Builder()
        .name("vida-comer")
        .description("Come cuando vida + absorcion es esto o menos (8 = 4 corazones).")
        .defaultValue(8.0)
        .range(2.0, 19.0)
        .sliderRange(2.0, 16.0)
        .build());

    private final Setting<List<Item>> comida = sgComer.add(new ItemListSetting.Builder()
        .name("comida")
        .description("Que comer, en orden de preferencia.")
        .defaultValue(Items.GOLDEN_APPLE, Items.ENCHANTED_GOLDEN_APPLE)
        .build());

    private final Setting<Integer> maxSeguidas = sgComer.add(new IntSetting.Builder()
        .name("max-seguidas")
        .description("Maximo de gaps seguidos si sigue con poca vida.")
        .defaultValue(3)
        .range(1, 6)
        .sliderRange(1, 6)
        .build());

    private final Setting<Boolean> comerHambre = sgComer.add(new BoolSetting.Builder()
        .name("comer-por-hambre")
        .description("Tambien come cuando baja la barra de hambre (con 6 o menos ya no se puede correr).")
        .defaultValue(true)
        .build());

    private final Setting<Integer> hambreMinima = sgComer.add(new IntSetting.Builder()
        .name("hambre-comer")
        .description("Come cuando la comida es esto o menos (6 = 3 pollitos, ya no podes correr).")
        .defaultValue(6)
        .range(1, 19)
        .sliderRange(1, 19)
        .build());

    private final Setting<List<Item>> comidaHambre = sgComer.add(new ItemListSetting.Builder()
        .name("comida-hambre")
        .description("Que comer cuando es por hambre (asi no gastas gaps), en orden de preferencia.")
        .defaultValue(Items.COOKED_BEEF, Items.COOKED_PORKCHOP, Items.COOKED_MUTTON, Items.COOKED_CHICKEN,
            Items.GOLDEN_CARROT, Items.BAKED_POTATO, Items.BREAD)
        .build());

    private final Setting<Boolean> gapPorHambre = sgComer.add(new BoolSetting.Builder()
        .name("gap-si-no-hay-comida")
        .description("Si tiene hambre y no tiene comida comun, come gap igual.")
        .defaultValue(true)
        .build());

    // ------------------------------------------------------------------- estado
    private Modo modo = Modo.LIBRE;
    private int gracia, paso, espera, ticksModo, ticksComiendo, seguidas, eatCooldown;
    private float ultimaVida = -1;
    private boolean cambiado;
    private long ultimoAviso = -10000;
    private final Map<Integer, Long> agresores = new HashMap<>();
    private final Random rnd = new Random();

    public ObsiDefensa() {
        super(Categories.Combat, "obsi-defensa", "Responde a golpes con criticos y come gap con poca vida, pausando el printer.");
    }

    @Override
    public void onActivate() {
        modo = Modo.LIBRE;
        ocupado = false;
        gracia = paso = espera = ticksModo = ticksComiendo = seguidas = eatCooldown = 0;
        ultimaVida = -1;
        cambiado = false;
        agresores.clear();
    }

    @Override
    public void onDeactivate() {
        terminarTodo();
        agresores.clear();
    }

    // --------------------------------------------------------------------- tick
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            ocupado = false;
            modo = Modo.LIBRE;
            cambiado = false;
            PrinterControl.alDesconectar(this); // si no, el printer quedaba apagado para siempre
            return;
        }
        PrinterControl.restaurarPendiente();

        if (!mc.player.isAlive()) {
            if (modo != Modo.LIBRE) terminarTodo();
            agresores.clear();
            ultimaVida = -1;
            return;
        }

        long ahora = mc.world.getTime();
        float total = vidaTotal();
        if (ultimaVida >= 0 && total < ultimaVida - 0.05f) alRecibirGolpe(ahora);
        ultimaVida = total;

        agresores.values().removeIf(t -> t < ahora);
        if (eatCooldown > 0) eatCooldown--;

        if (gracia > 0) { gracia--; return; }
        if (espera > 0) { espera--; return; }

        switch (modo) {
            case LIBRE -> decidirModo(total, ahora);
            case COMER -> tickComer();
            case PELEA -> tickPelea();
        }
    }

    private float vidaTotal() {
        return mc.player.getHealth() + mc.player.getAbsorptionAmount();
    }

    private void decidirModo(float total, long ahora) {
        if (debeComer() && eatCooldown == 0) {
            if (buscarComida() >= 0) {
                empezar(Modo.COMER);
                return;
            }
            aviso(pocaVida() ? "Poca vida pero no tengo gaps en el inventario." : "Tengo hambre pero no tengo comida.", ahora);
            eatCooldown = 100;
        }
        if (pelear.get() && elegirObjetivo() != null) empezar(Modo.PELEA);
    }

    private void aviso(String msg, long ahora) {
        if (ahora - ultimoAviso > 200) {
            ultimoAviso = ahora;
            warning(msg);
        }
    }

    // ------------------------------------------------------------ control de modo
    private void empezar(Modo m) {
        ocupado = true;
        if (pausarPrinter.get()) PrinterControl.pausar(this, printer.get());
        PathManagers.get().stop();
        modo = m;
        paso = 0;
        ticksModo = 0;
        ticksComiendo = 0;
        gracia = 3; // deja que ObsiRefill se frene y limpie antes de tocar el inventario
        soltarTeclas();
    }

    private void cambiarModo(Modo m) {
        soltarTeclas();
        modo = m;
        paso = 0;
        ticksModo = 0;
        ticksComiendo = 0;
        espera = 0;
    }

    private void terminarTodo() {
        soltarTeclas();
        if (cambiado && mc.player != null) InvUtils.swapBack();
        cambiado = false;
        modo = Modo.LIBRE;
        ocupado = false;
        PrinterControl.liberar(this, false);
    }

    private void soltarMovimiento() {
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
    }

    private void soltarTeclas() {
        if (mc.options == null) return;
        soltarMovimiento();
        mc.options.useKey.setPressed(false);
    }

    // -------------------------------------------------------------------- COMER
    private void tickComer() {
        ticksModo++;
        soltarMovimiento();

        if (ticksModo > 250) {
            eatCooldown = 100;
            salirDeComer();
            return;
        }

        switch (paso) {
            case 0 -> {
                int s = buscarComida();
                if (s < 0) { eatCooldown = 100; salirDeComer(); return; }
                if (s >= 9) {
                    int hb = hotbarParaComida();
                    InvUtils.move().from(s).toHotbar(hb);
                    paso = 1;
                    espera = 3;
                } else {
                    InvUtils.swap(s, true);
                    cambiado = true;
                    paso = 2;
                    ticksComiendo = 0;
                    espera = 1;
                }
            }
            case 1 -> {
                int s = buscarComida();
                if (s < 0 || s >= 9) { eatCooldown = 100; salirDeComer(); return; }
                InvUtils.swap(s, true);
                cambiado = true;
                paso = 2;
                ticksComiendo = 0;
                espera = 1;
            }
            case 2 -> {
                ticksComiendo++;
                mc.options.useKey.setPressed(true);
                if (ticksComiendo > 8 && !mc.player.isUsingItem()) {
                    mc.options.useKey.setPressed(false);
                    terminarComida();
                } else if (ticksComiendo > 90) {
                    mc.options.useKey.setPressed(false);
                    eatCooldown = 100;
                    salirDeComer();
                }
            }
        }
    }

    private void terminarComida() {
        seguidas++;
        if (debeComer() && seguidas < maxSeguidas.get() && buscarComida() >= 0) {
            paso = 0;
            ticksComiendo = 0;
            espera = 2;
            return;
        }
        seguidas = 0;
        eatCooldown = 60;
        salirDeComer();
    }

    private void salirDeComer() {
        mc.options.useKey.setPressed(false);
        if (pelear.get() && elegirObjetivo() != null) cambiarModo(Modo.PELEA);
        else terminarTodo();
    }

    private boolean pocaVida() {
        return vidaTotal() <= vidaComer.get();
    }

    private boolean tieneHambre() {
        return comerHambre.get() && mc.player.getHungerManager().getFoodLevel() <= hambreMinima.get();
    }

    private boolean debeComer() {
        return comer.get() && (pocaVida() || tieneHambre());
    }

    /** Con poca vida: gaps. Solo por hambre: comida comun primero, y gap si no hay (si esta permitido). */
    private int buscarComida() {
        if (!pocaVida()) {
            int s = buscarEn(comidaHambre.get());
            if (s >= 0) return s;
            if (!gapPorHambre.get()) return -1;
        }
        return buscarEn(comida.get());
    }

    private int buscarEn(List<Item> lista) {
        for (Item it : lista) {
            for (int i = 0; i < 36; i++) {
                ItemStack s = mc.player.getInventory().getStack(i);
                if (!s.isEmpty() && s.isOf(it)) return i;
            }
        }
        return -1;
    }

    private int hotbarParaComida() {
        for (int i = 0; i < 9; i++) if (mc.player.getInventory().getStack(i).isEmpty()) return i;
        for (int i = 8; i >= 0; i--) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!(s.getItem() instanceof BlockItem) && !esArma(s)) return i;
        }
        return 8;
    }

    // -------------------------------------------------------------------- PELEA
    private void tickPelea() {
        ticksModo++;

        // la vida manda: si bajo mucho, primero comer
        if (debeComer() && eatCooldown == 0 && buscarComida() >= 0) {
            cambiarModo(Modo.COMER);
            return;
        }

        LivingEntity t = elegirObjetivo();
        if (t == null || ticksModo > 1200) {
            if (ticksModo > 1200) agresores.clear();
            terminarTodo();
            return;
        }

        // arma en la mano
        if (!esArma(mc.player.getMainHandStack())) {
            int a = slotArma();
            if (a >= 0) {
                InvUtils.swap(a, true);
                cambiado = true;
                espera = 1;
                return;
            }
        }

        apuntar(t);

        double d = distanciaHitbox(t);
        boolean enAlcance = d <= alcance.get();
        boolean apuntando = mc.targetedEntity == t;
        float cd = mc.player.getAttackCooldownProgress(0.5f);

        // sin correr: correr anula los criticos
        mc.player.setSprinting(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.forwardKey.setPressed(d > 2.3 && (!noCaer.get() || haySueloAdelante()));

        boolean critPosible = criticos.get() && !mc.player.isTouchingWater() && !mc.player.isClimbing();

        if (critPosible) {
            if (mc.player.isOnGround()) {
                mc.options.jumpKey.setPressed(d <= alcance.get() + 0.6 && cd >= 0.55f);
            } else {
                mc.options.jumpKey.setPressed(false);
                boolean cayendo = mc.player.getVelocity().y < -0.03 && mc.player.fallDistance > 0;
                if (cayendo && enAlcance && apuntando && cd >= 0.95f) golpear(t);
            }
        } else {
            mc.options.jumpKey.setPressed(false);
            if (enAlcance && apuntando && cd >= 0.95f) golpear(t);
        }
    }

    /** true si 1 y 2 bloques adelante (segun hacia donde mira) hay piso en los 3 bloques de abajo. */
    private boolean haySueloAdelante() {
        double yr = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(yr);
        double fz = Math.cos(yr);
        int y0 = mc.player.getBlockPos().getY();
        for (double dist : new double[] {0.9, 1.7}) {
            int bx = MathHelper.floor(mc.player.getX() + fx * dist);
            int bz = MathHelper.floor(mc.player.getZ() + fz * dist);
            boolean hay = false;
            for (int dy = 1; dy <= 3; dy++) {
                BlockPos p = new BlockPos(bx, y0 - dy, bz);
                if (!mc.world.getBlockState(p).getCollisionShape(mc.world, p).isEmpty()) { hay = true; break; }
            }
            if (!hay) return false;
        }
        return true;
    }

    private void golpear(Entity t) {
        mc.interactionManager.attackEntity(mc.player, t);
        mc.player.swingHand(Hand.MAIN_HAND);
    }

    /** Gira la camara de a poco hacia el objetivo, con un poco de variacion. */
    private void apuntar(LivingEntity t) {
        Vec3d ojos = mc.player.getEyePos();
        double dx = t.getX() - ojos.x;
        double dy = (t.getY() + t.getHeight() * 0.7) - ojos.y;
        double dz = t.getZ() - ojos.z;
        double h = Math.sqrt(dx * dx + dz * dz);

        float yawObj = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitchObj = (float) (-Math.toDegrees(Math.atan2(dy, h)));

        float paso = (float) (giro.get() * (0.75 + rnd.nextDouble() * 0.5));
        float dYaw = MathHelper.wrapDegrees(yawObj - mc.player.getYaw());
        float dPitch = pitchObj - mc.player.getPitch();

        float nuevoYaw = mc.player.getYaw() + MathHelper.clamp(dYaw, -paso, paso);
        float nuevoPitch = mc.player.getPitch() + MathHelper.clamp(dPitch, -paso * 0.6f, paso * 0.6f);

        mc.player.setYaw(nuevoYaw);
        mc.player.setPitch(MathHelper.clamp(nuevoPitch, -90.0f, 90.0f));
    }

    /** Distancia del ojo al punto mas cercano de la hitbox del objetivo. */
    private double distanciaHitbox(Entity t) {
        Vec3d ojos = mc.player.getEyePos();
        Box b = t.getBoundingBox();
        double cx = MathHelper.clamp(ojos.x, b.minX, b.maxX);
        double cy = MathHelper.clamp(ojos.y, b.minY, b.maxY);
        double cz = MathHelper.clamp(ojos.z, b.minZ, b.maxZ);
        return ojos.distanceTo(new Vec3d(cx, cy, cz));
    }

    // ------------------------------------------------------------ atacantes
    private void alRecibirGolpe(long ahora) {
        if (!pelear.get()) return;
        // dano que no es de un golpe (fuego, lava): no buscar a nadie a quien culpar
        if (mc.player.isOnFire() || mc.player.isInLava()) return;
        long hasta = ahora + olvidar.get();

        // si el que ya sabemos que ataca sigue cerca, solo se refresca
        boolean refrescado = false;
        for (Integer id : new ArrayList<>(agresores.keySet())) {
            Entity e = mc.world.getEntityById(id);
            if (e != null && e.isAlive() && mc.player.distanceTo(e) <= radioDeteccion.get()) {
                agresores.put(id, hasta);
                refrescado = true;
            }
        }
        if (refrescado) return;

        // si no, buscamos al mas probable: el mas cerca que nos esta mirando
        LivingEntity mejor = null;
        double mejorScore = Double.MAX_VALUE;
        for (Entity e : mc.world.getEntities()) {
            if (!(e instanceof LivingEntity)) continue;
            LivingEntity le = (LivingEntity) e;
            if (!esAmenaza(le)) continue;

            double d = mc.player.distanceTo(le);
            if (d > radioDeteccion.get()) continue;
            if (!mc.player.canSee(le)) continue; // si no lo veo, no pudo ser el

            Vec3d mirada = le.getRotationVec(1.0f);
            Vec3d haciaMi = mc.player.getEyePos().subtract(le.getEyePos()).normalize();
            double score = d - (mirada.dotProduct(haciaMi) > 0.3 ? 3.0 : 0.0);
            if (score < mejorScore) {
                mejorScore = score;
                mejor = le;
            }
        }
        if (mejor != null) agresores.put(mejor.getId(), hasta);
    }

    private boolean esAmenaza(LivingEntity le) {
        if (le == mc.player || !le.isAlive()) return false;
        if (le instanceof PlayerEntity) {
            PlayerEntity p = (PlayerEntity) le;
            if (!jugadores.get() || p.isSpectator()) return false;
            return !Friends.get().isFriend(p);
        }
        return mobs.get() && le instanceof Monster;
    }

    private LivingEntity elegirObjetivo() {
        LivingEntity mejor = null;
        double mejorD = Double.MAX_VALUE;
        for (Integer id : agresores.keySet()) {
            Entity e = mc.world.getEntityById(id);
            if (!(e instanceof LivingEntity)) continue;
            LivingEntity le = (LivingEntity) e;
            if (!esAmenaza(le)) continue;
            double d = mc.player.distanceTo(le);
            if (d > radioPelea.get()) continue;
            if (d < mejorD) {
                mejorD = d;
                mejor = le;
            }
        }
        return mejor;
    }

    // ------------------------------------------------------------------ armas
    private boolean esArma(ItemStack s) {
        if (s.isEmpty()) return false;
        for (Item a : ARMAS) if (s.isOf(a)) return true;
        return false;
    }

    private int slotArma() {
        for (Item a : ARMAS) {
            for (int i = 0; i < 9; i++) {
                ItemStack s = mc.player.getInventory().getStack(i);
                if (!s.isEmpty() && s.isOf(a)) return i;
            }
        }
        return -1;
    }
}
