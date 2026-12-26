package com.example.autototem.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Client-only AutoTotem for Minecraft 1.21.11 with Mojang mappings.
 * Uses ordinary inventory click handling; it does not modify packets or bypass server checks.
 */
public class AutoTotemClient implements ClientModInitializer {

    private static final String MOD_ID = "autototem";
    private static final int OFFHAND_SWAP_BUTTON = 40;

    private static KeyMapping openMenuKey;
    private static KeyMapping toggleKey;

    private static boolean enabled = true;
    private static boolean hotbarFirst = true;
    private static int retryDelayTicks = 2;
    private static int cooldownTicks = 0;

    private static final int[] DELAY_OPTIONS = {1, 2, 4, 8};

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("autototem.properties");
    }

    @Override
    public void onInitializeClient() {
        loadSettings();

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath(MOD_ID, "controls")
        );

        openMenuKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.autototem.open_menu",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_O,
                category
        ));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.autototem.toggle",
                InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_P,
                category
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openMenuKey.consumeClick()) {
                if (client.screen == null) {
                    client.setScreen(new AutoTotemScreen());
                }
            }

            while (toggleKey.consumeClick()) {
                if (client.screen == null) {
                    enabled = !enabled;
                    cooldownTicks = 0;
                    saveSettings();
                    if (client.player != null) {
                        client.player.displayClientMessage(
                                Component.literal("AutoTotem: " + (enabled ? "ВКЛ" : "ВЫКЛ")), true
                        );
                    }
                }
            }

            tickAutoTotem(client);
        });
    }

    private static void tickAutoTotem(Minecraft client) {
        if (!enabled || client.player == null || client.level == null
                || client.gameMode == null || client.screen != null) {
            return;
        }

        if (cooldownTicks > 0) {
            cooldownTicks--;
            return;
        }

        var player = client.player;

        // Nothing to do when a Totem is already equipped in the offhand.
        if (player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
            return;
        }

        // Search the preferred section first, then the other section.
        if (hotbarFirst) {
            if (tryInventoryRange(client, 0, 9)) return;
            tryInventoryRange(client, 9, 36);
        } else {
            if (tryInventoryRange(client, 9, 36)) return;
            tryInventoryRange(client, 0, 9);
        }
    }

    /** Searches player inventory indexes [start, end) and requests a normal offhand swap. */
    private static boolean tryInventoryRange(Minecraft client, int start, int end) {
        var player = client.player;

        for (int inventoryIndex = start; inventoryIndex < end; inventoryIndex++) {
            if (!player.getInventory().getItem(inventoryIndex).is(Items.TOTEM_OF_UNDYING)) {
                continue;
            }

            // Player inventory menu slots: hotbar 0-8 maps to 36-44; main inventory 9-35 stays unchanged.
            int menuSlot = inventoryIndex < 9 ? inventoryIndex + 36 : inventoryIndex;

            client.gameMode.handleInventoryMouseClick(
                    player.containerMenu.containerId,
                    menuSlot,
                    OFFHAND_SWAP_BUTTON,
                    ClickType.SWAP,
                    player
            );

            // A short configurable retry delay avoids sending repeated clicks every frame/tick.
            cooldownTicks = retryDelayTicks;
            return true;
        }

        return false;
    }

    private static int countTotems() {
        if (Minecraft.getInstance().player == null) return 0;

        var player = Minecraft.getInstance().player;
        int count = 0;

        if (player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
            count += player.getOffhandItem().getCount();
        }

        for (int i = 0; i < 36; i++) {
            var stack = player.getInventory().getItem(i);
            if (stack.is(Items.TOTEM_OF_UNDYING)) {
                count += stack.getCount();
            }
        }

        return count;
    }

    private static String statusText() {
        Minecraft client = Minecraft.getInstance();

        if (!enabled) return "Статус: выключен";
        if (client.player == null) return "Статус: ожидание мира";
        if (client.player.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
            return "Статус: тотем уже во второй руке";
        }
        if (countTotems() > 0) return "Статус: тотем найден, ожидание перемещения";
        return "Статус: тотемов в инвентаре нет";
    }

    private static String delayLabel() {
        return "Интервал повтора: " + retryDelayTicks + " тик.";
    }

    private static void loadSettings() {
        Properties properties = new Properties();
        Path path = configPath();

        if (Files.isRegularFile(path)) {
            try (InputStream input = Files.newInputStream(path)) {
                properties.load(input);
            } catch (IOException exception) {
                System.err.println("[AutoTotem] Не удалось прочитать настройки: " + exception.getMessage());
            }
        }

        enabled = Boolean.parseBoolean(properties.getProperty("enabled", "true"));
        hotbarFirst = Boolean.parseBoolean(properties.getProperty("hotbarFirst", "true"));

        try {
            retryDelayTicks = Integer.parseInt(properties.getProperty("retryDelayTicks", "2"));
        } catch (NumberFormatException ignored) {
            retryDelayTicks = 2;
        }

        retryDelayTicks = Math.max(1, Math.min(20, retryDelayTicks));
    }

    private static void saveSettings() {
        Properties properties = new Properties();
        properties.setProperty("enabled", Boolean.toString(enabled));
        properties.setProperty("hotbarFirst", Boolean.toString(hotbarFirst));
        properties.setProperty("retryDelayTicks", Integer.toString(retryDelayTicks));

        Path path = configPath();
        try {
            Files.createDirectories(path.getParent());
            try (OutputStream output = Files.newOutputStream(path)) {
                properties.store(output, "AutoTotem client settings");
            }
        } catch (IOException exception) {
            System.err.println("[AutoTotem] Не удалось сохранить настройки: " + exception.getMessage());
        }
    }

    private static final class AutoTotemScreen extends Screen {

        private AutoTotemScreen() {
            super(Component.literal("AutoTotem — Панель управления"));
        }

        @Override
        protected void init() {
            int left = this.width / 2 - 130;
            int top = this.height / 2 - 105;
            int buttonWidth = 236;

            this.addRenderableWidget(Button.builder(enabledLabel(), button -> {
                enabled = !enabled;
                cooldownTicks = 0;
                button.setMessage(enabledLabel());
                saveSettings();
            }).bounds(left + 12, top + 36, buttonWidth, 20).build());

            this.addRenderableWidget(Button.builder(priorityLabel(), button -> {
                hotbarFirst = !hotbarFirst;
                button.setMessage(priorityLabel());
                saveSettings();
            }).bounds(left + 12, top + 62, buttonWidth, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(delayLabel()), button -> {
                int nextIndex = 0;
                for (int i = 0; i < DELAY_OPTIONS.length; i++) {
                    if (DELAY_OPTIONS[i] == retryDelayTicks) {
                        nextIndex = (i + 1) % DELAY_OPTIONS.length;
                        break;
                    }
                }
                retryDelayTicks = DELAY_OPTIONS[nextIndex];
                button.setMessage(Component.literal(delayLabel()));
                saveSettings();
            }).bounds(left + 12, top + 88, buttonWidth, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Закрыть"), button -> this.onClose())
                    .bounds(left + 12, top + 174, buttonWidth, 20).build());
        }

        private static Component enabledLabel() {
            return Component.literal("AutoTotem: " + (enabled ? "ВКЛ" : "ВЫКЛ"));
        }

        private static Component priorityLabel() {
            return Component.literal("Приоритет: " + (hotbarFirst ? "хотбар" : "основной инвентарь"));
        }

        @Override
        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            this.renderBackground(graphics, mouseX, mouseY, partialTick);

            int left = this.width / 2 - 130;
            int top = this.height / 2 - 105;

            graphics.fill(left, top, left + 260, top + 210, 0xE61A1E28);
            graphics.fill(left, top, left + 260, top + 28, 0xFF30394A);
            graphics.drawCenteredString(this.font, "AutoTotem", this.width / 2, top + 9, 0xFFFFFFFF);
            graphics.drawCenteredString(this.font, statusText(), this.width / 2, top + 119, 0xFFE6EAF2);
            graphics.drawCenteredString(this.font, "Меню: O    Вкл./выкл.: P", this.width / 2, top + 139, 0xFFB8C2D6);
            graphics.drawCenteredString(this.font, "Настройки сохраняются автоматически", this.width / 2, top + 153, 0xFF9BA8BE);

            super.render(graphics, mouseX, mouseY, partialTick);
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }
}
