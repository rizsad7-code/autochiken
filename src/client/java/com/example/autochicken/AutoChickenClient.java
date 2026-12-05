package com.example.autochicken;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.passive.ChickenEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

public class AutoChickenClient implements ClientModInitializer {
    // ===== PENGATURAN (20 tick = 1 detik) =====
    private static final double SEARCH_RADIUS = 16.0;
    private static final double CLICK_REACH = 2.6;     // boleh klik kalau kursor kena ayam
    private static final double STOP_DIST = 1.7;       // berhenti maju kalau sudah sedekat ini
    private static final boolean USE_SPRINT = false;   // true = boleh lari kalau ayam jauh

    private static final int CLICK_DELAY_MIN = 12;     // jeda sebelum klik setelah kursor kena ayam
    private static final int CLICK_DELAY_RANDOM = 12;  // + acak 0 sampai 12 tick
    private static final int POST_KILL_MIN = 20;       // jeda setelah ayam mati sebelum cari ayam lain
    private static final int POST_KILL_RANDOM = 20;
    private static final int FORCE_CLICK_TICKS = 60;   // 3 detik menatap tanpa kena -> klik paksa
    private static final int MAX_TARGET_TICKS = 1200;  // 60 detik, pengaman kalau ayam tidak pernah mati

    private static final float TURN_SMOOTH = 0.15f;    // makin kecil = makin pelan
    private static final float MAX_YAW_STEP = 6f;
    private static final float MAX_PITCH_STEP = 4f;
    // ==========================================

    private static KeyBinding toggleKey;
    private static boolean enabled = false;
    private static int cooldown = 0;
    private static int pressTicks = 0;
    private static final Random RNG = new Random();

