package com.vexium.client.client;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.util.InputUtil;
import java.util.function.IntConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.Set;
import java.util.HashSet;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.io.UncheckedIOException;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.CloudRenderMode;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.BlockItem;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.entity.projectile.FishingBobberEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.particle.ParticlesMode;
import net.minecraft.registry.Registries;
import net.minecraft.screen.PlayerScreenHandler;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.recipe.book.RecipeBookType;
import net.minecraft.util.Identifier;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.block.Blocks;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.Direction;
import net.minecraft.world.Heightmap;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * VEXIUM client-side mod for Minecraft 1.21.11, Yarn 1.21.11+build.6,
 * Fabric Loader 0.20.1, Fabric API 0.141.7+1.21.11 and Java 21.
 *
 * VEXIUM 3.0.1. All modules use the same controls in local and multiplayer worlds.
 * Inventory operations use normal ScreenHandler slot actions; time and weather changes
 * are local visual overrides and do not send world commands.
 */
public final class VexiumClient implements ClientModInitializer {
    static final Logger LOGGER = LoggerFactory.getLogger("Vexium");
    private static final Path ROOT = FabricLoader.getInstance().getConfigDir().resolve("vexium");
    private static final Path CONFIG_FILE = ROOT.resolve("settings.properties");
    private static final Path PROFILES_DIR = ROOT.resolve("profiles");

    private static final int MENU_KEY = GLFW.GLFW_KEY_RIGHT_SHIFT;


    private static boolean menuKeyWasDown;
    private static List<String> profileCache = List.of();

    // Hold the configured key (C by default) for smooth zoom. Original FOV is restored when released/disabled.
    private static boolean zoomOverridden;
    private static int oldZoomFov = 70;
    private static float zoomCurrentFov = 70.0f;

    // FullBright uses an extended client-only gamma value. Vanilla's slider is
    // limited to 0.0..1.0, so setValue(1.0) is only normal maximum brightness.
    // We write SimpleOption's backing value directly and restore it afterwards.
    private static boolean gammaOverridden;
    private static double oldGamma = 1.0;
    private static Field gammaValueField;
    private static Class<?> gammaOptionClass;
    private static boolean gammaReflectionErrorLogged;

    // Client-only time/weather override restoration state.
    private static ClientWorld activeWorld;
    private static boolean timeOverridden;
    private static long oldTimeOfDay;
    private static boolean oldShouldTickTimeOfDay = true;
    private static long timeAnchorWorldTime;
    private static long timeAnchorOfDay;
    private static String appliedTimePreset;
    private static int appliedCustomTimeTicks = -1;
    private static boolean appliedTimeFreeze;
    private static boolean timeSettingsApplied;
    private static long timeTransitionStartOfDay;
    private static long timeTransitionTargetOfDay;
    private static long timeTransitionStartWorldTime;
    private static boolean timeTransitionActive;
    private static Field shouldTickTimeField;
    private static boolean shouldTickTimeWarningLogged;
    private static boolean weatherOverridden;
    private static float oldRainGradient;
    private static float oldThunderGradient;
    private static ClientWorld snowWorld;
    private static float snowFade, snowBudget, snowQuality = 1.0f;
    private static int snowTick;
    private static ClientPlayerEntity automationPlayer;
    private static int eatSlot = -1, eatPreviousSlot = -1, eatTicks, eatCooldown;
    private static ClientWorld automationWorld;
    private static boolean suppliedUse;
    private static ItemStack eatingFood = ItemStack.EMPTY;
    private static FishingBobberEntity reeledHook;
    private static int recastSlot = -1;
    private static int fishDelay, fishWait;
    private static boolean fishRecast;
    private static Field biteField;
    private static boolean biteUnavailable;

