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
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

public class AutoChickenClient implements ClientModInitializer {
    private static final double SEARCH_RADIUS = 16.0;
    private static final double REACH = 2.6;
    private static final int MAX_TARGET_TICKS = 300; // 15 detik, lewat itu ayam dilewati

    private static final float TURN_SMOOTH = 0.25f;
    private static final float MAX_YAW_STEP = 10f;
    private static final float MAX_PITCH_STEP = 6f;

    private static KeyBinding toggleKey;
    private static boolean enabled = false;
    private static int cooldown = 0;
    private static final Random RNG = new Random();

    private static final Set<Integer> skipped = new HashSet<>();
    private static int targetId = -1;
    private static int targetTicks = 0;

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
            cooldown = 0;
            client.player.sendMessage(
                    Text.literal("AutoChicken: " + (enabled ? "ON" : "OFF")), true);
            if (!enabled) releaseAll(client);
        }
        if (!enabled) return;

        // Jeda singkat setelah ayam mati
        if (cooldown > 0) {
            cooldown--;
            releaseAll(client);
            return;
        }

        skipped.removeIf(id -> client.world.getEntityById(id) == null);

        var player = client.player;
        ChickenEntity chicken = null;

        // 1) Lanjutkan target yang sudah dikunci sampai mati
        if (targetId != -1) {
            Entity locked = client.world.getEntityById(targetId);
            if (locked instanceof ChickenEntity found && found.isAlive()) {
                targetTicks++;
                if (targetTicks > MAX_TARGET_TICKS
                        || player.distanceTo(found) > SEARCH_RADIUS * 1.5) {
                    skipped.add(targetId); // tidak tercapai/tidak mati, lewati
                    targetId = -1;
                    releaseAll(client);
                } else {
                    chicken = found;
                }
            } else {
                // Ayam mati atau hilang -> jeda sebentar lalu cari ayam lain
                targetId = -1;
                cooldown = 6 + RNG.nextInt(8);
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

        if (dist > REACH) {
            // Jalan mendekat, tahan klik kanan dilepas
            boolean facing = absYaw < 40f;
            client.options.useKey.setPressed(false);
            client.options.forwardKey.setPressed(facing);
            client.options.sprintKey.setPressed(facing && dist > 6.0 && absYaw < 20f);
            client.options.jumpKey.setPressed(facing && player.horizontalCollision);
        } else {
            // Sudah dekat: berhenti jalan, tahan klik kanan ke ayam
            client.options.forwardKey.setPressed(false);
            client.options.sprintKey.setPressed(false);
            client.options.jumpKey.setPressed(false);
            client.options.useKey.setPressed(absYaw < 15f);
        }
    }
                                        }
