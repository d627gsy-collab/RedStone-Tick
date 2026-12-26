package dev.killaura.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.client.player.ClientPreAttackCallback;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.sound.PositionedSoundInstance;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * KillAura Ultimate — single-file client mod for Minecraft 1.21.11 / Yarn.
 * Client-side combat automation for filtered hostile mobs and optional player targets.
 * This implementation does not attempt to hide automation or bypass anti-cheat systems.
 */
public final class KillAura implements ClientModInitializer {
    public static final String MOD_ID = "killaura";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String[] PROFILE_DEFAULTS = {"Основной", "Бой", "Визуальный", "PvE", "Минимализм"};
    private static final String[] PROFILE_NAMES = PROFILE_DEFAULTS.clone();
    private static final String[] PROFILE_FILES = {"main", "combat", "visual", "pve", "minimal"};

    private static KeyBinding menuKey;
    private static KeyBinding auraToggleKey;
    private static KeyBinding activationHoldKey;
    private static final Settings S = new Settings();
    private static final Deque<Toast> TOASTS = new ArrayDeque<>();
    private static final Map<UUID, HostileEntity> GLOWED_BY_US = new HashMap<>();
    private static final Map<String, Float> TOGGLE_PROGRESS = new HashMap<>();

    private static Path configFile;
    private static Path profilesDir;
    private static LivingEntity currentTarget;
    private static long lastAttackAt;
    private static boolean previousAttackKeyPressed;
    private static boolean previousUseKeyPressed;
    private static boolean attackKeyJustPressed;
    private static boolean useKeyJustPressed;
    private static boolean gammaApplied;
    private static double previousGamma = 1.0;

