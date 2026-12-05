package com.example.autochicken;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.passive.ChickenEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.Comparator;
import java.util.Optional;

public class AutoChickenClient implements ClientModInitializer {
    private static final double SEARCH_RADIUS = 16.0;
    private static final double REACH = 2.5;
    private static final int COOLDOWN_TICKS = 10;

    private static KeyBinding toggleKey;
    private static boolean enabled = false;
    private static int cooldown = 0;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autochicken.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                KeyBinding.Category.create(Identifier.of("autochicken", "main"))));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(MinecraftClient client) {
        if (client.player == null || client.world == null) return;

        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            client.player.sendMessage(
                    Text.literal("AutoChicken: " + (enabled ? "ON" : "OFF")), true);
            if (!enabled) {
                client.options.forwardKey.setPressed(false);
                client.options.jumpKey.setPressed(false);
            }
        }
        if (!enabled) return;
        if (cooldown > 0) cooldown--;

        var player = client.player;
        Box area = player.getBoundingBox().expand(SEARCH_RADIUS);

        Optional<ChickenEntity> target = client.world
                .getEntitiesByClass(ChickenEntity.class, area, c -> c.isAlive())
                .stream()
                .min(Comparator.comparingDouble(player::squaredDistanceTo));

        if (target.isEmpty()) {
            client.options.forwardKey.setPressed(false);
            client.options.jumpKey.setPressed(false);
            return;
        }

        ChickenEntity chicken = target.get();

        Vec3d eye = player.getEyePos();
        Vec3d dest = new Vec3d(chicken.getX(), chicken.getY() + chicken.getHeight() / 2, chicken.getZ());
        double dx = dest.x - eye.x, dy = dest.y - eye.y, dz = dest.z - eye.z;
        double flat = Math.sqrt(dx * dx + dz * dz);
        player.setYaw((float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0));
        player.setPitch((float) -Math.toDegrees(Math.atan2(dy, flat)));

        double dist = player.distanceTo(chicken);
        if (dist > REACH) {
            client.options.forwardKey.setPressed(true);
            client.options.jumpKey.setPressed(player.horizontalCollision);
        } else {
            client.options.forwardKey.setPressed(false);
            client.options.jumpKey.setPressed(false);
            if (cooldown == 0) {
                client.interactionManager.interactEntity(player, chicken, Hand.MAIN_HAND);
                player.swingHand(Hand.MAIN_HAND);
                cooldown = COOLDOWN_TICKS;
            }
        }
    }
}