    @Override
    public void onInitializeClient() {
        loadSettings();
        loadWaypoints();
        lastDeath=props(DEATH_FILE).getProperty("last","");
        HudElementRegistry.addLast(Identifier.of("vexium","widgets"), (c,t)->drawHud(c,MinecraftClient.getInstance(),false));
        HudElementRegistry.replaceElement(VanillaHudElements.CROSSHAIR, vanilla -> (c,t)-> {
            var mc=MinecraftClient.getInstance();
            if (S.customCrosshair && !mc.options.hudHidden) renderCustomCrosshair(c,mc);
            else vanilla.render(c,t);
        });
        refreshProfileCache();

        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            releaseVisuals(client.world);
            startSprintInput(client);
            startEatingInput(client);
        });
        WorldRenderEvents.AFTER_ENTITIES.register(SnowCover::draw);
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof InventoryScreen inventory) SortSession.attach(client, inventory);
        });
        ClientTickEvents.END_CLIENT_TICK.register(VexiumClient::onClientTick);
        net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            restoreClientState(client);
            restoreOptions(client);
            previousPlayer = null;
            sessionTicks = sampleCursor = 0;
            Arrays.fill(samples, 0);
            notices.clear();
        });
        // Restore the user's real gamma before Minecraft writes its options on exit.
        ClientLifecycleEvents.CLIENT_STOPPING.register(VexiumClient::restoreClientState);
        ClientLifecycleEvents.CLIENT_STOPPING.register(VexiumClient::restoreOptions);

        // Player chat messages: replace the incoming display with a locally
        // timestamped Text. This does not send anything back to the server.
        ClientReceiveMessageEvents.ALLOW_CHAT.register((message, signedMessage, sender, params, receivedAt) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (!S.chatTimestamps) return true;
            MutableText decoratedMessage = decorateChatOnce(message, params);
            MutableText displayedMessage = S.chatTimestamps
                    ? timestampPrefix(receivedAt).append(decoratedMessage)
                    : decoratedMessage;
            client.execute(() -> {
                if (client.inGameHud != null) {
                    client.inGameHud.getChatHud().addMessage(displayedMessage);
                }
            });
            return false;
        });

        // Keep ordinary game-chat text white; optional timestamps stay local.
        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> {
            if (overlay || !S.chatTimestamps || !S.timestampSystemMessages) return message;
            MutableText whiteMessage = message.copy().formatted(Formatting.WHITE);
            if (!S.chatTimestamps || !S.timestampSystemMessages) return whiteMessage;
            return timestampPrefix(Instant.now()).append(whiteMessage);
        });

        LOGGER.info("VEXIUM initialized. Нажми Правый Shift, чтобы открыть меню.");
    }

    private static MutableText decorateChatOnce(
            Text message, net.minecraft.network.message.MessageType.Parameters params) {
        String raw = message.getString().stripLeading();
        String senderName = params.name().getString().trim().replaceAll("^<|>$", "");
        String senderTag = "<" + senderName + ">";

        // Some servers already include "<name>" in the message body. Do not
        // apply vanilla chat decoration a second time; collapse repeated tags too.
        if (!senderName.isBlank() && raw.startsWith(senderTag)) {
            String remainder = raw;
            int prefixCount = 0;
            while (remainder.startsWith(senderTag)) {
                prefixCount++;
                remainder = remainder.substring(senderTag.length()).stripLeading();
            }
            if (prefixCount > 1) {
                String normalized = senderTag + (remainder.isEmpty() ? "" : " " + remainder);
                return Text.literal(normalized).formatted(Formatting.WHITE);
            }
            return message.copy().formatted(Formatting.WHITE);
        }

        if (!senderName.isBlank() && (raw.startsWith(senderName + ":")
                || raw.startsWith(senderName + " "))) {
            return message.copy().formatted(Formatting.WHITE);
        }

        return params.applyChatDecoration(message).copy().formatted(Formatting.WHITE);
    }

    private static MutableText timestampPrefix(Instant instant) {
        String pattern;
        if (S.timestamp24Hour) {
            pattern = S.timestampSeconds ? "HH:mm:ss" : "HH:mm";
        } else {
            pattern = S.timestampSeconds ? "hh:mm:ss a" : "hh:mm a";
        }
        String time = DateTimeFormatter.ofPattern(pattern, Locale.ROOT)
                .withZone(ZoneId.systemDefault()).format(instant);
        return Text.literal("[" + time + "] ").formatted(timestampFormatting());
    }

    private static Formatting timestampFormatting() {
        return switch (S.timestampColor) {
            case "GRAY" -> Formatting.GRAY;
            case "YELLOW" -> Formatting.YELLOW;
            case "AQUA" -> Formatting.AQUA;
            default -> Formatting.WHITE;
        };
    }

    private static void onClientTick(MinecraftClient client) {
        if (client == null) return;

        finishSprintInput(client);
        releaseEatingInput(client);
        boolean menuDown = isKeyDown(client, MENU_KEY);
        if (menuDown && !menuKeyWasDown && client.isWindowFocused() && client.getOverlay() == null
                && !(client.currentScreen instanceof VexiumScreen menu && menu.waiting >= 0)) {
            if (client.currentScreen instanceof VexiumScreen) {
                client.setScreen(null);
            } else if (client.currentScreen == null) {
                client.setScreen(new VexiumScreen());
            }
        }
        menuKeyWasDown = menuDown;

        updateZoom(client);
        updateAutoTool(client);
        if (sorting != null) sorting.tick();
        updateFullBright(client);
        updateLocalTimeAndWeather(client);
        updateSnowParticles(client);
        SnowCover.tick(client);
        updateAutomation(client);
        tickTools(client);
    }

    private static boolean isKeyDown(MinecraftClient client, int key) {
        return client.getWindow() != null
                && GLFW.glfwGetKey(client.getWindow().getHandle(), key) == GLFW.GLFW_PRESS;
    }

    // ---------------------------------------------------------------------
    // ZOOM AND INVENTORY MODULES
    // ---------------------------------------------------------------------

    private static void updateZoom(MinecraftClient client) {
        if (client.options == null) return;
        if (client.currentScreen != null || client.world == null || !client.isWindowFocused()) { restoreZoom(client); return; }
        boolean zoomDown = S.zoom && client.player!=null && client.isWindowFocused() && client.currentScreen == null
                && bound(client, ZOOM);
        if (zoomDown && !zoomOverridden) {
            oldZoomFov = client.options.getFov().getValue();
            zoomCurrentFov = oldZoomFov;
            zoomOverridden = true;
        }
        if (!zoomOverridden) return;

        float target = zoomDown ? clamp(S.zoomFov, 30, 90) : oldZoomFov;
        zoomCurrentFov += (target - zoomCurrentFov) * 0.32f;
        client.options.getFov().setValue(clamp(Math.round(zoomCurrentFov), 30, 110));
        if (!zoomDown && Math.abs(zoomCurrentFov - oldZoomFov) < 0.55f) {
            client.options.getFov().setValue(oldZoomFov);
            zoomOverridden = false;
        }
    }

    private static void restoreZoom(MinecraftClient client) {
        if (!zoomOverridden) return;
        if (client != null && client.options != null) {
            client.options.getFov().setValue(oldZoomFov);
        }
        zoomOverridden = false;
    }

    private static void updateAutoTool(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (!client.isWindowFocused() || client.isPaused() || client.getOverlay()!=null
                || eatSlot >= 0 || !S.autoTool || player == null || client.world == null || client.currentScreen != null
                || client.interactionManager == null || !player.isAlive() || player.isSpectator()
                || player.isUsingItem() || !client.options.attackKey.isPressed()) return;
        if (!(client.crosshairTarget instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return;

        var state = client.world.getBlockState(hit.getBlockPos());
        if (state.isAir()) return;

        var inventory = player.getInventory();
        int currentSlot = inventory.getSelectedSlot();
        ItemStack current = inventory.getStack(currentSlot);
        float bestScore = fragile(current) ? 0f : Math.max(1f, toolScore(current, state));
        int bestSlot = currentSlot;
        for (int slot = 0; slot < 9; slot++) {
            ItemStack candidate = inventory.getStack(slot);
            if (candidate.isEmpty() || fragile(candidate)) continue;
            float score = toolScore(candidate, state);
            if (score > 1f && score > bestScore + 0.001f) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        if (bestSlot != currentSlot) inventory.setSelectedSlot(bestSlot);
    }

    private static float toolScore(ItemStack stack, net.minecraft.block.BlockState state) {
        if (stack.isEmpty()) return 0.0f;
        float speed = stack.getMiningSpeedMultiplier(state);
        return stack.isSuitableFor(state) ? speed + 0.25f : speed;
    }

    // Supply the normal sprint input for one game tick. Never toggle a user's held key.
    private static boolean suppliedSprint;
    private static ClientPlayerEntity sprintOwner;

    private static void startSprintInput(MinecraftClient client) {
        ClientPlayerEntity p = client.player;
        if (sprintOwner != p || p == null || !p.isSprinting()) sprintOwner = null;
        if (p == null) return;
        var keys = client.options;
        if (keys.sprintKey.isPressed()) {
            sprintOwner = null;
            return;
        }
        boolean run = S.autoSprint && client.world != null && client.getOverlay() == null && client.currentScreen == null && client.isWindowFocused()
                && !client.isPaused() && p.isAlive() && !p.isSpectator() && !p.hasVehicle()
                && !p.getAbilities().flying && !p.isGliding() && !p.isSneaking()
                && keys.forwardKey.isPressed() && !keys.backKey.isPressed() && !keys.sneakKey.isPressed()
                && (S.autoSprintAllowWater || !p.isTouchingWater())
                && (!S.autoSprintPauseWhileUsingItem || !p.isUsingItem());
        if (!run) {
            if (sprintOwner == p) p.setSprinting(false);
            sprintOwner = null;
        } else if (!p.isSprinting()) {
            keys.sprintKey.setPressed(true);
            suppliedSprint = true;
        }
    }

    private static void finishSprintInput(MinecraftClient client) {
        if (!suppliedSprint) return;
        suppliedSprint = false;
        var key = client.options.sprintKey;
        if (key.isPressed()) key.setPressed(client.options.getSprintToggled().getValue());
        if (client.player != null && client.player.isSprinting()) sprintOwner = client.player;
    }

    // Indices 0..26 are the backpack, 27..35 the hotbar. No equipment or crafting slots.
    private static final int GRID_SIZE = PlayerScreenHandler.HOTBAR_END - PlayerScreenHandler.INVENTORY_START;
    private static final int BAR = PlayerScreenHandler.HOTBAR_START - PlayerScreenHandler.INVENTORY_START;
    private static SortSession sorting;

    private record Transfer(int from, int to, int singles, ItemStack left, ItemStack right) {}

    /** Simulate all exchanges on copies. The preview and execution share this exact plan. */
    private static final class SortPlan {
        final ItemStack[] result;
        final List<Transfer> moves = new ArrayList<>();
        final List<Integer> slots = new ArrayList<>();
        final List<ItemStack> groups = new ArrayList<>();
        final int[] totals = new int[GRID_SIZE], largest = new int[GRID_SIZE];

        static boolean excluded(int i, ItemStack stack) {
            return (i >= BAR && (!S.autoSortIncludeHotbar || S.autoSortProtectHotbar)) || (S.autoSortLocked & (1L << i)) != 0
                    || stack.contains(DataComponentTypes.BUNDLE_CONTENTS);
        }

        SortPlan(ItemStack[] input) {
            // All entries are immutable snapshots here. Replace entries instead of mutating counts.
            result = input.clone();
            for (int i=0; i<GRID_SIZE; i++) {
                ItemStack stack = input[i];
                if (excluded(i, stack)) continue;
                slots.add(i);
                if (stack.isEmpty()) continue;
                int group = group(stack);
                if (group == groups.size()) groups.add(stack);
                totals[group] += stack.getCount();
            }
            if (S.autoSortMergeStacks) {
                for (int i : slots) {
                    if (result[i].isEmpty()) continue;
                    for (int j : slots) {
                        int space = result[i].getMaxCount() - result[i].getCount();
                        if (space <= 0) break;
                        if (j > i && same(i,j)) combine(j, i, Math.min(space, result[j].getCount()), false);
                    }
                }
            }
            // Break equal-size ties in the same order the groups will first appear after sorting.
            if (S.autoSortMode.equals("STACK")) {
                for (int i : slots) if (!result[i].isEmpty()) {
                    int g = group(result[i]);
                    largest[g] = Math.max(largest[g], result[i].getCount());
                }
            }
            for (int i : slots) {
                int best = i;
                for (int j : slots)
                    if (j > i && compare(result[j],result[best]) < 0) best = j;
                if (best == i) continue;
                if (!same(best,i)) exchange(best,i);
                else exchangeCounts(best,i);
            }
        }

        int group(ItemStack stack) {
            for (int i=0; i<groups.size(); i++)
                if (ItemStack.areItemsAndComponentsEqual(stack, groups.get(i))) return i;
            return groups.size();
        }

        private boolean same(int a, int b) {
            return !result[a].isEmpty() && !result[b].isEmpty()
                    && ItemStack.areItemsAndComponentsEqual(result[a], result[b]);
        }

        private static int category(ItemStack s) {
            if (s.contains(DataComponentTypes.TOOL) || s.contains(DataComponentTypes.WEAPON)) return 0;
            if (s.contains(DataComponentTypes.EQUIPPABLE)) return 1;
            if (s.getItem() instanceof BlockItem) return 2;
            if (s.contains(DataComponentTypes.FOOD)) return 3;
            return 4;
        }

        int compare(ItemStack a, ItemStack b) {
            if (a.isEmpty() || b.isEmpty()) return Boolean.compare(a.isEmpty(), b.isEmpty());
            int ga = group(a), gb = group(b);
            int c = switch (S.autoSortMode) {
                case "COUNT" -> Integer.compare(totals[gb], totals[ga]);
                case "STACK" -> Integer.compare(b.getCount(), a.getCount());
                case "RARITY" -> Integer.compare(b.getRarity().ordinal(), a.getRarity().ordinal());
                case "CATEGORY" -> Integer.compare(category(a),category(b));
                case "NAME" -> a.getName().getString().compareToIgnoreCase(b.getName().getString());
                default -> 0;
            };
            if (c != 0) return c;
            c = Registries.ITEM.getId(a.getItem()).toString().compareTo(Registries.ITEM.getId(b.getItem()).toString());
            if (c != 0) return c;
            if (largest[ga] != largest[gb]) return Integer.compare(largest[gb],largest[ga]);
            if (ga != gb) return Integer.compare(ga,gb);
            return S.autoSortMergeStacks ? Integer.compare(b.getCount(), a.getCount()) : 0;
        }

        private void record(int a, int b, int singles, ItemStack left, ItemStack right) {
            moves.add(new Transfer(a,b,singles,left,right));
            result[a] = left;
            result[b] = right;
        }

        private void combine(int a, int b, int count, boolean singles) {
            record(a,b,singles ? count : 0,result[a].copyWithCount(result[a].getCount()-count),
                    result[b].copyWithCount(result[b].getCount()+count));
        }

        private void exchange(int a, int b) {
            if (result[a].isEmpty()) { int t=a; a=b; b=t; }
            record(a,b,0,result[b],result[a]);
        }

        private void exchangeCounts(int a, int b) {
            int delta = result[a].getCount()-result[b].getCount();
            if (delta == result[b].getMaxCount()-result[b].getCount()) {
                combine(a,b,delta,false);
                return;
            }
            // Two compatible stacks would merge on a normal click. Use another unlocked slot.
            for (int spare : slots) {
                if (same(a,spare)) continue;
                exchange(a,spare);
                exchange(a,b);
                exchange(b,spare);
                return;
            }
            // Every usable slot contains the same item. Bound right-click transfers per tick.
            while (delta > 0) {
                int n = Math.min(3,delta);
                combine(a,b,n,true);
                delta -= n;
            }
        }
    }

    private static final class SortSession {
        final MinecraftClient client;
        final InventoryScreen screen;
        final PlayerScreenHandler handler;
        ItemStack[] expected;
        SortPlan plan;
        boolean preview, verifying;
        int next, delay, held = -1, noticeTicks;
        String notice = "";

        SortSession(MinecraftClient client, InventoryScreen screen) {
            this.client = client;
            this.screen = screen;
            handler = screen.getScreenHandler();
        }

        static void attach(MinecraftClient client, InventoryScreen screen) {
            // A resize reinitializes Fabric screen callbacks, but isn't another inventory opening.
            boolean fresh = sorting == null || sorting.screen != screen;
            if (fresh) sorting = new SortSession(client,screen);
            SortSession s = sorting;
            if (fresh && S.autoSort && S.sortOnOpen) {
                if (s.ready()) s.prepare(false, 10);
                else if (s.bookOpen()) s.stop("AutoSort · закройте книгу рецептов");
            }
            ScreenEvents.afterRender(screen).register((view, ctx, x, y, dt) -> s.render(ctx,x,y));
            ScreenKeyboardEvents.allowKeyPress(screen).register((view,key) -> s.key(key));
            ScreenKeyboardEvents.afterKeyRelease(screen).register((view,key) -> {
                if (s.held == key.key()) s.held = -1;
            });
            ScreenMouseEvents.allowMouseClick(screen).register((view,click) -> s.mouse(click));
            ScreenMouseEvents.allowMouseRelease(screen).register((view,click) -> !s.preview);
            ScreenMouseEvents.allowMouseDrag(screen).register((view,click,dx,dy) -> !s.preview);
            ScreenMouseEvents.allowMouseScroll(screen).register((view,x,y,dx,dy) -> {
                if (s.preview) return false;
                s.cancel();
                return true;
            });
        }

        boolean bookOpen() {
            return client.player != null && client.player.getRecipeBook().isGuiOpen(RecipeBookType.CRAFTING);
        }

        boolean ready() {
            var p = client.player;
            return client.currentScreen == screen && client.isWindowFocused() && client.world != null && client.getOverlay() == null
                    && p != null && p.isAlive() && !p.isCreative() && !p.isSpectator()
                    && handler == p.currentScreenHandler && handler == p.playerScreenHandler
                    && client.interactionManager != null && handler.getCursorStack().isEmpty()
                    && handler.slots.size() >= PlayerScreenHandler.HOTBAR_END && !bookOpen();
        }

        ItemStack stack(int i) {
            return handler.getSlot(PlayerScreenHandler.INVENTORY_START+i).getStack();
        }

        boolean unchanged() {
            for (int i=0; i<GRID_SIZE; i++)
                if (!ItemStack.areEqual(expected[i],stack(i))) return false;
            return true;
        }

        void prepare(boolean show, int wait) {
            if (!ready()) { cancel(); return; }
            expected = new ItemStack[GRID_SIZE];
            for (int i=0; i<GRID_SIZE; i++) expected[i] = stack(i).copy();
            plan = new SortPlan(expected);
            verifying = false;
            preview = show;
            next = noticeTicks = 0;
            delay = wait;
            if (!show && plan.moves.isEmpty()) stop("Уже отсортировано");
        }

        void stop(String text) {
            plan = null;
            preview = verifying = false;
            notice = text;
            noticeTicks = 32;
        }

        void cancel() {
            if (plan != null) stop(preview ? "Просмотр закрыт" : "Сортировка остановлена");
        }

        boolean key(KeyInput key) {
            int k = key.key();
            if (k < 0) { cancel(); return true; }
            if (held == k) return false;
            if (!S.autoSort && !preview && k != S.keys[PREVIEW]) return true;
            if (client.options.inventoryKey.matchesKey(key)) { cancel(); return true; }
            if (!ready()) {
                if (bookOpen() && (k == S.keys[PREVIEW] || k == S.keys[SORT])) stop("Закройте книгу рецептов");
                else cancel();
                return true;
            }
            if (k == GLFW.GLFW_KEY_ESCAPE && preview) { cancel(); return false; }
            if ((key.modifiers() & (GLFW.GLFW_MOD_ALT | GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SHIFT
                    | GLFW.GLFW_MOD_SUPER)) == 0) {
                if (k == S.keys[PREVIEW]) {
                    if (preview) cancel(); else prepare(true,0);
                } else if (k == S.keys[SORT] && S.autoSort) {
                    if (preview) {
                        if (!unchanged()) stop("Инвентарь изменился");
                        else if (plan.moves.isEmpty()) stop("Уже отсортировано");
                        else preview = false;
                    } else if (plan == null) prepare(false,0);
                } else if (k == S.keys[CANCEL] && plan != null) cancel();
                else { cancel(); return true; }
                held = k;
                return false;
            }
            cancel();
            return true;
        }

        boolean mouse(Click click) {
            if (!preview) { cancel(); return true; }
            if (!ready() || !unchanged()) { stop("Инвентарь изменился"); return false; }
            int i = cell(click.x(),click.y());
            if (click.button() == 0 && i >= 0 && (i < BAR || (S.autoSortIncludeHotbar && !S.autoSortProtectHotbar))
                    && !expected[i].contains(DataComponentTypes.BUNDLE_CONTENTS)) {
                S.autoSortLocked ^= 1L << i;
                saveSettings();
                plan = new SortPlan(expected);
            }
            return false;
        }

        void tick() {
            if (client.currentScreen != screen) { cancel(); sorting = null; return; }
            if (!client.isWindowFocused()) { held = -1; cancel(); return; }
            if (noticeTicks > 0) noticeTicks--;
            if (!S.autoSort && !preview) { cancel(); return; }
            if (plan == null) return;
            if (!ready()) { stop("Сортировка остановлена"); return; }
            if (!unchanged()) { stop("Инвентарь изменился"); return; }
            if (preview || --delay > 0) return;
            if (verifying) { stop("Инвентарь отсортирован"); return; }
            if (next >= plan.moves.size()) { stop("Уже отсортировано"); return; }
            Transfer t = plan.moves.get(next);
            if (!execute(t)) { stop("Сортировка остановлена"); return; }
            expected[t.from()] = t.left();
            expected[t.to()] = t.right();
            if (!unchanged()) { stop("Инвентарь изменился"); return; }
            delay = S.autoSortDelay;
            if (++next == plan.moves.size()) {
                // Give late slot corrections a chance to invalidate the local result.
                verifying = true;
                delay = Math.max(delay, 6);
            }
        }

        void clickSlot(int id, int button) {
            client.interactionManager.clickSlot(handler.syncId,id,button,SlotActionType.PICKUP,client.player);
        }

        boolean execute(Transfer move) {
            int a = PlayerScreenHandler.INVENTORY_START + move.from();
            int b = PlayerScreenHandler.INVENTORY_START + move.to();
            var source = handler.getSlot(a);
            var target = handler.getSlot(b);
            if (!source.isEnabled() || !target.isEnabled() || !source.canTakeItems(client.player)
                    || !target.canTakeItems(client.player) || !target.canInsert(source.getStack())
                    || target.getMaxItemCount(move.right()) < move.right().getCount()
                    || (!move.left().isEmpty() && (!source.canInsert(move.left())
                        || source.getMaxItemCount(move.left()) < move.left().getCount()))) return false;
            // Each transfer starts and finishes in the same tick, with no outside/drop clicks.
            clickSlot(a,0);
            if (!source.hasStack() && ItemStack.areEqual(handler.getCursorStack(),expected[move.from()])) {
                if (move.singles() == 0) clickSlot(b,0);
                else for (int n=0; n<move.singles() && !handler.getCursorStack().isEmpty(); n++) clickSlot(b,1);
            }
            if (!handler.getCursorStack().isEmpty() && !source.hasStack()
                    && handler == client.player.currentScreenHandler && source.canInsert(handler.getCursorStack()))
                clickSlot(a,0);
            return handler.getCursorStack().isEmpty() && ItemStack.areEqual(source.getStack(),move.left())
                    && ItemStack.areEqual(target.getStack(),move.right());
        }

        int cell(double x, double y) {
            double dx = x - (screen.width/2-99);
            double dy = y - (screen.height/2-42);
            if (dx<0 || dx>=198 || dy<0 || dy>=94 || (dy>=66 && dy<72)) return -1;
            return (int)(dx/22) + 9 * (dy>=72 ? 3 : (int)(dy/22));
        }

        void render(DrawContext c, int mx, int my) {
            if (client.currentScreen != screen || client.player == null || (!S.autoSort && !preview && noticeTicks == 0)) return;
            var font = client.textRenderer;
            int x = screen.width/2, y = screen.height/2;
            if (!preview) {
                if (plan == null && noticeTicks == 0) return;
                String hint = bookOpen() ? "AutoSort · закройте книгу рецептов"
                        : verifying ? "AutoSort · проверка инвентаря…"
                        : plan != null ? "AutoSort   " + next + " / " + plan.moves.size() + "     "+keyName(S.keys[CANCEL])+" · стоп"
                        : notice;
                hint = font.trimToWidth(hint,screen.width-16);
                int w = font.getWidth(hint)/2;
                c.fill(x-w-6,screen.height-17,x+w+6,screen.height-2,0xDD111722);
                c.drawText(font,hint,x-w,screen.height-14,VexiumScreen.WHITE,false);
                return;
            }
            c.drawDeferredElements();
            c.createNewRootLayer();
            c.fill(0,0,screen.width,screen.height,0xA0101114);
            c.fill(x-115,y-76,x+115,y+84,VexiumScreen.PANEL);
            c.fill(x-115,y-76,x+115,y-74,accent());
            c.drawText(font,"AutoSort   /   Предпросмотр",x-99,y-65,VexiumScreen.WHITE,false);
            int hover = cell(mx,my);
            for (int i=0; i<GRID_SIZE; i++) {
                int px=x-99+22*(i%9), py=y-42+22*(i/9)+(i>=BAR?6:0);
                boolean locked = SortPlan.excluded(i,expected[i]);
                c.fill(px,py,px+21,py+21,i==hover ? VexiumScreen.CARD_HOVER : locked ? 0xFF39342C : VexiumScreen.CARD);
                if (locked) c.fill(px,py,px+21,py+2,0xFFE5B56E);
                ItemStack item=plan.result[i];
                if (!item.isEmpty()) {
                    c.drawItem(item,px+2,py+3);
                    c.drawStackOverlay(font,item,px+2,py+3);
                }
            }
            String label = "ЛКМ · закрепить исходную ячейку";
            if (hover>=0) {
                ItemStack original = expected[hover];
                String name = original.isEmpty() ? "пусто" : original.getName().getString();
                if (hover>=BAR && (!S.autoSortIncludeHotbar || S.autoSortProtectHotbar)) label="Быстрый доступ защищён";
                else if (original.contains(DataComponentTypes.BUNDLE_CONTENTS)) label="Мешочек защищён";
                else label = ((S.autoSortLocked & (1L<<hover))!=0 ? "Открепить · " : "Закрепить · ") + name;
            }
            c.drawText(font,font.trimToWidth(label,204),x-99,y+56,0xFFE5B56E,false);
            c.drawText(font,font.trimToWidth((S.autoSort ? keyName(S.keys[SORT])+" · применить" : "Только просмотр")+"    "+keyName(S.keys[CANCEL])+" · закрыть",204),x-99,y+70,VexiumScreen.WHITE,false);
        }
    }

    // ---------------------------------------------------------------------
    // FULLBRIGHT
    // ---------------------------------------------------------------------

    private static void updateFullBright(MinecraftClient client) {
        if (client == null || client.options == null) return;

        if (!S.fullBright || client.world == null || client.player == null
                || client.currentScreen instanceof net.minecraft.client.gui.screen.option.GameOptionsScreen
                || client.currentScreen instanceof net.minecraft.client.gui.screen.option.OptionsScreen) {
            restoreFullBright(client);
            return;
        }

        if (!gammaOverridden) {
            // Capture the user's real setting once, before applying FullBright.
            oldGamma = client.options.getGamma().getValue();
            gammaOverridden = true;
        }

        // Keep the override active if another client-side feature changes gamma.
        double currentGamma = client.options.getGamma().getValue();
        double targetGamma = clamp(S.fullBrightPercent, 100, 1000) / 100.0;
        if (Math.abs(currentGamma - targetGamma) > 0.001
                && !writeGammaWithoutValidation(client, targetGamma)) {
            // Fail safely: do not leave a half-enabled module or corrupt options.
            restoreFullBright(client);
            S.fullBright = false;
            saveSettings();
            LOGGER.error("FullBright could not access the gamma option value; module disabled.");
            if (!gammaReflectionErrorLogged) {
                gammaReflectionErrorLogged = true;
                LOGGER.error("This Minecraft version may have changed SimpleOption's internal fields.");
            }
        }
    }

    /**
     * Writes the gamma option's stored value without the vanilla 0.0..1.0 slider
     * validator. SimpleOption has one mutable, non-static Object field for its
     * generic value; locating it by modifiers/type works in both Yarn and
     * intermediary runtime namespaces (reflection strings are not remapped).
     */
    private static boolean writeGammaWithoutValidation(MinecraftClient client, double value) {
        try {
            Object gammaOption = client.options.getGamma();
            Class<?> optionClass = gammaOption.getClass();

            if (gammaValueField == null || gammaOptionClass != optionClass) {
                Field candidateValueField = null;
                for (Field candidate : optionClass.getDeclaredFields()) {
                    int modifiers = candidate.getModifiers();
                    if (!Modifier.isStatic(modifiers)
                            && !Modifier.isFinal(modifiers)
                            && candidate.getType() == Object.class) {
                        if (candidateValueField != null) {
                            throw new IllegalStateException("Ambiguous mutable value field in SimpleOption");
                        }
                        candidateValueField = candidate;
                    }
                }

                if (candidateValueField == null || !candidateValueField.trySetAccessible()) {
                    throw new IllegalAccessException("Could not access SimpleOption's mutable value field");
                }

                gammaValueField = candidateValueField;
                gammaOptionClass = optionClass;
            }

            gammaValueField.set(gammaOption, Double.valueOf(value));
            return true;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            if (!gammaReflectionErrorLogged) {
                gammaReflectionErrorLogged = true;
                LOGGER.error("Failed to apply VEXIUM FullBright gamma override.", exception);
            }
            return false;
        }
    }

    /** Restores the exact gamma value captured before FullBright was enabled. */
    private static void restoreFullBright(MinecraftClient client) {
        if (!gammaOverridden) return;
        if (client == null || client.options == null) {
            gammaOverridden = false;
            return;
        }

        if (!writeGammaWithoutValidation(client, oldGamma)) {
            // The public setter is a safe fallback because oldGamma came from the
            // vanilla option before the override was applied.
            try {
                client.options.getGamma().setValue(oldGamma);
            } catch (RuntimeException exception) {
                LOGGER.error("Could not restore the previous Minecraft gamma value.", exception);
            }
        }
        gammaOverridden = false;
    }

    private static void restoreClientState(MinecraftClient client) {
        SnowCover.clear();
        sorting = null;
        finishSprintInput(client);
        sprintOwner = null;
        automationPlayer = null; // No outgoing item actions on disconnect.
        stopAutomation(client);
        restoreFullBright(client);
        restoreZoom(client);
        if (activeWorld != null) restoreWorldOverrides(activeWorld);
        timeOverridden = false;
        weatherOverridden = false;
        timeSettingsApplied = false;
        timeTransitionActive = false;
        activeWorld = null;
    }

    // ---------------------------------------------------------------------
    // LOCAL TIME, WEATHER CHANGER AND WEATHER VISUALS
    // ---------------------------------------------------------------------

    private static void updateLocalTimeAndWeather(MinecraftClient client) {
        ClientWorld world = client.world;
        if (world == null) {
            restoreWorldOverrides(activeWorld);
            activeWorld = null;
            timeOverridden = false;
            weatherOverridden = false;
            timeSettingsApplied = false;
            timeTransitionActive = false;
            return;
        }
        if (activeWorld != world) {
            restoreWorldOverrides(activeWorld);
            activeWorld = world;
            timeOverridden = false;
            weatherOverridden = false;
            timeSettingsApplied = false;
            timeTransitionActive = false;
        }

        if (S.timeChanger) {
            oldTimeOfDay = world.getLevelProperties().getTimeOfDay();
            oldShouldTickTimeOfDay = readShouldTickTimeOfDay(world);
            timeOverridden = true;
            long worldTime = world.getLevelProperties().getTime();
            long currentTimeOfDay = Math.floorMod(world.getTimeOfDay(), 24000L);
            boolean presetChanged = !timeSettingsApplied
                    || !Objects.equals(appliedTimePreset, S.timePreset)
                    || appliedCustomTimeTicks != S.customTimeTicks;
            boolean freezeChanged = timeSettingsApplied && appliedTimeFreeze != S.timeFreeze;

            if (presetChanged) {
                timeAnchorWorldTime = worldTime;
                timeAnchorOfDay = timeValue(S.timePreset);
                timeTransitionStartOfDay = currentTimeOfDay;
                timeTransitionTargetOfDay = timeAnchorOfDay;
                timeTransitionStartWorldTime = worldTime;
                timeTransitionActive = S.timeTransitionTicks > 0
                        && shortestTimeDelta(timeTransitionStartOfDay, timeTransitionTargetOfDay) != 0L;
                appliedTimePreset = S.timePreset;
                appliedCustomTimeTicks = S.customTimeTicks;
                appliedTimeFreeze = S.timeFreeze;
                timeSettingsApplied = true;
            } else if (freezeChanged) {
                timeAnchorWorldTime = worldTime;
                timeAnchorOfDay = visualTime;
                timeTransitionStartOfDay = currentTimeOfDay;
                timeTransitionTargetOfDay = currentTimeOfDay;
                timeTransitionStartWorldTime = worldTime;
                timeTransitionActive = false;
                appliedTimeFreeze = S.timeFreeze;
            }

            long targetTime;
            boolean transitionInProgress = false;
            if (timeTransitionActive) {
                long elapsed = Math.max(0L, worldTime - timeTransitionStartWorldTime);
                double progress = Math.min(1.0, elapsed / (double) Math.max(1, S.timeTransitionTicks));
                progress = progress * progress * (3.0 - 2.0 * progress);
                long delta = shortestTimeDelta(timeTransitionStartOfDay, timeTransitionTargetOfDay);
                targetTime = Math.floorMod(timeTransitionStartOfDay + Math.round(delta * progress), 24000L);
                if (elapsed >= S.timeTransitionTicks) {
                    targetTime = timeTransitionTargetOfDay;
                    timeTransitionActive = false;
                    timeAnchorWorldTime = worldTime;
                    timeAnchorOfDay = targetTime;
                } else {
                    transitionInProgress = true;
                }
            } else {
                long elapsed = S.timeFreeze ? 0L : Math.max(0L, worldTime - timeAnchorWorldTime);
                targetTime = Math.floorMod(timeAnchorOfDay + elapsed, 24000L);
            }
            visualTime=targetTime;
            world.setTime(worldTime, targetTime, !S.timeFreeze && !transitionInProgress);
        } else {
            timeSettingsApplied = timeTransitionActive = false;
        }
        boolean weatherActive = S.weatherChanger || S.weatherVisuals;
        if (weatherActive) {
            oldRainGradient=world.getRainGradient(1f);
            oldThunderGradient=rawThunder(world);
            if (!blending) { visualRain=oldRainGradient; visualThunder=oldThunderGradient; }
            blending=true;
            weatherOverridden=true;
            float rain = oldRainGradient;
            float thunder = oldThunderGradient;
            if (S.weatherChanger) {
                switch (S.weatherPreset) {
                    case "RAIN" -> { rain = 1.0f; thunder = 0.0f; }
                    case "THUNDER" -> { rain = 1.0f; thunder = 1.0f; }
                    case "SNOW" -> { rain = 0.0f; thunder = 0.0f; }
                    default -> { rain = 0.0f; thunder = 0.0f; }
                }
            }
            float overall = S.weatherVisuals ? clamp(S.weatherIntensity, 0, 100) / 100.0f : 1.0f;
            float rainScale = S.weatherVisuals ? clamp(S.weatherRainIntensity, 0, 100) / 100.0f : 1.0f;
            float thunderScale = S.weatherVisuals ? clamp(S.weatherThunderIntensity, 0, 100) / 100.0f : 1.0f;
            float targetRain = clamp01(rain * overall * rainScale);
            float targetThunder = clamp01(thunder * overall * thunderScale);
            float speed = clamp(S.weatherTransitionSpeed, 1, 100) / 100.0f;
            visualRain=approach(visualRain,targetRain,speed);
            visualThunder=approach(visualThunder,targetThunder,speed);
            world.setRainGradient(visualRain);
            world.setThunderGradient(visualThunder);
        } else blending=false;
    }

    private static long visualTime;
    private static float visualRain,visualThunder;
    private static boolean blending;

    // The vanilla getter multiplies thunder by rain, even when rain is zero.
    private static float rawThunder(ClientWorld world) {
        float rain = world.getRainGradient(1f);
        if (rain == 1f) return world.getThunderGradient(1f);
        world.setRainGradient(1f);
        try { return world.getThunderGradient(1f); }
        finally { world.setRainGradient(rain); }
    }

    // Restore the natural client state before simulation. Keep fresh server changes
    // if they replaced any displayed value between the two callbacks.
    private static void releaseVisuals(ClientWorld world) {
        if (world!=null && world==activeWorld) {
            if (timeOverridden && world.getTimeOfDay()==visualTime)
                world.setTime(world.getLevelProperties().getTime(),oldTimeOfDay,oldShouldTickTimeOfDay);
            if (weatherOverridden) {
                if (world.getRainGradient(1f)==visualRain) world.setRainGradient(oldRainGradient);
                if (rawThunder(world)==visualThunder) world.setThunderGradient(oldThunderGradient);
            }
        } else blending=false;
        timeOverridden=weatherOverridden=false;
    }

    private static boolean readShouldTickTimeOfDay(ClientWorld world) {
        try {
            if (shouldTickTimeField == null) {
                Field found = null;
                for (Field field : ClientWorld.class.getDeclaredFields()) {
                    if (field.getType() == boolean.class && !Modifier.isStatic(field.getModifiers())) {
                        if (found != null) throw new IllegalStateException("Ambiguous ClientWorld time flag");
                        found = field;
                    }
                }
                if (found == null || !found.trySetAccessible()) {
                    throw new IllegalAccessException("ClientWorld time flag is inaccessible");
                }
                shouldTickTimeField = found;
            }
            return shouldTickTimeField.getBoolean(world);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            if (!shouldTickTimeWarningLogged) {
                shouldTickTimeWarningLogged = true;
                LOGGER.warn("Could not read ClientWorld day-cycle state; restoring with the normal cycle.", exception);
            }
            return true;
        }
    }

    private static void restoreWorldOverrides(ClientWorld world) {
        releaseVisuals(world);
        blending=false;
    }

    private static long shortestTimeDelta(long from, long to) {
        long delta = Math.floorMod(to - from, 24000L);
        return delta > 12000L ? delta - 24000L : delta;
    }

    private static float approach(float current, float target, float amount) {
        return current + (target - current) * clamp01(amount);
    }

    // Visual-only snowfall. No block, biome, server weather or lighting mutation.
    private static void updateSnowParticles(MinecraftClient client) {
        if (client.world != snowWorld) {
            snowWorld = client.world;
            snowFade = snowBudget = 0;
            snowQuality = 1;
            snowTick = 0;
        }
        if (client.world == null || client.player == null) return;
        boolean snow = S.weatherChanger && S.snowParticles && "SNOW".equals(S.weatherPreset);
        // Never render artificial precipitation in the Nether or End.
        if (!snow && snowFade <= 0) return;
        boolean skyDimension = client.world.getRegistryKey().equals(net.minecraft.world.World.OVERWORLD);
        // Check each column independently so snow stays visible through windows.
        float target = snow && skyDimension ? 1f : 0f;
        float step = 1f / Math.max(1, S.snowTransition * 20);
        snowFade = S.snowTransition == 0 ? target : snowFade < target
                ? Math.min(target, snowFade + step) : Math.max(target, snowFade - step);
        if (snowFade <= 0 || !skyDimension || client.isPaused()) { snowBudget = 0; return; }
        snowTick++;
        float preset = switch (S.snowStyle) { case "FLURRY" -> 0.45f; case "BLIZZARD" -> 1.8f; default -> 1f; };
        float fpsScale = !S.snowAdaptive ? 1f : client.getCurrentFps() < 30 ? .35f : client.getCurrentFps() < 55 ? .65f : 1f;
        snowQuality = approach(snowQuality, fpsScale, .10f);
        float global = S.weatherVisuals ? S.weatherIntensity / 100f : 1f;
        float particleRate = 12f * preset * S.snowDensity / 100f * global * snowFade * snowQuality;
        snowBudget = Math.min(32f, snowBudget + particleRate);
        int count = Math.min(32, (int) snowBudget);
        snowBudget -= count;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        ClientPlayerEntity player = client.player;
        double radius = S.snowRadius;
        double direction = Math.toRadians(S.snowDirection);
        double gust = S.snowGusts ? 1 + .45 * Math.sin(snowTick / 22.0) + .2 * Math.sin(snowTick / 7.0) : 1;
        double wind = S.snowWind / 100.0 * .065 * gust;
        double fall = S.snowFallSpeed / 100.0;
        for (int i = 0; i < count; i++) {
            double angle = random.nextDouble(0, Math.PI * 2);
            // A near layer brings flakes up to windows, the wider layer adds depth.
            boolean near = random.nextDouble() < .24;
            double r = Math.sqrt(random.nextDouble()) * (near ? Math.min(5.5, radius) : radius);
            double x = player.getX() + Math.cos(angle) * r;
            double y = player.getY() + (near ? random.nextDouble(.6, 5.5) : random.nextDouble(2.0, Math.min(14, radius + 3)));
            double z = player.getZ() + Math.sin(angle) * r;
            BlockPos pos = BlockPos.ofFloored(x, y, z);
            if (!client.world.getChunkManager().isChunkLoaded(pos.getX() >> 4,pos.getZ() >> 4)) continue;
            if (!client.world.isAir(pos) || (S.snowOutdoor && (!client.world.isSkyVisible(pos)
                    || pos.getY() < client.world.getTopY(Heightmap.Type.MOTION_BLOCKING,pos.getX(),pos.getZ())))) continue;
            if (S.snowGusts && near && random.nextDouble()<.22) {
                double swirl=snowTick*.105 + Math.sin(x*.31+z*.22);
                angle+=swirl;
            }
            double eddy = S.snowGusts ? .011 * Math.sin(snowTick*.09 + x*.27 + z*.19) : 0;
            double vx = random.nextDouble(-.009, .009) + Math.cos(direction)*wind - Math.sin(direction)*eddy;
            double vz = random.nextDouble(-.009, .009) + Math.sin(direction)*wind + Math.cos(direction)*eddy;
            if (S.snowGusts && near) {
                vx-=Math.sin(angle)*.023;
                vz+=Math.cos(angle)*.023;
            }
            double vy = -random.nextDouble(.015, .048) * fall;
            client.world.addParticleClient(ParticleTypes.SNOWFLAKE, x, y, z, vx, vy, vz);
        }
    }

    /**
     * Client-only snow blanket. Gather exposed surfaces on client ticks. The render pass
     * only reads the snapshot and submits camera-relative, depth-tested textured quads.
     */
    private static final class SnowCover {
        private static final Identifier SNOW = Identifier.ofVanilla("textures/block/snow.png");
        private static final int MAX_RADIUS = 24;
        private static final int SIDE = MAX_RADIUS * 2 + 3;
        private static final int SIZE = SIDE * SIDE;
        private static final int EMPTY = Integer.MIN_VALUE;
        private static float[] buildup = new float[SIZE], oldBuildup = new float[SIZE];
        private static int[] levels = new int[SIZE], oldLevels = new int[SIZE];
        private static int[] lighting = new int[SIZE], oldLighting = new int[SIZE];
        private static final float[] depth = new float[SIZE];
        private static final int[] opacity = new int[SIZE];
        private static final float[] drift = new float[SIZE];
        private static final int[] visible = new int[SIZE];
        private static int reduction,qualityTicks;
        private static int cx, cz, radius, count, refresh;
        private static float amount;
        private static ClientWorld world;

        private static void clear() {
            count = radius = refresh = reduction = qualityTicks = 0;
            amount = 0;
            world = null;
        }

        // Stable in world coordinates, so moving the camera does not reshuffle patches.
        private static float speckle(int x, int z) {
            int v = x * 73428767 ^ z * 912931 ^ 0x45d9f3b;
            v = (v ^ (v >>> 16)) * 0x45d9f3b;
            v = (v ^ (v >>> 16)) * 0x45d9f3b;
            return ((v ^ (v >>> 16)) & 65535) / 65535f;
        }

        private static float patch(int x, int z) {
            int gx = x >> 2, gz = z >> 2;
            float u = (x & 3) * .25f, v = (z & 3) * .25f;
            float a = speckle(gx, gz) * (1-u) + speckle(gx+1, gz) * u;
            float b = speckle(gx, gz+1) * (1-u) + speckle(gx+1, gz+1) * u;
            return (a * (1-v) + b * v) * .77f + speckle(x,z) * .23f;
        }

        private static int surface(int x, int z) {
            if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) return EMPTY;
            int y = world.getTopY(Heightmap.Type.MOTION_BLOCKING, x, z);
            if (y <= world.getBottomY() || y > world.getTopYInclusive()) return EMPTY;
            BlockPos air = new BlockPos(x, y, z);
            BlockPos base = air.down();
            var block = world.getBlockState(base);
            if (!block.getFluidState().isEmpty() || block.isOf(Blocks.SNOW_BLOCK)
                    || block.isOf(Blocks.SNOW) || block.isOf(Blocks.POWDER_SNOW)
                    || !block.isSideSolidFullSquare(world, base, Direction.UP)) return EMPTY;
            var above = world.getBlockState(air);
            if (!above.isAir() && !above.isOf(Blocks.SHORT_GRASS) && !above.isOf(Blocks.TALL_GRASS)
                    && !above.isIn(BlockTags.FLOWERS) && !above.isOf(Blocks.FERN)) return EMPTY;
            if (!above.getFluidState().isEmpty() || !world.isSkyVisible(air)) return EMPTY;
            return y;
        }

        private static void sample(int i) {
            int dx = i % SIDE - MAX_RADIUS - 1, dz = i / SIDE - MAX_RADIUS - 1;
            int x = cx + dx, z = cz + dz;
            int y = surface(x, z);
            if (levels[i] != y) buildup[i] = 0f;
            levels[i] = y;
            if (y != EMPTY) lighting[i] = WorldRenderer.getLightmapCoordinates(world, new BlockPos(x,y,z));
        }

        private static void rebuild(int x, int z, int r) {
            int shiftX=x-cx, shiftZ=z-cz, previous=radius;
            float[] swap=oldBuildup; oldBuildup=buildup; buildup=swap;
            int[] tmp=oldLevels; oldLevels=levels; levels=tmp;
            tmp=oldLighting; oldLighting=lighting; lighting=tmp;
            cx = x; cz = z; radius = r; count = 0;
            java.util.Arrays.fill(buildup, 0f);
            java.util.Arrays.fill(levels, EMPTY);
            java.util.Arrays.fill(depth, 0f);
            for (int dz=-r; dz<=r; dz++) for (int dx=-r; dx<=r; dx++) {
                if (dx * dx + dz * dz > r * r) continue;
                int i = (dz + MAX_RADIUS + 1) * SIDE + dx + MAX_RADIUS + 1;
                visible[count++] = i;
                drift[i] = patch(cx + dx, cz + dz);
                int ox=dx+shiftX, oz=dz+shiftZ;
                if (previous>0 && Math.abs(ox)<=previous && Math.abs(oz)<=previous
                        && ox*ox+oz*oz<=previous*previous) {
                    int old=(oz+MAX_RADIUS+1)*SIDE+ox+MAX_RADIUS+1;
                    levels[i]=oldLevels[old]; lighting[i]=oldLighting[old];
                    buildup[i]=oldBuildup[old];
                } else {
                    sample(i);
                    // Preserve existing weather on terrain entering the view radius.
                    if (levels[i]!=EMPTY) buildup[i]=amount;
                }
            }
        }

        private static float nextAmount(float value, boolean falling, float intensity, int seconds) {
            if (!falling || intensity <= 0f) return Math.max(0f, value - 1f / (20 * Math.max(1, seconds)));
            return Math.min(1f, value + intensity / 300f);
        }

        static void tick(MinecraftClient client) {
            if (client.world != world && world != null) clear();
            if (client.world == null || client.player == null || !S.snowGround
                    || !client.world.getRegistryKey().equals(net.minecraft.world.World.OVERWORLD)) {
                if (world != null) clear();
                return;
            }
            if (client.isPaused()) return;
            boolean enabled = S.weatherChanger && "SNOW".equals(S.weatherPreset);
            if (!enabled && amount <= 0f) return;
            float strength = S.snowDensity / 100f * (S.weatherVisuals ? S.weatherIntensity / 100f : 1f);
            strength *= switch (S.snowStyle) { case "FLURRY" -> .55f; case "BLIZZARD" -> 1.65f; default -> 1f; };
            amount = nextAmount(amount, enabled, strength, S.snowTransition);
            if (amount <= 0) { if (world != null) clear(); return; }
            world = client.world;
            int x = client.player.getBlockX(), z = client.player.getBlockZ();
            int r = clamp(S.snowRadius, 6, MAX_RADIUS);
            float maxDepth = switch (S.snowStyle) {
                case "FLURRY" -> .065f;
                case "BLIZZARD" -> .185f;
                default -> .125f;
            };
            maxDepth *= S.snowDepth/100f;
            if (S.snowAdaptive) {
                if (++qualityTicks>=40) {
                    int fps=client.getCurrentFps();
                    if (fps>0 && fps<35) reduction=Math.min(12,reduction+2);
                    if (fps>55) reduction=Math.max(0,reduction-2);
                    qualityTicks=0;
                }
                r=Math.max(6,r-reduction);
            } else reduction=qualityTicks=0;
            boolean moved = r != radius || x != cx || z != cz;
            if (moved) rebuild(x,z,r);
            refresh %= count;
            {
                // Check a fraction of cached surfaces each tick, including while walking.
                int budget = (count + 5) / 6;
                for (int k=0; k<budget; k++) {
                    sample(visible[refresh]);
                    refresh = (refresh+1) % count;
                }
            }
            for (int k=0; k<count; k++) {
                int i = visible[k];
                depth[i] = 0f;
                if (levels[i] == EMPTY) continue;
                int dx = i % SIDE - MAX_RADIUS - 1, dz = i / SIDE - MAX_RADIUS - 1;
                float rim = clamp01((float)(r + .5 - Math.sqrt(dx*dx + dz*dz)) / 2.5f);
                float local=buildup[i]=Math.min(amount,nextAmount(buildup[i],enabled,strength,S.snowTransition));
                float spread = clamp01((local - .48f * drift[i]) * 3.5f);
                float cover = spread * spread * (3 - 2*spread) * rim;
                if (cover < .012f) continue;
                opacity[i] = Math.round(255 * cover);
                depth[i] = .003f + maxDepth * local * cover * (.76f + .24f * drift[i]);
            }
        }

        private static void point(VertexConsumer out, MatrixStack.Entry pose, float x, float y, float z,
                                  float u, float v, int light, int alpha, int nx, int ny, int nz) {
            int shade = ny == 1 ? 255 : nx == 0 ? 216 : 196;
            int cool = S.visualEffects ? (ny == 1 ? 4 : 12) : 0;
            out.vertex(pose,x,y,z).color(shade-cool,shade-cool/2,shade,alpha).texture(u,v)
                    .overlay(OverlayTexture.DEFAULT_UV).light(light).normal(pose,nx,ny,nz);
        }

        // Adjacent snow tiles share the same four samples at each corner.
        // Taper outer lips and keep neighbouring columns at different elevations separate.
        private static float corner(int i, int dx, int dz) {
            int y = levels[i];
            float sum = depth[i];
            int n = 1;
            if (levels[i+dx] == y && depth[i+dx] > 0) { sum += depth[i+dx]; n++; }
            if (levels[i+dz] == y && depth[i+dz] > 0) { sum += depth[i+dz]; n++; }
            int diagonal = i + dx + dz;
            if (levels[diagonal] == y && depth[diagonal] > 0) { sum += depth[diagonal]; n++; }
            return Math.max(.002f, sum / n * (.65f + .0875f*n));
        }

        private static void edge(VertexConsumer out, MatrixStack.Entry pose, int i, int other,
                                 float x, float y, float z, int nx, int nz, float start, float end) {
            if (levels[other] == levels[i] && depth[other] > 0f) return;
            float endX = x+nz, endZ = z-nx;
            int light=lighting[i], a=opacity[i];
            point(out,pose,x,y,z,0,start,light,a,nx,0,nz);
            point(out,pose,endX,y,endZ,1,end,light,a,nx,0,nz);
            point(out,pose,endX,y+end,endZ,1,0,light,a,nx,0,nz);
            point(out,pose,x,y+start,z,0,0,light,a,nx,0,nz);
        }

        static void draw(WorldRenderContext context) {
            if (count == 0 || !S.snowGround || world == null || MinecraftClient.getInstance().world != world) return;
            var camera = context.worldState().cameraRenderState.pos;
            MatrixStack.Entry pose = context.matrices().peek();
            VertexConsumer out = context.consumers().getBuffer(RenderLayers.entityTranslucent(SNOW, false));
            for (int k=0; k<count; k++) {
                int i = visible[k];
                if (depth[i] <= 0) continue;
                float y = (float)(levels[i]-camera.y);
                if (y > 12 || y < -48) continue;
                float x = (float)(cx + i % SIDE - MAX_RADIUS - 1 - camera.x);
                float z = (float)(cz + i / SIDE - MAX_RADIUS - 1 - camera.z);
                float nw = corner(i,-1,-SIDE), ne = corner(i,1,-SIDE);
                float sw = corner(i,-1,SIDE), se = corner(i,1,SIDE);
                int light = lighting[i], a = opacity[i];
                if (y < 0) {
                    point(out,pose,x,y+nw,z,0,0,light,a,0,1,0);
                    point(out,pose,x,y+sw,z+1,0,1,light,a,0,1,0);
                    point(out,pose,x+1,y+se,z+1,1,1,light,a,0,1,0);
                    point(out,pose,x+1,y+ne,z,1,0,light,a,0,1,0);
                }
                if (x > 0) edge(out,pose,i,i-1,x,y,z,-1,0,nw,sw);
                if (x < -1) edge(out,pose,i,i+1,x+1,y,z+1,1,0,se,ne);
                if (z > 0) edge(out,pose,i,i-SIDE,x+1,y,z,0,-1,ne,nw);
                if (z < -1) edge(out,pose,i,i+SIDE,x,y,z+1,0,1,sw,se);
            }
        }
    }

    private static boolean canAutomate(MinecraftClient client) {
        ClientPlayerEntity p = client.player;
        return p != null && client.world != null && client.interactionManager != null
                && client.currentScreen == null && client.getOverlay() == null
                && !client.isPaused() && client.isWindowFocused()
                && p.isAlive() && !p.isSpectator() && !p.isCreative()
                && p.currentScreenHandler == p.playerScreenHandler;
    }

    private static boolean sameSession(MinecraftClient client) {
        return client.player != null && client.player == automationPlayer
                && client.world != null && client.world == automationWorld;
    }

    private static boolean eatingOurFood(ClientPlayerEntity p) {
        return eatSlot >= 0 && p.isUsingItem() && p.getActiveHand() == Hand.MAIN_HAND
                && ItemStack.areItemsAndComponentsEqual(p.getActiveItem(), eatingFood);
    }

    // Supply input only during vanilla's tick. A real press between ticks takes priority.
    private static void startEatingInput(MinecraftClient client) {
        if (eatSlot < 0 || !sameSession(client) || !canAutomate(client)) return;
        var p = client.player;
        if (client.options.useKey.isPressed()) {
            abandonMeal();
            eatCooldown = 10;
            return;
        }
        if (S.autoEat && eatingOurFood(p) && p.getInventory().getSelectedSlot() == eatSlot
                && ItemStack.areItemsAndComponentsEqual(p.getMainHandStack(), eatingFood)
                && ordinaryFood(p.getMainHandStack()) && !client.options.attackKey.isPressed()) {
            client.options.useKey.setPressed(true);
            suppliedUse = true;
        }
    }

    private static void releaseEatingInput(MinecraftClient client) {
        if (!suppliedUse) return;
        suppliedUse = false;
        var key = client.options.useKey;
        // A StickyKeyBinding toggles on true and ignores false in toggle mode.
        if (key.isPressed()) key.setPressed(client.options.getUseToggled().getValue());
    }

    private static void abandonMeal() {
        eatingFood = ItemStack.EMPTY;
        eatPreviousSlot = eatSlot = -1;
        eatTicks = 0;
    }

    private static void finishEating(MinecraftClient client) {
        releaseEatingInput(client);
        if (eatSlot >= 0 && sameSession(client) && !client.options.useKey.isPressed()) {
            var p = client.player;
            if (eatingOurFood(p) && client.interactionManager != null && p.isAlive())
                client.interactionManager.stopUsingItem(p);
            if (p.getInventory().getSelectedSlot() == eatSlot && eatPreviousSlot >= 0)
                p.getInventory().setSelectedSlot(eatPreviousSlot);
        }
        abandonMeal();
    }

    private static void cancelRecast() {
        fishRecast = false;
        recastSlot = -1;
        fishWait = 0;
    }

    private static void stopAutomation(MinecraftClient client) {
        finishEating(client);
        automationPlayer = null;
        automationWorld = null;
        reeledHook = null;
        cancelRecast();
        fishDelay = eatCooldown = 0;
    }

    private static final net.minecraft.item.Item[] FOOD = {
        Items.BREAD,Items.COOKED_BEEF,Items.COOKED_PORKCHOP,Items.COOKED_CHICKEN,
        Items.COOKED_MUTTON,Items.COOKED_RABBIT,Items.COOKED_COD,Items.COOKED_SALMON,
        Items.BAKED_POTATO,Items.CARROT,Items.APPLE,Items.MELON_SLICE,Items.BEETROOT,
        Items.PUMPKIN_PIE,Items.GOLDEN_CARROT
    };
    private static int foodRank(ItemStack stack) {
        if (stack.isEmpty() || !stack.contains(DataComponentTypes.FOOD)) return -1;
        for(int i=0;i<FOOD.length;i++) if(stack.isOf(FOOD[i]) && (S.foodMask&(1<<i))!=0)
            return S.foodFirst==i ? 0 : 1;
        return -1;
    }
    private static boolean ordinaryFood(ItemStack stack) { return foodRank(stack)>=0; }

    private static boolean fishBiting(FishingBobberEntity bobber) {
        if (biteUnavailable) return false;
        try {
            if (biteField == null) {
                String name = FabricLoader.getInstance().getMappingResolver().mapFieldName(
                        "intermediary", "net.minecraft.class_1536", "field_23232", "Z");
                biteField = FishingBobberEntity.class.getDeclaredField(name);
                if (!biteField.trySetAccessible()) throw new IllegalAccessException(name);
            }
            return biteField.getBoolean(bobber);
        } catch (ReflectiveOperationException | RuntimeException e) {
            biteUnavailable = true;
            S.autoFish = false;
            notifyUser("Авторыбалка недоступна для этой версии");
            LOGGER.warn("AutoFish unavailable for this mapping; disabled.", e);
            saveSettings();
            return false;
        }
    }

    // Use the ordinary client interaction manager. The server decides the outcome.
    private static void updateAutomation(MinecraftClient client) {
        if (!canAutomate(client)) {
            if (!sameSession(client)) {
                stopAutomation(client);
            } else {
                // A short loss of focus must not make an already reeled bobber new again.
                finishEating(client);
                cancelRecast();
                if (client.player.fishHook != reeledHook) reeledHook = null;
                if (fishDelay > 0) fishDelay--;
            }
            return;
        }
        ClientPlayerEntity player = client.player;
        if (!sameSession(client)) {
            stopAutomation(client);
            automationPlayer = player;
            automationWorld = client.world;
        }
        if (eatCooldown > 0) eatCooldown--;
        if (fishDelay > 0) fishDelay--;
        var inv = player.getInventory();
        if (eatSlot >= 0) {
            if (!S.autoEat || inv.getSelectedSlot() != eatSlot || !ordinaryFood(player.getMainHandStack())
                    || !eatingOurFood(player) || ++eatTicks > 80 || client.options.attackKey.isPressed()) {
                finishEating(client);
                eatCooldown = 10;
            }
            return;
        }

        if (client.options.attackKey.isPressed() || client.options.useKey.isPressed() || player.isUsingItem()) {
            cancelRecast();
            return;
        }
        var hook = player.fishHook;
        if (hook != null && hook != reeledHook) {
            cancelRecast();
            reeledHook = null;
        }
        if (!S.fishRecast || !S.autoFish || recastSlot != inv.getSelectedSlot()) cancelRecast();
        if (S.autoEat && eatCooldown == 0 && hook == null
                && player.getHungerManager().getFoodLevel() <= S.eatThreshold) {
            int selected = inv.getSelectedSlot(), found = -1;
            int rank = Integer.MAX_VALUE;
            for (int n=0; n<9; n++) {
                int slot = (selected+n)%9;
                int score = foodRank(inv.getStack(slot));
                if (score >= 0 && score < rank) { rank = score; found = slot; }
            }
            if (found >= 0) {
                eatPreviousSlot = selected;
                eatSlot = found;
                eatTicks = 0;
                eatingFood = inv.getStack(found).copy();
                inv.setSelectedSlot(found);
                client.interactionManager.interactItem(player, Hand.MAIN_HAND);
                if (!eatingOurFood(player)) { finishEating(client); eatCooldown = 20; }
                return;
            }
        }

        ItemStack rod = player.getMainHandStack();
        if (!S.autoFish || biteUnavailable || !rod.isOf(Items.FISHING_ROD)
                || (rod.isDamageable() && rod.getMaxDamage() - rod.getDamage() <= 2)) {
            cancelRecast();
            if (hook == null) reeledHook = null;
            return;
        }

        if (hook != null) {
            // A delayed removal packet must not cause another pull on the same bobber.
            if (hook == reeledHook) {
                if (fishRecast && ++fishWait > 60) cancelRecast();
                return;
            }
            if (fishDelay == 0 && !hook.isRemoved() && fishBiting(hook)) {
                reeledHook = hook;
                boolean accepted = client.interactionManager.interactItem(player, Hand.MAIN_HAND).isAccepted();
                fishDelay = S.fishDelay;
                fishWait = 0;
                fishRecast = accepted && S.fishRecast;
                recastSlot = fishRecast ? inv.getSelectedSlot() : -1;
            }
        } else {
            reeledHook = null;
            // The first cast is manual. Recast only after the previous bobber disappeared.
            if (fishRecast && fishDelay == 0) {
                cancelRecast();
                client.interactionManager.interactItem(player, Hand.MAIN_HAND);
                fishDelay = 20;
            }
        }
    }

    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static long timeValue(String preset) {
        return switch (preset) {
            case "DAWN" -> 23000L;
            case "SUNRISE" -> 0L;
            case "MORNING" -> 1000L;
            case "NOON" -> 6000L;
            case "EVENING" -> 12000L;
            case "NIGHT" -> 13000L;
            case "MIDNIGHT" -> 18000L;
            case "CUSTOM" -> clamp(S.customTimeTicks, 0, 23999);
            default -> 6000L;
        };
    }

    private static String formatMinecraftTime(int ticks) {
        int normalized = Math.floorMod(ticks, 24000);
        int totalMinutes = Math.floorMod((normalized / 1000 + 6) * 60
                + (normalized % 1000) * 60 / 1000, 1440);
        return String.format(Locale.ROOT, "%02d:%02d", totalMinutes / 60, totalMinutes % 60);
    }

    // ---------------------------------------------------------------------
    // GUI
    // ---------------------------------------------------------------------

    static void renderFrost(DrawContext context, MinecraftClient client) {
        ClientPlayerEntity player = client == null ? null : client.player;
        if (player == null || client.world == null || client.options.hudHidden
                || client.currentScreen != null) return;
        if (S.snowFrost && snowFade > .01f && (!S.snowOutdoor || client.world.isSkyVisible(player.getBlockPos().up()))) {
            int sw = client.getWindow().getScaledWidth(), sh = client.getWindow().getScaledHeight();
            int band = Math.max(4, Math.min(22, Math.min(sw, sh) / 12));
            for (int i = 0; i < band; i++) {
                int alpha = Math.round(32 * snowFade * (1f - i / (float) band));
                int color = (alpha << 24) | 0xC4E8FF;
                context.fill(i, i, sw - i, i + 1, color);
                context.fill(i, sh - i - 1, sw - i, sh - i, color);
                context.fill(i, i + 1, i + 1, sh - i - 1, color);
                context.fill(sw - i - 1, i + 1, sw - i, sh - i - 1, color);
            }
        }
    }

    private static void drawExtendedKey(DrawContext context, MinecraftClient client,
                                        String label, int x, int y, boolean pressed) {
        int width = label.length() > 2 ? 40 : 26;
        context.fill(x, y, x + width, y + 20, pressed ? accent() : 0xB91C2633);
        context.drawCenteredTextWithShadow(client.textRenderer, label, x + width / 2, y + 6, 0xFFFFFFFF);
    }

    // ---------------------------------------------------------------------
    // CONFIG MANAGER
    // ---------------------------------------------------------------------

    private static void loadSettings() {
        try {
            Files.createDirectories(ROOT);
            Files.createDirectories(PROFILES_DIR);
            if (Files.exists(CONFIG_FILE)) {
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(CONFIG_FILE)) {
                    p.load(in);
                }
                // The old secondary screen stored the latest live preferences separately.
                // Apply them only on migration of the main file, never over a saved profile.
                if (!"3".equals(p.getProperty("version"))) {
                    Properties previous=props(ROOT.resolve("extras.properties"));
                    for (String key:previous.stringPropertyNames()) p.setProperty("extra."+key,previous.getProperty(key));
                }
                readSettings(p);
            } else {
                readNew(new Properties());
                saveSettings();
            }
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not load VEXIUM settings", e);
        }
    }

    private static Properties createProperties() {
        Properties p = new Properties();
        p.setProperty("autoSprint", Boolean.toString(S.autoSprint));
        p.setProperty("fullBright", Boolean.toString(S.fullBright));
        p.setProperty("fullBrightPercent", Integer.toString(S.fullBrightPercent));
        p.setProperty("autoSprintPauseWhileUsingItem", Boolean.toString(S.autoSprintPauseWhileUsingItem));
        p.setProperty("autoSprintAllowWater", Boolean.toString(S.autoSprintAllowWater));
        p.setProperty("timeChanger", Boolean.toString(S.timeChanger));
        p.setProperty("timePreset", S.timePreset);
        p.setProperty("customTimeTicks", Integer.toString(S.customTimeTicks));
        p.setProperty("weatherChanger", Boolean.toString(S.weatherChanger));
        p.setProperty("weatherPreset", S.weatherPreset);
        p.setProperty("weatherVisuals", Boolean.toString(S.weatherVisuals));
        p.setProperty("weatherIntensity", Integer.toString(S.weatherIntensity));
        p.setProperty("autoSort", Boolean.toString(S.autoSort));
        p.setProperty("autoSortIncludeHotbar", Boolean.toString(S.autoSortIncludeHotbar));
        p.setProperty("autoSortLocked", Long.toString(S.autoSortLocked));
        p.setProperty("autoSortDelay", Integer.toString(S.autoSortDelay));
        p.setProperty("autoSortMode", S.autoSortMode);
        p.setProperty("timeFreeze", Boolean.toString(S.timeFreeze));
        p.setProperty("timeTransitionTicks", Integer.toString(S.timeTransitionTicks));
        p.setProperty("weatherRainIntensity", Integer.toString(S.weatherRainIntensity));
        p.setProperty("weatherThunderIntensity", Integer.toString(S.weatherThunderIntensity));
        p.setProperty("weatherTransitionSpeed", Integer.toString(S.weatherTransitionSpeed));
        p.setProperty("snowWind", Integer.toString(S.snowWind));
        p.setProperty("snowStyle", S.snowStyle);
        p.setProperty("snowDensity", Integer.toString(S.snowDensity));
        p.setProperty("snowRadius", Integer.toString(S.snowRadius));
        p.setProperty("snowFallSpeed", Integer.toString(S.snowFallSpeed));
        p.setProperty("snowDirection", Integer.toString(S.snowDirection));
        p.setProperty("snowTransition", Integer.toString(S.snowTransition));
        p.setProperty("snowOutdoor", Boolean.toString(S.snowOutdoor));
        p.setProperty("snowGusts", Boolean.toString(S.snowGusts));
        p.setProperty("snowAdaptive", Boolean.toString(S.snowAdaptive));
        p.setProperty("snowFrost", Boolean.toString(S.snowFrost));
        p.setProperty("autoFish", Boolean.toString(S.autoFish));
        p.setProperty("fishRecast", Boolean.toString(S.fishRecast));
        p.setProperty("fishDelay", Integer.toString(S.fishDelay));
        p.setProperty("autoEat", Boolean.toString(S.autoEat));
        p.setProperty("eatThreshold", Integer.toString(S.eatThreshold));
        p.setProperty("autoSortProtectHotbar", Boolean.toString(S.autoSortProtectHotbar));
        p.setProperty("autoSortMergeStacks", Boolean.toString(S.autoSortMergeStacks));
        p.setProperty("autoTool", Boolean.toString(S.autoTool));
        p.setProperty("zoom", Boolean.toString(S.zoom));
        p.setProperty("zoomFov", Integer.toString(S.zoomFov));
        p.setProperty("hudCoordinates", Boolean.toString(S.hudCoordinates));
        p.setProperty("hudFps", Boolean.toString(S.hudFps));
        p.setProperty("hudKeystrokes", Boolean.toString(S.hudKeystrokes));
        p.setProperty("hudArmor", Boolean.toString(S.hudArmor));
        p.setProperty("hudItemCounter", Boolean.toString(S.hudItemCounter));
        p.setProperty("hudWeather", Boolean.toString(S.hudWeather));
        p.setProperty("hudTime", Boolean.toString(S.hudTime));
        p.setProperty("snowParticles", Boolean.toString(S.snowParticles));
        p.setProperty("chatTimestamps", Boolean.toString(S.chatTimestamps));
        p.setProperty("timestampSeconds", Boolean.toString(S.timestampSeconds));
        p.setProperty("timestamp24Hour", Boolean.toString(S.timestamp24Hour));
        p.setProperty("timestampColor", S.timestampColor);
        p.setProperty("smoothAnimations", Boolean.toString(S.smoothAnimations));
        p.setProperty("timestampSystemMessages", Boolean.toString(S.timestampSystemMessages));
        writeNew(p);
        return p;
    }

    private static void readSettings(Properties p) {
        S.autoSprint = bool(p, "autoSprint", S.autoSprint);
        S.fullBright = bool(p, "fullBright", S.fullBright);
        S.fullBrightPercent = clamp(integer(p, "fullBrightPercent", S.fullBrightPercent), 100, 1000);
        S.autoSprintPauseWhileUsingItem = bool(p, "autoSprintPauseWhileUsingItem", S.autoSprintPauseWhileUsingItem);
        S.autoSprintAllowWater = bool(p, "autoSprintAllowWater", S.autoSprintAllowWater);
        S.timeChanger = bool(p, "timeChanger", S.timeChanger);
        S.timePreset = validTime(p.getProperty("timePreset", S.timePreset));
        S.customTimeTicks = clamp(integer(p, "customTimeTicks", S.customTimeTicks), 0, 23999);
        S.weatherChanger = bool(p, "weatherChanger", S.weatherChanger);
        S.weatherPreset = validWeather(p.getProperty("weatherPreset", S.weatherPreset));
        S.weatherVisuals = bool(p, "weatherVisuals", S.weatherVisuals);
        S.weatherIntensity = clamp(integer(p, "weatherIntensity", S.weatherIntensity), 0, 100);
        S.autoSort = bool(p, "autoSort", S.autoSort);
        S.autoSortIncludeHotbar = bool(p, "autoSortIncludeHotbar", S.autoSortIncludeHotbar);
        try {
            long mask = Long.parseLong(p.getProperty("autoSortLocked", "0"));
            S.autoSortLocked = mask >= 0 && mask < (1L << 36) ? mask : 0L;
        } catch (NumberFormatException ignored) { S.autoSortLocked = 0L; }
        S.autoSortDelay = clamp(integer(p, "autoSortDelay", 2), 1, 10);
        S.autoSortMode = validAutoSortMode(p.getProperty("autoSortMode", S.autoSortMode));
        S.timeFreeze = bool(p, "timeFreeze", S.timeFreeze);
        S.timeTransitionTicks = clamp(integer(p, "timeTransitionTicks", S.timeTransitionTicks), 0, 200);
        S.weatherRainIntensity = clamp(integer(p, "weatherRainIntensity", S.weatherRainIntensity), 0, 100);
        S.weatherThunderIntensity = clamp(integer(p, "weatherThunderIntensity", S.weatherThunderIntensity), 0, 100);
        S.weatherTransitionSpeed = clamp(integer(p, "weatherTransitionSpeed", S.weatherTransitionSpeed), 1, 100);
        S.snowWind = clamp(integer(p, "snowWind", S.snowWind), -100, 100);
        S.snowStyle = switch (p.getProperty("snowStyle", S.snowStyle)) { case "FLURRY" -> "FLURRY"; case "BLIZZARD" -> "BLIZZARD"; default -> "STEADY"; };
        S.snowDensity = clamp(integer(p, "snowDensity", S.snowDensity), 0, 150);
        S.snowRadius = clamp(integer(p, "snowRadius", S.snowRadius), 6, 24);
        S.snowFallSpeed = clamp(integer(p, "snowFallSpeed", S.snowFallSpeed), 40, 200);
        S.snowDirection = clamp(integer(p, "snowDirection", S.snowDirection), 0, 359);
        S.snowTransition = clamp(integer(p, "snowTransition", S.snowTransition), 0, 10);
        S.snowOutdoor = bool(p, "snowOutdoor", S.snowOutdoor);
        S.snowGusts = bool(p, "snowGusts", S.snowGusts);
        S.snowAdaptive = bool(p, "snowAdaptive", S.snowAdaptive);
        S.snowFrost = bool(p, "snowFrost", S.snowFrost);
        S.autoFish = bool(p, "autoFish", S.autoFish);
        S.fishRecast = bool(p, "fishRecast", S.fishRecast);
        S.fishDelay = clamp(integer(p, "fishDelay", S.fishDelay), 10, 80);
        S.autoEat = bool(p, "autoEat", S.autoEat);
        S.eatThreshold = clamp(integer(p, "eatThreshold", S.eatThreshold), 6, 18);
        S.autoSortProtectHotbar = bool(p, "autoSortProtectHotbar", S.autoSortProtectHotbar);
        S.autoSortMergeStacks = bool(p, "autoSortMergeStacks", S.autoSortMergeStacks);
        S.autoTool = bool(p, "autoTool", S.autoTool);
        S.zoom = bool(p, "zoom", S.zoom);
        S.zoomFov = clamp(integer(p, "zoomFov", S.zoomFov), 30, 90);
        S.hudCoordinates = bool(p, "hudCoordinates", S.hudCoordinates);
        S.hudFps = bool(p, "hudFps", S.hudFps);
        S.hudKeystrokes = bool(p, "hudKeystrokes", S.hudKeystrokes);
        S.hudArmor = bool(p, "hudArmor", S.hudArmor);
        S.hudItemCounter = bool(p, "hudItemCounter", S.hudItemCounter);
        S.hudWeather = bool(p, "hudWeather", S.hudWeather);
        S.hudTime = bool(p, "hudTime", S.hudTime);
        S.snowParticles = bool(p, "snowParticles", S.snowParticles);
        S.chatTimestamps = bool(p, "chatTimestamps", S.chatTimestamps);
        S.timestampSeconds = bool(p, "timestampSeconds", S.timestampSeconds);
        S.timestamp24Hour = bool(p, "timestamp24Hour", S.timestamp24Hour);
        S.timestampColor = validTimestampColor(p.getProperty("timestampColor", S.timestampColor));
        S.smoothAnimations = bool(p, "smoothAnimations", S.smoothAnimations);
        readNew(p);
        S.timestampSystemMessages = bool(p, "timestampSystemMessages", S.timestampSystemMessages);
    }

    private static boolean bool(Properties p, String key, boolean fallback) {
        return Boolean.parseBoolean(p.getProperty(key, Boolean.toString(fallback)));
    }

    private static int integer(Properties p, String key, int fallback) {
        try { return Integer.parseInt(p.getProperty(key, Integer.toString(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }


    private static String validTime(String preset) {
        return switch (preset) {
            case "DAWN", "SUNRISE", "MORNING", "NOON", "EVENING", "NIGHT", "MIDNIGHT", "CUSTOM" -> preset;
            default -> "NOON";
        };
    }

    private static String validWeather(String preset) {
        return switch (preset) {
            case "CLEAR", "RAIN", "THUNDER", "SNOW" -> preset;
            default -> "CLEAR";
        };
    }

    private static String validAutoSortMode(String mode) {
        return switch (mode) {
            case "COUNT", "STACK", "NAME", "CATEGORY", "RARITY" -> mode;
            default -> "TYPE";
        };
    }

    private static String validTimestampColor(String color) {
        return switch (color) {
            case "GRAY", "YELLOW", "AQUA" -> color;
            default -> "WHITE";
        };
    }

    private static void saveSettings() {
        try {
            Files.createDirectories(ROOT);
            try (OutputStream out = Files.newOutputStream(CONFIG_FILE)) {
                createProperties().store(out, "Настройки клиента VEXIUM");
            }
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not save VEXIUM settings", e);
        }
    }

    private static String cleanProfileName(String raw) {
        if (raw == null) return "";
        String clean = raw.trim().replaceAll("[^\\p{L}\\p{N}_-]", "_");
        if (clean.length() > 24) clean = clean.substring(0, 24);
        return clean;
    }

    private static boolean saveProfile(String rawName) {
        String name = cleanProfileName(rawName);
        if (name.isBlank()) return false;
        try {
            Files.createDirectories(PROFILES_DIR);
            Path path = PROFILES_DIR.resolve(name + ".properties");
            try (OutputStream out = Files.newOutputStream(path)) {
                createProperties().store(out, "VEXIUM profile: " + name);
            }
            saveSettings();
            refreshProfileCache();
            return true;
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not save profile " + name, e);
            return false;
        }
    }

    private static boolean loadProfile(String rawName) {
        String name = cleanProfileName(rawName);
        if (name.isBlank()) return false;
        Path path = PROFILES_DIR.resolve(name + ".properties");
        if (!Files.isRegularFile(path)) return false;
        try (InputStream in = Files.newInputStream(path)) {
            Properties p = new Properties();
            p.load(in);
            readSettings(p);
            activeProfile=name;
            saveSettings();
            refreshProfileCache();
            return true;
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not load profile " + name, e);
            return false;
        }
    }

    private static boolean deleteProfile(String rawName) {
        String name = cleanProfileName(rawName);
        if (name.isBlank()) return false;
        try {
            boolean deleted = Files.deleteIfExists(PROFILES_DIR.resolve(name + ".properties"));
            refreshProfileCache();
            return deleted;
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not delete profile " + name, e);
            return false;
        }
    }

    private static void refreshProfileCache() {
        profileCache = listProfiles();
    }

    private static List<String> listProfiles() {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(PROFILES_DIR)) return names;
        try (var stream = Files.list(PROFILES_DIR)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".properties"))
                    .map(path -> path.getFileName().toString().replaceFirst("\\.properties$", ""))
                    .sorted(Comparator.naturalOrder())
                    .forEach(names::add);
        } catch (IOException | IllegalArgumentException e) {
            LOGGER.warn("Could not list profiles", e);
        }
        return names;
    }

    private static void resetSettings() {
        MinecraftClient client = MinecraftClient.getInstance();
        restoreClientState(client);
        S.reset();
        restoreOptions(client);
        gammaOverridden = false;
        timeOverridden = false;
        weatherOverridden = false;
        timeSettingsApplied = false;
        timeTransitionActive = false;
        saveSettings();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static final class Settings {
        boolean autoSprint;
        boolean autoSprintPauseWhileUsingItem = true;
        boolean autoSprintAllowWater;
        boolean fullBright;
        int fullBrightPercent = 1000;
        boolean timeChanger;
        String timePreset = "NOON";
        int customTimeTicks = 6000;
        boolean weatherChanger;
        String weatherPreset = "CLEAR";
        boolean weatherVisuals;
        int weatherIntensity = 70;
        int weatherRainIntensity = 100;
        int weatherThunderIntensity = 100;
        int weatherTransitionSpeed = 24;
        int snowWind;
        String snowStyle = "STEADY";
        int snowDensity = 100;
        int snowRadius = 12;
        int snowFallSpeed = 100;
        int snowDirection = 0;
        int snowTransition = 3;
        boolean snowOutdoor = true;
        boolean snowGusts = true;
        boolean snowAdaptive = true;
        boolean snowFrost = false;
        boolean autoFish = false;
        boolean fishRecast = true;
        int fishDelay = 20;
        boolean autoEat = false;
        int eatThreshold = 14;
        boolean timeFreeze = true;
        int timeTransitionTicks = 40;
        boolean autoSort;
        long autoSortLocked;
        int autoSortDelay = 2;
        boolean autoSortIncludeHotbar;
        String autoSortMode = "TYPE";
        boolean autoSortProtectHotbar = true;
        boolean autoSortMergeStacks = true;
        boolean autoTool;
        boolean zoom;
        int zoomFov = 30;
        boolean hudCoordinates = true;
        boolean hudFps = true;
        boolean hudKeystrokes;
        boolean hudArmor;
        boolean hudItemCounter;
        boolean hudWeather;
        boolean hudTime;
        boolean snowParticles = true;
        boolean chatTimestamps = true;
        boolean timestampSeconds = true;
        boolean timestamp24Hour = true;
        String timestampColor = "WHITE";
        boolean timestampSystemMessages = true;
        boolean smoothAnimations = true;

        boolean customCrosshair = false;
        boolean potionHud = true;
        boolean memoryMonitor = false;
        boolean deathCoordinates = false;
        boolean fpsOptimizer = false;
        boolean particleControl = false;
        boolean entityDistanceControl = false;
        boolean soundDirectionHud = false;
        boolean screenshotManager = true;
        boolean notificationCenter = true;
        boolean visualEffects = true;
        boolean snowGround = true;
        boolean sortOnOpen = true;
        boolean protectTool = true;
        boolean durability = true;
        boolean hunger = false;
        boolean session = false;
        boolean graph = false;
        boolean fishHud = true;
        int crosshairSize = 5;
        int crosshairGap = 3;
        int snowDepth = 100;
        int foodMask = 32767;
        int foodFirst = -1;
        int toolLimit = 5;
        int alertLimit = 10;
        int hungerLimit = 6;
        int accentIndex = 0;
        int[] keys=DEFAULT_KEYS.clone();
        int[] hx=HUD_X.clone(), hy=HUD_Y.clone(), scale=new int[HUD_X.length];
        final Set<String> stars=new HashSet<>();
        { Arrays.fill(scale,100); }
        void resetNew() {
            stars.clear();
            keys=DEFAULT_KEYS.clone(); hx=HUD_X.clone(); hy=HUD_Y.clone(); Arrays.fill(scale,100);
            customCrosshair = false;
            potionHud = true;
            memoryMonitor = false;
            deathCoordinates = false;
            fpsOptimizer = false;
            particleControl = false;
            entityDistanceControl = false;
            soundDirectionHud = false;
            screenshotManager = true;
            notificationCenter = true;
            visualEffects = true;
            snowGround = true;
            sortOnOpen = true;
            protectTool = true;
            durability = true;
            hunger = false;
            session = false;
            graph = false;
            fishHud = true;
            crosshairSize = 5;
            crosshairGap = 3;
            snowDepth = 100;
            foodMask = 32767;
            foodFirst = -1;
            toolLimit = 5;
            alertLimit = 10;
            hungerLimit = 6;
            accentIndex = 0;
        }

        void reset() {
            resetNew();
            autoSprint = false;
            fullBright = false;
            fullBrightPercent = 1000;
            autoSprintPauseWhileUsingItem = true;
            autoSprintAllowWater = false;
            timeChanger = false;
            timePreset = "NOON";
            customTimeTicks = 6000;
            weatherChanger = false;
            weatherPreset = "CLEAR";
            weatherVisuals = false;
            weatherIntensity = 70;
            weatherRainIntensity = 100;
            weatherThunderIntensity = 100;
            weatherTransitionSpeed = 24;
            snowWind = 0;
            snowStyle = "STEADY";
            snowDensity = 100;
            snowRadius = 12;
            snowFallSpeed = 100;
            snowDirection = 0;
            snowTransition = 3;
            snowOutdoor = true;
            snowGusts = true;
            snowAdaptive = true;
            snowFrost = false;
            autoFish = false;
            fishRecast = true;
            fishDelay = 20;
            autoEat = false;
            eatThreshold = 14;
            timeFreeze = true;
            timeTransitionTicks = 40;
            autoSort = false;
            autoSortLocked = 0L;
            autoSortDelay = 2;
            autoSortIncludeHotbar = false;
            autoSortMode = "TYPE";
            autoSortProtectHotbar = true;
            autoSortMergeStacks = true;
            autoTool = false;
            zoom = false;
            zoomFov = 30;
            hudCoordinates = true;
            hudFps = true;
            hudKeystrokes = false;
            hudArmor = false;
            hudItemCounter = false;
            hudWeather = false;
            hudTime = false;
            snowParticles = true;
            chatTimestamps = true;
            timestampSeconds = true;
            timestamp24Hour = true;
            timestampColor = "WHITE";
            smoothAnimations = true;
            timestampSystemMessages = true;
        }
    }

    // ---------------------------------------------------------------------
    private static final Path WAYPOINT_FILE = ROOT.resolve("waypoints.properties");

    private static boolean deathRecorded;
    private static String lastDeath = "Not recorded yet";
    private static final Deque<Notice> notices = new ArrayDeque<>();
    private static final List<Waypoint> waypoints = new ArrayList<>();

    // Values captured before the performance profile is applied.
    private static boolean qualityCaptured;
    private static Boolean oldEntityShadows;
    private static CloudRenderMode oldCloudMode;
    private static ParticlesMode oldParticleMode;
    private static Integer oldWeatherRadius;
    private static Double oldEntityDistance;
    private static Boolean oldSubtitles;
    private static Boolean oldDirectionalAudio;

    private static void applyPerformanceOptions(MinecraftClient client) {
        if (client.options == null) return;
        boolean active = S.fpsOptimizer || S.particleControl || S.entityDistanceControl;
        if (active && !qualityCaptured) {
            oldEntityShadows = client.options.getEntityShadows().getValue();
            oldCloudMode = client.options.getCloudRenderMode().getValue();
            oldParticleMode = client.options.getParticles().getValue();
            oldWeatherRadius = client.options.getWeatherRadius().getValue();
            oldEntityDistance = client.options.getEntityDistanceScaling().getValue();
            qualityCaptured = true;
        }
        if (active) {
            if (S.fpsOptimizer) {
                client.options.getEntityShadows().setValue(false);
                client.options.getCloudRenderMode().setValue(CloudRenderMode.OFF);
                client.options.getParticles().setValue(snowing() ? ParticlesMode.DECREASED : ParticlesMode.MINIMAL);
                client.options.getWeatherRadius().setValue(4);
                client.options.getEntityDistanceScaling().setValue(0.65);
            } else {
                if (oldEntityShadows != null) client.options.getEntityShadows().setValue(oldEntityShadows);
                if (oldCloudMode != null) client.options.getCloudRenderMode().setValue(oldCloudMode);
                if (oldWeatherRadius != null) client.options.getWeatherRadius().setValue(oldWeatherRadius);
                if (oldEntityDistance != null) client.options.getEntityDistanceScaling().setValue(S.entityDistanceControl ? 0.7 : oldEntityDistance);
                if (S.particleControl) client.options.getParticles().setValue(ParticlesMode.DECREASED);
                else if (oldParticleMode != null) client.options.getParticles().setValue(oldParticleMode);
            }
        } else if (qualityCaptured) {
            if (oldEntityShadows != null) client.options.getEntityShadows().setValue(oldEntityShadows);
            if (oldCloudMode != null) client.options.getCloudRenderMode().setValue(oldCloudMode);
            if (oldParticleMode != null) client.options.getParticles().setValue(oldParticleMode);
            if (oldWeatherRadius != null) client.options.getWeatherRadius().setValue(oldWeatherRadius);
            if (oldEntityDistance != null) client.options.getEntityDistanceScaling().setValue(oldEntityDistance);
            qualityCaptured = false;
        }
    }

    private static void applySoundDirection(MinecraftClient client) {
        if (client.options == null) return;
        if (S.soundDirectionHud) {
            if (oldSubtitles == null) oldSubtitles = client.options.getShowSubtitles().getValue();
            if (oldDirectionalAudio == null) oldDirectionalAudio = client.options.getDirectionalAudio().getValue();
            client.options.getShowSubtitles().setValue(true);
            client.options.getDirectionalAudio().setValue(true);
        } else if (oldSubtitles != null || oldDirectionalAudio != null) {
            if (oldSubtitles != null) client.options.getShowSubtitles().setValue(oldSubtitles);
            if (oldDirectionalAudio != null) client.options.getDirectionalAudio().setValue(oldDirectionalAudio);
            oldSubtitles = null;
            oldDirectionalAudio = null;
        }
    }

    private static void renderCustomCrosshair(DrawContext context, MinecraftClient client) {
        int cx = client.getWindow().getScaledWidth() / 2;
        int cy = client.getWindow().getScaledHeight() / 2;
        int s = S.crosshairSize + S.crosshairGap;
        int gap = Math.max(1, Math.min(10, S.crosshairGap));
        int c = accent();
        context.fill(cx - s, cy - 1, cx - gap, cy + 1, c);
        context.fill(cx + gap, cy - 1, cx + s + 1, cy + 1, c);
        context.fill(cx - 1, cy - s, cx + 1, cy - gap, c);
        context.fill(cx - 1, cy + gap, cx + 1, cy + s + 1, c);
    }


    private static void saveCurrentWaypoint(MinecraftClient client) {
        if (client.player == null || client.world == null || client.hasReducedDebugInfo()) return;
        var pos = client.player.getBlockPos();
        String dimension = client.world.getRegistryKey().getValue().toString();
        String name = "Метка " + (waypoints.size() + 1);
        waypoints.add(new Waypoint(name, dimension, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
        while (waypoints.size() > 50) waypoints.remove(0);
        saveWaypoints();
        notifyUser("Сохранена " + name + " · " + pos.getX() + ", " + pos.getY() + ", " + pos.getZ());
    }

    private static void loadWaypoints() {
        waypoints.clear();
        if (!Files.isRegularFile(WAYPOINT_FILE)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(WAYPOINT_FILE)) {
            p.load(in);
            int count = Math.min(50, Math.max(0, Integer.parseInt(p.getProperty("count", "0"))));
            for (int i = 0; i < count; i++) {
                String prefix = "wp." + i + ".";
                String name = p.getProperty(prefix + "name", "Waypoint " + (i + 1));
                String dim = p.getProperty(prefix + "dimension", "minecraft:overworld");
                double x = Double.parseDouble(p.getProperty(prefix + "x", "0"));
                double y = Double.parseDouble(p.getProperty(prefix + "y", "0"));
                double z = Double.parseDouble(p.getProperty(prefix + "z", "0"));
                waypoints.add(new Waypoint(name, dim, x, y, z));
            }
        } catch (IOException | IllegalArgumentException e) {
            VexiumClient.LOGGER.warn("Could not load VEXIUM waypoints", e);
        }
    }

    private static void saveWaypoints() {
        Properties p = new Properties();
        p.setProperty("count", Integer.toString(waypoints.size()));
        for (int i = 0; i < waypoints.size(); i++) {
            Waypoint wp = waypoints.get(i);
            String prefix = "wp." + i + ".";
            p.setProperty(prefix + "name", wp.name);
            p.setProperty(prefix + "dimension", wp.dimension);
            p.setProperty(prefix + "x", Double.toString(wp.x));
            p.setProperty(prefix + "y", Double.toString(wp.y));
            p.setProperty(prefix + "z", Double.toString(wp.z));
        }
        try {
            Files.createDirectories(ROOT);
            try (OutputStream out = Files.newOutputStream(WAYPOINT_FILE)) {
                p.store(out, "VEXIUM waypoints");
            }
        } catch (IOException e) {
            VexiumClient.LOGGER.warn("Could not save VEXIUM waypoints", e);
        }
    }

    private static void notifyUser(String message) {
        notices.addFirst(new Notice(message, System.currentTimeMillis()));
        while (notices.size() > 10) notices.removeLast();
    }

    private record Waypoint(String name, String dimension, double x, double y, double z) {}
    private record Notice(String message, long createdAt) {}

    private static final int WP=0,FIND=1,SHOTS=2,NOTICES=3,SPRINT=4,ZOOM=5,PROFILE=6,SORT=7,PREVIEW=8,CANCEL=9;
    private static final String[] KEY_TITLES={"Создать метку","Поиск предметов","Галерея","Уведомления","Автобег","Приближение","Следующий профиль","Сортировать","Предпросмотр","Стоп"};
    private static final String[] KEY_IDS={"saveWaypointKey","inventorySearchKey","screenshotsKey","notificationsKey","sprintKey","zoomKey","profileKey","sortKey","previewKey","cancelKey"};
    private static final int[] DEFAULT_KEYS={80,75,295,296,-1,67,-1,82,80,88};
    private static final boolean[] pressed=new boolean[DEFAULT_KEYS.length];
    private static final int[] COLORS={0xff63d8c8,0xffb58cff,0xff75d69a,0xff85c9ff,0xffffb578,0xffff91b1};
    private static final int[] HUD_X={12,12,12,12,12,12,985,985,985,985,12,500,500,500};
    private static final int[] HUD_Y={16,100,184,268,352,436,16,480,555,655,520,965,35,135};
    private static final String[] HUD_NAMES={"Координаты","Частота кадров","Время","Погода","Предметы","Броня","Клавиши","Зелья","Память","График FPS","Сеанс","Место смерти","Рыбалка","Оповещения"};
    private static final Settings S = new Settings();
    private static int accent(){return COLORS[S.accentIndex];}
    private static String activeProfile="";
    private static final Path DEATH_FILE=ROOT.resolve("death.properties");
    private static void writeNew(Properties p) {
        p.setProperty("version","3");
        p.setProperty("favorites",String.join(",",S.stars));
                p.setProperty("extra.customCrosshair",String.valueOf(S.customCrosshair));
        p.setProperty("extra.potionHud",String.valueOf(S.potionHud));
        p.setProperty("extra.memoryMonitor",String.valueOf(S.memoryMonitor));
        p.setProperty("extra.deathCoordinates",String.valueOf(S.deathCoordinates));
        p.setProperty("extra.fpsOptimizer",String.valueOf(S.fpsOptimizer));
        p.setProperty("extra.particleControl",String.valueOf(S.particleControl));
        p.setProperty("extra.entityDistanceControl",String.valueOf(S.entityDistanceControl));
        p.setProperty("extra.soundDirectionHud",String.valueOf(S.soundDirectionHud));
        p.setProperty("extra.screenshotManager",String.valueOf(S.screenshotManager));
        p.setProperty("extra.notificationCenter",String.valueOf(S.notificationCenter));
        p.setProperty("extra.visualEffects",String.valueOf(S.visualEffects));
        p.setProperty("extra.snowGround",String.valueOf(S.snowGround));
        p.setProperty("extra.sortOnOpen",String.valueOf(S.sortOnOpen));
        p.setProperty("extra.protectTool",String.valueOf(S.protectTool));
        p.setProperty("extra.durability",String.valueOf(S.durability));
        p.setProperty("extra.hunger",String.valueOf(S.hunger));
        p.setProperty("extra.session",String.valueOf(S.session));
        p.setProperty("extra.graph",String.valueOf(S.graph));
        p.setProperty("extra.fishHud",String.valueOf(S.fishHud));
        p.setProperty("extra.crosshairSize",String.valueOf(S.crosshairSize));
        p.setProperty("extra.crosshairGap",String.valueOf(S.crosshairGap));
        p.setProperty("extra.snowDepth",String.valueOf(S.snowDepth));
        p.setProperty("extra.foodMask",String.valueOf(S.foodMask));
        p.setProperty("extra.foodFirst",String.valueOf(S.foodFirst));
        p.setProperty("extra.toolLimit",String.valueOf(S.toolLimit));
        p.setProperty("extra.alertLimit",String.valueOf(S.alertLimit));
        p.setProperty("extra.hungerLimit",String.valueOf(S.hungerLimit));
        p.setProperty("extra.accentIndex",String.valueOf(S.accentIndex));

        for(int i=0;i<S.keys.length;i++)p.setProperty("extra."+KEY_IDS[i],""+S.keys[i]);
        for(int i=0;i<S.hx.length;i++) {
            p.setProperty("hud."+i+".x",""+S.hx[i]);
            p.setProperty("hud."+i+".y",""+S.hy[i]);
            p.setProperty("hud."+i+".scale",""+S.scale[i]);
        }
    }
    private static Properties props(Path file) {
        Properties p=new Properties();
        if(Files.isRegularFile(file))try(InputStream in=Files.newInputStream(file)){p.load(in);}
        catch(IOException|IllegalArgumentException ex){LOGGER.warn("Vexium: {}",file,ex);}
        return p;
    }
    private static void readNew(Properties p) {
        boolean legacy=!"3".equals(p.getProperty("version"));
        Properties q=legacy?props(ROOT.resolve("extras.properties")):new Properties();
        for(String key:p.stringPropertyNames())if(key.startsWith("extra."))q.setProperty(key.substring(6),p.getProperty(key));
        S.customCrosshair = bool(q,"customCrosshair",false);
        S.potionHud = bool(q,"potionHud",true);
        S.memoryMonitor = bool(q,"memoryMonitor",false);
        S.deathCoordinates = bool(q,"deathCoordinates",false);
        S.fpsOptimizer = bool(q,"fpsOptimizer",false);
        S.particleControl = bool(q,"particleControl",false);
        S.entityDistanceControl = bool(q,"entityDistanceControl",false);
        S.soundDirectionHud = bool(q,"soundDirectionHud",false);
        S.screenshotManager = bool(q,"screenshotManager",true);
        S.notificationCenter = bool(q,"notificationCenter",true);
        S.visualEffects = bool(q,"visualEffects",true);
        S.snowGround = bool(q,"snowGround",true);
        S.sortOnOpen = bool(q,"sortOnOpen",true);
        S.protectTool = bool(q,"protectTool",true);
        S.durability = bool(q,"durability",true);
        S.hunger = bool(q,"hunger",false);
        S.session = bool(q,"session",false);
        S.graph = bool(q,"graph",false);
        S.fishHud = bool(q,"fishHud",true);
        S.crosshairSize = clamp(integer(q,"crosshairSize",5),2,12);
        S.crosshairGap = clamp(integer(q,"crosshairGap",3),1,10);
        S.snowDepth = clamp(integer(q,"snowDepth",100),20,150);
        S.foodMask = clamp(integer(q,"foodMask",32767),0,32767);
        S.foodFirst = clamp(integer(q,"foodFirst",-1),-1,14);
        S.toolLimit = clamp(integer(q,"toolLimit",5),1,50);
        S.alertLimit = clamp(integer(q,"alertLimit",10),1,50);
        S.hungerLimit = clamp(integer(q,"hungerLimit",6),1,18);
        S.accentIndex = clamp(integer(q,"accentIndex",0),0,5);

        if(legacy) {
            S.accentIndex=switch(q.getProperty("theme","BLUE")) {case "GREEN"->2;case "PURPLE"->1;default->0;};
            S.deathCoordinates=false;
        }
        S.stars.clear();
        for(String id:p.getProperty("favorites","").split(","))if(!id.isBlank() && !id.equals("serverMode"))S.stars.add(id);
        for(int i=0;i<S.keys.length;i++) {
            int k=integer(q,KEY_IDS[i],DEFAULT_KEYS[i]);
            S.keys[i]=k>=32&&k<=348&&k!=MENU_KEY&&k!=256?k:-1;
        }
        for(int i=0;i<S.hx.length;i++) {
            S.hx[i]=clamp(integer(p,"hud."+i+".x",HUD_X[i]),0,1000);
            S.hy[i]=clamp(integer(p,"hud."+i+".y",HUD_Y[i]),0,1000);
            S.scale[i]=clamp(integer(p,"hud."+i+".scale",100),60,180);
        }
    }
    private static boolean snowing(){return S.weatherChanger && S.weatherPreset.equals("SNOW");}
    private static boolean fragile(ItemStack a){return S.protectTool && a.isDamageable() && a.getMaxDamage()-a.getDamage()<=S.toolLimit;}
    private static boolean bound(MinecraftClient c,int id){return S.keys[id]>=32 && isKeyDown(c,S.keys[id]);}
    private static String keyName(int k){
        if(k<32)return "Нет";
        return InputUtil.fromKeyCode(new KeyInput(k,0,0)).getLocalizedText().getString().toUpperCase(Locale.ROOT);
    }
    private static String conflict(MinecraftClient c,int id,int key){
        if(key<32)return "";
        if(key==MENU_KEY||key==256)return "Клавиша меню";
        for(int i=0;i<S.keys.length;i++)if(i!=id&&(i>=SORT)==(id>=SORT)&&S.keys[i]==key)return KEY_TITLES[i];
        var input=new KeyInput(key,0,0);
        if(c.options.inventoryKey.matchesKey(input))return "Инвентарь";
        if(id<SORT)for(var b:c.options.allKeys)if(b.matchesKey(input))return Text.translatable(b.getId()).getString();
        return "";
    }
    private static void hotkeys(MinecraftClient c){
        for(int i=0;i<SORT;i++){
            boolean down=bound(c,i), fire=down&&!pressed[i];
            pressed[i]=down;
            if(!fire || c.currentScreen!=null || c.getOverlay()!=null || !c.isWindowFocused() || c.player==null || c.world==null)continue;
            switch(i){
                case WP -> saveCurrentWaypoint(c);
                case FIND -> c.setScreen(new VexiumScreen(ITEMS_SEARCH));
                case SHOTS -> {if(S.screenshotManager)c.setScreen(new VexiumScreen(GALLERY));}
                case NOTICES -> {if(S.notificationCenter)c.setScreen(new VexiumScreen(LOG));}
                case SPRINT -> {
                    S.autoSprint=!S.autoSprint;saveSettings();notifyUser(S.autoSprint?"Автобег включён":"Автобег выключен");
                }
                case PROFILE -> {nextProfile();return;}
            }
        }
    }
    private static void nextProfile(){
        if(profileCache.isEmpty()){notifyUser("Сначала сохрани профиль");return;}
        String n=profileCache.get((profileCache.indexOf(activeProfile)+1)%profileCache.size());
        notifyUser(loadProfile(n)?"Профиль · "+n:"Не удалось загрузить профиль");
    }
    private static void recordDeath(String value){
        lastDeath=value;
        try{
            Files.createDirectories(ROOT);
            Properties p=new Properties();p.setProperty("last",value);
            try(OutputStream out=Files.newOutputStream(DEATH_FILE)){p.store(out,"Vexium");}
        }catch(IOException e){LOGGER.warn("Death position",e);}
    }
    private static void restoreOptions(MinecraftClient c){
        boolean a=S.fpsOptimizer,b=S.particleControl,d=S.entityDistanceControl,f=S.soundDirectionHud;
        S.fpsOptimizer=S.particleControl=S.entityDistanceControl=S.soundDirectionHud=false;
        applyPerformanceOptions(c);applySoundDirection(c);
        S.fpsOptimizer=a;S.particleControl=b;S.entityDistanceControl=d;S.soundDirectionHud=f;
    }
    private static final int[] samples=new int[80];
    private static int sampleCursor,sessionTicks;
    private static ClientPlayerEntity previousPlayer;
    private static boolean hungry,worn;
    private static void tickTools(MinecraftClient c){
        hotkeys(c);
        if(c.player!=null && c.world!=null){applyPerformanceOptions(c);applySoundDirection(c);}
        else if(qualityCaptured || oldSubtitles!=null || oldDirectionalAudio!=null)restoreOptions(c);
        var p=c.player;
        if(p!=previousPlayer){
            previousPlayer=p;deathRecorded=hungry=worn=false;
            if(p==null){sessionTicks=sampleCursor=0;Arrays.fill(samples,0);notices.clear();}
        }
        if(p==null||c.world==null||c.isPaused())return;
        if(++sessionTicks%5==0)samples[sampleCursor++%samples.length]=c.getCurrentFps();
        if(!p.isAlive()){
            if(!deathRecorded && S.deathCoordinates && !c.hasReducedDebugInfo()){
                var pos=p.getBlockPos();
                recordDeath(pos.getX()+"  "+pos.getY()+"  "+pos.getZ()+" · "+c.world.getRegistryKey().getValue().getPath());
                notifyUser("Место смерти сохранено");
            }
            deathRecorded=true;return;
        }
        deathRecorded=false;
        boolean low=S.hunger&&!p.isCreative()&&!p.isSpectator()&&p.getHungerManager().getFoodLevel()<=S.hungerLimit;
        if(low&&!hungry)notifyUser("Мало еды · "+p.getHungerManager().getFoodLevel()+" / 20");
        hungry=low;
        ItemStack weak=ItemStack.EMPTY;
        if(S.durability)for(var slot:net.minecraft.entity.EquipmentSlot.values()){
            var a=p.getEquippedStack(slot);
            if(a.isDamageable()&&(a.getMaxDamage()-a.getDamage())*100L<=S.alertLimit*(long)a.getMaxDamage()){weak=a;break;}
        }
        if(!weak.isEmpty()&&!worn)notifyUser("Низкая прочность · "+weak.getName().getString());
        worn=!weak.isEmpty();
    }

    private static String fishing(MinecraftClient c){
        var p=c.player;
        if(p==null || p.isCreative() || p.isSpectator())return "Рыбалка · пауза";
        var rod=p.getMainHandStack();
        if(!rod.isOf(Items.FISHING_ROD))return "Возьми удочку";
        if(rod.isDamageable() && rod.getMaxDamage()-rod.getDamage()<=2)return "Удочка изношена";
        if(p.fishHook!=null && p.fishHook==reeledHook)return "Подсечка…";
        if(fishRecast)return "Заброс через "+((fishDelay+19)/20)+" с";
        return p.fishHook==null?"Забрось удочку":"Ожидание поклёвки";
    }
    private static String clock(){
        int t=sessionTicks/20;
        return String.format(Locale.ROOT,"%d:%02d:%02d",t/3600,t/60%60,t%60);
    }
    private static void fpsChart(DrawContext c,int x,int y,int w,int h){
        int max=60;
        for(int s:samples)max=Math.max(max,s);
        int prev=y+h;
        for(int i=0;i<w;i++){
            int index=(sampleCursor+i*samples.length/w)%samples.length;
            int py=y+h-samples[index]*(h-1)/max;
            c.fill(x+i,py,x+i+1,y+h+1,0x2929bfb7);
            c.fill(x+i,Math.min(py,prev),x+i+1,Math.max(py,prev)+1,accent());
            prev=py;
        }
    }
    private static boolean visible(int id,MinecraftClient c,boolean edit) {
        return switch(id){
            case 0->S.hudCoordinates&&!c.hasReducedDebugInfo();
            case 1->S.hudFps;case 2->S.hudTime;case 3->S.hudWeather;
            case 4->S.hudItemCounter;case 5->S.hudArmor;case 6->S.hudKeystrokes;
            case 7->S.potionHud&&(edit||!c.player.getStatusEffects().isEmpty());
            case 8->S.memoryMonitor;case 9->S.graph;case 10->S.session;
            case 11->S.deathCoordinates&&!c.hasReducedDebugInfo()&&(edit||!lastDeath.isBlank());
            case 12->S.autoFish&&S.fishHud;
            default->S.notificationCenter&&(edit||(!notices.isEmpty()&&System.currentTimeMillis()-notices.peek().createdAt<4200));
        };
    }
    private static String hudValue(int i,MinecraftClient c){
        var p=c.player;
        return switch(i) {
            case 0 -> "XYZ   "+p.getBlockX()+"   "+p.getBlockY()+"   "+p.getBlockZ();
            case 1 -> c.getCurrentFps()+" FPS";
            case 2 -> formatMinecraftTime((int)Math.floorMod(c.world.getTimeOfDay(),24000L));
            case 3 -> S.weatherChanger?switch(S.weatherPreset){case "SNOW"->"Снег";case "RAIN"->"Дождь";case "THUNDER"->"Гроза";default->"Ясно";}:c.world.isThundering()?"Гроза":c.world.isRaining()?"Осадки":"Ясно";
            case 4 -> {
                var a=p.getMainHandStack();int n=0;
                if(a.isEmpty())yield "Пустая рука";
                for(int j=0;j<36;j++){var b=p.getInventory().getStack(j);if(ItemStack.areItemsAndComponentsEqual(a,b))n+=b.getCount();}
                yield a.getName().getString()+" ×"+n;
            }
            case 8 -> {
                var rt=Runtime.getRuntime();yield "Память   "+((rt.totalMemory()-rt.freeMemory())>>20)+" / "+(rt.maxMemory()>>20)+" МБ";
            }
            case 10 -> "В игре   "+clock();
            case 11 -> "Место смерти   "+lastDeath;
            case 12 -> fishing(c);
            default -> HUD_NAMES[i];
        };
    }
    private record Rect(int x,int y,int w,int h){
        boolean has(double a,double b){return a>=x&&a<x+w&&b>=y&&b<y+h;}
    }
    private static Rect bounds(int i,int w,int h){
        int bw=switch(i){case 0->158;case 1,2,3->66;case 5->82;case 6->84;case 7->192;case 9->144;case 10->110;case 11,13->230;default->167;};
        int bh=switch(i){case 5->22;case 6->70;case 7->72;case 9->43;case 13->55;default->16;};
        int rw=Math.min(w,Math.round(bw*S.scale[i]*.01f)),rh=Math.min(h,Math.round(bh*S.scale[i]*.01f));
        return new Rect((w-rw)*S.hx[i]/1000,(h-rh)*S.hy[i]/1000,rw,rh);
    }
    private static void drawHud(DrawContext c,MinecraftClient mc,boolean edit){
        if(mc.player==null||mc.world==null||(!edit&&(mc.currentScreen!=null||mc.options.hudHidden)))return;
        if(!edit)renderFrost(c,mc);
        int w=c.getScaledWindowWidth(),h=c.getScaledWindowHeight();
        for(int i=0;i<HUD_NAMES.length;i++)if(visible(i,mc,edit)){
            var b=bounds(i,w,h);float scale=S.scale[i]/100f;
            int wide=(int)(b.w/scale);
            var mat=c.getMatrices();mat.pushMatrix();mat.translate(b.x,b.y);mat.scale(scale,scale);
            if(edit){
                c.fill(0,0,wide,(int)(b.h/scale),0xCF111722);
                c.fill(0,0,wide,1,accent());
                c.drawText(mc.textRenderer,mc.textRenderer.trimToWidth(HUD_NAMES[i]+" "+S.scale[i]+"%",wide-6),3,4,0xfff2f6fc,false);
            }else if(i==6){
                var k=mc.options;
                drawExtendedKey(c,mc,"W",28,0,k.forwardKey.isPressed());
                drawExtendedKey(c,mc,"A",0,25,k.leftKey.isPressed());
                drawExtendedKey(c,mc,"S",28,25,k.backKey.isPressed());
                drawExtendedKey(c,mc,"D",56,25,k.rightKey.isPressed());
                drawExtendedKey(c,mc,"JUMP",0,50,k.jumpKey.isPressed());
                drawExtendedKey(c,mc,"SHIFT",42,50,k.sneakKey.isPressed());
            }else if(i==13){
                int y=0;
                for(var notice:notices){
                    long age=System.currentTimeMillis()-notice.createdAt;
                    if(age>=4200 || y>=54)break;
                    float a=S.smoothAnimations?clamp01(Math.min(age/180f,(4200-age)/300f)):1;
                    if(a>.04f){
                        int dx=Math.round(10*(1-a));
                        String msg=mc.textRenderer.trimToWidth(notice.message,wide-20);
                        int left=(wide-mc.textRenderer.getWidth(msg))/2;
                        c.fill(left-6,y+dx,wide-left+6,y+dx+16,(Math.round(222*a)<<24)|0x111722);
                        c.drawText(mc.textRenderer,msg,left,y+dx+4,(Math.round(255*a)<<24)|0xf2f6fc,false);
                    }
                    y+=18;
                }
            }else if(i==7){
                int row=0;
                for(var e:mc.player.getStatusEffects()){
                    int t=e.getDuration()/20;
                    String tm=e.isInfinite()?"∞":String.format(Locale.ROOT,"%d:%02d",t/60,t%60);
                    c.fill(0,row,wide,row+13,0xbc111722);
                    c.drawText(mc.textRenderer,mc.textRenderer.trimToWidth(e.getEffectType().value().getName().getString(),wide-51),4,row+2,0xffe6eef7,false);
                    c.drawText(mc.textRenderer,tm,wide-44,row+2,accent(),false);
                    if((row+=14)>=70)break;
                }
            }else if(i==5){
                int x=3;
                for(var slot:List.of(net.minecraft.entity.EquipmentSlot.HEAD,net.minecraft.entity.EquipmentSlot.CHEST,net.minecraft.entity.EquipmentSlot.LEGS,net.minecraft.entity.EquipmentSlot.FEET)){
                    var a=mc.player.getEquippedStack(slot);
                    if(!a.isEmpty()){c.drawItem(a,x,2);c.drawStackOverlay(mc.textRenderer,a,x,2);}x+=20;
                }
            }else if(i==9){
                c.fill(0,0,wide,43,0xbb111722);
                c.drawText(mc.textRenderer,"FPS   "+mc.getCurrentFps(),5,4,accent(),false);
                fpsChart(c,4,15,wide-8,24);
            }else{
                var text=mc.textRenderer.trimToWidth(hudValue(i,mc),wide-10);
                int len=mc.textRenderer.getWidth(text)+10,left=(wide-len)*S.hx[i]/1000;
                c.fill(left,0,left+len,16,0xb3111722);
                c.drawTextWithShadow(mc.textRenderer,text,left+5,4,0xffeef4fc);
            }
            mat.popMatrix();
        }
    }

    private static final class HudEditor extends Screen {
        final Screen back;
        int moving=-1,ox,oy;
        HudEditor(Screen parent){super(Text.literal("Редактор HUD"));back=parent;}
        @Override public boolean shouldPause(){return false;}
        @Override public void render(DrawContext c,int mx,int my,float delta){
            c.fill(0,0,width,height,0x65070f1b);
            String tip="Перетащи панель · Колесо — размер · Esc — готово";
            c.drawCenteredTextWithShadow(textRenderer,textRenderer.trimToWidth(tip,width-8),width/2,height-12,0xffd0e3ed);
            drawHud(c,client,true);
            int i=at(mx,my);
            if(i>=0)c.drawTooltip(textRenderer,Text.literal(HUD_NAMES[i]+" · "+S.scale[i]+"%"),mx,my);
        }
        int at(double x,double y){
            if(client.player!=null&&client.world!=null)for(int i=HUD_X.length-1;i>=0;i--)
                if(visible(i,client,true)&&bounds(i,width,height).has(x,y))return i;
            return -1;
        }
        @Override public boolean mouseClicked(Click k,boolean dbl){
            if(k.button()!=0)return false;
            moving=at(k.x(),k.y());if(moving<0)return false;
            Rect b=bounds(moving,width,height);ox=(int)k.x()-b.x;oy=(int)k.y()-b.y;return true;
        }
        @Override public boolean mouseDragged(Click k,double dx,double dy){
            if(moving<0)return false;
            Rect b=bounds(moving,width,height);
            S.hx[moving]=clamp((int)((k.x()-ox)*1000/Math.max(1,width-b.w)),0,1000);
            S.hy[moving]=clamp((int)((k.y()-oy)*1000/Math.max(1,height-b.h)),0,1000);return true;
        }
        @Override public boolean mouseReleased(Click k){moving=-1;return true;}
        @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
            int i=at(x,y);if(i<0)return false;
            S.scale[i]=clamp(S.scale[i]+(int)Math.signum(dy)*5,60,180);return true;
        }
        @Override public void removed(){saveSettings();}
        @Override public void close(){client.setScreen(back);}
    }

    private static final int HOME=0,MOVE=1,VIDEO=2,WORLD=3,SNOW=4,ITEMS=5,HUD=6,CHAT=7,TOOLS=8,CONFIG=9,
        HELP=10,SEARCH=11,KEYS=12,FOOD_PAGE=13,POINTS=14,ITEMS_SEARCH=15,GALLERY=16,LOG=17,PROFILES=18;
    private static final class VexiumScreen extends Screen {
        static final int PANEL=0xff111722,SIDE=0xff151d29,CARD=0xff1c2633,CARD_HOVER=0xff263447,
            WHITE=0xfff2f6fc,MUTED=0xffa4b5c8,LINE=0xff303d4f,INK=0xff0c131e;
        static final String[] PAGES={"Главная","Движение","Графика","Мир","Снег","Инвентарь","HUD","Чат","Сервисы","Настройки",
            "Помощь","Поиск модулей","Клавиши","Выбор еды","Метки","Поиск предметов","Галерея","Уведомления","Профили"};
        static final String[] EN={"Home","Movement","Visuals","World","Snow Studio","Inventory","HUD","Chat","Tools","Settings"};
        enum Kind {SWITCH,RANGE,ACTION,NOTE,SECTION,SNOW,TIME,PERF,BAG,IMAGE}
        record Row(Kind kind,int pos,int h,String id,String name,String hint,String value,boolean on,
                   int num,int lo,int hi,int step,IntConsumer change,Runnable run){}
        final List<Row> rows=new ArrayList<>();
        final Map<String,Float> motions=new HashMap<>();
        final int[] offsets=new int[PAGES.length];
        final Deque<Integer> history=new ArrayDeque<>();
        TextFieldWidget field;
        int page,from,px,py,pw,ph,left,right,top,bottom,side,navStep,head,scroll,total,barY,barH,barGrab;
        int waiting=-1,hoverSinceX,hoverSinceY;
        boolean compact,dragBar,collect,dirty;
        Row dragging;
        float view,dt,indicator=-1;
        long last,opened,changed,hoverStart,messageEnd;
        String hover="",status="",pending="",query="",profile="основной",inventoryQuery="";
        int selectedShot;
        List<Path> photos=List.of();
        final Picture picture=new Picture();
        VexiumScreen(){this(HOME);}
        VexiumScreen(int page){super(Text.literal("VEXIUM 3.0.1"));this.page=page;opened=last=changed=System.nanoTime();}
        @Override public boolean shouldPause(){return false;}
        @Override protected void init(){
            layout();
            field=new TextFieldWidget(textRenderer,left,top,Math.max(60,right-left),18,Text.literal("Ввод"));
            field.setMaxLength(60);addDrawableChild(field);
            field.setChangedListener(value->{
                if(page==SEARCH)query=value;
                if(page==ITEMS_SEARCH)inventoryQuery=value;
                if(page==PROFILES)profile=value;
                if(page==SEARCH||page==ITEMS_SEARCH){scroll=0;view=0;}
                pending="";
            });
            prepare();
        }
        void layout(){
            pw=Math.min(980,width-(width<480?8:24));ph=Math.min(660,height-(height<330?8:24));
            compact=pw<490||ph<355;
            px=(width-pw)/2;py=(height-ph)/2;
            head=compact?33:51;
            side=clamp(pw/5,76,176);
            left=px+side+(compact?6:14);right=px+pw-(compact?9:17);
            top=py+head+(compact?6:12);bottom=py+ph-(compact?18:24);
            navStep=Math.min(42,(ph-head-6)/10);
            if(inputPage())top+=24;
        }
        boolean inputPage(){return page==SEARCH||page==ITEMS_SEARCH||page==PROFILES;}
        int totalScroll(){return Math.max(0,total-(bottom-top));}
        void prepare(){
            layout();
            waiting=-1;pending="";dragging=null;dragBar=false;hover="";
            field.setVisible(inputPage());field.setMaxLength(page==PROFILES?24:60);
            field.setText(page==SEARCH?query:page==ITEMS_SEARCH?inventoryQuery:page==PROFILES?profile:"");
            field.setPlaceholder(Text.literal(page==PROFILES?"Название профиля":page==SEARCH?"Найти модуль…":"Название предмета…"));
            setFocused(inputPage()?field:null);field.setFocused(inputPage());
            if(page==GALLERY){photos=Picture.files();selectedShot=clamp(selectedShot,0,Math.max(0,photos.size()-1));}
            if(page==PROFILES)refreshProfileCache();
            changed=System.nanoTime();scroll=offsets[page];view=scroll;build();
        }
        void go(int p){
            if(p==page){scroll=0;return;}
            if(p>=HELP)history.push(page);else history.clear();
            switchTo(p);
        }
        void switchTo(int p){
            if(dirty)commit();
            if(page==GALLERY)picture.release(client);
            offsets[page]=scroll;page=p;prepare();
        }
        void back(){if(!history.isEmpty())switchTo(history.pop());else close();}
        @Override public void removed(){if(dirty)commit();picture.release(client);}
        void commit(){saveSettings();dirty=false;}
        void message(String v){status=v;messageEnd=System.nanoTime()+2700000000L;}
        void confirm(String key,Runnable action){
            if(pending.equals(key)&&System.nanoTime()<messageEnd){pending="";action.run();}
            else{pending=key;message("Нажми ещё раз для подтверждения");}
        }
        void row(Kind k,String id,String title,String hint,String value,boolean on,Runnable run){
            int h=switch(k){
                case SECTION->compact?18:23;case NOTE->compact?21:26;
                case SNOW,TIME,PERF,BAG->compact?64:86;
                case IMAGE->clamp(bottom-top-48,78,265);
                default->compact?30:41;
            };
            rows.add(new Row(k,total,h,id,title,hint,value,on,0,0,0,0,null,run));total+=h+(compact?4:6);
        }
        void title(String name){if(!collect)row(Kind.SECTION,"",name,"","",false,null);}
        void note(String name){if(!collect)row(Kind.NOTE,"",name,name,"",false,null);}
        void scene(Kind k){if(!collect)row(k,"","","","",false,null);}
        void action(String name,String hint,String value,Runnable run){
            if(!collect)row(Kind.ACTION,"",name,hint,value,false,run);
        }
        void link(String name,String hint,int p){action(name,hint,"Открыть ›",()->go(p));}
        void flag(String id,String name,String hint,boolean state,Runnable change){
            if(collect){
                if(page==HOME&&!S.stars.contains(id))return;
                if(page==SEARCH&&!(name+" "+id+" "+hint+" "+PAGES[from]+" "+EN[from]).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT).trim()))return;
            }
            row(Kind.SWITCH,id,name,collect?PAGES[from]+" · "+hint:hint,"",state,change);
        }
        void range(String name,int n,int lo,int hi,int step,String unit,IntConsumer change){
            if(collect)return;
            int h=compact?31:39;
            rows.add(new Row(Kind.RANGE,total,h,"",name,"Перетащи ползунок или нажми − / +",n+unit,false,n,lo,hi,step,change,null));
            total+=h+(compact?4:6);
        }
        void choice(String name,String hint,String now,String ids,String labels,Consumer<String> update){
            if(collect)return;
            String[] values=ids.split(" "),names=labels.split("[|]");
            int i=Math.max(0,Arrays.asList(values).indexOf(now));
            action(name,hint+" · нажатие меняет выбор",names[i]+" ›",()->update.accept(values[(i+1)%values.length]));
        }
        void build(){
            rows.clear();total=0;collect=false;
            if(page==HOME||page==SEARCH){
                if(page==HOME){
                    scene(Kind.PERF);
                    title("БЫСТРЫЙ ДОСТУП");
                    link("Студия снега","Ветер, метель и покров",SNOW);
                    link("Студия времени","Небо, часы и погода",WORLD);
                    link("Профили",activeProfile.isEmpty()?"Сохранить или выбрать настройки":activeProfile,PROFILES);
                    title("ИЗБРАННОЕ");
                }
                int start=rows.size();
                collect=true;
                for(from=1;from<=CONFIG;from++)section(from);
                collect=false;
                if(rows.size()==start)note(page==HOME?"Нажми звезду у модуля, чтобы добавить его сюда":"Совпадений нет");
            }else section(page);
            scroll=clamp(scroll,0,totalScroll());view=Math.min(view,totalScroll());
        }

        void section(int p){
            switch(p){
                case MOVE->{
                    title("ДВИЖЕНИЕ И КАМЕРА");
                    flag("AutoSprint","Автобег","Обычный бег при движении вперёд",S.autoSprint,()->S.autoSprint=!S.autoSprint);
                    flag("sprintUse","Пауза с предметом","При еде и использовании предметов",S.autoSprintPauseWhileUsingItem,()->S.autoSprintPauseWhileUsingItem=!S.autoSprintPauseWhileUsingItem);
                    flag("sprintWater","Бег в воде","Разрешить при касании воды",S.autoSprintAllowWater,()->S.autoSprintAllowWater=!S.autoSprintAllowWater);
                    flag("AutoTool","Подбор инструмента","Выбор в быстром доступе при добыче",S.autoTool,()->S.autoTool=!S.autoTool);
                    flag("protectTool","Беречь инструменты","Пропускать изношенные при автовыборе",S.protectTool,()->S.protectTool=!S.protectTool);
                    range("Запас прочности",S.toolLimit,1,50,1," ед.",v->S.toolLimit=v);
                    flag("Zoom","Приближение","Удерживай "+keyName(S.keys[ZOOM]),S.zoom,()->S.zoom=!S.zoom);
                    range("Угол обзора",S.zoomFov,30,90,1,"°",v->S.zoomFov=v);
                    link("Назначить клавиши","Автобег, зум и другие действия",KEYS);
                }
                case VIDEO->{
                    scene(Kind.PERF);
                    flag("FullBright","Полная яркость","При выключении возвращает яркость",S.fullBright,()->S.fullBright=!S.fullBright);
                    range("Яркость",S.fullBrightPercent,100,1000,25,"%",v->S.fullBrightPercent=v);
                    title("ПРОИЗВОДИТЕЛЬНОСТЬ");
                    flag("FPS Optimizer","Экономия ресурсов","Снижает дальность, тени и частицы",S.fpsOptimizer,()->S.fpsOptimizer=!S.fpsOptimizer);
                    flag("Particle Control","Меньше частиц",S.fpsOptimizer?"Управляет экономия ресурсов":"Умеренное снижение",S.particleControl,()->S.particleControl=!S.particleControl);
                    flag("Entity Distance","Дальность существ",S.fpsOptimizer?"Управляет экономия ресурсов":"Сократить до 70%",S.entityDistanceControl,()->S.entityDistanceControl=!S.entityDistanceControl);
                    flag("Sound Direction","Направление звука","Субтитры и направленный звук",S.soundDirectionHud,()->S.soundDirectionHud=!S.soundDirectionHud);
                    flag("weatherVisuals","Сила погоды","Общая интенсивность осадков",S.weatherVisuals,()->S.weatherVisuals=!S.weatherVisuals);
                    range("Интенсивность",S.weatherIntensity,0,100,1,"%",v->S.weatherIntensity=v);
                }
                case WORLD->{
                    scene(Kind.TIME);
                    flag("Time Changer","Локальное время","Влияет только на твою картинку",S.timeChanger,()->S.timeChanger=!S.timeChanger);
                    choice("Время суток","Выбери положение солнца",S.timePreset,"DAWN SUNRISE MORNING NOON EVENING NIGHT MIDNIGHT CUSTOM","Рассвет|Восход|Утро|Полдень|Закат|Сумерки|Полночь|Своё",v->S.timePreset=v);
                    range("Часы · "+formatMinecraftTime(S.customTimeTicks),S.customTimeTicks,0,23999,1," т.",v->{S.customTimeTicks=v;S.timePreset="CUSTOM";});
                    flag("timeFreeze","Остановить часы","Сохранять выбранное время",S.timeFreeze,()->S.timeFreeze=!S.timeFreeze);
                    range("Смена времени",S.timeTransitionTicks,0,200,5," т.",v->S.timeTransitionTicks=v);
                    flag("Weather Changer","Локальная погода","Видна только тебе",S.weatherChanger,()->S.weatherChanger=!S.weatherChanger);
                    choice("Погода","Режим осадков",S.weatherPreset,"CLEAR RAIN THUNDER SNOW","Ясно|Дождь|Гроза|Снег",v->{S.weatherPreset=v;S.weatherChanger=true;});
                    link("Студия снега","Настроить снегопад и покров",SNOW);
                    range("Скорость перехода",S.weatherTransitionSpeed,1,100,1,"%",v->S.weatherTransitionSpeed=v);
                    range("Дождь",S.weatherRainIntensity,0,100,1,"%",v->{S.weatherRainIntensity=v;S.weatherVisuals=true;});
                    range("Гроза",S.weatherThunderIntensity,0,100,1,"%",v->{S.weatherThunderIntensity=v;S.weatherVisuals=true;});
                }
                case SNOW->{
                    scene(Kind.SNOW);
                    flag("snow","Снежная погода","В обычном мире, только на клиенте",snowing(),()->{boolean enable=!snowing();S.weatherChanger=enable;S.weatherPreset="SNOW";});
                    choice("Снегопад","Меняет плотность и толщину",S.snowStyle,"FLURRY STEADY BLIZZARD","Лёгкий|Ровный|Метель",v->S.snowStyle=v);
                    flag("snowParticles","Снежинки","Ближний и дальний слои",S.snowParticles,()->S.snowParticles=!S.snowParticles);
                    flag("snowGround","Снежный покров","Постепенное накопление без блоков",S.snowGround,()->S.snowGround=!S.snowGround);
                    range("Толщина покрова",S.snowDepth,20,150,5,"%",v->S.snowDepth=v);
                    range("Плотность",S.snowDensity,0,150,5,"%",v->S.snowDensity=v);
                    range("Радиус",S.snowRadius,6,24,1," м",v->S.snowRadius=v);
                    range("Скорость падения",S.snowFallSpeed,40,200,5,"%",v->S.snowFallSpeed=v);
                    range("Ветер",S.snowWind,-100,100,5,"%",v->S.snowWind=v);
                    range("Направление",S.snowDirection,0,359,1,"°",v->S.snowDirection=v);
                    range("Плавность",S.snowTransition,0,10,1," с",v->S.snowTransition=v);
                    flag("snowOutdoor","Под открытым небом","Не создавать снежинки в доме",S.snowOutdoor,()->S.snowOutdoor=!S.snowOutdoor);
                    flag("snowGusts","Порывы ветра","Лёгкие завихрения вблизи",S.snowGusts,()->S.snowGusts=!S.snowGusts);
                    flag("snowAdaptive","Адаптивное качество","Снижает число частиц и радиус при низком FPS",S.snowAdaptive,()->S.snowAdaptive=!S.snowAdaptive);
                    flag("snowFrost","Иней","Холодный оттенок по краям экрана",S.snowFrost,()->S.snowFrost=!S.snowFrost);
                    flag("visualEffects","Холодные тени","Голубой оттенок на снегу",S.visualEffects,()->S.visualEffects=!S.visualEffects);
                    action("Сбросить снег","Вернуть исходные параметры","Сброс",()->confirm("snow",()->{
                        S.snowStyle="STEADY";S.snowDepth=S.snowDensity=S.snowFallSpeed=100;S.snowRadius=12;
                        S.snowWind=S.snowDirection=0;S.snowTransition=3;S.snowOutdoor=S.snowGround=S.snowParticles=S.snowGusts=S.snowAdaptive=S.visualEffects=true;S.snowFrost=false;
                    }));
                }
                case ITEMS->{
                    scene(Kind.BAG);
                    flag("AutoSort","Сортировка","В инвентаре игрока · "+keyName(S.keys[SORT]),S.autoSort,()->S.autoSort=!S.autoSort);
                    flag("sortOnOpen","При открытии","Выключи для ручного запуска",S.sortOnOpen,()->S.sortOnOpen=!S.sortOnOpen);
                    choice("Порядок","Сначала выбранная группа",S.autoSortMode,"TYPE CATEGORY RARITY COUNT STACK NAME","Тип|Категория|Редкость|Всего|Стопка|Имя",v->S.autoSortMode=v);
                    flag("sortHotbar","Быстрый доступ","Включить девять нижних ячеек",S.autoSortIncludeHotbar&&!S.autoSortProtectHotbar,()->{
                        S.autoSortIncludeHotbar=!S.autoSortIncludeHotbar||S.autoSortProtectHotbar;S.autoSortProtectHotbar=!S.autoSortIncludeHotbar;
                    });
                    flag("sortMerge","Объединять стопки","Только с одинаковыми свойствами",S.autoSortMergeStacks,()->S.autoSortMergeStacks=!S.autoSortMergeStacks);
                    range("Интервал",S.autoSortDelay,1,10,1," т.",v->S.autoSortDelay=v);
                    action("Снять закрепления","Закрепить · "+keyName(S.keys[PREVIEW])+" и ЛКМ по ячейке",""+Long.bitCount(S.autoSortLocked),()->confirm("unlock",()->S.autoSortLocked=0));
                    link("Найти предмет","Поиск по инвентарю",ITEMS_SEARCH);
                    title("РЫБАЛКА И ПИТАНИЕ");
                    flag("AutoFish","Авторыбалка",biteUnavailable?"Недоступна в этой версии":"Первый заброс вручную",S.autoFish,()->{S.autoFish=!S.autoFish&&!biteUnavailable;fishRecast=false;});
                    flag("fishHud","Статус рыбалки","Поклёвка и повторный заброс",S.fishHud,()->S.fishHud=!S.fishHud);
                    flag("fishRecast","Повторный заброс","После успешной подсечки",S.fishRecast,()->{S.fishRecast=!S.fishRecast;fishRecast=false;});
                    range("Задержка",S.fishDelay,10,80,5," т.",v->S.fishDelay=v);
                    flag("AutoEat","Автопитание","Еда из быстрого доступа",S.autoEat,()->{S.autoEat=!S.autoEat;if(!S.autoEat)finishEating(client);});
                    range("Начать есть при",S.eatThreshold,6,18,1," / 20",v->S.eatThreshold=v);
                    link("Выбор еды","Разрешённые продукты и приоритет",FOOD_PAGE);
                }
                case FOOD_PAGE->{
                    action("Сначала есть","Далее — выбранная ячейка и соседние",S.foodFirst<0?"По порядку":FOOD[S.foodFirst].getName().getString(),()->{
                        int n=S.foodFirst;do{n=(n+2)%(FOOD.length+1)-1;}while(n>=0&&(S.foodMask&(1<<n))==0);S.foodFirst=n;
                    });
                    for(int i=0;i<FOOD.length;i++){
                        int j=i;
                        flag("food"+j,FOOD[i].getName().getString(),S.foodFirst==i?"В приоритете":"Разрешить для автопитания",(S.foodMask&(1<<j))!=0,()->{S.foodMask^=1<<j;if(S.foodFirst==j)S.foodFirst=-1;});
                    }
                }
                case HUD->{
                    linkEditor();
                    flag("hudCoordinates","Координаты","Учитывают ограничения мира",S.hudCoordinates,()->S.hudCoordinates=!S.hudCoordinates);
                    flag("hudFps","Счётчик FPS","Текущая частота кадров",S.hudFps,()->S.hudFps=!S.hudFps);
                    flag("graph","График FPS","Изменения за 20 игровых секунд",S.graph,()->S.graph=!S.graph);
                    flag("session","Таймер сеанса","Игровое время после входа",S.session,()->S.session=!S.session);
                    flag("hudKeystrokes","Клавиши","Движение, прыжок и приседание",S.hudKeystrokes,()->S.hudKeystrokes=!S.hudKeystrokes);
                    flag("hudArmor","Броня","Твоя экипировка и износ",S.hudArmor,()->S.hudArmor=!S.hudArmor);
                    flag("hudItemCounter","Счётчик предметов","Предмет в руке и его количество",S.hudItemCounter,()->S.hudItemCounter=!S.hudItemCounter);
                    flag("hudWeather","Погода","Текущая локальная погода",S.hudWeather,()->S.hudWeather=!S.hudWeather);
                    flag("hudTime","Часы","Игровое время",S.hudTime,()->S.hudTime=!S.hudTime);
                    flag("potionHud","Эффекты зелий","Название и оставшееся время",S.potionHud,()->S.potionHud=!S.potionHud);
                    flag("memoryMonitor","Память","Использование памяти Java",S.memoryMonitor,()->S.memoryMonitor=!S.memoryMonitor);
                    flag("Death Coordinates","Место смерти","Выключение останавливает запись",S.deathCoordinates,()->S.deathCoordinates=!S.deathCoordinates);
                    action("Очистить место смерти","Удалить сохранённые координаты","Очистить",()->confirm("death",()->recordDeath("")));
                    flag("customCrosshair","Свой прицел","Цвет выбранной темы",S.customCrosshair,()->S.customCrosshair=!S.customCrosshair);
                    range("Размер прицела",S.crosshairSize,2,12,1,"",v->S.crosshairSize=v);
                    range("Зазор",S.crosshairGap,1,10,1,"",v->S.crosshairGap=v);
                    action("Сбросить панели","Исходные позиции и масштаб","Сброс",()->confirm("layout",()->{S.hx=HUD_X.clone();S.hy=HUD_Y.clone();Arrays.fill(S.scale,100);}));
                }
                case CHAT->{
                    flag("chatTimestamps","Время сообщений","Местное время перед текстом",S.chatTimestamps,()->S.chatTimestamps=!S.chatTimestamps);
                    flag("timestampSystemMessages","Системные сообщения","Добавлять время к сообщениям игры",S.timestampSystemMessages,()->S.timestampSystemMessages=!S.timestampSystemMessages);
                    flag("timestampSeconds","Секунды","Показывать секунды в чате",S.timestampSeconds,()->S.timestampSeconds=!S.timestampSeconds);
                    flag("timestamp24Hour","Формат 24 часа","Выключи для AM и PM",S.timestamp24Hour,()->S.timestamp24Hour=!S.timestamp24Hour);
                    choice("Цвет времени","Цвет метки",S.timestampColor,"WHITE GRAY YELLOW AQUA","Белый|Серый|Жёлтый|Бирюза",v->S.timestampColor=v);
                }
                case TOOLS->{
                    link("Метки","Сохранённые координаты",POINTS);
                    link("Галерея","Последние снимки экрана",GALLERY);
                    link("Уведомления","История текущего сеанса",LOG);
                    link("Клавиши","Назначения и конфликты",KEYS);
                    link("Поиск предметов","Содержимое инвентаря",ITEMS_SEARCH);
                    flag("notificationCenter","Оповещения","Плавные уведомления на экране",S.notificationCenter,()->S.notificationCenter=!S.notificationCenter);
                    flag("screenshotManager","Клавиша галереи","Открыть по "+keyName(S.keys[SHOTS]),S.screenshotManager,()->S.screenshotManager=!S.screenshotManager);
                    flag("Durability Alert","Износ вещей","Предупреждать об износе снаряжения",S.durability,()->S.durability=!S.durability);
                    range("Остаток прочности",S.alertLimit,1,50,1,"%",v->S.alertLimit=v);
                    flag("Hunger Alert","Голод","Предупреждать о низкой сытости",S.hunger,()->S.hunger=!S.hunger);
                    range("Сытость",S.hungerLimit,1,18,1," / 20",v->S.hungerLimit=v);
                }
                case CONFIG->{
                    link("Профили","Сохранение и быстрая загрузка",PROFILES);
                    link("Клавиши","Изменить назначение",KEYS);
                    flag("smoothAnimations","Плавные анимации","Переходы, переключатели и эффекты",S.smoothAnimations,()->S.smoothAnimations=!S.smoothAnimations);
                    action("Цвет интерфейса","Нажми для смены темы",new String[]{"Бирюза","Сирень","Мята","Небо","Персик","Роза"}[S.accentIndex],()->S.accentIndex=(S.accentIndex+1)%COLORS.length);
                    action("Сбросить настройки","Сохранённые профили останутся","Сброс",()->confirm("reset",()->{resetSettings();activeProfile="";message("Настройки сброшены");}));
                }
                case PROFILES->{
                    action("Сохранить","Введи имя в поле выше","Записать",()->{
                        String n=cleanProfileName(profile);
                        Runnable save=()->{boolean ok=saveProfile(n);if(ok)activeProfile=n;message(ok?"Сохранено · "+n:"Проверь имя и доступ к файлу");};
                        if(profileCache.contains(n))confirm("save"+n,save);else save.run();
                    });
                    action("Следующий профиль","Быстрое переключение",keyName(S.keys[PROFILE]),()->{
                        if(profileCache.isEmpty()){message("Сначала сохрани профиль");return;}
                        String name=profileCache.get((profileCache.indexOf(activeProfile)+1)%profileCache.size());
                        if(loadProfile(name)){field.setText(name);message("Профиль · "+name);}
                        else message("Ошибка загрузки");
                    });
                    for(String n:profileCache){
                        action(n,n.equals(activeProfile)?"Последний выбранный":"Нажми, чтобы загрузить","Загрузить",()->{if(loadProfile(n)){field.setText(n);message("Загружен · "+n);}else message("Ошибка загрузки");});
                    }
                    action("Удалить по имени","Имя из поля ввода","Удалить",()->confirm("del"+profile,()->{
                        boolean ok=deleteProfile(profile);if(ok&&activeProfile.equals(cleanProfileName(profile)))activeProfile="";message(ok?"Удалено":"Файл не найден");
                    }));
                }
                case KEYS->{
                    note("Esc — отмена · Backspace — снять");
                    for(int i=0;i<S.keys.length;i++){
                        int j=i;
                        if(i==SORT)title("В ИНВЕНТАРЕ");
                        String clash=conflict(client,i,S.keys[i]);
                        action(KEY_TITLES[i],clash.isBlank()?"Нажми и выбери клавишу":"Совпадение · "+clash,waiting==i?"Нажми…":keyName(S.keys[i]),()->waiting=j);
                    }
                }
                case ITEMS_SEARCH->{
                    if(client.player==null){note("Сначала открой мир");break;}
                    int count=0;
                    for(int i=0;i<36;i++){
                        ItemStack a=client.player.getInventory().getStack(i);
                        if(a.isEmpty())continue;
                        String n=a.getName().getString();
                        if(n.toLowerCase(Locale.ROOT).contains(inventoryQuery.toLowerCase(Locale.ROOT).trim())){
                            note((i<9?"Панель "+(i+1):"Слот "+(i-8))+"   "+n+" ×"+a.getCount());count++;
                        }
                    }
                    if(count==0)note("Предметы не найдены");
                }
                case POINTS->{
                    if(client.hasReducedDebugInfo()){note("Мир скрывает координаты");break;}
                    action("Новая метка","Текущее положение","Сохранить",()->{saveCurrentWaypoint(client);message("Меток · "+waypoints.size());});
                    for(var a:waypoints)action(a.name+"   "+(int)Math.floor(a.x)+" "+(int)a.y+" "+(int)Math.floor(a.z),a.dimension,"Удалить",()->confirm(a.toString(),()->{waypoints.remove(a);saveWaypoints();}));
                }
                case LOG->{
                    action("История уведомлений","До 10 последних событий","Очистить",()->notices.clear());
                    for(var n:notices)note(Instant.ofEpochMilli(n.createdAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))+"   "+n.message);
                }
                case GALLERY->{
                    if(photos.isEmpty()){note("В папке screenshots пока пусто");break;}
                    scene(Kind.IMAGE);
                    action((selectedShot+1)+" / "+photos.size(),photos.get(selectedShot).getFileName().toString(),"Далее ›",()->selectedShot=(selectedShot+1)%photos.size());
                    for(int i=0;i<photos.size();i++){int j=i;action(photos.get(i).getFileName().toString(),"Открыть снимок",i==selectedShot?"✓":"›",()->{selectedShot=j;scroll=0;});}
                }
                case HELP->{
                    title("VEXIUM 3.0.1");
                    note("Правый Shift — открыть и закрыть меню");
                    note("Звезда у переключателя — в избранное");
                    note("Наведи курсор для полной подсказки");
                    note("Поиск понимает AutoSort и «Сортировка»");
                    link("Найти модуль","Введи название функции",SEARCH);
                    link("Снег","Включи погоду и покров под открытым небом",SNOW);
                    title("ИНВЕНТАРЬ");
                    note("Еда и удочка — в панели быстрого доступа");
                    note("В инвентаре закрой книгу рецептов");
                    note(keyName(S.keys[PREVIEW])+" — просмотр · ЛКМ — закрепить");
                    note(keyName(S.keys[SORT])+" — сортировка · "+keyName(S.keys[CANCEL])+" — остановить");
                    note("20 игровых тактов ≈ 1 секунда");
                    link("Настроить клавиши","Полный список действий",KEYS);
                    linkEditor();
                }
            }
        }
        void linkEditor(){action("Редактор HUD","ЛКМ — двигать, колесо — масштаб","Открыть ›",()->{
            if(client.player!=null&&client.world!=null)client.setScreen(new HudEditor(this));else message("Открой мир");
        });}

        static int mix(int a,int b,float t){
            t=clamp01(t);int c=0;
            for(int i=0;i<32;i+=8)c|=Math.round(((a>>>i)&255)*(1-t)+((b>>>i)&255)*t)<<i;
            return c;
        }
        void text(DrawContext c,String s,int x,int y,int max,int color){
            if(max<5)return;
            if(textRenderer.getWidth(s)>max)s=textRenderer.trimToWidth(s,Math.max(0,max-6))+"…";
            c.drawTextWithShadow(textRenderer,s,x,y,color);
        }
        void center(DrawContext c,String s,int x,int y,int w,int color){
            s=textRenderer.trimToWidth(s,Math.max(w-4,0));
            c.drawCenteredTextWithShadow(textRenderer,s,x+w/2,y,color);
        }
        float motion(String id,float to){
            float old=motions.getOrDefault(id,to);
            float n=S.smoothAnimations?old+(to-old)*(1-(float)Math.exp(-dt*20)):to;
            motions.put(id,n);return n;
        }
        static boolean hit(double x,double y,int a,int b,int w,int h){return x>=a&&x<a+w&&y>=b&&y<b+h;}
        int tabStart(){return px+(compact?56:side);}
        int tabW(){return (px+pw-tabStart()-(compact?31:47))/3-3;}
        int tabY(){return py+(compact?5:10);}
        int tabH(){return head-(compact?10:20);}
        int navY(int i){return py+head+3+i*navStep;}
        int activeNav(){return page<10?page:page==FOOD_PAGE?ITEMS:page==PROFILES||page==KEYS?CONFIG:TOOLS;}
        int rowY(Row r){return top+r.pos-Math.round(view);}
        int track(){return right-left-54;}
        void button(DrawContext c,int x,int y,int w,int h,String s,boolean on,boolean over){
            c.fill(x,y,x+w,y+h,on?accent():LINE);
            c.fill(x+1,y+1,x+w-1,y+h-1,on?mix(CARD,accent(),.18f):over?CARD_HOVER:CARD);
            if(on)c.fill(x+2,y+2,x+w-2,y+3,accent());
            center(c,s,x,y+(h-8)/2,w,on?accent():WHITE);
        }
        @Override public void render(DrawContext c,int mx,int my,float delta){
            long now=System.nanoTime();dt=clamp01((now-last)*1e-9f);last=now;
            layout();build();
            float open=S.smoothAnimations?clamp01((now-opened)/220000000f):1;
            float slide=S.smoothAnimations?clamp01((now-changed)/155000000f):1;
            view+= (scroll-view)*(S.smoothAnimations&&!dragBar?1-(float)Math.exp(-dt*21):1);
            c.fill(0,0,width,height,Math.round(184*open)<<24);
            c.fill(px-2,py-2,px+pw+2,py+ph+2,0xdf080e15);
            c.fill(px,py,px+pw,py+ph,PANEL);
            c.fill(px,py,px+(int)(pw*open),py+2,accent());
            c.fill(px,py+head,px+side,py+ph,SIDE);
            text(c,"VEXIUM",px+(compact?6:13),py+(compact?13:12),tabStart()-px-9,accent());
            if(!compact)text(c,"3.0.1  /  1.21.11",px+13,py+29,side-16,MUTED);
            String[] tabs={"Главная","Настройка","Помощь"};
            for(int i=0;i<3;i++){
                int x=tabStart()+i*(tabW()+3);
                button(c,x,tabY(),tabW(),tabH(),tabs[i],(page==HOME?0:page==HELP?2:1)==i,hit(mx,my,x,tabY(),tabW(),tabH()));
            }
            button(c,px+pw-26,tabY(),21,tabH(),"×",false,hit(mx,my,px+pw-26,tabY(),21,tabH()));
            for(int i=0;i<10;i++){
                int y=navY(i);boolean sel=activeNav()==i&&page!=HELP&&page!=SEARCH;
                boolean over=hit(mx,my,px+3,y,side-6,navStep-1);
                c.fill(px+4,y,px+side-4,y+navStep-2,mix(SIDE,CARD_HOVER,motion("nav"+i,sel?1:over?.6f:0)));
                text(c,PAGES[i],px+(compact?8:15),y+(navStep-10)/2,side-(compact?11:20),sel?WHITE:MUTED);
            }
            if(page!=HELP&&page!=SEARCH){
                indicator=motion("indicator",navY(activeNav()));
                c.fill(px+4,(int)indicator,px+6,(int)indicator+navStep-2,accent());
            }
            if(inputPage()){
                field.setX(left);field.setY(top-24);field.setWidth(right-left);
            }
            c.fill(left,top,right,bottom,0xff131b27);
            c.enableScissor(left,top,right,bottom);
            var matrix=c.getMatrices();matrix.pushMatrix();matrix.translate(0,Math.round(7*(1-slide)*(1-slide)));
            String tip="";
            for(Row r:rows){
                int y=rowY(r);
                if(y>=bottom||y+r.h<=top)continue;
                boolean over=hit(mx,my,left,y,right-left,r.h)&&my>=top&&my<bottom;
                drawRow(c,r,y,over,mx);
                if(over&&!r.hint.isBlank())tip=r.name.equals(r.hint)?r.hint:r.name+" · "+r.hint;
            }
            matrix.popMatrix();c.disableScissor();
            if(totalScroll()>0){
                int vh=bottom-top;barH=Math.max(14,vh*vh/total);barY=top+Math.round((vh-barH)*view/totalScroll());
                c.fill(right+2,top,right+5,bottom,LINE);c.fill(right+2,barY,right+5,barY+barH,accent());
            }
            int base=bottom+3;
            text(c,now<messageEnd?status:page==HOME?"VEXIUM   /   "+clock():PAGES[page],left,base+2,right-left-59,now<messageEnd?accent():MUTED);
            button(c,right-54,base,54,compact?13:17,history.isEmpty()?"Поиск":"Назад",false,hit(mx,my,right-54,base,54,17));
            super.render(c,mx,my,delta);
            if(!hover.equals(tip)){hover=tip;hoverStart=now;}
            if(!tip.isBlank() && dragging==null && now-hoverStart>420000000L)
                showHint(c,tip,mx,my,S.smoothAnimations?clamp01((now-hoverStart-420000000L)/145000000f):1f);
        }
        void showHint(DrawContext c,String tip,int mx,int my,float t){
            int max=Math.min(240,width-32),w=0;
            if(t<.04f||max<16)return;
            List<String> lines=new ArrayList<>();
            while(!tip.isEmpty() && lines.size()<Math.max(1,(height-24)/11)){
                String line=textRenderer.trimToWidth(tip,max);
                if(line.isEmpty())break;
                int gap=line.lastIndexOf(' ');
                if(gap>0 && line.length()<tip.length() && tip.charAt(line.length())!=' ')line=line.substring(0,gap);
                lines.add(line);
                w=Math.max(w,textRenderer.getWidth(line));
                tip=tip.substring(line.length()).stripLeading();
            }
            t=1-(1-t)*(1-t);
            int h=lines.size()*11+10;
            int x=clamp(mx+10,5,width-w-21),y=my+16+h<height?my+13:my-h-9;
            y=clamp(y+Math.round(4*(1-t)),4,height-h-4);
            c.fill(x,y,x+w+16,y+h,mix(0x000e1724,0xfa0e1724,t));
            c.fill(x,y,x+2,y+h,mix(accent()&0xffffff,accent(),t));
            int color=mix(WHITE&0xffffff,WHITE,t);
            for(String line:lines){text(c,line,x+8,y+6,w,color);y+=11;}
        }
        void drawRow(DrawContext c,Row r,int y,boolean over,int mx){
            int w=right-left,h=r.h,mid=y+(h-8)/2;
            if(r.kind==Kind.SECTION||r.kind==Kind.NOTE){
                text(c,r.name,left+6,mid,w-10,r.kind==Kind.SECTION?accent():MUTED);return;
            }
            if(r.kind==Kind.SNOW||r.kind==Kind.TIME||r.kind==Kind.PERF||r.kind==Kind.BAG||r.kind==Kind.IMAGE){
                sceneArt(c,r.kind,y,h,w);return;
            }
            c.fill(left,y,right,y+h,over?CARD_HOVER:CARD);
            c.fill(left,y,right,y+1,LINE);
            if(r.kind==Kind.RANGE){
                int ty=y+h-11,tx=left+27;
                text(c,r.name,left+8,y+5,w-70,WHITE);
                text(c,r.value,right-8-textRenderer.getWidth(r.value),y+5,64,accent());
                c.fill(tx,ty,tx+track(),ty+3,LINE);
                int ix=tx+Math.round(track()*(r.num-r.lo)/(float)(r.hi-r.lo));
                c.fill(tx,ty,ix,ty+3,accent());c.fill(ix-2,ty-3,ix+3,ty+6,WHITE);
                center(c,"−",left,ty-3,23,WHITE);center(c,"+",right-23,ty-3,23,WHITE);return;
            }
            boolean sw=r.kind==Kind.SWITCH;
            int reserve=sw?54:Math.min(w/2,textRenderer.getWidth(r.value)+19);
            int start=left+(sw?23:9),available=right-start-reserve-4;
            text(c,r.name,start,y+(compact?4:8),available,WHITE);
            text(c,r.hint,start,y+(compact?17:24),available,MUTED);
            if(sw){
                center(c,S.stars.contains(r.id)?"★":"☆",left,mid,22,S.stars.contains(r.id)?0xffffd78b:MUTED);
                float t=motion(r.id,r.on?1:0);
                int x=right-46,ty=mid-4;
                c.fill(x,ty,x+38,ty+16,mix(0xff3a4758,mix(PANEL,accent(),.65f),t));
                int pos=x+2+Math.round(22*t);
                c.fill(pos,ty+2,pos+12,ty+14,mix(0xffafbfce,WHITE,t));
            }else text(c,r.value,right-reserve+7,mid,reserve-11,accent());
        }
        private SortPlan demo;
        private long demoAt;
        void sceneArt(DrawContext c,Kind k,int y,int h,int w){
            if(k==Kind.IMAGE){picture.draw(client,c,photos.get(selectedShot),left,y,w,h);return;}
            double sec=S.smoothAnimations?(System.nanoTime()-opened)*1e-9:0;
            int day=(int)timeValue(S.timePreset);
            float light=clamp01((float)(.45+.7*Math.cos((day-6000)*Math.PI/12000)));
            int sky=k==Kind.TIME?mix(0xff111934,0xff4789b7,light):0xff152a40;
            int horizon=k==Kind.TIME?mix(mix(0xff1a2c51,0xffe69160,clamp01(1-Math.abs(light-.45f)*2.1f)),0xffb3def4,light):0xff285275;
            for(int i=0;i<h;i+=2)c.fill(left,y+i,right,y+i+2,mix(sky,horizon,i/(float)h));
            if(k==Kind.PERF){
                fpsChart(c,left+4,y+h/2,w-8,h/2-5);
                text(c,"VEXIUM   /   "+client.getCurrentFps()+" FPS",left+10,y+9,w-18,WHITE);
                text(c,"В игре"+"   ·   "+clock(),left+10,y+23,w-18,MUTED);
            }else if(k==Kind.BAG){
                if(client.player!=null&&(demo==null||System.nanoTime()-demoAt>250000000L)){
                    ItemStack[] a=new ItemStack[36];
                    for(int i=0;i<36;i++)a[i]=client.player.getInventory().getStack((i+9)%36).copy();
                    demo=new SortPlan(a);demoAt=System.nanoTime();
                }
                text(c,"ИНВЕНТАРЬ   /   "+S.autoSortMode,left+8,y+6,w-13,WHITE);
                if(demo!=null)for(int j=0;j<18;j++){
                    int x=left+(w-162)/2+j%9*18,ty=y+21+j/9*18;
                    c.fill(x,ty,x+17,ty+17,0x990c131e);
                    if(!demo.result[j].isEmpty())c.drawItem(demo.result[j],x,ty);
                }
            }else{
                boolean snow=k==Kind.SNOW;
                if(!snow){
                    boolean night=day>=13000&&day<23000;
                    if(night)for(int i=0;i<32;i++){int x=left+(i*157)%w,sy=y+4+(i*47)%(h/2);c.fill(x,sy,x+1,sy+1,0xffbddeff);}
                    double arc=Math.floorMod(day+(night?-13000:1000),24000)/(night?10000.0:14000.0);
                    int x=left+6+(int)((w-12)*arc),sy=y+h-18-(int)((h-34)*Math.sin(arc*Math.PI));
                    c.fill(x-5,sy-5,x+5,sy+5,night?0xffe0ecff:0xffffde8e);
                }
                for(int i=0;i<w;i+=3){
                    int sy=y+h-9-(int)(5*Math.sin(i*.065)+4*Math.sin(i*.14));
                    c.fill(left+i,sy,Math.min(right,left+i+3),y+h,0xff192e43);
                    if(snow&&S.snowGround)c.fill(left+i,sy-1,Math.min(right,left+i+3),sy+1+S.snowDepth/35,0xffdaeeff);
                }
                if(snow&&S.snowParticles){
                    int n=(int)(S.snowDensity*(S.snowStyle.equals("BLIZZARD")?.65:S.snowStyle.equals("FLURRY")?.18:.38));
                    double rad=Math.toRadians(S.snowDirection),wind=S.snowWind*.55;
                    for(int i=0;i<n;i++){
                        double layer=.55+(i%3)*.35;
                        double gust=S.snowGusts?Math.sin(sec*1.6+i*.1)*4:0;
                        double dx=sec*wind*(Math.cos(rad)+.35*Math.sin(rad))+gust;
                        int x=left+Math.floorMod((int)(i*83+layer*dx),w-3);
                        int yy=y+Math.floorMod((int)(i*41+sec*layer*S.snowFallSpeed*.26),h-3);
                        int size=1+i%3;
                        c.fill(x,yy,x+size,yy+size,i%3==0?0x75b3dcff:0xcdebfbff);
                    }
                }
                int box=Math.min(w-14,compact?117:152);
                c.fill(left+7,y+10,left+box,y+h-10,0xcf112132);
                text(c,snow?"СТУДИЯ СНЕГА":"ВРЕМЯ СУТОК",left+14,y+h/2-12,box-18,0xffcbecff);
                String sub=snow?switch(S.snowStyle){case "FLURRY"->"Лёгкий снег";case "BLIZZARD"->"Метель";default->"Ровный снег";}:formatMinecraftTime(day);
                text(c,sub,left+14,y+h/2+4,box-18,WHITE);
            }
            c.fill(left,y,right,y+2,k==Kind.SNOW?0xff9cddf8:accent());
        }

        void setRange(Row r,double mx){
            double f=Math.max(0,Math.min(1,(mx-left-27)/track()));
            int v=r.lo+(int)Math.round(f*(r.hi-r.lo)/r.step)*r.step;
            r.change.accept(clamp(v,r.lo,r.hi));dirty=true;demo=null;
        }
        @Override public boolean mouseClicked(Click k,boolean dbl){
            if(k.button()!=0)return super.mouseClicked(k,dbl);
            double x=k.x(),y=k.y();waiting=-1;
            if(hit(x,y,px+pw-26,tabY(),21,tabH())){close();return true;}
            for(int i=0;i<3;i++)if(hit(x,y,tabStart()+i*(tabW()+3),tabY(),tabW(),tabH())){
                go(i==0?HOME:i==1?MOVE:HELP);return true;
            }
            for(int i=0;i<10;i++)if(hit(x,y,px,navY(i),side,navStep)){go(i);return true;}
            if(hit(x,y,right-54,bottom+3,54,17)){if(history.isEmpty())go(SEARCH);else back();return true;}
            if(inputPage()&&field.isMouseOver(x,y))return super.mouseClicked(k,dbl);
            setFocused(null);field.setFocused(false);
            if(totalScroll()>0&&hit(x,y,right,top,9,bottom-top)){
                dragBar=true;barGrab=y>=barY&&y<barY+barH?(int)y-barY:barH/2;
                scrollAt(y);return true;
            }
            if(!hit(x,y,left,top,right-left,bottom-top))return false;
            for(Row r:rows)if(hit(x,y,left,rowY(r),right-left,r.h)){
                if(r.kind==Kind.RANGE){
                    if(x<left+23||x>=right-23){
                        r.change.accept(clamp(r.num+(x<left+23?-1:1)*r.step,r.lo,r.hi));commit();
                    }else{dragging=r;setRange(r,x);}
                }else if(r.kind==Kind.SWITCH&&x<left+22){
                    if(!S.stars.add(r.id))S.stars.remove(r.id);
                    message(S.stars.contains(r.id)?"Добавлено в избранное":"Убрано из избранного");commit();
                }else if(r.run!=null){
                    int oldPage=page;r.run.run();
                    if(oldPage==page&&client.currentScreen==this&&(r.kind==Kind.SWITCH||r.kind==Kind.ACTION))commit();
                }
                demo=null;build();return true;
            }
            return true;
        }
        void scrollAt(double y){
            scroll=clamp((int)((y-top-barGrab)*totalScroll()/Math.max(1,bottom-top-barH)),0,totalScroll());view=scroll;
        }
        @Override public boolean mouseDragged(Click k,double dx,double dy){
            if(dragBar){scrollAt(k.y());return true;}
            if(dragging!=null){setRange(dragging,k.x());return true;}
            return super.mouseDragged(k,dx,dy);
        }
        @Override public boolean mouseReleased(Click k){
            if(dragging!=null||dragBar){dragging=null;dragBar=false;if(dirty)commit();return true;}
            return super.mouseReleased(k);
        }
        @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
            if(dragging!=null)return true;
            scroll=clamp(scroll-(int)Math.round(dy*(compact?34:47)),0,totalScroll());return true;
        }
        @Override public boolean keyPressed(KeyInput key){
            int k=key.key();
            if(waiting>=0){
                if(k==GLFW.GLFW_KEY_ESCAPE){waiting=-1;return true;}
                int n=k==GLFW.GLFW_KEY_BACKSPACE?-1:k;
                if(n!=-1&&(n<32||n>348))return true;
                String collision=conflict(client,waiting,n);
                if(!collision.isEmpty()){message("Уже занято · "+collision);return true;}
                S.keys[waiting]=n;waiting=-1;commit();message("Клавиша сохранена");return true;
            }
            if(k==GLFW.GLFW_KEY_ESCAPE){back();return true;}
            if(k==MENU_KEY)return true;
            if(k==GLFW.GLFW_KEY_F&&(key.modifiers()&GLFW.GLFW_MOD_CONTROL)!=0){go(SEARCH);return true;}
            if(field.isFocused()&&inputPage())return super.keyPressed(key);
            if(k==GLFW.GLFW_KEY_HOME){scroll=0;return true;}
            if(k==GLFW.GLFW_KEY_END){scroll=totalScroll();return true;}
            if(k==GLFW.GLFW_KEY_PAGE_UP||k==GLFW.GLFW_KEY_PAGE_DOWN){
                scroll=clamp(scroll+(k==GLFW.GLFW_KEY_PAGE_UP?-1:1)*(bottom-top),0,totalScroll());return true;
            }
            return super.keyPressed(key);
        }
    }

    // Load only the selected screenshot. Decode on a worker and upload on the render thread.
    private static final class Picture {
        static final Identifier ID=Identifier.of("vexium","gallery/selected");
        int ww,hh;
        Path wanted;
        CompletableFuture<NativeImage> job;
        boolean ready,failed;
        static List<Path> files(){
            Path dir=FabricLoader.getInstance().getGameDir().resolve("screenshots");
            if(!Files.isDirectory(dir))return List.of();
            try(var f=Files.list(dir)){
                return f.filter(p->Files.isRegularFile(p)&&p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                        .sorted(Comparator.comparingLong((Path p)->p.toFile().lastModified()).reversed()).limit(24).toList();
            }catch(IOException|UncheckedIOException ex){LOGGER.warn("Screenshot list",ex);return List.of();}
        }
        static NativeImage read(Path file){
            try(var input=new java.io.BufferedInputStream(Files.newInputStream(file))){
                if(Files.size(file)>67108864L)return null;
                input.mark(32);
                var header=new java.io.DataInputStream(input);
                if(header.readLong()!=0x89504E470D0A1A0AL || header.readInt()!=13 || header.readInt()!=0x49484452)return null;
                int w=header.readInt(),h=header.readInt();
                if(w<1||h<1||(long)w*h>36000000L)return null;
                input.reset();
                try(NativeImage img=NativeImage.read(input)){
                    double scale=Math.min(1,1024.0/Math.max(w,h));
                    var out=new NativeImage(Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),false);
                    try{img.resizeSubRectTo(0,0,img.getWidth(),img.getHeight(),out);return out;}
                    catch(RuntimeException e){out.close();throw e;}
                }
            }catch(IOException|RuntimeException ex){LOGGER.warn("Screenshot preview",ex);return null;}
        }
        void release(MinecraftClient client){
            if(job!=null){job.thenAccept(img->{if(img!=null)img.close();});job=null;}
            if(ready)client.getTextureManager().destroyTexture(ID);
            ready=failed=false;wanted=null;
        }
        void draw(MinecraftClient client,DrawContext c,Path file,int x,int y,int w,int h){
            if(!file.equals(wanted)){
                release(client);wanted=file;job=CompletableFuture.supplyAsync(()->read(file));
            }
            if(job!=null&&job.isDone()){
                NativeImage im=job.getNow(null);job=null;
                if(im==null)failed=true;
                else{
                    ww=im.getWidth();hh=im.getHeight();
                    client.getTextureManager().registerTexture(ID,new NativeImageBackedTexture(()->"Vexium preview",im));
                    ready=true;
                }
            }
            c.fill(x,y,x+w,y+h,0xff0a1018);
            if(!ready){c.drawCenteredTextWithShadow(client.textRenderer,failed?"Не удалось открыть PNG":"Загрузка…",x+w/2,y+h/2,0xffbacee0);return;}
            float f=Math.min(w/(float)ww,h/(float)hh);
            int sw=Math.max(1,(int)(ww*f)),sh=Math.max(1,(int)(hh*f));
            c.drawTexture(RenderPipelines.GUI_TEXTURED,ID,x+(w-sw)/2,y+(h-sh)/2,0,0,sw,sh,ww,hh,ww,hh);
        }
    }

}