    @Override
    public void onInitializeClient() {
        configFile = FabricLoader.getInstance().getConfigDir().resolve("killaura-ultimate.json");
        profilesDir = FabricLoader.getInstance().getConfigDir().resolve("killaura").resolve("profiles");
        loadConfig();

        KeyBinding.Category category = KeyBinding.Category.MISC;
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Открыть меню KillAura", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, category));
        auraToggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Переключить KillAura", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, category));
        activationHoldKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "Удерживать KillAura (режим удержания)", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, category));

        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            attackKeyJustPressed = false;
            useKeyJustPressed = false;
        });
        ClientPreAttackCallback.EVENT.register((client, player, clickCount) -> {
            if (clickCount > 0) attackKeyJustPressed = true;
            return false; // Let vanilla block breaking / manual combat continue normally.
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (auraToggleKey.wasPressed()) {
                boolean next = !S.killAura;
                S.killAura = next;
                saveConfig();
                showNotification("KillAura " + (next ? "включена" : "выключена"));
                playToggleSound();
            }
            while (menuKey.wasPressed()) {
                if (client.currentScreen instanceof ClickGuiScreen) {
                    client.setScreen(null);
                } else if (client.currentScreen == null) {
                    client.setScreen(new ClickGuiScreen());
                }
            }
            tick(client);
        });

        HudElementRegistry.addLast(Identifier.of(MOD_ID, "ultimate_hud"), (context, tickCounter) -> renderHud(context));
        WorldRenderEvents.AFTER_ENTITIES.register(KillAura::renderOverheadEntityInfo);
    }

    // ---------------------------------------------------------------------
    // Tick logic
    // ---------------------------------------------------------------------

    private static void tick(MinecraftClient client) {
        boolean attackPressed = client.options != null && client.options.attackKey.isPressed();
        boolean usePressed = client.options != null && client.options.useKey.isPressed();
        attackKeyJustPressed |= attackPressed && !previousAttackKeyPressed;
        useKeyJustPressed |= usePressed && !previousUseKeyPressed;
        previousAttackKeyPressed = attackPressed;
        previousUseKeyPressed = usePressed;

        if (client.player == null || client.world == null) {
            attackKeyJustPressed = false;
            useKeyJustPressed = false;
            previousAttackKeyPressed = false;
            previousUseKeyPressed = false;
            currentTarget = null;
            restoreGlow();
            restoreGamma(client);
            return;
        }

        if (S.fullbright) applyGamma(client);
        else restoreGamma(client);

        if (S.esp) updateGlow(client);
        else restoreGlow();

        currentTarget = findTarget(client, S.attackRadius);
        if (!S.killAura || client.currentScreen != null ||
                client.player.isSpectator() || client.interactionManager == null ||
                client.player.getHealth() <= 0) {
            return;
        }

        // Дополнительные условия применяются только к выполнению атаки; поиск цели и HUD работают независимо.
        if (S.pauseAtLowHealth && client.player.getHealth() <= S.lowHealthThreshold) return;
        if (S.requireWeapon && !hasRequiredWeapon(client)) return;
        if (!activationInputSatisfied(client)) return;

        if (currentTarget != null) {
            applyVisibleRotation(client, currentTarget);
            long now = System.currentTimeMillis();
            if (now - lastAttackAt >= S.attackDelayMs) {
                client.interactionManager.attackEntity(client.player, currentTarget);
                client.player.swingHand(Hand.MAIN_HAND);
                lastAttackAt = now;
            }
        }
    }

    private static boolean activationInputSatisfied(MinecraftClient client) {
        return switch (S.activationMode) {
            case 1 -> activationHoldKey != null && activationHoldKey.isPressed();
            case 2 -> client.options.attackKey.isPressed();
            case 3 -> client.options.useKey.isPressed();
            case 4 -> client.options.attackKey.isPressed() || client.options.useKey.isPressed();
            case 5 -> attackKeyJustPressed;
            case 6 -> useKeyJustPressed;
            default -> true;
        };
    }

    private static boolean hasRequiredWeapon(MinecraftClient client) {
        if (client.player == null) return false;
        String itemId = Registries.ITEM.getId(client.player.getMainHandStack().getItem()).getPath();
        boolean sword = itemId.endsWith("_sword");
        boolean axe = itemId.endsWith("_axe");
        return switch (S.weaponMode) {
            case 1 -> sword;
            case 2 -> axe;
            default -> sword || axe;
        };
    }

    private static LivingEntity findTarget(MinecraftClient client, double radius) {
        if (client.player == null || client.world == null) return null;
        Box searchBox = client.player.getBoundingBox().expand(radius);
        List<LivingEntity> candidates = client.world.getEntitiesByClass(LivingEntity.class, searchBox,
                entity -> isValidTarget(client, entity)
                        && (!S.requireVisible || client.player.canSee(entity))
                        && (!S.limitTargetFov || isWithinTargetFov(client, entity)));
        if (candidates.isEmpty()) return null;
        return candidates.stream().min((a, b) -> {
            if (S.targetPriority == 1) return Float.compare(a.getHealth(), b.getHealth());
            if (S.targetPriority == 2) return Double.compare(angleToTarget(client, a), angleToTarget(client, b));
            return Double.compare(client.player.squaredDistanceTo(a), client.player.squaredDistanceTo(b));
        }).filter(entity -> client.player.squaredDistanceTo(entity) <= radius * radius).orElse(null);
    }

    private static boolean isValidTarget(MinecraftClient client, LivingEntity entity) {
        if (entity == null || entity == client.player || !entity.isAlive()) return false;
        if (entity instanceof PlayerEntity playerEntity) {
            return S.targetPlayers && playerEntity != client.player && !playerEntity.isSpectator()
                    && (!playerEntity.isInvisible() || S.targetInvisiblePlayers);
        }
        return !entity.isInvisible() && entity instanceof HostileEntity hostile && matchesTargetType(hostile);
    }

    private static boolean isWithinTargetFov(MinecraftClient client, LivingEntity entity) {
        return angleToTarget(client, entity) <= S.targetFov / 2.0;
    }

    private static double angleToTarget(MinecraftClient client, LivingEntity entity) {
        double dx = entity.getX() - client.player.getX();
        double dz = entity.getZ() - client.player.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double dy = targetAimY(entity) - (client.player.getY() + client.player.getStandingEyeHeight());
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double targetPitch = -Math.toDegrees(Math.atan2(dy, Math.max(0.001, horizontal)));
        double yawDelta = wrapDegrees(targetYaw - client.player.getYaw());
        double pitchDelta = targetPitch - client.player.getPitch();
        return Math.hypot(yawDelta, pitchDelta);
    }

    private static double targetAimY(LivingEntity target) {
        double factor = switch (S.rotationAimPoint) {
            case 1 -> 0.72; // chest
            case 2 -> 0.90; // head area
            default -> 0.50; // body center
        };
        return target.getY() + target.getHeight() * factor;
    }

    /** Rotates the actual client view. No silent rotations, packet spoofing or anti-cheat evasion. */
    private static void applyVisibleRotation(MinecraftClient client, LivingEntity target) {
        if (S.rotationMode == 0 || client.player == null || target == null) return;

        double dx = target.getX() - client.player.getX();
        double dz = target.getZ() - client.player.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        double dy = targetAimY(target) - (client.player.getY() + client.player.getStandingEyeHeight());
        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float desiredPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.max(0.001, horizontal)));
        desiredPitch = (float) clamp(desiredPitch, -90.0, 90.0);

        if (S.rotationMode == 2) {
            if (S.rotateYaw) client.player.setYaw(desiredYaw);
            if (S.rotatePitch) client.player.setPitch(desiredPitch);
            return;
        }

        float maxStep = (float) S.rotationSpeed;
        if (S.rotateYaw) {
            float yawDelta = (float) wrapDegrees(desiredYaw - client.player.getYaw());
            client.player.setYaw(client.player.getYaw() + (float) clamp(yawDelta, -maxStep, maxStep));
        }
        if (S.rotatePitch) {
            float pitchDelta = desiredPitch - client.player.getPitch();
            client.player.setPitch((float) clamp(client.player.getPitch()
                    + clamp(pitchDelta, -maxStep, maxStep), -90.0, 90.0));
        }
    }

    private static boolean matchesTargetType(HostileEntity entity) {
        String id = Registries.ENTITY_TYPE.getId(entity.getType()).getPath();
        if (id.contains("zombie") || id.equals("husk") || id.equals("drowned")) return S.targetZombies;
        if (id.contains("skeleton") || id.equals("stray") || id.equals("bogged")) return S.targetSkeletons;
        if (id.contains("creeper")) return S.targetCreepers;
        if (id.contains("spider")) return S.targetSpiders;
        if (id.contains("enderman")) return S.targetEndermen;
        if (id.contains("pillager") || id.contains("vindicator") || id.contains("evoker") ||
                id.contains("ravager") || id.contains("witch") || id.contains("illusioner")) return S.targetIllagers;
        return S.targetOther;
    }

    private static void updateGlow(MinecraftClient client) {
        if (client.world == null || client.player == null) return;
        Box box = client.player.getBoundingBox().expand(S.espDistance);
        java.util.Set<UUID> eligible = new java.util.HashSet<>();
        for (HostileEntity entity : client.world.getEntitiesByClass(HostileEntity.class, box,
                e -> e.isAlive() && !e.isInvisible() && matchesTargetType(e))) {
            eligible.add(entity.getUuid());
            if (!entity.isGlowing()) {
                entity.setGlowing(true);
                GLOWED_BY_US.put(entity.getUuid(), entity);
            }
        }
        Iterator<Map.Entry<UUID, HostileEntity>> iterator = GLOWED_BY_US.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, HostileEntity> entry = iterator.next();
            if (!eligible.contains(entry.getKey())) {
                HostileEntity old = entry.getValue();
                if (old != null && old.isGlowing()) old.setGlowing(false);
                iterator.remove();
            }
        }
    }

    private static void restoreGlow() {
        for (HostileEntity entity : GLOWED_BY_US.values()) {
            if (entity != null && entity.isGlowing()) entity.setGlowing(false);
        }
        GLOWED_BY_US.clear();
    }

    private static void applyGamma(MinecraftClient client) {
        if (client.options == null) return;
        if (!gammaApplied) {
            previousGamma = client.options.getGamma().getValue();
            gammaApplied = true;
        }
        // Vanilla clamps the value according to the current option range.
        client.options.getGamma().setValue(16.0);
    }

    private static void restoreGamma(MinecraftClient client) {
        if (!gammaApplied) return;
        try {
            if (client.options != null) client.options.getGamma().setValue(previousGamma);
        } catch (RuntimeException ignored) {
            // A shutdown or options reload can invalidate the option object.
        }
        gammaApplied = false;
    }

    // ---------------------------------------------------------------------
    // HUD
    // ---------------------------------------------------------------------

    private static void renderHud(DrawContext ctx) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.currentScreen != null) return;

        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().scale(S.hudScale, S.hudScale);
        int width = (int) (client.getWindow().getScaledWidth() / S.hudScale);
        int height = (int) (client.getWindow().getScaledHeight() / S.hudScale);
        int accent = accentColor();
        int left = 10 + S.hudOffsetX;

        if (S.targetHud && currentTarget != null) {
            int x = Math.max(6, width - 166 + S.hudOffsetX + S.targetHudOffsetX);
            int y = Math.max(6, 12 + S.hudOffsetY + S.targetHudOffsetY);
            float health = Math.max(0, currentTarget.getHealth());
            float maxHealth = Math.max(1, currentTarget.getMaxHealth());
            float pct = Math.min(1f, health / maxHealth);
            ctx.fill(x, y, x + 156, y + 48, 0xD9141721);
            ctx.fill(x, y, x + 3, y + 48, accent);
            ctx.drawTextWithShadow(client.textRenderer, "ЦЕЛЬ", x + 10, y + 6, 0xFFB7A7FF);
            String name = currentTarget.getName().getString();
            ctx.drawTextWithShadow(client.textRenderer, trim(name, 19), x + 10, y + 19, 0xFFFFFFFF);
            ctx.fill(x + 10, y + 34, x + 146, y + 40, 0xFF343744);
            ctx.fill(x + 10, y + 34, x + 10 + (int) (136 * pct), y + 40, healthColor(pct));
            ctx.drawTextWithShadow(client.textRenderer, String.format(java.util.Locale.ROOT, "%.1f / %.1f", health, maxHealth),
                    x + 10, y + 40, 0xFFE0E0E0);
        }

        if (S.arrayList) {
            List<String> enabled = enabledModules();
            int y = 12 + S.hudOffsetY + S.arrayListOffsetY;
            for (String module : enabled) {
                int textWidth = client.textRenderer.getWidth(module);
                int x = width - textWidth - 18 + S.hudOffsetX + S.arrayListOffsetX;
                ctx.fill(x - 6, y - 2, width - 8 + S.hudOffsetX + S.arrayListOffsetX, y + 11, 0xA9141721);
                ctx.fill(width - 10 + S.hudOffsetX + S.arrayListOffsetX, y - 2,
                        width - 8 + S.hudOffsetX + S.arrayListOffsetX, y + 11, accent);
                ctx.drawTextWithShadow(client.textRenderer, module, x, y, 0xFFF4F1FF);
                y += 14;
            }
        }

        if (S.coordinates) {
            String coords = String.format(java.util.Locale.ROOT, "X %.1f   Y %.1f   Z %.1f",
                    client.player.getX(), client.player.getY(), client.player.getZ());
            int coordsX = left + S.coordsOffsetX;
            int coordsY = height - 48 + S.hudOffsetY + S.coordsOffsetY;
            drawHudCard(ctx, coordsX, coordsY, 170, 36, accent);
            ctx.drawTextWithShadow(client.textRenderer, "КООРДИНАТЫ", coordsX + 9, coordsY + 6, 0xFFB7A7FF);
            ctx.drawTextWithShadow(client.textRenderer, coords, coordsX + 9, coordsY + 21, 0xFFFFFFFF);
        }

        if (S.statusHud) {
            String status = "FPS " + client.getCurrentFps() + "  |  БРОНЯ " + client.player.getArmor()
                    + "  |  ЭФФЕКТЫ " + client.player.getActiveStatusEffects().size();
            int y = height - 16 + S.hudOffsetY + S.statusOffsetY;
            ctx.drawTextWithShadow(client.textRenderer, status, left + S.statusOffsetX, y, 0xFFE5E1F0);
        }

        if (S.clock) {
            String time = LocalTime.now().format(CLOCK);
            int x = width / 2 - client.textRenderer.getWidth(time) / 2 + S.clockOffsetX;
            ctx.drawTextWithShadow(client.textRenderer, time, x, 10 + S.hudOffsetY + S.clockOffsetY, 0xFFFFFFFF);
        }

        if (S.espLabels) renderEspLabels(ctx, client,
                10 + S.hudOffsetX + S.labelsOffsetX, 58 + S.hudOffsetY + S.labelsOffsetY);
        if (S.radar) renderRadar(ctx, client,
                width - S.radarSize - 18 + S.hudOffsetX + S.radarOffsetX, 70 + S.hudOffsetY + S.radarOffsetY);
        if (S.tracers) renderTracers(ctx, client, width, height);
        if (S.notifications) renderToasts(ctx, width, height, accent);
        ctx.getMatrices().popMatrix();
    }

    /** World-space labels for hostile mobs and other players. */
    private static void renderOverheadEntityInfo(WorldRenderContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null || client.currentScreen != null ||
                (!S.overheadShowName && !S.overheadShowHealth &&
                !S.overheadShowDistance && !S.overheadShowArmor)) {
            return;
        }

        MatrixStack matrices = context.matrices();
        if (matrices == null || context.consumers() == null) return;

        Vec3d cameraPos = client.gameRenderer.getCamera().getCameraPos();
        TextRenderer renderer = client.textRenderer;
        Box searchBox = client.player.getBoundingBox().expand(S.overheadDistance);
        List<LivingEntity> entities = new ArrayList<>(client.world.getEntitiesByClass(LivingEntity.class, searchBox,
                entity -> entity != client.player && entity.isAlive() &&
                        ((!entity.isInvisible() || (entity instanceof PlayerEntity && S.overheadShowInvisiblePlayers)) &&
                         ((entity instanceof PlayerEntity && S.overheadShowPlayers) ||
                          (entity instanceof HostileEntity hostile && S.overheadMobInfo && matchesTargetType(hostile))))));
        entities.sort((a, b) -> Double.compare(client.player.squaredDistanceTo(a), client.player.squaredDistanceTo(b)));

        int rendered = 0;
        for (LivingEntity entity : entities) {
            if (rendered++ >= S.overheadMobLimit) break;
            double distance = Math.sqrt(client.player.squaredDistanceTo(entity));
            boolean playerEntity = entity instanceof PlayerEntity;
            List<String> lines = new ArrayList<>(4);
            List<Integer> colors = new ArrayList<>(4);

            if (S.overheadShowName) {
                lines.add(trim(entity.getName().getString(), 28));
                colors.add(playerEntity ? 0xFF79C7FF : 0xFFF4F1FF);
            }
            if (S.overheadShowHealth) {
                float maxHealth = Math.max(1.0f, entity.getMaxHealth());
                float health = Math.max(0.0f, entity.getHealth());
                float pct = Math.min(1.0f, health / maxHealth);
                int bars = Math.max(0, Math.min(10, Math.round(pct * 10.0f)));
                String bar = "[" + "|".repeat(bars) + "-".repeat(10 - bars) + "]";
                lines.add(String.format(java.util.Locale.ROOT, "%.1f/%.1f HP  %s", health, maxHealth, bar));
                colors.add(healthColor(pct));
            }
            if (playerEntity && S.overheadShowArmor) {
                lines.add("БРОНЯ " + entity.getArmor());
                colors.add(0xFFD6D9E8);
            }
            if (S.overheadShowDistance) {
                lines.add(String.format(java.util.Locale.ROOT, "%.1f м", distance));
                colors.add(0xFFB7A7FF);
            }

            matrices.push();
            matrices.translate(
                    entity.getX() - cameraPos.x,
                    entity.getY() + entity.getHeight() + 0.35 - cameraPos.y,
                    entity.getZ() - cameraPos.z
            );
            matrices.multiply(client.gameRenderer.getCamera().getRotation());
            matrices.scale(-0.025f, -0.025f, 0.025f);

            for (int line = 0; line < lines.size(); line++) {
                String value = lines.get(line);
                float textX = -renderer.getWidth(value) / 2.0f;
                renderer.draw(value, textX, line * 10.0f, colors.get(line), true,
                        matrices.peek().getPositionMatrix(), context.consumers(),
                        TextRenderer.TextLayerType.NORMAL, 0xA010121A, 0xF000F0);
            }
            matrices.pop();
        }
    }

    private static void renderRadar(DrawContext ctx, MinecraftClient client, int x, int y) {
        int size = S.radarSize;
        int centerX = x + size / 2;
        int centerY = y + size / 2;
        int range = S.radarRange;
        double scale = (size / 2.0 - 8.0) / range;
        ctx.fill(x, y, x + size, y + size, 0xB9141721);
        ctx.fill(centerX - 1, y + 7, centerX + 1, y + size - 7, 0x553F4658);
        ctx.fill(x + 7, centerY - 1, x + size - 7, centerY + 1, 0x553F4658);
        ctx.fill(centerX - 3, centerY - 3, centerX + 3, centerY + 3, accentColor());
        if (client.player == null || client.world == null) return;
        Box box = client.player.getBoundingBox().expand(range);
        for (HostileEntity mob : client.world.getEntitiesByClass(HostileEntity.class, box,
                e -> e.isAlive() && !e.isInvisible() && matchesTargetType(e))) {
            double dx = mob.getX() - client.player.getX();
            double dz = mob.getZ() - client.player.getZ();
            double yaw = Math.toRadians(client.player.getYaw());
            double rx = dx * Math.cos(yaw) - dz * Math.sin(yaw);
            double rz = dx * Math.sin(yaw) + dz * Math.cos(yaw);
            int px = centerX + (int) Math.round(rx * scale);
            int py = centerY + (int) Math.round(rz * scale);
            px = Math.max(x + 5, Math.min(x + size - 5, px));
            py = Math.max(y + 5, Math.min(y + size - 5, py));
            ctx.fill(px - 2, py - 2, px + 2, py + 2, entityVisualColor(mob, client));
        }
        ctx.drawTextWithShadow(client.textRenderer, "РАДАР · " + range + "м", x + 5, y - 11, 0xFFE9E2FF);
    }

    private static void renderEspLabels(DrawContext ctx, MinecraftClient client, int x, int y) {
        if (client.player == null || client.world == null) return;
        Box box = client.player.getBoundingBox().expand(S.espDistance);
        List<HostileEntity> mobs = new ArrayList<>(client.world.getEntitiesByClass(HostileEntity.class, box,
                e -> e.isAlive() && !e.isInvisible() && matchesTargetType(e)));
        mobs.sort((a, b) -> Double.compare(client.player.squaredDistanceTo(a), client.player.squaredDistanceTo(b)));
        ctx.drawTextWithShadow(client.textRenderer, "МОБЫ РЯДОМ", x, y, 0xFFB7A7FF);
        int row = 0;
        for (HostileEntity mob : mobs) {
            if (row >= S.espLabelLimit) break;
            double distance = Math.sqrt(client.player.squaredDistanceTo(mob));
            String line = trim(mob.getName().getString(), 16) + "  " + String.format(java.util.Locale.ROOT, "%.1fm  %.0fHP", distance, mob.getHealth());
            int lineY = y + 13 + row * 13;
            ctx.fill(x - 3, lineY - 2, x + 170, lineY + 11, 0x92141721);
            ctx.drawTextWithShadow(client.textRenderer, line, x + 2, lineY, entityVisualColor(mob, client));
            row++;
        }
    }

    private static int entityVisualColor(HostileEntity entity, MinecraftClient client) {
        if (S.espColorMode == 1) {
            float pct = entity.getMaxHealth() <= 0 ? 0 : entity.getHealth() / entity.getMaxHealth();
            return healthColor(pct);
        }
        if (S.espColorMode == 2 && client.player != null) {
            double distance = Math.sqrt(client.player.squaredDistanceTo(entity));
            return distance <= S.attackRadius ? 0xFFFF6572 : distance <= 16 ? 0xFFFFC45C : 0xFF68C7FF;
        }
        String id = Registries.ENTITY_TYPE.getId(entity.getType()).getPath();
        if (id.contains("creeper")) return 0xFF7EDB78;
        if (id.contains("skeleton")) return 0xFFD8E5FF;
        if (id.contains("spider")) return 0xFFFF9A6B;
        if (id.contains("enderman")) return 0xFFB58CFF;
        return 0xFFFF7185;
    }

    /** Screen-space guide lines for visible hostile mobs. */
    private static void renderTracers(DrawContext ctx, MinecraftClient client, int width, int height) {
        if (client.player == null || client.world == null) return;
        Box box = client.player.getBoundingBox().expand(S.espDistance);
        int startX = width / 2;
        int startY = height - 24;
        double focal = width * 0.72;
        int drawn = 0;
        for (HostileEntity mob : client.world.getEntitiesByClass(HostileEntity.class, box,
                e -> e.isAlive() && !e.isInvisible() && matchesTargetType(e))) {
            if (drawn++ >= 12) break;
            double dx = mob.getX() - client.player.getX();
            double dy = mob.getY() + mob.getHeight() * 0.65 - (client.player.getY() + client.player.getStandingEyeHeight());
            double dz = mob.getZ() - client.player.getZ();
            double distance = Math.sqrt(dx * dx + dz * dz);
            if (distance < 0.01) continue;
            double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
            double yawDiff = wrapDegrees(targetYaw - client.player.getYaw());
            double targetPitch = -Math.toDegrees(Math.atan2(dy, distance));
            double pitchDiff = targetPitch - client.player.getPitch();
            if (Math.abs(yawDiff) > 68 || Math.abs(pitchDiff) > 58) continue;
            int endX = (int) Math.round(width / 2.0 + Math.tan(Math.toRadians(yawDiff)) * focal);
            int endY = (int) Math.round(height / 2.0 + Math.tan(Math.toRadians(pitchDiff)) * focal);
            if (endX < 0 || endX >= width || endY < 0 || endY >= height) continue;
            int color = entityVisualColor(mob, client);
            drawLine(ctx, startX, startY, endX, endY, withAlpha(color, 190));
            ctx.fill(endX - 2, endY - 2, endX + 3, endY + 3, color);
        }
    }

    private static void drawLine(DrawContext ctx, int x1, int y1, int x2, int y2, int color) {
        int steps = Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1));
        if (steps <= 0) return;
        for (int i = 0; i <= steps; i += 3) {
            float t = i / (float) steps;
            int x = Math.round(x1 + (x2 - x1) * t);
            int y = Math.round(y1 + (y2 - y1) * t);
            ctx.fill(x, y, x + 2, y + 2, color);
        }
    }

    private static double wrapDegrees(double value) {
        value %= 360.0;
        if (value >= 180) value -= 360;
        if (value < -180) value += 360;
        return value;
    }

    private static void drawHudCard(DrawContext ctx, int x, int y, int w, int h, int accent) {
        ctx.fill(x, y, x + w, y + h, 0xB9141721);
        ctx.fill(x, y, x + 2, y + h, accent);
    }

    private static void renderToasts(DrawContext ctx, int width, int height, int accent) {
        long now = System.currentTimeMillis();
        Iterator<Toast> iterator = TOASTS.iterator();
        int index = 0;
        while (iterator.hasNext()) {
            Toast toast = iterator.next();
            long age = now - toast.createdAt;
            if (age > 3600) {
                iterator.remove();
                continue;
            }
            int x = width - 222;
            int y = height - 44 - index * 36;
            int alpha = age > 3100 ? Math.max(0, (int) (255 * (3600 - age) / 500.0)) : 220;
            ctx.fill(x, y, x + 210, y + 29, (alpha << 24) | 0x141721);
            ctx.fill(x, y, x + 3, y + 29, withAlpha(accent, alpha));
            ctx.drawTextWithShadow(MinecraftClient.getInstance().textRenderer, toast.message, x + 10, y + 10,
                    withAlpha(0xFFFFFFFF, alpha));
            index++;
        }
    }

    private static List<String> enabledModules() {
        List<String> list = new ArrayList<>();
        if (S.killAura) list.add("KillAura");
        if (S.esp) list.add("ESP мобов");
        if (S.espLabels) list.add("Подписи ESP");
        if (S.overheadMobInfo) list.add("Инфо над мобами");
        if (S.tracers) list.add("Трейсеры");
        if (S.radar) list.add("Радар");
        if (S.fullbright) list.add("Макс. яркость");
        if (S.targetHud) list.add("Панель цели");
        if (S.clock) list.add("Часы");
        return list;
    }

    private static int healthColor(float pct) {
        if (pct > 0.6f) return 0xFF66D88A;
        if (pct > 0.3f) return 0xFFFFC45C;
        return 0xFFFF6677;
    }

    private static String trim(String value, int max) {
        return value.length() <= max ? value : value.substring(0, Math.max(1, max - 1)) + "…";
    }

    // ---------------------------------------------------------------------
    // GUI
    // ---------------------------------------------------------------------

    private static final class ClickGuiScreen extends Screen {
        private static final int PANEL_W = 560;
        private static final int PANEL_H = 390;
        private int panelX;
        private int panelY;
        private int page;
        private long openedAt;
        private boolean initialized;
        private boolean searchFocused;
        private boolean profileNameFocused;
        private String profileNameInput = "";
        private String searchText = "";
        private int searchOffset;
        private int scrollOffset;
        private boolean dragging;

        private ClickGuiScreen() {
            super(Text.literal("KillAura Ultimate"));
        }

        @Override
        protected void init() {
            if (!initialized) {
                panelX = (width - PANEL_W) / 2;
                panelY = (height - PANEL_H) / 2;
                initialized = true;
                openedAt = System.currentTimeMillis();
            }
            clampPanelPosition();
        }

        /** Scales the complete panel down only when the Minecraft GUI viewport is too small. */
        private float effectiveUiScale() {
            float fitWidth = (width - 16.0f) / PANEL_W;
            float fitHeight = (height - 16.0f) / PANEL_H;
            return Math.max(0.35f, Math.min(S.guiScale, Math.min(fitWidth, fitHeight)));
        }

        private void clampPanelPosition() {
            float scale = effectiveUiScale();
            int minX = (int) Math.ceil(width / 2.0 + (8.0 - width / 2.0) / scale);
            int maxX = (int) Math.floor(width / 2.0 + (width - 8.0 - width / 2.0) / scale - PANEL_W);
            int minY = (int) Math.ceil(height / 2.0 + (8.0 - height / 2.0) / scale);
            int maxY = (int) Math.floor(height / 2.0 + (height - 8.0 - height / 2.0) / scale - PANEL_H);
            panelX = maxX < minX ? (width - PANEL_W) / 2 : Math.max(minX, Math.min(maxX, panelX));
            panelY = maxY < minY ? (height - PANEL_H) / 2 : Math.max(minY, Math.min(maxY, panelY));
        }

        @Override
        public void renderBackground(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
            // Intentionally no vanilla blur; the panel draws its own dim overlay.
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY, float deltaTicks) {
            float t = Math.min(1f, (System.currentTimeMillis() - openedAt) / 190f);
            float eased = 1f - (1f - t) * (1f - t);
            int slide = (int) ((1f - eased) * 14);
            int x = panelX + slide;
            int y = panelY;
            int accent = accentColor();

            ctx.fill(0, 0, width, height, withAlpha(0xFF080A10, (int) (150 * eased)));
            ctx.getMatrices().pushMatrix();
            ctx.getMatrices().translate(width / 2.0f, height / 2.0f);
            ctx.getMatrices().scale(effectiveUiScale(), effectiveUiScale());
            ctx.getMatrices().translate(-width / 2.0f, -height / 2.0f);
            ctx.fill(x, y, x + PANEL_W, y + PANEL_H, panelColor());
            ctx.fill(x, y, x + PANEL_W, y + 3, withAlpha(accent, (int) (255 * eased)));
            // Fixed left navigation rail and fixed top/bottom bars.
            ctx.fill(x, y + 3, x + 136, y + PANEL_H, 0xF80D1018);
            ctx.fill(x + 136, y + 52, x + 137, y + PANEL_H - 42, 0xFF2A2E3A);
            ctx.fill(x + 137, y + 52, x + PANEL_W - 1, y + 53, 0xFF202532);
            ctx.fill(x + 1, y + PANEL_H - 42, x + PANEL_W - 1, y + PANEL_H - 41, 0xFF2A2E3A);

            ctx.drawTextWithShadow(textRenderer, "KILLAURA", x + 18, y + 16, 0xFFFFFFFF);
            ctx.drawTextWithShadow(textRenderer, "ULTIMATE  /  НАСТРОЙКИ КЛИЕНТА", x + 18, y + 31, 0xFF9B91B8);
            ctx.fill(x + 218, y + 13, x + 356, y + 36, searchFocused ? 0xFF303047 : 0xFF202532);
            ctx.drawTextWithShadow(textRenderer, searchText.isEmpty() ? "Поиск модулей..." : trim(searchText, 18),
                    x + 225, y + 21, searchText.isEmpty() ? 0xFF7E8494 : 0xFFFFFFFF);
            ctx.fill(x + PANEL_W - 36, y + 14, x + PANEL_W - 18, y + 32, 0xFF292D39);
            ctx.drawCenteredTextWithShadow(textRenderer, "×", x + PANEL_W - 27, y + 17, 0xFFFFFFFF);
            ctx.drawTextWithShadow(textRenderer, "FABRIC 1.21.11", x + PANEL_W - 150, y + 39, 0xFF9D9EAD);

            String[] tabs = {"БОЙ", "АКТИВАЦИЯ", "ЦЕЛИ", "ВИЗУАЛ", "HUD", "ПРОФИЛИ"};
            String[] tabHints = {"АТАКА И ДИСТАНЦИЯ", "КОГДА АТАКОВАТЬ", "ФИЛЬТРЫ МОБОВ", "ESP И РАДАР", "ЭКРАН И ИНФО", "ПРОФИЛИ И ТЕМА"};
            for (int i = 0; i < tabs.length; i++) {
                int ty = y + 72 + i * 44;
                boolean active = page == i;
                if (active) {
                    ctx.fill(x + 9, ty - 10, x + 127, ty + 31, 0xFF201D31);
                    ctx.fill(x + 9, ty - 10, x + 12, ty + 31, accent);
                    ctx.fill(x + 17, ty - 3, x + 21, ty + 21, accent);
                }
                ctx.drawTextWithShadow(textRenderer, tabs[i], x + 29, ty - 2, active ? 0xFFFFFFFF : 0xFF9EA0AE);
                ctx.drawTextWithShadow(textRenderer, tabHints[i], x + 29, ty + 12, 0xFF777D8E);
            }
            ctx.drawTextWithShadow(textRenderer, "RIGHT SHIFT", x + 14, y + PANEL_H - 28, 0xFFB7A7FF);
            ctx.drawTextWithShadow(textRenderer, "закрыть меню", x + 14, y + PANEL_H - 15, 0xFF727889);
            ctx.drawTextWithShadow(textRenderer, MinecraftClient.getInstance().isInSingleplayer() ? "ОДИНОЧНЫЙ МИР" : "МУЛЬТИПЛЕЕР",
                    x + 151, y + PANEL_H - 26, MinecraftClient.getInstance().isInSingleplayer() ? 0xFF9ED6B0 : 0xFFFFC078);
            ctx.drawTextWithShadow(textRenderer, "КОЛЁСИКО — ПРОКРУТКА", x + PANEL_W - 174, y + PANEL_H - 26, 0xFF777D8E);

            scrollOffset = (int) clamp(scrollOffset, 0, maxScroll());
            int viewportTop = y + 57;
            int viewportBottom = y + PANEL_H - 48;
            ctx.fill(x + 138, viewportTop, x + PANEL_W - 10, viewportBottom, 0x12000000);
            ctx.enableScissor(x + 138, viewportTop, x + PANEL_W - 10, viewportBottom);
            if (searchText.isBlank()) {
                int contentY = y - scrollOffset;
                switch (page) {
                    case 0 -> renderCombat(ctx, x, contentY);
                    case 1 -> renderActivation(ctx, x, contentY);
                    case 2 -> renderTargets(ctx, x, contentY);
                    case 3 -> renderVisual(ctx, x, contentY);
                    case 4 -> renderHudPage(ctx, x, contentY);
                    case 5 -> renderProfiles(ctx, x, contentY);
                    default -> page = 0;
                }
            } else {
                renderSearchResults(ctx, x, y);
            }
            ctx.disableScissor();
            renderScrollbar(ctx, x, y, viewportTop, viewportBottom);
            ctx.getMatrices().popMatrix();
            super.render(ctx, mouseX, mouseY, deltaTicks);
        }

        private int contentBottom() {
            return switch (page) {
                case 0 -> 565;
                case 1 -> 410;
                case 2 -> 670;
                case 3 -> 955;
                case 4 -> 460;
                case 5 -> 500;
                default -> 330;
            };
        }

        private int maxScroll() {
            int viewportBottom = PANEL_H - 48;
            return Math.max(0, contentBottom() - viewportBottom);
        }

        private void renderScrollbar(DrawContext ctx, int x, int y, int top, int bottom) {
            int max = searchText.isBlank() ? maxScroll() : Math.max(0, matchingModules().size() - 5);
            if (max <= 0) return;
            int trackX = x + PANEL_W - 8;
            int trackHeight = bottom - top;
            ctx.fill(trackX, top + 2, trackX + 2, bottom - 2, 0xFF292D39);
            int thumbHeight = Math.max(24, trackHeight * trackHeight / (trackHeight + max));
            int travel = Math.max(1, trackHeight - thumbHeight - 4);
            int offset = searchText.isBlank() ? scrollOffset : searchOffset;
            int thumbY = top + 2 + (int) ((long) travel * offset / max);
            ctx.fill(trackX - 1, thumbY, trackX + 3, thumbY + thumbHeight, accentColor());
        }

        private String[] searchModules() {
            return new String[]{
                    "KillAura", "Радиус атаки", "Задержка атаки", "Режим активации", "Требовать оружие",
                    "Тип оружия", "Только видимые цели", "Пауза при низком здоровье", "Порог здоровья",
                    "Приоритет цели", "Ограничить угол обзора", "Угол обзора", "Атаковать игроков", "Атаковать невидимых игроков",
                    "Режим ротации", "Поворот по горизонтали", "Поворот по вертикали", "Скорость ротации", "Точка наведения",
                    "Фильтр зомби", "Фильтр скелетов", "Фильтр криперов", "Фильтр пауков",
                    "Фильтр эндерменов", "Фильтр разбойников", "Прочие враждебные",
                    "ESP мобов", "Подписи ESP", "Трейсеры", "Радар", "Макс. яркость",
                    "Дальность ESP", "Дальность радара", "Размер радара", "Цвет ESP", "Количество подписей",
                    "Инфо над мобами", "Имя моба", "Здоровье моба", "Дистанция до моба", "Инфо над игроками", "Броня игроков", "Метки невидимых игроков", "Дальность меток", "Лимит 3D-меток",
                    "Панель цели", "Список модулей", "Координаты", "Статус игрока", "Часы",
                    "Уведомления", "Масштаб HUD", "Редактор HUD", "Профили", "Тема", "Стиль",
                    "Звук интерфейса", "Название профиля"
            };
        }

        private List<String> matchingModules() {
            List<String> matches = new ArrayList<>();
            for (String module : searchModules()) {
                if (module.toLowerCase(java.util.Locale.ROOT).contains(searchText.toLowerCase(java.util.Locale.ROOT))) {
                    matches.add(module);
                }
            }
            return matches;
        }

        private boolean moduleEnabled(String module) {
            return switch (module) {
                case "KillAura" -> S.killAura;
                case "ESP мобов" -> S.esp;
                case "Подписи ESP" -> S.espLabels;
                case "Инфо над мобами" -> S.overheadMobInfo;
                case "Атаковать игроков" -> S.targetPlayers;
                case "Атаковать невидимых игроков" -> S.targetInvisiblePlayers;
                case "Поворот по горизонтали" -> S.rotateYaw;
                case "Поворот по вертикали" -> S.rotatePitch;
                case "Метки невидимых игроков" -> S.overheadShowInvisiblePlayers;
                case "Инфо над игроками" -> S.overheadShowPlayers;
                case "Броня игроков" -> S.overheadShowArmor;
                case "Имя моба" -> S.overheadShowName;
                case "Здоровье моба" -> S.overheadShowHealth;
                case "Дистанция до моба" -> S.overheadShowDistance;
                case "Требовать оружие" -> S.requireWeapon;
                case "Только видимые цели" -> S.requireVisible;
                case "Пауза при низком здоровье" -> S.pauseAtLowHealth;
                case "Ограничить угол обзора" -> S.limitTargetFov;
                case "Фильтр зомби" -> S.targetZombies;
                case "Фильтр скелетов" -> S.targetSkeletons;
                case "Фильтр криперов" -> S.targetCreepers;
                case "Фильтр пауков" -> S.targetSpiders;
                case "Фильтр эндерменов" -> S.targetEndermen;
                case "Фильтр разбойников" -> S.targetIllagers;
                case "Прочие враждебные" -> S.targetOther;
                case "Трейсеры" -> S.tracers;
                case "Радар" -> S.radar;
                case "Макс. яркость" -> S.fullbright;
                case "Панель цели" -> S.targetHud;
                case "Список модулей" -> S.arrayList;
                case "Координаты" -> S.coordinates;
                case "Статус игрока" -> S.statusHud;
                case "Часы" -> S.clock;
                case "Уведомления" -> S.notifications;
                case "Звук интерфейса" -> S.sounds;
                default -> false;
            };
        }

        private String moduleDescription(String module) {
            return switch (module) {
                case "KillAura" -> "Главный переключатель автоатаки по выбранным целям";
                case "Атаковать игроков" -> "Добавляет других игроков в список возможных целей";
                case "Атаковать невидимых игроков" -> "Включает невидимых игроков, если сервер передал их сущности клиенту";
                case "Режим ротации" -> "Отключено, плавный или мгновенный видимый поворот камеры";
                case "Поворот по горизонтали" -> "Разрешает менять направление по оси Yaw";
                case "Поворот по вертикали" -> "Разрешает менять направление по оси Pitch";
                case "Скорость ротации" -> "Максимальное изменение yaw/pitch за тик в плавном режиме";
                case "Точка наведения" -> "Центр тела, грудь или область головы";
                case "Метки невидимых игроков" -> "Рисовать мировые подписи над уже загруженными невидимыми игроками";
                case "Инфо над игроками" -> "Показывает ник, HP и дистанцию над игроками";
                case "Броня игроков" -> "Показывает значение брони в подписи игрока";
                case "Радиус атаки" -> "Максимальное расстояние до выбранной цели";
                case "Задержка атаки" -> "Интервал между ударами в миллисекундах";
                case "Режим активации" -> "Всегда, удержание кнопки или одиночное нажатие ЛКМ/ПКМ";
                case "Требовать оружие" -> "Ограничить работу мечом или топором";
                case "Тип оружия" -> "Любое из двух, только меч или только топор";
                case "Только видимые цели" -> "Проверять прямую видимость до цели";
                case "Пауза при низком здоровье" -> "Приостанавливать атаки при малом HP";
                case "Порог здоровья" -> "Минимум HP игрока для продолжения работы";
                case "Приоритет цели" -> "Ближайшая, слабейшая или ближе к прицелу";
                case "Ограничить угол обзора" -> "Искать цель только в заданном секторе";
                case "Угол обзора" -> "Ширина сектора поиска цели в градусах";
                case "Фильтр зомби" -> "Зомби, утопленники и кадавры";
                case "Фильтр скелетов" -> "Скелеты, зимогоры, болотники";
                case "Фильтр криперов" -> "Криперы";
                case "Фильтр пауков" -> "Пауки и пещерные пауки";
                case "Фильтр эндерменов" -> "Эндермены";
                case "Фильтр разбойников" -> "Илладжеры, ведьмы и варианты";
                case "Прочие враждебные" -> "Остальные враждебные сущности";
                case "ESP мобов" -> "Подсветка враждебных мобов контуром";
                case "Подписи ESP" -> "Имя, расстояние и здоровье ближайших мобов в HUD";
                case "Инфо над мобами" -> "Надписи в мире над выбранными враждебными мобами";
                case "Имя моба" -> "Показывает имя над выбранным типом моба";
                case "Здоровье моба" -> "Показывает текущее/максимальное HP и полоску здоровья";
                case "Дистанция до моба" -> "Показывает расстояние до враждебного моба";
                case "Дальность меток" -> "Максимальное расстояние отображения надписей";
                case "Лимит 3D-меток" -> "Максимальное количество подписей над мобами одновременно";
                case "Трейсеры" -> "Линии HUD к мобам перед камерой";
                case "Радар" -> "Мини-карта ближайших враждебных мобов";
                case "Макс. яркость" -> "Устанавливает максимальную гамму Minecraft";
                case "Дальность ESP" -> "Максимальная дистанция визуальных модулей";
                case "Дальность радара" -> "Радиус обнаружения точек на мини-карте";
                case "Размер радара" -> "Размер мини-карты в пикселях интерфейса";
                case "Цвет ESP" -> "Цвет подписей, трейсеров и точек радара; контур Minecraft стандартный";
                case "Количество подписей" -> "Максимум строк в списке ESP";
                case "Панель цели" -> "Имя и здоровье текущей цели";
                case "Список модулей" -> "Показывает активные функции справа";
                case "Координаты" -> "Отображает XYZ игрока";
                case "Статус игрока" -> "Показывает FPS, броню и эффекты";
                case "Часы" -> "Показывает текущее время";
                case "Уведомления" -> "Всплывающие сообщения о настройках";
                case "Масштаб HUD" -> "Размер всех элементов игрового HUD";
                case "Редактор HUD" -> "Перетащи отдельные виджеты в нужные места";
                case "Профили" -> "Пять именуемых слотов настроек";
                case "Тема" -> "Цвет акцента интерфейса";
                case "Стиль" -> "Вариант оформления панелей";
                case "Звук интерфейса" -> "Звуки при изменении настроек";
                case "Название профиля" -> "Переименовать выбранный слот профиля";
                default -> "Настройка KillAura Ultimate";
            };
        }

        private boolean isToggleSearchEntry(String entry) {
            return switch (entry) {
                case "KillAura", "Атаковать игроков", "Требовать оружие", "Только видимые цели", "Пауза при низком здоровье",
                        "Ограничить угол обзора", "Атаковать невидимых игроков", "Поворот по горизонтали", "Поворот по вертикали", "Метки невидимых игроков", "Фильтр зомби", "Фильтр скелетов", "Фильтр криперов",
                        "Фильтр пауков", "Фильтр эндерменов", "Фильтр разбойников", "Прочие враждебные",
                        "ESP мобов", "Подписи ESP", "Инфо над мобами", "Инфо над игроками", "Броня игроков", "Имя моба", "Здоровье моба", "Дистанция до моба",
                        "Трейсеры", "Радар", "Макс. яркость",
                        "Панель цели", "Список модулей", "Координаты", "Статус игрока", "Часы",
                        "Уведомления", "Звук интерфейса" -> true;
                default -> false;
            };
        }

        private String searchEntryValue(String entry) {
            return switch (entry) {
                case "Радиус атаки" -> String.format(java.util.Locale.ROOT, "%.1f", S.attackRadius);
                case "Задержка атаки" -> S.attackDelayMs + " мс";
                case "Режим активации" -> activationModeName();
                case "Тип оружия" -> weaponModeName();
                case "Порог здоровья" -> String.format(java.util.Locale.ROOT, "%.1f HP", S.lowHealthThreshold);
                case "Приоритет цели" -> targetPriorityName();
                case "Угол обзора" -> String.format(java.util.Locale.ROOT, "%.0f°", S.targetFov);
                case "Режим ротации" -> rotationModeName();
                case "Скорость ротации" -> String.format(java.util.Locale.ROOT, "%.1f°/тик", S.rotationSpeed);
                case "Точка наведения" -> rotationAimPointName();
                case "Дальность ESP" -> S.espDistance + " бл.";
                case "Дальность радара" -> S.radarRange + " бл.";
                case "Размер радара" -> S.radarSize + " px";
                case "Цвет ESP" -> espColorModeName();
                case "Количество подписей" -> S.espLabelLimit + " шт.";
                case "Дальность меток" -> String.format(java.util.Locale.ROOT, "%.0f бл.", S.overheadDistance);
                case "Лимит 3D-меток" -> S.overheadMobLimit + " шт.";
                case "Масштаб HUD" -> String.format(java.util.Locale.ROOT, "%.1fx", S.hudScale);
                case "Профили" -> PROFILE_NAMES.length + " слотов";
                case "Тема" -> themeName();
                case "Стиль" -> styleName();
                case "Редактор HUD" -> "Открыть";
                case "Название профиля" -> PROFILE_NAMES[S.profileIndex];
                default -> "";
            };
        }

        private void openSearchEntry(String entry) {
            if (entry.equals("Редактор HUD")) {
                searchText = "";
                searchFocused = false;
                MinecraftClient.getInstance().setScreen(new HudEditorScreen(this));
                return;
            }
            int targetPage = 0;
            int targetY = 108;
            switch (entry) {
                case "Радиус атаки" -> { targetPage = 0; targetY = 166; }
                case "Задержка атаки" -> { targetPage = 0; targetY = 216; }
                case "Режим ротации" -> { targetPage = 0; targetY = 309; }
                case "Поворот по горизонтали" -> { targetPage = 0; targetY = 350; }
                case "Поворот по вертикали" -> { targetPage = 0; targetY = 393; }
                case "Скорость ротации" -> { targetPage = 0; targetY = 436; }
                case "Точка наведения" -> { targetPage = 0; targetY = 480; }
                case "Режим активации" -> { targetPage = 1; targetY = 108; }
                case "Требовать оружие" -> { targetPage = 1; targetY = 164; }
                case "Тип оружия" -> { targetPage = 1; targetY = 207; }
                case "Только видимые цели" -> { targetPage = 1; targetY = 247; }
                case "Пауза при низком здоровье" -> { targetPage = 1; targetY = 290; }
                case "Порог здоровья" -> { targetPage = 1; targetY = 334; }
                case "Приоритет цели" -> { targetPage = 2; targetY = 106; }
                case "Ограничить угол обзора" -> { targetPage = 2; targetY = 145; }
                case "Угол обзора" -> { targetPage = 2; targetY = 188; }
                case "Атаковать игроков" -> { targetPage = 2; targetY = 239; }
                case "Атаковать невидимых игроков" -> { targetPage = 2; targetY = 281; }
                case "Фильтр зомби" -> { targetPage = 2; targetY = 341; }
                case "Фильтр скелетов" -> { targetPage = 2; targetY = 383; }
                case "Фильтр криперов" -> { targetPage = 2; targetY = 425; }
                case "Фильтр пауков" -> { targetPage = 2; targetY = 467; }
                case "Фильтр эндерменов" -> { targetPage = 2; targetY = 509; }
                case "Фильтр разбойников" -> { targetPage = 2; targetY = 551; }
                case "Прочие враждебные" -> { targetPage = 2; targetY = 593; }
                case "ESP мобов" -> { targetPage = 3; targetY = 108; }
                case "Подписи ESP" -> { targetPage = 3; targetY = 151; }
                case "Трейсеры" -> { targetPage = 3; targetY = 194; }
                case "Радар" -> { targetPage = 3; targetY = 237; }
                case "Макс. яркость" -> { targetPage = 3; targetY = 280; }
                case "Дальность ESP" -> { targetPage = 3; targetY = 324; }
                case "Дальность радара" -> { targetPage = 3; targetY = 368; }
                case "Размер радара" -> { targetPage = 3; targetY = 412; }
                case "Цвет ESP" -> { targetPage = 3; targetY = 457; }
                case "Количество подписей" -> { targetPage = 3; targetY = 500; }
                case "Инфо над мобами" -> { targetPage = 3; targetY = 543; }
                case "Имя моба" -> { targetPage = 3; targetY = 586; }
                case "Здоровье моба" -> { targetPage = 3; targetY = 629; }
                case "Дистанция до моба" -> { targetPage = 3; targetY = 672; }
                case "Дальность меток" -> { targetPage = 3; targetY = 715; }
                case "Лимит 3D-меток" -> { targetPage = 3; targetY = 758; }
                case "Инфо над игроками" -> { targetPage = 3; targetY = 801; }
                case "Броня игроков" -> { targetPage = 3; targetY = 844; }
                case "Метки невидимых игроков" -> { targetPage = 3; targetY = 887; }
                case "Панель цели" -> { targetPage = 4; targetY = 108; }
                case "Список модулей" -> { targetPage = 4; targetY = 151; }
                case "Координаты" -> { targetPage = 4; targetY = 194; }
                case "Статус игрока" -> { targetPage = 4; targetY = 237; }
                case "Часы" -> { targetPage = 4; targetY = 280; }
                case "Уведомления" -> { targetPage = 4; targetY = 323; }
                case "Масштаб HUD" -> { targetPage = 4; targetY = 367; }
                case "Редактор HUD" -> { targetPage = 4; targetY = 411; }
                case "Профили", "Тема", "Стиль", "Звук интерфейса", "Название профиля" -> { targetPage = 5; targetY = 429; }
                default -> { targetPage = 0; targetY = 111; }
            }
            page = targetPage;
            searchText = "";
            searchFocused = false;
            profileNameFocused = false;
            scrollOffset = (int) clamp(targetY - (PANEL_H - 48 - 60), 0, maxScroll());
        }

        private void renderSearchResults(DrawContext ctx, int x, int y) {
            List<String> matches = matchingModules();
            renderSectionTitle(ctx, x, y, "ПОИСК НАСТРОЕК", "Найдено: " + matches.size() + " · переключай или открывай параметр");
            if (matches.isEmpty()) {
                ctx.drawTextWithShadow(textRenderer, "Ничего не найдено. Измени запрос вверху.",
                        x + 150, y + 125, 0xFFB7AFC8);
                return;
            }
            int maxOffset = Math.max(0, matches.size() - 5);
            searchOffset = Math.max(0, Math.min(searchOffset, maxOffset));
            int visible = Math.min(5, matches.size() - searchOffset);
            for (int i = 0; i < visible; i++) {
                String module = matches.get(searchOffset + i);
                if (isToggleSearchEntry(module)) {
                    drawToggle(ctx, x + 150, y + 108 + i * 43, module, moduleDescription(module), moduleEnabled(module));
                } else {
                    drawSearchValue(ctx, x + 150, y + 108 + i * 43, module,
                            moduleDescription(module), searchEntryValue(module));
                }
            }
        }

        private void drawSearchValue(DrawContext ctx, int x, int y, String title, String description, String value) {
            ctx.fill(x, y, x + 320, y + 38, cardColor());
            ctx.drawTextWithShadow(textRenderer, title, x + 10, y + 6, 0xFFF2F0FA);
            ctx.drawTextWithShadow(textRenderer, trim(description, 38), x + 10, y + 21, 0xFF9296A6);
            ctx.drawTextWithShadow(textRenderer, trim(value, 16), x + 252, y + 13, 0xFFB9ADFF);
        }

        private void renderSectionTitle(DrawContext ctx, int x, int y, String title, String subtitle) {
            ctx.drawTextWithShadow(textRenderer, title, x + 150, y + 68, 0xFFFFFFFF);
            ctx.drawTextWithShadow(textRenderer, subtitle, x + 150, y + 83, 0xFF9699AA);
        }

        private void renderCombat(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "БОЕВЫЕ ФУНКЦИИ", "Атака выбранных мобов и игроков · настройка целей отдельно.");
            drawToggle(ctx, x + 150, y + 111, "KillAura", "Главный переключатель модуля · " + boundKeyName(auraToggleKey, "K"), S.killAura);
            drawValue(ctx, x + 150, y + 166, "Радиус атаки", String.format(java.util.Locale.ROOT, "%.1f блока", S.attackRadius), "radius");
            drawValue(ctx, x + 150, y + 216, "Задержка атаки", S.attackDelayMs + " мс", "delay");
            drawInfo(ctx, x + 150, y + 284, "РЕГУЛИРУЕМЫЕ ПОВОРОТЫ · видимое движение камеры");
            drawButton(ctx, x + 150, y + 309, 320, 32, "Ротация: " + rotationModeName(), true);
            drawToggle(ctx, x + 150, y + 350, "Поворот по горизонтали", "Поворачивать камеру по оси Yaw", S.rotateYaw);
            drawToggle(ctx, x + 150, y + 393, "Поворот по вертикали", "Поворачивать камеру по оси Pitch", S.rotatePitch);
            drawValue(ctx, x + 150, y + 436, "Скорость ротации", String.format(java.util.Locale.ROOT, "%.1f°/тик", S.rotationSpeed), "rotationSpeed");
            drawButton(ctx, x + 150, y + 480, 320, 31, "Точка наведения: " + rotationAimPointName(), false);
            drawInfo(ctx, x + 150, y + 519, "Поворот виден игроку: камера действительно меняет направление.");
        }

        private void renderActivation(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "УСЛОВИЯ АКТИВАЦИИ", "Выбери, при каком действии игрока выполнять атаку.");
            drawButton(ctx, x + 150, y + 108, 320, 32, "Режим: " + activationModeName(), true);
            drawInfo(ctx, x + 150, y + 145, "G: удерживать · ЛКМ/ПКМ: удерживать или нажать один раз.");
            drawToggle(ctx, x + 150, y + 164, "Требовать оружие", "Атаковать только с мечом или топором", S.requireWeapon);
            drawButton(ctx, x + 150, y + 207, 320, 31, "Тип оружия: " + weaponModeName(), false);
            drawToggle(ctx, x + 150, y + 247, "Только видимые цели", "Не выбирать мобов за препятствиями", S.requireVisible);
            drawToggle(ctx, x + 150, y + 290, "Пауза при низком здоровье", "Не атаковать ниже заданного здоровья", S.pauseAtLowHealth);
            drawValue(ctx, x + 150, y + 334, "Порог здоровья", String.format(java.util.Locale.ROOT, "%.1f HP", S.lowHealthThreshold), "lowHealth");
            drawInfo(ctx, x + 150, y + 383, "Меню открыто / игрок мёртв / режим наблюдателя — атака всегда на паузе.");
        }

        private void renderTargets(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "ФИЛЬТРЫ ЦЕЛЕЙ", "Настрой игроков, мобов и приоритет выбора.");
            drawButton(ctx, x + 150, y + 106, 320, 31, "Приоритет: " + targetPriorityName(), true);
            drawToggle(ctx, x + 150, y + 145, "Ограничить угол обзора", "Выбирать цели только перед игроком", S.limitTargetFov);
            drawValue(ctx, x + 150, y + 188, "Угол обзора", String.format(java.util.Locale.ROOT, "%.0f°", S.targetFov), "targetFov");
            drawToggle(ctx, x + 150, y + 239, "Атаковать игроков", "Разрешить выбирать других игроков как цели", S.targetPlayers);
            drawToggle(ctx, x + 150, y + 281, "Атаковать невидимых игроков", "Учитывать эффект невидимости у уже загруженных игроков", S.targetInvisiblePlayers);
            drawInfo(ctx, x + 150, y + 323, "ТИПЫ МОБОВ · нажми на строку, чтобы включить / выключить");
            drawToggle(ctx, x + 150, y + 341, "Зомби и варианты", "Зомби, утопленники, кадавры", S.targetZombies);
            drawToggle(ctx, x + 150, y + 383, "Скелеты и варианты", "Скелеты, зимогоры, болотники", S.targetSkeletons);
            drawToggle(ctx, x + 150, y + 425, "Криперы", "Взрывающиеся мобы", S.targetCreepers);
            drawToggle(ctx, x + 150, y + 467, "Пауки", "Пауки и пещерные пауки", S.targetSpiders);
            drawToggle(ctx, x + 150, y + 509, "Эндермены", "Эндермены", S.targetEndermen);
            drawToggle(ctx, x + 150, y + 551, "Разбойники и ведьмы", "Илладжеры, ведьмы и другие варианты", S.targetIllagers);
            drawToggle(ctx, x + 150, y + 593, "Прочие враждебные", "Все остальные Hostile-мобы", S.targetOther);
        }

        private void renderVisual(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "ВИЗУАЛЬНЫЕ МОДУЛИ", "ESP, подписи, радар и информация над сущностями.");
            drawToggle(ctx, x + 150, y + 108, "ESP мобов", "Контур враждебных мобов", S.esp);
            drawToggle(ctx, x + 150, y + 151, "Подписи ESP", "Имя, расстояние и здоровье ближайших мобов", S.espLabels);
            drawToggle(ctx, x + 150, y + 194, "Трейсеры", "Линии HUD к мобам перед камерой", S.tracers);
            drawToggle(ctx, x + 150, y + 237, "Радар", "Мини-радар с настраиваемым размером", S.radar);
            drawToggle(ctx, x + 150, y + 280, "Макс. яркость", "Максимальное значение гаммы Minecraft", S.fullbright);
            drawValue(ctx, x + 150, y + 324, "Дальность ESP", String.format(java.util.Locale.ROOT, "%.0f блоков", S.espDistance), "espDistance");
            drawValue(ctx, x + 150, y + 368, "Дальность радара", S.radarRange + " блоков", "radarRange");
            drawValue(ctx, x + 150, y + 412, "Размер радара", S.radarSize + " px", "radarSize");
            drawButton(ctx, x + 150, y + 457, 320, 30, "Цвет ESP: " + espColorModeName(), false);
            drawValue(ctx, x + 150, y + 500, "Количество подписей", S.espLabelLimit + " шт.", "espLabelLimit");
            drawToggle(ctx, x + 150, y + 543, "Инфо над мобами", "Имя, HP и расстояние над враждебными мобами", S.overheadMobInfo);
            drawToggle(ctx, x + 150, y + 586, "Имя моба", "Показывать название над мобом", S.overheadShowName);
            drawToggle(ctx, x + 150, y + 629, "Здоровье моба", "Текущие и максимальные HP с полосой", S.overheadShowHealth);
            drawToggle(ctx, x + 150, y + 672, "Дистанция до моба", "Расстояние от игрока в блоках", S.overheadShowDistance);
            drawValue(ctx, x + 150, y + 715, "Дальность меток", String.format(java.util.Locale.ROOT, "%.0f блоков", S.overheadDistance), "overheadDistance");
            drawValue(ctx, x + 150, y + 758, "Лимит 3D-меток", S.overheadMobLimit + " шт.", "overheadMobLimit");
            drawToggle(ctx, x + 150, y + 801, "Инфо над игроками", "Показывать ник, HP и дистанцию над игроками", S.overheadShowPlayers);
            drawToggle(ctx, x + 150, y + 844, "Броня игроков", "Добавить показатель брони в подпись игрока", S.overheadShowArmor);
            drawToggle(ctx, x + 150, y + 887, "Метки невидимых игроков", "Показывать мировые подписи над невидимыми игроками", S.overheadShowInvisiblePlayers);
        }

        private void renderHudPage(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "ЭЛЕМЕНТЫ HUD", "Включай элементы и подстраивай расположение интерфейса.");
            drawToggle(ctx, x + 150, y + 108, "Панель цели", "Здоровье и имя текущей цели", S.targetHud);
            drawToggle(ctx, x + 150, y + 151, "Список модулей", "Список активных функций справа", S.arrayList);
            drawToggle(ctx, x + 150, y + 194, "Координаты", "XYZ в нижней части экрана", S.coordinates);
            drawToggle(ctx, x + 150, y + 237, "Статус игрока", "FPS, броня и эффекты", S.statusHud);
            drawToggle(ctx, x + 150, y + 280, "Часы", "Время в верхней части экрана", S.clock);
            drawToggle(ctx, x + 150, y + 323, "Уведомления", "Всплывающие сообщения о настройках", S.notifications);
            drawValue(ctx, x + 150, y + 367, "Масштаб HUD", String.format(java.util.Locale.ROOT, "%.1fx", S.hudScale), "scale");
            drawButton(ctx, x + 150, y + 411, 320, 30, "ОТКРЫТЬ РЕДАКТОР HUD · ПЕРЕТАСКИВАНИЕ", true);
        }

        private void renderProfiles(DrawContext ctx, int x, int y) {
            renderSectionTitle(ctx, x, y, "ПРОФИЛИ И ОФОРМЛЕНИЕ", "Конфигурации, темы, звуки и редактор HUD.");
            drawButton(ctx, x + 150, y + 105, 320, 30, "Профиль: " + PROFILE_NAMES[S.profileIndex], true);
            drawButton(ctx, x + 150, y + 146, 154, 30, "СОХРАНИТЬ ПРОФИЛЬ", true);
            drawButton(ctx, x + 316, y + 146, 154, 30, "ЗАГРУЗИТЬ ПРОФИЛЬ", false);
            drawButton(ctx, x + 150, y + 187, 154, 30, "Тема: " + themeName(), true);
            drawButton(ctx, x + 316, y + 187, 154, 30, "Стиль: " + styleName(), false);
            drawButton(ctx, x + 150, y + 228, 154, 30, "ЭКСПОРТ JSON", false);
            drawButton(ctx, x + 316, y + 228, 154, 30, "ИМПОРТ JSON", false);
            drawCompactToggle(ctx, x + 150, y + 269, 154, "Часы", S.clock);
            drawCompactToggle(ctx, x + 316, y + 269, 154, "Звуки интерфейса", S.sounds);
            drawCompactToggle(ctx, x + 150, y + 310, 154, "Уведомления", S.notifications);
            drawButton(ctx, x + 316, y + 310, 154, 27, "СБРОСИТЬ", false);
            drawButton(ctx, x + 150, y + 351, 75, 27, "Сдвиг X −", false);
            drawButton(ctx, x + 231, y + 351, 75, 27, "Сдвиг X +", true);
            drawButton(ctx, x + 316, y + 351, 75, 27, "Сдвиг Y −", false);
            drawButton(ctx, x + 397, y + 351, 73, 27, "Сдвиг Y +", true);
            drawValue(ctx, x + 150, y + 392, "Размер меню", String.format(java.util.Locale.ROOT, "%.2fx", S.guiScale), "guiScale");
            drawButton(ctx, x + 150, y + 429, 320, 28,
                    profileNameFocused ? "Введи имя и нажми Enter: " + trim(profileNameInput, 18) : "ПЕРЕИМЕНОВАТЬ: " + trim(PROFILE_NAMES[S.profileIndex], 22),
                    profileNameFocused);
        }

        private void drawCompactToggle(DrawContext ctx, int x, int y, int w, String label, boolean enabled) {
            ctx.fill(x, y, x + w, y + 27, cardColor());
            ctx.drawTextWithShadow(textRenderer, label, x + 8, y + 9, 0xFFF2F0FA);
            float progress = animatedProgress(label, enabled);
            ctx.fill(x + w - 24, y + 7, x + w - 8, y + 20, enabled ? accentColor() : 0xFF424755);
            int knobX = x + w - 22 + Math.round(progress * 12);
            ctx.fill(knobX, y + 9, knobX + 6, y + 18, 0xFFFFFFFF);
        }

        private float animatedProgress(String id, boolean enabled) {
            float current = TOGGLE_PROGRESS.getOrDefault(id, enabled ? 1.0f : 0.0f);
            float target = enabled ? 1.0f : 0.0f;
            current += (target - current) * 0.28f;
            if (Math.abs(target - current) < 0.015f) current = target;
            TOGGLE_PROGRESS.put(id, current);
            return current;
        }

        private void drawToggle(DrawContext ctx, int x, int y, String title, String description, boolean enabled) {
            ctx.fill(x, y, x + 320, y + 38, cardColor());
            ctx.drawTextWithShadow(textRenderer, title, x + 10, y + 6, 0xFFF2F0FA);
            ctx.drawTextWithShadow(textRenderer, description, x + 10, y + 21, 0xFF9296A6);
            int sx = x + 280;
            float progress = animatedProgress(title, enabled);
            ctx.fill(sx, y + 10, sx + 28, y + 27, enabled ? accentColor() : 0xFF424755);
            int knobX = sx + 2 + Math.round(progress * 12);
            ctx.fill(knobX, y + 12, knobX + 12, y + 25, 0xFFFFFFFF);
        }

        private void drawValue(DrawContext ctx, int x, int y, String title, String value, String id) {
            ctx.fill(x, y, x + 320, y + 37, cardColor());
            ctx.drawTextWithShadow(textRenderer, title, x + 10, y + 12, 0xFFF2F0FA);
            ctx.drawTextWithShadow(textRenderer, value, x + 174, y + 12, 0xFFB9ADFF);
            drawButton(ctx, x + 268, y + 6, 20, 25, "−", false);
            drawButton(ctx, x + 294, y + 6, 20, 25, "+", true);
        }

        private void drawButton(DrawContext ctx, int x, int y, int w, int h, String label, boolean bright) {
            ctx.fill(x, y, x + w, y + h, bright ? 0xFF29263D : 0xFF252A36);
            ctx.drawCenteredTextWithShadow(textRenderer, label, x + w / 2, y + (h - 8) / 2, bright ? 0xFFEDE8FF : 0xFFBABDCA);
        }

        private void drawInfo(DrawContext ctx, int x, int y, String text) {
            ctx.drawTextWithShadow(textRenderer, text, x, y, 0xFF85899A);
        }

        @Override
        public boolean mouseClicked(Click click, boolean doubled) {
            if (click.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return super.mouseClicked(click, doubled);
            int mx = (int) Math.round((click.x() - width / 2.0) / effectiveUiScale() + width / 2.0);
            int my = (int) Math.round((click.y() - height / 2.0) / effectiveUiScale() + height / 2.0);
            int x = panelX;
            int y = panelY;
            if (inside(mx, my, x + 218, y + 13, 138, 23)) {
                searchFocused = true;
                scrollOffset = 0;
                dragging = false;
                return true;
            }
            searchFocused = false;
            profileNameFocused = false;
            if (inside(mx, my, x + PANEL_W - 38, y + 10, 26, 26)) {
                close();
                return true;
            }
            if (inside(mx, my, x + 8, y + 4, PANEL_W - 52, 46)) {
                dragging = true;
                return true;
            }
            if (!searchText.isBlank()) {
                List<String> matches = matchingModules();
                int maxOffset = Math.max(0, matches.size() - 5);
                for (int i = 0; i < Math.min(5, matches.size() - Math.min(searchOffset, maxOffset)); i++) {
                    if (inside(mx, my, x + 150, y + 108 + i * 43, 320, 38)) {
                        String module = matches.get(searchOffset + i);
                        if (isToggleSearchEntry(module)) toggle(module, !moduleEnabled(module));
                        else openSearchEntry(module);
                        return true;
                    }
                }
                if (inside(mx, my, x + 138, y + 57, PANEL_W - 148, PANEL_H - 105)) return true;
            }
            if (inside(mx, my, x, y + 62, 136, PANEL_H - 108)) {
                int nextPage = (int) clamp((my - (y + 64)) / 44, 0, 5);
                if (nextPage != page) scrollOffset = 0;
                page = nextPage;
                return true;
            }
            int contentMouseY = my + scrollOffset;
            if (!inside(mx, my, x + 138, y + 57, PANEL_W - 148, PANEL_H - 105)) return true;

            if (page == 0) {
                if (inside(mx, contentMouseY, x + 150, y + 111, 320, 38)) toggle("KillAura", !S.killAura);
                else if (inside(mx, contentMouseY, x + 418, y + 166, 52, 37)) {
                    S.attackRadius = clamp(S.attackRadius + (mx < x + 443 ? -0.5 : 0.5), 1.0, 6.0); saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 216, 52, 37)) {
                    S.attackDelayMs = (int) clamp(S.attackDelayMs + (mx < x + 443 ? -50 : 50), 100, 2000); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 309, 320, 32)) {
                    S.rotationMode = (S.rotationMode + 1) % 3; saveConfig(); showNotification("Ротация: " + rotationModeName());
                } else if (inside(mx, contentMouseY, x + 150, y + 350, 320, 38)) toggle("Поворот по горизонтали", !S.rotateYaw);
                else if (inside(mx, contentMouseY, x + 150, y + 393, 320, 38)) toggle("Поворот по вертикали", !S.rotatePitch);
                else if (inside(mx, contentMouseY, x + 418, y + 436, 52, 37)) {
                    S.rotationSpeed = clamp(S.rotationSpeed + (mx < x + 443 ? -2.0 : 2.0), 2.0, 45.0); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 480, 320, 31)) {
                    S.rotationAimPoint = (S.rotationAimPoint + 1) % 3; saveConfig(); showNotification("Точка наведения: " + rotationAimPointName());
                }
            } else if (page == 1) {
                if (inside(mx, contentMouseY, x + 150, y + 108, 320, 32)) {
                    S.activationMode = (S.activationMode + 1) % 7; saveConfig(); showNotification("Режим: " + activationModeName());
                } else if (inside(mx, contentMouseY, x + 150, y + 164, 320, 38)) toggle("Требовать оружие", !S.requireWeapon);
                else if (inside(mx, contentMouseY, x + 150, y + 207, 320, 31)) {
                    S.weaponMode = (S.weaponMode + 1) % 3; saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 247, 320, 38)) toggle("Только видимые цели", !S.requireVisible);
                else if (inside(mx, contentMouseY, x + 150, y + 290, 320, 38)) toggle("Пауза при низком здоровье", !S.pauseAtLowHealth);
                else if (inside(mx, contentMouseY, x + 418, y + 334, 52, 37)) {
                    S.lowHealthThreshold = clamp(S.lowHealthThreshold + (mx < x + 443 ? -1.0 : 1.0), 1, 20); saveConfig();
                }
            } else if (page == 2) {
                if (inside(mx, contentMouseY, x + 150, y + 106, 320, 31)) {
                    S.targetPriority = (S.targetPriority + 1) % 3; saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 145, 320, 38)) toggle("Ограничить угол обзора", !S.limitTargetFov);
                else if (inside(mx, contentMouseY, x + 418, y + 188, 52, 37)) {
                    S.targetFov = clamp(S.targetFov + (mx < x + 443 ? -10 : 10), 30, 180); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 239, 320, 38)) toggle("Атаковать игроков", !S.targetPlayers);
                else if (inside(mx, contentMouseY, x + 150, y + 281, 320, 38)) toggle("Атаковать невидимых игроков", !S.targetInvisiblePlayers);
                else if (inside(mx, contentMouseY, x + 150, y + 341, 320, 38)) toggle("Фильтр зомби", !S.targetZombies);
                else if (inside(mx, contentMouseY, x + 150, y + 383, 320, 38)) toggle("Фильтр скелетов", !S.targetSkeletons);
                else if (inside(mx, contentMouseY, x + 150, y + 425, 320, 38)) toggle("Фильтр криперов", !S.targetCreepers);
                else if (inside(mx, contentMouseY, x + 150, y + 467, 320, 38)) toggle("Фильтр пауков", !S.targetSpiders);
                else if (inside(mx, contentMouseY, x + 150, y + 509, 320, 38)) toggle("Фильтр эндерменов", !S.targetEndermen);
                else if (inside(mx, contentMouseY, x + 150, y + 551, 320, 38)) toggle("Фильтр разбойников", !S.targetIllagers);
                else if (inside(mx, contentMouseY, x + 150, y + 593, 320, 38)) toggle("Прочие враждебные", !S.targetOther);
            } else if (page == 3) {
                if (inside(mx, contentMouseY, x + 150, y + 108, 320, 38)) toggle("ESP мобов", !S.esp);
                else if (inside(mx, contentMouseY, x + 150, y + 151, 320, 38)) toggle("Подписи ESP", !S.espLabels);
                else if (inside(mx, contentMouseY, x + 150, y + 194, 320, 38)) toggle("Трейсеры", !S.tracers);
                else if (inside(mx, contentMouseY, x + 150, y + 237, 320, 38)) toggle("Радар", !S.radar);
                else if (inside(mx, contentMouseY, x + 150, y + 280, 320, 38)) toggle("Макс. яркость", !S.fullbright);
                else if (inside(mx, contentMouseY, x + 418, y + 324, 52, 37)) {
                    S.espDistance = clamp(S.espDistance + (mx < x + 443 ? -2.0 : 2.0), 8, 64); saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 368, 52, 37)) {
                    S.radarRange = (int) clamp(S.radarRange + (mx < x + 443 ? -4 : 4), 8, 64); saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 412, 52, 37)) {
                    S.radarSize = (int) clamp(S.radarSize + (mx < x + 443 ? -8 : 8), 72, 160); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 457, 320, 30)) {
                    S.espColorMode = (S.espColorMode + 1) % 3; saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 500, 52, 37)) {
                    S.espLabelLimit = (int) clamp(S.espLabelLimit + (mx < x + 443 ? -1 : 1), 1, 8); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 543, 320, 38)) toggle("Инфо над мобами", !S.overheadMobInfo);
                else if (inside(mx, contentMouseY, x + 150, y + 586, 320, 38)) toggle("Имя моба", !S.overheadShowName);
                else if (inside(mx, contentMouseY, x + 150, y + 629, 320, 38)) toggle("Здоровье моба", !S.overheadShowHealth);
                else if (inside(mx, contentMouseY, x + 150, y + 672, 320, 38)) toggle("Дистанция до моба", !S.overheadShowDistance);
                else if (inside(mx, contentMouseY, x + 418, y + 715, 52, 37)) {
                    S.overheadDistance = clamp(S.overheadDistance + (mx < x + 443 ? -2.0 : 2.0), 8, 64); saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 758, 52, 37)) {
                    S.overheadMobLimit = (int) clamp(S.overheadMobLimit + (mx < x + 443 ? -1 : 1), 1, 24); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 801, 320, 38)) toggle("Инфо над игроками", !S.overheadShowPlayers);
                else if (inside(mx, contentMouseY, x + 150, y + 844, 320, 38)) toggle("Броня игроков", !S.overheadShowArmor);
                else if (inside(mx, contentMouseY, x + 150, y + 887, 320, 38)) toggle("Метки невидимых игроков", !S.overheadShowInvisiblePlayers);
            } else if (page == 4) {
                if (inside(mx, contentMouseY, x + 150, y + 108, 320, 38)) toggle("Панель цели", !S.targetHud);
                else if (inside(mx, contentMouseY, x + 150, y + 151, 320, 38)) toggle("Список модулей", !S.arrayList);
                else if (inside(mx, contentMouseY, x + 150, y + 194, 320, 38)) toggle("Координаты", !S.coordinates);
                else if (inside(mx, contentMouseY, x + 150, y + 237, 320, 38)) toggle("Статус игрока", !S.statusHud);
                else if (inside(mx, contentMouseY, x + 150, y + 280, 320, 38)) toggle("Часы", !S.clock);
                else if (inside(mx, contentMouseY, x + 150, y + 323, 320, 38)) toggle("Уведомления", !S.notifications);
                else if (inside(mx, contentMouseY, x + 418, y + 367, 52, 37)) {
                    S.hudScale = (float) clamp(S.hudScale + (mx < x + 443 ? -0.1 : 0.1), 0.7, 1.5); saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 411, 320, 30)) {
                    MinecraftClient.getInstance().setScreen(new HudEditorScreen(this));
                }
            } else if (page == 5) {
                if (inside(mx, contentMouseY, x + 150, y + 429, 320, 28)) {
                    profileNameFocused = true;
                    profileNameInput = "";
                } else if (inside(mx, contentMouseY, x + 150, y + 105, 320, 30)) {
                    S.profileIndex = (S.profileIndex + 1) % PROFILE_NAMES.length; saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 146, 154, 30)) saveProfile();
                else if (inside(mx, contentMouseY, x + 316, y + 146, 154, 30)) loadProfile();
                else if (inside(mx, contentMouseY, x + 150, y + 187, 154, 30)) {
                    S.theme = (S.theme + 1) % 4; saveConfig();
                } else if (inside(mx, contentMouseY, x + 316, y + 187, 154, 30)) {
                    S.style = (S.style + 1) % 3; saveConfig();
                } else if (inside(mx, contentMouseY, x + 150, y + 228, 154, 30)) exportConfigToClipboard();
                else if (inside(mx, contentMouseY, x + 316, y + 228, 154, 30)) importConfigFromClipboard();
                else if (inside(mx, contentMouseY, x + 150, y + 269, 154, 27)) toggle("Часы", !S.clock);
                else if (inside(mx, contentMouseY, x + 316, y + 269, 154, 27)) toggle("Звук интерфейса", !S.sounds);
                else if (inside(mx, contentMouseY, x + 150, y + 310, 154, 27)) toggle("Уведомления", !S.notifications);
                else if (inside(mx, contentMouseY, x + 316, y + 310, 154, 27)) {
                    S.reset(); restoreGamma(MinecraftClient.getInstance()); restoreGlow(); saveConfig(); showNotification("Настройки сброшены");
                } else if (inside(mx, contentMouseY, x + 150, y + 351, 75, 27)) {
                    S.hudOffsetX = (int) clamp(S.hudOffsetX - 10, -500, 500); saveConfig();
                } else if (inside(mx, contentMouseY, x + 231, y + 351, 75, 27)) {
                    S.hudOffsetX = (int) clamp(S.hudOffsetX + 10, -500, 500); saveConfig();
                } else if (inside(mx, contentMouseY, x + 316, y + 351, 75, 27)) {
                    S.hudOffsetY = (int) clamp(S.hudOffsetY - 10, -300, 300); saveConfig();
                } else if (inside(mx, contentMouseY, x + 397, y + 351, 73, 27)) {
                    S.hudOffsetY = (int) clamp(S.hudOffsetY + 10, -300, 300); saveConfig();
                } else if (inside(mx, contentMouseY, x + 418, y + 392, 52, 37)) {
                    S.guiScale = (float) clamp(S.guiScale + (mx < x + 443 ? -0.05 : 0.05), 0.80, 1.20); saveConfig();
                }
            }
            return true;
        }

        @Override
        public boolean mouseDragged(Click click, double offsetX, double offsetY) {
            if (dragging && click.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                panelX += (int) Math.round(offsetX / effectiveUiScale());
                panelY += (int) Math.round(offsetY / effectiveUiScale());
                clampPanelPosition();
                return true;
            }
            return super.mouseDragged(click, offsetX, offsetY);
        }

        @Override
        public boolean mouseReleased(Click click) {
            dragging = false;
            return super.mouseReleased(click);
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            int mx = (int) Math.round((mouseX - width / 2.0) / effectiveUiScale() + width / 2.0);
            int my = (int) Math.round((mouseY - height / 2.0) / effectiveUiScale() + height / 2.0);
            boolean inViewport = inside(mx, my, panelX + 138, panelY + 57,
                    PANEL_W - 148, PANEL_H - 105);
            if (inViewport && verticalAmount != 0) {
                if (!searchText.isBlank()) {
                    searchOffset = (int) clamp(searchOffset - Math.signum(verticalAmount), 0,
                            Math.max(0, matchingModules().size() - 5));
                } else {
                    scrollOffset = (int) clamp(scrollOffset - Math.signum(verticalAmount) * 28,
                            0, maxScroll());
                }
                return true;
            }
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }

        @Override
        public boolean charTyped(CharInput input) {
            if (profileNameFocused && input.isValidChar() && profileNameInput.length() < 24) {
                profileNameInput += input.asString();
                return true;
            }
            if (searchFocused && input.isValidChar() && searchText.length() < 24) {
                searchText += input.asString();
                searchOffset = 0;
                scrollOffset = 0;
                return true;
            }
            return super.charTyped(input);
        }

        @Override
        public boolean keyPressed(net.minecraft.client.input.KeyInput input) {
            if (profileNameFocused && input.key() == GLFW.GLFW_KEY_BACKSPACE) {
                if (!profileNameInput.isEmpty()) profileNameInput = profileNameInput.substring(0, profileNameInput.length() - 1);
                return true;
            }
            if (profileNameFocused && input.key() == GLFW.GLFW_KEY_ENTER) {
                String clean = profileNameInput.trim();
                if (!clean.isEmpty()) PROFILE_NAMES[S.profileIndex] = trim(clean, 24);
                profileNameFocused = false;
                saveConfig();
                showNotification("Название профиля сохранено");
                return true;
            }
            if (profileNameFocused && input.isEscape()) {
                profileNameFocused = false;
                profileNameInput = PROFILE_NAMES[S.profileIndex];
                return true;
            }
            if (!searchFocused && searchText.isBlank() && input.key() == GLFW.GLFW_KEY_DOWN && scrollOffset < maxScroll()) {
                scrollOffset = (int) clamp(scrollOffset + 28, 0, maxScroll());
                return true;
            }
            if (!searchFocused && searchText.isBlank() && input.key() == GLFW.GLFW_KEY_UP && scrollOffset > 0) {
                scrollOffset = (int) clamp(scrollOffset - 28, 0, maxScroll());
                return true;
            }
            if (!searchFocused && searchText.isBlank() && input.key() == GLFW.GLFW_KEY_PAGE_DOWN && scrollOffset < maxScroll()) {
                scrollOffset = maxScroll();
                return true;
            }
            if (!searchFocused && searchText.isBlank() && input.key() == GLFW.GLFW_KEY_PAGE_UP && scrollOffset > 0) {
                scrollOffset = 0;
                return true;
            }
            if (searchFocused && input.key() == GLFW.GLFW_KEY_BACKSPACE) {
                if (!searchText.isEmpty()) searchText = searchText.substring(0, searchText.length() - 1);
                searchOffset = 0;
                return true;
            }
            if (searchFocused && input.key() == GLFW.GLFW_KEY_ENTER) {
                searchFocused = false;
                return true;
            }
            if (input.isEscape()) {
                if (searchFocused || !searchText.isEmpty()) {
                    searchFocused = false;
                    searchText = "";
                    searchOffset = 0;
                    scrollOffset = 0;
                } else {
                    close();
                }
                return true;
            }
            return super.keyPressed(input);
        }

        @Override
        public void close() {
            saveConfig();
            MinecraftClient.getInstance().setScreen(null);
        }

        @Override
        public void removed() {
            saveConfig();
        }

        private void toggle(String name, boolean value) {
            switch (name) {
                case "KillAura" -> S.killAura = value;
                case "ESP мобов" -> S.esp = value;
                case "Подписи ESP" -> S.espLabels = value;
                case "Инфо над мобами" -> S.overheadMobInfo = value;
                case "Атаковать игроков" -> S.targetPlayers = value;
                case "Атаковать невидимых игроков" -> S.targetInvisiblePlayers = value;
                case "Поворот по горизонтали" -> S.rotateYaw = value;
                case "Поворот по вертикали" -> S.rotatePitch = value;
                case "Метки невидимых игроков" -> S.overheadShowInvisiblePlayers = value;
                case "Инфо над игроками" -> S.overheadShowPlayers = value;
                case "Броня игроков" -> S.overheadShowArmor = value;
                case "Имя моба" -> S.overheadShowName = value;
                case "Здоровье моба" -> S.overheadShowHealth = value;
                case "Дистанция до моба" -> S.overheadShowDistance = value;
                case "Трейсеры" -> S.tracers = value;
                case "Требовать оружие" -> S.requireWeapon = value;
                case "Только видимые цели" -> S.requireVisible = value;
                case "Пауза при низком здоровье" -> S.pauseAtLowHealth = value;
                case "Ограничить угол обзора" -> S.limitTargetFov = value;
                case "Фильтр зомби" -> S.targetZombies = value;
                case "Фильтр скелетов" -> S.targetSkeletons = value;
                case "Фильтр криперов" -> S.targetCreepers = value;
                case "Фильтр пауков" -> S.targetSpiders = value;
                case "Фильтр эндерменов" -> S.targetEndermen = value;
                case "Фильтр разбойников" -> S.targetIllagers = value;
                case "Прочие враждебные" -> S.targetOther = value;
                case "Радар" -> S.radar = value;
                case "Макс. яркость" -> S.fullbright = value;
                case "Панель цели" -> S.targetHud = value;
                case "Список модулей" -> S.arrayList = value;
                case "Координаты" -> S.coordinates = value;
                case "Статус игрока" -> S.statusHud = value;
                case "Часы" -> S.clock = value;
                case "Уведомления" -> S.notifications = value;
                case "Звук интерфейса" -> S.sounds = value;
            }
            saveConfig();
            showNotification(name + (value ? " включён" : " выключен"));
            playToggleSound();
        }

        private boolean inside(int mx, int my, int rx, int ry, int rw, int rh) {
            return mx >= rx && mx <= rx + rw && my >= ry && my <= ry + rh;
        }
    }

    /** In-game drag editor for individual HUD widgets. */
    private static final class HudEditorScreen extends Screen {
        private final Screen parent;
        private int selected = -1;
        private boolean dragging;

        private HudEditorScreen(Screen parent) {
            super(Text.literal("Редактор HUD KillAura"));
            this.parent = parent;
        }

        @Override
        public void renderBackground(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
            // No blur; keep the editor lightweight and readable.
        }

        @Override
        public void render(DrawContext ctx, int mouseX, int mouseY, float deltaTicks) {
            ctx.fill(0, 0, width, height, 0xD9080A10);
            ctx.fill(12, 12, width - 12, 48, 0xF0141721);
            ctx.fill(12, 12, width - 12, 14, accentColor());
            ctx.drawTextWithShadow(textRenderer, "РЕДАКТОР HUD", 24, 23, 0xFFFFFFFF);
            ctx.drawTextWithShadow(textRenderer, "Перетаскивай блоки мышью · ESC — назад · положение сохраняется автоматически",
                    150, 23, 0xFFB5B1C7);

            for (int id = 0; id < 7; id++) drawPreviewElement(ctx, id);

            ctx.fill(12, height - 34, width - 12, height - 12, 0xF0141721);
            String selectedName = selected < 0 ? "Ничего не выбрано" : hudElementName(selected);
            ctx.drawTextWithShadow(textRenderer, "Выбрано: " + selectedName, 24, height - 25, 0xFFB7A7FF);
            ctx.drawTextWithShadow(textRenderer, "Сбросить позиции: кнопка R", width - 220, height - 25, 0xFF9296A6);
            super.render(ctx, mouseX, mouseY, deltaTicks);
        }

        private void drawPreviewElement(DrawContext ctx, int id) {
            int[] r = rect(id);
            int x = r[0], y = r[1], w = r[2], h = r[3];
            boolean active = switch (id) {
                case 0 -> S.targetHud;
                case 1 -> S.radar;
                case 2 -> S.espLabels;
                case 3 -> S.coordinates;
                case 4 -> S.statusHud;
                case 5 -> S.arrayList;
                default -> S.clock;
            };
            int border = id == selected ? 0xFFFFD66E : accentColor();
            ctx.fill(x - 2, y - 2, x + w + 2, y + h + 2, withAlpha(border, 220));
            ctx.fill(x, y, x + w, y + h, active ? 0xE9141721 : 0x9A252A36);
            ctx.drawTextWithShadow(textRenderer, hudElementName(id), x + 6, y + 5,
                    active ? 0xFFFFFFFF : 0xFF9A9DA9);
            if (id == 0) {
                ctx.drawTextWithShadow(textRenderer, "Пример цели · 18/20 HP", x + 6, y + 20, 0xFFDFDCEB);
                ctx.fill(x + 6, y + h - 10, x + w - 6, y + h - 5, 0xFF343744);
                ctx.fill(x + 6, y + h - 10, x + w - 20, y + h - 5, 0xFF70D995);
            } else if (id == 1) {
                ctx.fill(x + w / 2 - 1, y + 18, x + w / 2 + 1, y + h - 5, 0xFF626A7C);
                ctx.fill(x + 5, y + h / 2 - 1, x + w - 5, y + h / 2 + 1, 0xFF626A7C);
                ctx.fill(x + w / 2 - 2, y + h / 2 - 2, x + w / 2 + 2, y + h / 2 + 2, accentColor());
                ctx.fill(x + w / 2 + 12, y + h / 2 - 11, x + w / 2 + 17, y + h / 2 - 6, 0xFFFF697B);
            } else if (id == 2) {
                ctx.drawTextWithShadow(textRenderer, "Зомби  8.4m  16HP", x + 6, y + 20, 0xFF80D987);
                ctx.drawTextWithShadow(textRenderer, "Скелет  12m  20HP", x + 6, y + 34, 0xFFD8E5FF);
                ctx.drawTextWithShadow(textRenderer, "Паук  15m  12HP", x + 6, y + 48, 0xFFFF9A6B);
            } else if (id == 3) {
                ctx.drawTextWithShadow(textRenderer, "X 125.5  Y 64  Z -32", x + 6, y + 20, 0xFFFFFFFF);
            } else if (id == 4) {
                ctx.drawTextWithShadow(textRenderer, "FPS 144 · БРОНЯ 16", x + 6, y + 17, 0xFFFFFFFF);
            } else if (id == 5) {
                ctx.drawTextWithShadow(textRenderer, "ESP мобов", x + 6, y + 20, 0xFFFFFFFF);
                ctx.drawTextWithShadow(textRenderer, "KillAura", x + 6, y + 34, 0xFFFFFFFF);
                ctx.drawTextWithShadow(textRenderer, "Радар", x + 6, y + 48, 0xFFFFFFFF);
            } else {
                ctx.drawTextWithShadow(textRenderer, LocalTime.now().format(CLOCK), x + 6, y + 5, 0xFFFFFFFF);
            }
        }

        private int[] rect(int id) {
            double scale = S.hudScale;
            int virtualWidth = (int) (width / scale);
            int virtualHeight = (int) (height / scale);
            int[] virtual = switch (id) {
                case 0 -> new int[]{virtualWidth - 166 + S.hudOffsetX + S.targetHudOffsetX,
                        12 + S.hudOffsetY + S.targetHudOffsetY, 156, 48};
                case 1 -> new int[]{virtualWidth - S.radarSize - 18 + S.hudOffsetX + S.radarOffsetX,
                        70 + S.hudOffsetY + S.radarOffsetY, S.radarSize, S.radarSize};
                case 2 -> new int[]{10 + S.hudOffsetX + S.labelsOffsetX,
                        58 + S.hudOffsetY + S.labelsOffsetY, 174, 22 + S.espLabelLimit * 13};
                case 3 -> new int[]{10 + S.hudOffsetX + S.coordsOffsetX,
                        virtualHeight - 48 + S.hudOffsetY + S.coordsOffsetY, 170, 36};
                case 4 -> new int[]{10 + S.hudOffsetX + S.statusOffsetX,
                        virtualHeight - 16 + S.hudOffsetY + S.statusOffsetY, 205, 12};
                case 5 -> new int[]{virtualWidth - 142 + S.hudOffsetX + S.arrayListOffsetX,
                        12 + S.hudOffsetY + S.arrayListOffsetY, 132, Math.max(28, enabledModules().size() * 14 + 4)};
                default -> new int[]{virtualWidth / 2 - 30 + S.clockOffsetX,
                        10 + S.hudOffsetY + S.clockOffsetY, 60, 18};
            };
            return new int[]{(int) Math.round(virtual[0] * scale), (int) Math.round(virtual[1] * scale),
                    (int) Math.round(virtual[2] * scale), (int) Math.round(virtual[3] * scale)};
        }

        private String hudElementName(int id) {
            return switch (id) {
                case 0 -> "Панель цели";
                case 1 -> "Радар";
                case 2 -> "Подписи ESP";
                case 3 -> "Координаты";
                case 4 -> "Статус игрока";
                case 5 -> "Список модулей";
                default -> "Часы";
            };
        }

        @Override
        public boolean mouseClicked(Click click, boolean doubled) {
            if (click.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return super.mouseClicked(click, doubled);
            for (int id = 0; id < 7; id++) {
                int[] r = rect(id);
                if (click.x() >= r[0] - 3 && click.x() <= r[0] + r[2] + 3 &&
                        click.y() >= r[1] - 3 && click.y() <= r[1] + r[3] + 3) {
                    selected = id;
                    dragging = true;
                    return true;
                }
            }
            return true;
        }

        @Override
        public boolean mouseDragged(Click click, double offsetX, double offsetY) {
            if (!dragging || selected < 0 || click.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                return super.mouseDragged(click, offsetX, offsetY);
            }
            int dx = (int) Math.round(offsetX / S.hudScale);
            int dy = (int) Math.round(offsetY / S.hudScale);
            switch (selected) {
                case 0 -> { S.targetHudOffsetX += dx; S.targetHudOffsetY += dy; }
                case 1 -> { S.radarOffsetX += dx; S.radarOffsetY += dy; }
                case 2 -> { S.labelsOffsetX += dx; S.labelsOffsetY += dy; }
                case 3 -> { S.coordsOffsetX += dx; S.coordsOffsetY += dy; }
                case 4 -> { S.statusOffsetX += dx; S.statusOffsetY += dy; }
                case 5 -> { S.arrayListOffsetX += dx; S.arrayListOffsetY += dy; }
                case 6 -> { S.clockOffsetX += dx; S.clockOffsetY += dy; }
            }
            keepSelectedOnScreen();
            return true;
        }

        private void keepSelectedOnScreen() {
            if (selected < 0) return;
            int[] r = rect(selected);
            int fixX = r[0] < 2 ? 2 - r[0] : (r[0] + r[2] > width - 2 ? width - 2 - (r[0] + r[2]) : 0);
            int fixY = r[1] < 2 ? 2 - r[1] : (r[1] + r[3] > height - 2 ? height - 2 - (r[1] + r[3]) : 0);
            int dx = (int) Math.round(fixX / Math.max(0.1, S.hudScale));
            int dy = (int) Math.round(fixY / Math.max(0.1, S.hudScale));
            switch (selected) {
                case 0 -> { S.targetHudOffsetX += dx; S.targetHudOffsetY += dy; }
                case 1 -> { S.radarOffsetX += dx; S.radarOffsetY += dy; }
                case 2 -> { S.labelsOffsetX += dx; S.labelsOffsetY += dy; }
                case 3 -> { S.coordsOffsetX += dx; S.coordsOffsetY += dy; }
                case 4 -> { S.statusOffsetX += dx; S.statusOffsetY += dy; }
                case 5 -> { S.arrayListOffsetX += dx; S.arrayListOffsetY += dy; }
                case 6 -> { S.clockOffsetX += dx; S.clockOffsetY += dy; }
            }
        }

        @Override
        public boolean mouseReleased(Click click) {
            if (dragging) saveConfig();
            dragging = false;
            return super.mouseReleased(click);
        }

        @Override
        public boolean keyPressed(net.minecraft.client.input.KeyInput input) {
            if (input.key() == GLFW.GLFW_KEY_R) {
                S.targetHudOffsetX = 0; S.targetHudOffsetY = 0;
                S.radarOffsetX = 0; S.radarOffsetY = 0;
                S.labelsOffsetX = 0; S.labelsOffsetY = 0;
                S.coordsOffsetX = 0; S.coordsOffsetY = 0;
                S.statusOffsetX = 0; S.statusOffsetY = 0;
                S.arrayListOffsetX = 0; S.arrayListOffsetY = 0;
                S.clockOffsetX = 0; S.clockOffsetY = 0;
                S.hudOffsetX = 0; S.hudOffsetY = 0;
                saveConfig();
                showNotification("Позиции HUD сброшены");
                return true;
            }
            if (input.isEscape()) {
                MinecraftClient.getInstance().setScreen(parent);
                return true;
            }
            return super.keyPressed(input);
        }

        @Override
        public void close() {
            saveConfig();
            MinecraftClient.getInstance().setScreen(parent);
        }

        @Override
        public void removed() {
            saveConfig();
        }
    }

    // ---------------------------------------------------------------------
    // Configuration, profiles and notifications
    // ---------------------------------------------------------------------

    private static void showNotification(String message) {
        if (!S.notifications) return;
        TOASTS.addFirst(new Toast(message, System.currentTimeMillis()));
        while (TOASTS.size() > 5) TOASTS.removeLast();
    }

    private static void playToggleSound() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (S.sounds && client.getSoundManager() != null) {
            client.getSoundManager().play(PositionedSoundInstance.ui(SoundEvents.UI_BUTTON_CLICK, 0.8f));
        }
    }

    private static void exportConfigToClipboard() {
        MinecraftClient client = MinecraftClient.getInstance();
        try {
            client.keyboard.setClipboard(GSON.toJson(toJson()));
            showNotification("JSON-конфигурация скопирована в буфер обмена");
        } catch (RuntimeException e) {
            showNotification("Не удалось экспортировать настройки");
        }
    }

    private static void importConfigFromClipboard() {
        MinecraftClient client = MinecraftClient.getInstance();
        try {
            JsonObject imported = JsonParser.parseString(client.keyboard.getClipboard()).getAsJsonObject();
            applyJson(imported);
            saveConfig();
            restoreGamma(client);
            showNotification("Настройки импортированы из JSON");
        } catch (Exception e) {
            showNotification("В буфере обмена нет корректного JSON KillAura");
        }
    }

    private static void saveConfig() {
        JsonObject json = toJson();
        writeJson(configFile, json);
    }

    private static JsonObject toJson() {
        JsonObject j = new JsonObject();
        j.addProperty("killAura", S.killAura);
        j.addProperty("attackRadius", S.attackRadius);
        j.addProperty("attackDelayMs", S.attackDelayMs);
        j.addProperty("esp", S.esp);
        j.addProperty("espDistance", S.espDistance);
        j.addProperty("tracers", S.tracers);
        j.addProperty("radar", S.radar);
        j.addProperty("fullbright", S.fullbright);
        j.addProperty("targetHud", S.targetHud);
        j.addProperty("arrayList", S.arrayList);
        j.addProperty("coordinates", S.coordinates);
        j.addProperty("statusHud", S.statusHud);
        j.addProperty("clock", S.clock);
        j.addProperty("notifications", S.notifications);
        j.addProperty("sounds", S.sounds);
        j.addProperty("hudScale", S.hudScale);
        j.addProperty("guiScale", S.guiScale);
        j.addProperty("hudOffsetX", S.hudOffsetX);
        j.addProperty("hudOffsetY", S.hudOffsetY);
        j.addProperty("theme", S.theme);
        j.addProperty("style", S.style);
        j.addProperty("profileIndex", S.profileIndex);
        for (int i = 0; i < PROFILE_NAMES.length; i++) j.addProperty("profileName" + i, PROFILE_NAMES[i]);
        j.addProperty("activationMode", S.activationMode);
        j.addProperty("weaponMode", S.weaponMode);
        j.addProperty("requireWeapon", S.requireWeapon);
        j.addProperty("requireVisible", S.requireVisible);
        j.addProperty("pauseAtLowHealth", S.pauseAtLowHealth);
        j.addProperty("lowHealthThreshold", S.lowHealthThreshold);
        j.addProperty("limitTargetFov", S.limitTargetFov);
        j.addProperty("targetFov", S.targetFov);
        j.addProperty("targetPriority", S.targetPriority);
        j.addProperty("targetPlayers", S.targetPlayers);
        j.addProperty("targetInvisiblePlayers", S.targetInvisiblePlayers);
        j.addProperty("rotationMode", S.rotationMode);
        j.addProperty("rotateYaw", S.rotateYaw);
        j.addProperty("rotatePitch", S.rotatePitch);
        j.addProperty("rotationSpeed", S.rotationSpeed);
        j.addProperty("rotationAimPoint", S.rotationAimPoint);
        j.addProperty("targetZombies", S.targetZombies);
        j.addProperty("targetSkeletons", S.targetSkeletons);
        j.addProperty("targetCreepers", S.targetCreepers);
        j.addProperty("targetSpiders", S.targetSpiders);
        j.addProperty("targetEndermen", S.targetEndermen);
        j.addProperty("targetIllagers", S.targetIllagers);
        j.addProperty("targetOther", S.targetOther);
        j.addProperty("espLabels", S.espLabels);
        j.addProperty("overheadMobInfo", S.overheadMobInfo);
        j.addProperty("overheadShowName", S.overheadShowName);
        j.addProperty("overheadShowHealth", S.overheadShowHealth);
        j.addProperty("overheadShowDistance", S.overheadShowDistance);
        j.addProperty("overheadShowPlayers", S.overheadShowPlayers);
        j.addProperty("overheadShowArmor", S.overheadShowArmor);
        j.addProperty("overheadShowInvisiblePlayers", S.overheadShowInvisiblePlayers);
        j.addProperty("overheadDistance", S.overheadDistance);
        j.addProperty("overheadMobLimit", S.overheadMobLimit);
        j.addProperty("espColorMode", S.espColorMode);
        j.addProperty("radarRange", S.radarRange);
        j.addProperty("radarSize", S.radarSize);
        j.addProperty("espLabelLimit", S.espLabelLimit);
        j.addProperty("targetHudOffsetX", S.targetHudOffsetX);
        j.addProperty("targetHudOffsetY", S.targetHudOffsetY);
        j.addProperty("radarOffsetX", S.radarOffsetX);
        j.addProperty("radarOffsetY", S.radarOffsetY);
        j.addProperty("labelsOffsetX", S.labelsOffsetX);
        j.addProperty("labelsOffsetY", S.labelsOffsetY);
        j.addProperty("coordsOffsetX", S.coordsOffsetX);
        j.addProperty("coordsOffsetY", S.coordsOffsetY);
        j.addProperty("statusOffsetX", S.statusOffsetX);
        j.addProperty("statusOffsetY", S.statusOffsetY);
        j.addProperty("arrayListOffsetX", S.arrayListOffsetX);
        j.addProperty("arrayListOffsetY", S.arrayListOffsetY);
        j.addProperty("clockOffsetX", S.clockOffsetX);
        j.addProperty("clockOffsetY", S.clockOffsetY);
        j.addProperty("version", 6);
        return j;
    }

    private static void applyJson(JsonObject j) {
        S.killAura = bool(j, "killAura", S.killAura);
        S.attackRadius = clamp(number(j, "attackRadius", S.attackRadius), 1.0, 6.0);
        S.attackDelayMs = (int) clamp(number(j, "attackDelayMs", S.attackDelayMs), 100, 2000);
        S.esp = bool(j, "esp", S.esp);
        S.espDistance = clamp(number(j, "espDistance", S.espDistance), 8, 64);
        S.tracers = bool(j, "tracers", S.tracers);
        S.radar = bool(j, "radar", S.radar);
        S.fullbright = bool(j, "fullbright", S.fullbright);
        S.targetHud = bool(j, "targetHud", S.targetHud);
        S.arrayList = bool(j, "arrayList", S.arrayList);
        S.coordinates = bool(j, "coordinates", S.coordinates);
        S.statusHud = bool(j, "statusHud", S.statusHud);
        S.clock = bool(j, "clock", S.clock);
        S.notifications = bool(j, "notifications", S.notifications);
        S.sounds = bool(j, "sounds", S.sounds);
        S.hudScale = (float) clamp(number(j, "hudScale", S.hudScale), 0.7, 1.5);
        S.guiScale = (float) clamp(number(j, "guiScale", S.guiScale), 0.80, 1.20);
        S.hudOffsetX = (int) clamp(number(j, "hudOffsetX", S.hudOffsetX), -500, 500);
        S.hudOffsetY = (int) clamp(number(j, "hudOffsetY", S.hudOffsetY), -300, 300);
        S.theme = (int) clamp(number(j, "theme", S.theme), 0, 3);
        S.style = (int) clamp(number(j, "style", S.style), 0, 2);
        S.profileIndex = (int) clamp(number(j, "profileIndex", S.profileIndex), 0, PROFILE_NAMES.length - 1);
        for (int i = 0; i < PROFILE_NAMES.length; i++) PROFILE_NAMES[i] = string(j, "profileName" + i, PROFILE_NAMES[i]);
        S.activationMode = (int) clamp(number(j, "activationMode", S.activationMode), 0, 6);
        S.weaponMode = (int) clamp(number(j, "weaponMode", S.weaponMode), 0, 2);
        S.requireWeapon = bool(j, "requireWeapon", S.requireWeapon);
        S.requireVisible = bool(j, "requireVisible", S.requireVisible);
        S.pauseAtLowHealth = bool(j, "pauseAtLowHealth", S.pauseAtLowHealth);
        S.lowHealthThreshold = clamp(number(j, "lowHealthThreshold", S.lowHealthThreshold), 1, 20);
        S.limitTargetFov = bool(j, "limitTargetFov", S.limitTargetFov);
        S.targetFov = clamp(number(j, "targetFov", S.targetFov), 30, 180);
        S.targetPriority = (int) clamp(number(j, "targetPriority", S.targetPriority), 0, 2);
        S.targetPlayers = bool(j, "targetPlayers", S.targetPlayers);
        S.targetInvisiblePlayers = bool(j, "targetInvisiblePlayers", S.targetInvisiblePlayers);
        S.rotationMode = (int) clamp(number(j, "rotationMode", S.rotationMode), 0, 2);
        S.rotateYaw = bool(j, "rotateYaw", S.rotateYaw);
        S.rotatePitch = bool(j, "rotatePitch", S.rotatePitch);
        S.rotationSpeed = clamp(number(j, "rotationSpeed", S.rotationSpeed), 2.0, 45.0);
        S.rotationAimPoint = (int) clamp(number(j, "rotationAimPoint", S.rotationAimPoint), 0, 2);
        S.targetZombies = bool(j, "targetZombies", S.targetZombies);
        S.targetSkeletons = bool(j, "targetSkeletons", S.targetSkeletons);
        S.targetCreepers = bool(j, "targetCreepers", S.targetCreepers);
        S.targetSpiders = bool(j, "targetSpiders", S.targetSpiders);
        S.targetEndermen = bool(j, "targetEndermen", S.targetEndermen);
        S.targetIllagers = bool(j, "targetIllagers", S.targetIllagers);
        S.targetOther = bool(j, "targetOther", S.targetOther);
        S.espLabels = bool(j, "espLabels", S.espLabels);
        S.overheadMobInfo = bool(j, "overheadMobInfo", S.overheadMobInfo);
        S.overheadShowName = bool(j, "overheadShowName", S.overheadShowName);
        S.overheadShowHealth = bool(j, "overheadShowHealth", S.overheadShowHealth);
        S.overheadShowDistance = bool(j, "overheadShowDistance", S.overheadShowDistance);
        S.overheadShowPlayers = bool(j, "overheadShowPlayers", S.overheadShowPlayers);
        S.overheadShowArmor = bool(j, "overheadShowArmor", S.overheadShowArmor);
        S.overheadShowInvisiblePlayers = bool(j, "overheadShowInvisiblePlayers", S.overheadShowInvisiblePlayers);
        S.overheadDistance = clamp(number(j, "overheadDistance", S.overheadDistance), 8, 64);
        S.overheadMobLimit = (int) clamp(number(j, "overheadMobLimit", S.overheadMobLimit), 1, 24);
        S.espColorMode = (int) clamp(number(j, "espColorMode", S.espColorMode), 0, 2);
        S.radarRange = (int) clamp(number(j, "radarRange", S.radarRange), 8, 64);
        S.radarSize = (int) clamp(number(j, "radarSize", S.radarSize), 72, 160);
        S.espLabelLimit = (int) clamp(number(j, "espLabelLimit", S.espLabelLimit), 1, 8);
        S.targetHudOffsetX = (int) clamp(number(j, "targetHudOffsetX", S.targetHudOffsetX), -800, 800);
        S.targetHudOffsetY = (int) clamp(number(j, "targetHudOffsetY", S.targetHudOffsetY), -500, 500);
        S.radarOffsetX = (int) clamp(number(j, "radarOffsetX", S.radarOffsetX), -800, 800);
        S.radarOffsetY = (int) clamp(number(j, "radarOffsetY", S.radarOffsetY), -500, 500);
        S.labelsOffsetX = (int) clamp(number(j, "labelsOffsetX", S.labelsOffsetX), -800, 800);
        S.labelsOffsetY = (int) clamp(number(j, "labelsOffsetY", S.labelsOffsetY), -500, 500);
        S.coordsOffsetX = (int) clamp(number(j, "coordsOffsetX", S.coordsOffsetX), -800, 800);
        S.coordsOffsetY = (int) clamp(number(j, "coordsOffsetY", S.coordsOffsetY), -500, 500);
        S.statusOffsetX = (int) clamp(number(j, "statusOffsetX", S.statusOffsetX), -800, 800);
        S.statusOffsetY = (int) clamp(number(j, "statusOffsetY", S.statusOffsetY), -500, 500);
        S.arrayListOffsetX = (int) clamp(number(j, "arrayListOffsetX", S.arrayListOffsetX), -800, 800);
        S.arrayListOffsetY = (int) clamp(number(j, "arrayListOffsetY", S.arrayListOffsetY), -500, 500);
        S.clockOffsetX = (int) clamp(number(j, "clockOffsetX", S.clockOffsetX), -800, 800);
        S.clockOffsetY = (int) clamp(number(j, "clockOffsetY", S.clockOffsetY), -500, 500);
    }

    private static void loadConfig() {
        try {
            if (configFile != null && Files.exists(configFile)) {
                JsonObject json = JsonParser.parseString(Files.readString(configFile)).getAsJsonObject();
                applyJson(json);
            }
        } catch (Exception e) {
            System.err.println("[KillAura] Не удалось загрузить конфигурацию: " + e.getMessage());
        }
    }

    private static void saveProfile() {
        try {
            Files.createDirectories(profilesDir);
            writeJson(profilesDir.resolve(PROFILE_FILES[S.profileIndex] + ".json"), toJson());
            saveConfig();
            showNotification("Профиль сохранён: " + PROFILE_NAMES[S.profileIndex]);
        } catch (Exception e) {
            showNotification("Ошибка сохранения профиля");
        }
    }

    private static void loadProfile() {
        int selectedProfile = S.profileIndex;
        String[] currentNames = PROFILE_NAMES.clone();
        Path file = profilesDir.resolve(PROFILE_FILES[selectedProfile] + ".json");
        try {
            if (!Files.exists(file)) {
                showNotification("Профиль пустой — сначала сохрани в него настройки");
                return;
            }
            applyJson(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
            // Profile files store feature settings, not the current slot selection or slot labels.
            S.profileIndex = selectedProfile;
            System.arraycopy(currentNames, 0, PROFILE_NAMES, 0, PROFILE_NAMES.length);
            saveConfig();
            showNotification("Профиль загружен: " + PROFILE_NAMES[selectedProfile]);
        } catch (Exception e) {
            showNotification("Ошибка загрузки профиля");
        }
    }

    private static void writeJson(Path file, JsonObject json) {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(json));
        } catch (IOException e) {
            System.err.println("[KillAura] Не удалось сохранить настройки: " + e.getMessage());
        }
    }

    private static boolean bool(JsonObject j, String key, boolean fallback) {
        try { return j.has(key) ? j.get(key).getAsBoolean() : fallback; }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static String string(JsonObject j, String key, String fallback) {
        try { return j.has(key) ? j.get(key).getAsString() : fallback; }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static double number(JsonObject j, String key, double fallback) {
        try { return j.has(key) ? j.get(key).getAsDouble() : fallback; }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static int panelColor() {
        return switch (S.style) {
            case 1 -> 0xF0101422;
            case 2 -> 0xF0191919;
            default -> 0xF0141721;
        };
    }

    private static int cardColor() {
        return switch (S.style) {
            case 1 -> 0xFF171E30;
            case 2 -> 0xFF292929;
            default -> 0xFF1C202B;
        };
    }

    private static int accentColor() {
        return switch (S.theme) {
            case 1 -> 0xFFFF596B;
            case 2 -> 0xFF45B8FF;
            case 3 -> 0xFF56D69A;
            default -> 0xFF9A72FF;
        };
    }

    private static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
    }

    private static String boundKeyName(KeyBinding binding, String fallback) {
        try {
            return binding == null ? fallback : binding.getBoundKeyLocalizedText().getString();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static String activationModeName() {
        return switch (S.activationMode) {
            case 1 -> "Пока удерживается " + boundKeyName(activationHoldKey, "G");
            case 2 -> "Пока зажат ЛКМ";
            case 3 -> "Пока зажата ПКМ";
            case 4 -> "Пока зажата ЛКМ или ПКМ";
            case 5 -> "Одно срабатывание по нажатию ЛКМ";
            case 6 -> "Одно срабатывание по нажатию ПКМ";
            default -> "Всегда при включённом модуле";
        };
    }

    private static String rotationModeName() {
        return switch (S.rotationMode) {
            case 1 -> "Плавная (видимая)";
            case 2 -> "Мгновенная (видимая)";
            default -> "Выключена";
        };
    }

    private static String rotationAimPointName() {
        return switch (S.rotationAimPoint) {
            case 1 -> "Грудь";
            case 2 -> "Голова";
            default -> "Центр тела";
        };
    }

    private static String weaponModeName() {
        return switch (S.weaponMode) {
            case 1 -> "Только меч";
            case 2 -> "Только топор";
            default -> "Меч или топор";
        };
    }

    private static String targetPriorityName() {
        return switch (S.targetPriority) {
            case 1 -> "С наименьшим здоровьем";
            case 2 -> "Ближе к прицелу";
            default -> "Ближайшая";
        };
    }

    private static String espColorModeName() {
        return switch (S.espColorMode) {
            case 1 -> "По здоровью";
            case 2 -> "По расстоянию";
            default -> "По типу моба";
        };
    }

    private static String themeName() {
        return switch (S.theme) {
            case 1 -> "Красная";
            case 2 -> "Синяя";
            case 3 -> "Зелёная";
            default -> "Фиолетовая";
        };
    }

    private static String styleName() {
        return switch (S.style) {
            case 1 -> "Футуристичный";
            case 2 -> "Классический";
            default -> "Современный";
        };
    }

    private static final class Settings {
        boolean killAura = false;
        double attackRadius = 3.5;
        int attackDelayMs = 600;
        int activationMode = 0; // 0 always, 1 hold G, 2 hold LMB, 3 hold RMB, 4 hold either, 5 click LMB, 6 click RMB
        int weaponMode = 0; // 0 sword or axe, 1 sword, 2 axe
        boolean requireWeapon = false;
        boolean requireVisible = false;
        boolean pauseAtLowHealth = false;
        double lowHealthThreshold = 4.0;
        boolean limitTargetFov = false;
        double targetFov = 110.0;
        int targetPriority = 0; // 0 nearest, 1 lowest health, 2 closest to crosshair
        boolean targetPlayers = true;
        boolean targetInvisiblePlayers = false;
        int rotationMode = 0; // 0 off, 1 smooth visible camera, 2 instant visible camera
        boolean rotateYaw = true;
        boolean rotatePitch = true;
        double rotationSpeed = 12.0;
        int rotationAimPoint = 0; // 0 body, 1 chest, 2 head area
        boolean targetZombies = true;
        boolean targetSkeletons = true;
        boolean targetCreepers = true;
        boolean targetSpiders = true;
        boolean targetEndermen = true;
        boolean targetIllagers = true;
        boolean targetOther = true;
        boolean esp = false;
        boolean espLabels = false;
        boolean overheadMobInfo = false;
        boolean overheadShowName = true;
        boolean overheadShowHealth = true;
        boolean overheadShowDistance = true;
        boolean overheadShowPlayers = true;
        boolean overheadShowArmor = true;
        boolean overheadShowInvisiblePlayers = false;
        double overheadDistance = 32.0;
        int overheadMobLimit = 12;
        int espColorMode = 0;
        int radarRange = 24;
        int radarSize = 94;
        int espLabelLimit = 5;
        double espDistance = 32.0;
        boolean tracers = false;
        boolean radar = false;
        boolean fullbright = false;
        boolean targetHud = true;
        boolean arrayList = true;
        boolean coordinates = true;
        boolean statusHud = true;
        boolean clock = false;
        boolean notifications = true;
        boolean sounds = true;
        float hudScale = 1.0f;
        float guiScale = 1.0f;
        int hudOffsetX = 0;
        int hudOffsetY = 0;
        int targetHudOffsetX = 0, targetHudOffsetY = 0;
        int radarOffsetX = 0, radarOffsetY = 0;
        int labelsOffsetX = 0, labelsOffsetY = 0;
        int coordsOffsetX = 0, coordsOffsetY = 0;
        int statusOffsetX = 0, statusOffsetY = 0;
        int arrayListOffsetX = 0, arrayListOffsetY = 0;
        int clockOffsetX = 0, clockOffsetY = 0;
        int theme = 0;
        int style = 1;
        int profileIndex = 0;

        void reset() {
            killAura = false; attackRadius = 3.5; attackDelayMs = 600;
            activationMode = 0; weaponMode = 0; requireWeapon = false; requireVisible = false;
            pauseAtLowHealth = false; lowHealthThreshold = 4.0; limitTargetFov = false;
            targetFov = 110.0; targetPriority = 0; targetPlayers = true; targetInvisiblePlayers = false;
            rotationMode = 0; rotateYaw = true; rotatePitch = true; rotationSpeed = 12.0; rotationAimPoint = 0;
            targetZombies = true; targetSkeletons = true; targetCreepers = true; targetSpiders = true;
            targetEndermen = true; targetIllagers = true; targetOther = true;
            esp = false; espLabels = false; overheadMobInfo = false; overheadShowName = true;
            overheadShowHealth = true; overheadShowDistance = true; overheadShowPlayers = true;
            overheadShowArmor = true; overheadShowInvisiblePlayers = false; overheadDistance = 32; overheadMobLimit = 12;
            espColorMode = 0; espDistance = 32;
            radarRange = 24; radarSize = 94; espLabelLimit = 5;
            tracers = false; radar = false; fullbright = false;
            targetHud = true; arrayList = true; coordinates = true; statusHud = true;
            clock = false; notifications = true; sounds = true; hudScale = 1.0f;
            hudOffsetX = 0; hudOffsetY = 0;
            targetHudOffsetX = 0; targetHudOffsetY = 0; radarOffsetX = 0; radarOffsetY = 0;
            labelsOffsetX = 0; labelsOffsetY = 0; coordsOffsetX = 0; coordsOffsetY = 0;
            statusOffsetX = 0; statusOffsetY = 0; arrayListOffsetX = 0; arrayListOffsetY = 0;
            clockOffsetX = 0; clockOffsetY = 0;
            theme = 0; style = 1; profileIndex = 0; guiScale = 1.0f;
        }
    }

    private record Toast(String message, long createdAt) { }
}