    private static final Set<Integer> skipped = new HashSet<>();
    private static int targetId = -1;
    private static int targetTicks = 0;
    private static int nearTicks = 0;
    private static int aimedTicks = 0;
    private static int clickDelay = 0;
    private static boolean clickedTarget = false; // sudah diklik 1x -> tunggu sampai mati

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autochicken.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                KeyBinding.Category.create(Identifier.of("autochicken", "main"))));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void releaseAll(MinecraftClient client) {
        client.options.forwardKey.setPressed(false);
        client.options.jumpKey.setPressed(false);
        client.options.sprintKey.setPressed(false);
        client.options.useKey.setPressed(false);
    }

    private void onTick(MinecraftClient client) {
        if (client.player == null || client.world == null) return;

        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            skipped.clear();
            targetId = -1;
            clickedTarget = false;
            cooldown = 0;
            pressTicks = 0;
            nearTicks = 0;
            aimedTicks = 0;
            client.player.sendMessage(
                    Text.literal("AutoChicken: " + (enabled ? "ON" : "OFF")), true);
            if (!enabled) releaseAll(client);
        }
        if (!enabled) return;

        // Sedang menahan klik kanan beberapa tick (tetap dihitung 1 klik)
        if (pressTicks > 0) {
            pressTicks--;
            client.options.useKey.setPressed(pressTicks > 0);
            return;
        }

        // Jeda setelah ayam mati
        if (cooldown > 0) {
            cooldown--;
            releaseAll(client);
            return;
        }

        skipped.removeIf(id -> client.world.getEntityById(id) == null);

        var player = client.player;
        ChickenEntity chicken = null;

        // 1) Lanjutkan target yang sudah dikunci
        if (targetId != -1) {
            Entity locked = client.world.getEntityById(targetId);
            if (locked instanceof ChickenEntity found && found.isAlive()) {
                targetTicks++;
                if (targetTicks > MAX_TARGET_TICKS
                        || player.distanceTo(found) > SEARCH_RADIUS * 1.5) {
                    skipped.add(targetId); // tidak mati / tidak terjangkau, lewati
                    targetId = -1;
                    clickedTarget = false;
                    releaseAll(client);
                } else {
                    chicken = found;
                }
            } else {
                // Ayam mati atau hilang -> cari ayam berikutnya
                targetId = -1;
                clickedTarget = false;
                cooldown = POST_KILL_MIN + RNG.nextInt(POST_KILL_RANDOM);
                releaseAll(client);
                return;
            }
        }

        // 2) Pilih ayam terdekat yang belum dilewati, lalu kunci
        if (chicken == null) {
            Box area = player.getBoundingBox().expand(SEARCH_RADIUS);
            Optional<ChickenEntity> nearest = client.world
                    .getEntitiesByClass(ChickenEntity.class, area,
                            c -> c.isAlive() && !skipped.contains(c.getId()))
                    .stream()
                    .min(Comparator.comparingDouble(player::squaredDistanceTo));

            if (nearest.isEmpty()) {
                releaseAll(client);
                return;
            }
            chicken = nearest.get();
            targetId = chicken.getId();
            targetTicks = 0;
            nearTicks = 0;
            aimedTicks = 0;
            clickDelay = CLICK_DELAY_MIN + RNG.nextInt(CLICK_DELAY_RANDOM);
            clickedTarget = false;
        }

        // Sudah diklik: diam dan tunggu ayam mati
        if (clickedTarget) {
            releaseAll(client);
            return;
        }

        // Menoleh halus ke arah ayam
        double dx = chicken.getX() - player.getX();
        double dy = (chicken.getY() + chicken.getHeight() / 2) - player.getEyeY();
        double dz = chicken.getZ() - player.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);

        float targetYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float targetPitch = (float) -Math.toDegrees(Math.atan2(dy, flat));

        float yawDiff = MathHelper.wrapDegrees(targetYaw - player.getYaw());
        float pitchDiff = targetPitch - player.getPitch();

        player.setYaw(player.getYaw()
                + MathHelper.clamp(yawDiff * TURN_SMOOTH, -MAX_YAW_STEP, MAX_YAW_STEP));
        player.setPitch(player.getPitch()
                + MathHelper.clamp(pitchDiff * TURN_SMOOTH, -MAX_PITCH_STEP, MAX_PITCH_STEP));

        double dist = player.distanceTo(chicken);
        float absYaw = Math.abs(yawDiff);
        boolean facing = absYaw < 40f;

        // Ayam yang sedang tepat di kursor (ayam mana pun)
        ChickenEntity aimed = null;
        if (client.crosshairTarget instanceof EntityHitResult ehr
                && ehr.getEntity() instanceof ChickenEntity hitChicken
                && hitChicken.isAlive()) {
            aimed = hitChicken;
        }

        if (dist > CLICK_REACH) {
            // Masih jauh: jalan mendekat
            nearTicks = 0;
            aimedTicks = 0;
            client.options.forwardKey.setPressed(facing);
            client.options.sprintKey.setPressed(USE_SPRINT && facing && dist > 6.0 && absYaw < 20f);
            client.options.jumpKey.setPressed(facing && player.horizontalCollision);
        } else {
            client.options.sprintKey.setPressed(false);
            client.options.jumpKey.setPressed(false);

            if (aimed != null) {
                // Kursor kena ayam: berhenti, tunggu sebentar, lalu klik kanan 1x
                client.options.forwardKey.setPressed(false);
                aimedTicks++;
                if (aimedTicks >= clickDelay) {
                    targetId = aimed.getId();
                    client.options.useKey.setPressed(true);
                    pressTicks = 3;
                    clickedTarget = true;
                }
            } else {
                // Dekat tapi kursor belum kena
                if (aimedTicks > 0) aimedTicks--;
                nearTicks++;
                if (nearTicks > FORCE_CLICK_TICKS) {
                    // Terlalu lama menatap: klik paksa ke ayam target
                    client.options.forwardKey.setPressed(false);
                    client.interactionManager.interactEntity(player, chicken, Hand.MAIN_HAND);
                    client.options.useKey.setPressed(true);
                    pressTicks = 3;
                    clickedTarget = true;
                } else {
                    client.options.forwardKey.setPressed(facing && dist > STOP_DIST);
                }
            }
        }
    }
                }
