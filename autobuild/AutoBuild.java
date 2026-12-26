package dev.autobuild;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.GlowLichenBlock;
import net.minecraft.block.LadderBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.TripwireHookBlock;
import net.minecraft.block.VineBlock;
import net.minecraft.block.WallHangingSignBlock;
import net.minecraft.block.WallSignBlock;
import net.minecraft.block.WallTorchBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexRendering;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.server.MinecraftServer;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.block.BedBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.item.Item;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.world.GameMode;
import net.minecraft.world.RaycastContext;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.lwjgl.glfw.GLFW;

/**
 * AutoBuild, Fabric / Yarn 1.21.11, Java 21. Single client entrypoint.
 * All live world, player, render and inventory access happens on the client thread.
 * IO owns the file queue. Immutable snapshots cross the thread boundary.
 */
public final class AutoBuild implements ClientModInitializer {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_SELECTION_BLOCKS = 16_384, MAX_BLUEPRINT_OFFSET = 60_000_000;
    private static final long MAX_BLUEPRINT_FILE_BYTES = 8L * 1024 * 1024;
    private static final Path ROOT_DIR = FabricLoader.getInstance().getConfigDir().resolve("autobuild");
    private static final Path BLUEPRINT_DIR = ROOT_DIR.resolve("blueprints");
    private static final Path ACTIVE_BLUEPRINT = ROOT_DIR.resolve("active-blueprint.json");
    private static final Path RESUME_FILE = ROOT_DIR.resolve("resume.json");
    private static final Path SETTINGS = ROOT_DIR.resolve("settings.json");
    private static final Direction[] HORIZONTAL_DIRECTIONS = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};
    private static final Direction[] SIDES = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST, Direction.UP};
    private static final BlockRotation[] TURNS = {BlockRotation.NONE, BlockRotation.CLOCKWISE_90,
            BlockRotation.CLOCKWISE_180, BlockRotation.COUNTERCLOCKWISE_90};
    private static KeyBinding startKey,pauseKey,previewKey,pos1Key,pos2Key,saveKey,loadKey,originKey,menuKey;
    private static BlockPos selectionOne,selectionTwo;
    private static String selectionWorldKey = "", status = "F6 и F7 — углы, F8 — сохранить, F9 — открыть";
    private static String activeWorld = "";
    private static boolean running, busy, dirty, navigationKeysCaptured;
    private static long tick, lastWrite, session, nextAction;
    private static int fileRevision;
    private static List<Path> files = List.of();
    private static Job job;
    private static Options options = new Options();
    private static final class Options {
        boolean ghosts = true, walk = true, jump = true, supports = true, supply = true, green = true;
        int distance = 48, interval = 8;
        void normalize() {
            distance = Math.clamp(distance, 16, 96);
            interval = Math.clamp(interval, 5, 30);
        }
        Options copy() {
            Options o = new Options();
            o.ghosts = ghosts; o.walk = walk; o.jump = jump; o.supports = supports;
            o.supply = supply; o.green = green; o.distance = distance; o.interval = interval;
            return o;
        }
    }

    @Override public void onInitializeClient() {
        startKey = key("Старт / продолжить", GLFW.GLFW_KEY_B);
        pauseKey = key("Пауза", GLFW.GLFW_KEY_H);
        previewKey = key("Фантомы", GLFW.GLFW_KEY_J);
        pos1Key = key("Первый угол", GLFW.GLFW_KEY_F6);
        pos2Key = key("Второй угол", GLFW.GLFW_KEY_F7);
        saveKey = key("Сохранить область", GLFW.GLFW_KEY_F8);
        loadKey = key("Чертежи", GLFW.GLFW_KEY_F9);
        originKey = key("Привязать", GLFW.GLFW_KEY_G);
        menuKey = key("Панель", GLFW.GLFW_KEY_M);
        ClientTickEvents.END_CLIENT_TICK.register(AutoBuild::onTick);
        WorldRenderEvents.AFTER_ENTITIES.register(AutoBuild::renderGhosts);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, c) -> leave(c));
        ClientLifecycleEvents.CLIENT_STOPPING.register(c -> {
            leave(c);
            IO.shutdown();
        });
        boot();
    }
    private static KeyBinding key(String name, int code) {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding("AutoBuild • " + name,
                InputUtil.Type.KEYSYM, code, KeyBinding.Category.MISC));
    }
    private static void leave(MinecraftClient c) {
        session++;
        stopControls(c);
        selectionOne = selectionTwo = null;
        selectionWorldKey = activeWorld = "";
        Ghosts.clear();
        // Drain queued writes even if the user closed the game just after pressing H.
        if (!IO.isShutdown()) {
            if (!busy && job != null) checkpoint(true);
            try { IO.submit(() -> {}).get(); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            catch (ExecutionException ex) { System.err.println("[AutoBuild] " + ex); }
        }
    }
    private static boolean bound() {
        return job != null && !job.world.isBlank() && job.world.equals(activeWorld);
    }
    private static boolean creative(MinecraftClient c) {
        return c.interactionManager != null && c.interactionManager.getCurrentGameMode() == GameMode.CREATIVE;
    }
    private static boolean flying(MinecraftClient c) {
        return creative(c) && c.player.getAbilities().flying;
    }
    private static void onTick(MinecraftClient c) {
        tick++;
        activeWorld = c.world == null ? "" : currentWorldKey(c);
        for (Runnable r; (r = callbacks.poll()) != null;) r.run();
        if (c.player == null || c.world == null || c.interactionManager == null) {
            if (running) pause(c, "Мир недоступен.");
            return;
        }
        while (pauseKey.wasPressed()) pause(c, "Пауза.");
        while (menuKey.wasPressed()) c.setScreen(new Panel(0));
        while (loadKey.wasPressed()) { refreshFiles(); c.setScreen(new Panel(2)); }
        while (pos1Key.wasPressed()) markSelection(c,true);
        while (pos2Key.wasPressed()) markSelection(c,false);
        while (saveKey.wasPressed()) capture(c, "");
        while (originKey.wasPressed()) anchor(c);
        while (previewKey.wasPressed()) {
            options.ghosts = !options.ghosts;
            changedOptions();
            tell(c, "Фантомы " + onOff(options.ghosts));
        }
        while (startKey.wasPressed()) start(c);
        if (dirty && !busy && tick - lastWrite >= 100) checkpoint(false);
        if (bound() && options.ghosts) Ghosts.update(c);
        if (!running) return;
        if (!bound() || !c.player.isAlive() || c.player.isSpectator()
                || c.interactionManager.getCurrentGameMode() != runMode) {
            pause(c,"Мир или режим изменился. Проверь привязку и нажми B.");
            return;
        }
        if (c.currentScreen != null || !c.isWindowFocused() || c.isPaused()) {
            releaseNavigationKeys(c);
            Nav.cancel();
            return;
        }
        if (!Inventory.unchanged(c)) {
            pause(c,"Рабочий слот изменён. Проверь инвентарь.");
            return;
        }
        build(c);
    }
    private static boolean editable(MinecraftClient c) {
        if (busy || running) { tell(c, busy ? "Дождись завершения загрузки." : "Сначала поставь стройку на паузу (H)."); return false; }
        return true;
    }
    private static void anchor(MinecraftClient c) {
        if (!editable(c)) return;
        if (job == null) { tell(c,"Сначала выбери чертёж (F9)."); return; }
        BlockPos at = c.player.getBlockPos().toImmutable();
        if (!bound() || !at.equals(job.origin) || job.complete()) {
            install(new Job(job.base, job.hash, at, activeWorld, job.turn, job.mirror, job.lo, job.hi));
        }
        checkpoint(true);
        tell(c,"Точка привязки " + coords(at) + ". B — построить.");
    }
    private static void install(Job next) {
        job = next;
        dirty = true;
        Nav.clear();
        Ghosts.clear();
        target = null;
        pending = null;
        scanning = false;
        selected = -1;
        elapsed = completedThisRun = 0;
    }
    private static void changePlan(MinecraftClient c, int turn, boolean mirror, int low, int high) {
        if (job == null || !editable(c)) return;
        if (low > high || low < job.min || high > job.max) {
            tell(c, "Нужен диапазон Y от " + job.min + " до " + job.max + "."); return;
        }
        Job next = new Job(job.base, job.hash, job.origin, job.world, turn, mirror, low, high);
        if (next.size() == 0) { tell(c,"В этих слоях пусто."); return; }
        install(next);
        checkpoint(true);
        tell(c, "План обновлён. Совпадающие блоки будут учтены при старте.");
    }
    private static String onOff(boolean v) { return v ? "ВКЛ" : "ВЫКЛ"; }
    private static void tell(MinecraftClient c,String text) {
        status = text;
        if (c != null && c.player != null) c.player.sendMessage(Text.literal("[AutoBuild] " + text),false);
        else System.out.println("[AutoBuild] " + text);
    }
    private static String coords(BlockPos p) { return p.getX() + ", " + p.getY() + ", " + p.getZ(); }

    private record BlueprintBlock(int x, int y, int z, BlockState state) {}
    private record Blueprint(String name, BlockPos savedOrigin, List<BlueprintBlock> blocks) {
        Blueprint { blocks = List.copyOf(blocks); savedOrigin = savedOrigin.toImmutable(); }
    }
    private record Cell(BlockPos pos, BlockState state, Item item, boolean child, boolean twice) {}
    private static BlockPos rotated(int x,int y,int z,int turns,boolean mirror) {
        if (mirror) x = -x;
        return switch (turns & 3) {
            case 1 -> new BlockPos(-z,y,x);
            case 2 -> new BlockPos(-x,y,-z);
            case 3 -> new BlockPos(z,y,-x);
            default -> new BlockPos(x,y,z);
        };
    }
    private static boolean child(BlockState s) {
        return s.getBlock() instanceof DoorBlock && "upper".equals(propertyValueName(s,"half"))
                || s.getBlock() instanceof BedBlock && "head".equals(propertyValueName(s,"part"));
    }
    private static boolean doubled(BlockState s) {
        return s.getBlock() instanceof SlabBlock && "double".equals(propertyValueName(s,"type"));
    }
    private static long chunkKey(int x,int z) { return ((long)x << 32) ^ (z & 0xffffffffL); }
    private static final class Job {
        final Blueprint base;
        final String hash, world;
        final BlockPos origin;
        final boolean mirror;
        final int turn, lo, hi, min, max;
        final List<Cell> cells = new ArrayList<>();
        final Set<BlockPos> reserved = new HashSet<>();
        final Map<Long,List<Integer>> chunks = new HashMap<>();
        final BitSet done = new BitSet();
        final int[] mate, failures, failedAtCount;
        final long[] defer;
        int count, supports, sortedStart;
        long[] nearest;
        BlockPos orderedFrom;
        Job(Blueprint base, String hash, BlockPos origin, String world, int turn, boolean mirror, int low, int high) {
            this.base = base; this.hash = hash; this.origin = origin.toImmutable(); this.world = world;
            this.turn = turn & 3; this.mirror = mirror;
            min = base.blocks.stream().mapToInt(BlueprintBlock::y).min().orElse(0);
            max = base.blocks.stream().mapToInt(BlueprintBlock::y).max().orElse(0);
            lo = Math.clamp(low, min, max);
            hi = Math.clamp(high, lo, max);
            Map<BlockPos,Integer> indexes = new HashMap<>();
            Map<BlockState,BlockState> rotatedStates = new HashMap<>();
            for (BlueprintBlock b : base.blocks) {
                BlockPos delta = rotated(b.x,b.y,b.z,this.turn,mirror);
                BlockPos p = origin.add(delta.getX(),delta.getY(),delta.getZ());
                reserved.add(p); // never use another layer's destination as scaffolding
                if (b.y < lo || b.y > hi) continue;
                BlockState s = rotatedStates.computeIfAbsent(b.state, original ->
                        (mirror ? original.mirror(BlockMirror.FRONT_BACK) : original).rotate(TURNS[this.turn]));
                int i = cells.size();
                indexes.put(p,i);
                chunks.computeIfAbsent(chunkKey(p.getX() >> 4,p.getZ() >> 4), k -> new ArrayList<>()).add(i);
                cells.add(new Cell(p,s,s.getBlock().asItem(),child(s),doubled(s)));
            }
            mate = new int[size()]; failures = new int[size()]; failedAtCount=new int[size()]; defer = new long[size()];
            Arrays.fill(mate,-1);
            // -2 means an incomplete pair. Never create an unselected upper half or bed head.
            for (int i=0;i<size();i++) {
                Cell a = cells.get(i);
                if (a.child || !(a.state.getBlock() instanceof DoorBlock || a.state.getBlock() instanceof BedBlock)) continue;
                Direction dir = a.state.getBlock() instanceof DoorBlock ? Direction.UP : getHorizontalFacing(a.state);
                int j = dir == null ? -1 : indexes.getOrDefault(a.pos.offset(dir),-1);
                mate[i] = -2;
                if (j >= 0) {
                    Cell b = cells.get(j);
                    if (b.child && b.state.isOf(a.state.getBlock()) && getHorizontalFacing(a.state)==getHorizontalFacing(b.state)
                            && propertyValueName(a.state,"hinge").equals(propertyValueName(b.state,"hinge"))) {
                        mate[i]=j; mate[j]=i;
                    }
                }
            }
        }
        int size() { return cells.size(); }
        boolean complete() { return count == size(); }
        void mark(int index, boolean value) {
            if (done.get(index) == value) return;
            done.set(index,value); count += value ? 1 : -1;
            if (!value) sortedStart=0;
            dirty = true;
        }
        void order(BlockPos from) {
            if (from.equals(orderedFrom)) return;
            orderedFrom = from.toImmutable();
            sortedStart=0;
            nearest = new long[size()];
            for (int i=0;i<size();i++) {
                BlockPos p = cells.get(i).pos;
                long dx=(long)p.getX()-from.getX(), dy=(long)p.getY()-from.getY(), dz=(long)p.getZ()-from.getZ();
                long cost = Math.min(Long.MAX_VALUE >>> 16, dx*dx + dy*dy + dz*dz);
                nearest[i] = (cost << 16) | i;
            }
            Arrays.sort(nearest);
        }
    }

    // One writer preserves the order of periodic, pause and exit saves. Tasks never wait on the client.
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r,"AutoBuild-IO"); t.setDaemon(true); return t;
    });
    private static final ConcurrentLinkedQueue<Runnable> callbacks = new ConcurrentLinkedQueue<>();
    private record Resume(String blueprintHash,String world,int x,int y,int z,int turns,boolean mirror,
                          int lo,int hi,String bits,int supports) {}
    private record Boot(Options options,Blueprint blueprint,String hash,Resume resume,String warning) {}
    private record Loaded(Blueprint blueprint,String hash) {}
    private static MinecraftClient client() { return MinecraftClient.getInstance(); }
    private static <T> void async(Callable<T> read,Consumer<T> success,boolean exclusive) {
        if (exclusive) busy = true;
        IO.execute(() -> {
            try {
                T value = read.call();
                callbacks.add(() -> {
                    if (exclusive) busy=false;
                    try { success.accept(value); }
                    catch (RuntimeException ex) { tell(client(),"Не удалось применить данные: " + ex.getMessage()); }
                });
            } catch (Exception ex) {
                callbacks.add(() -> {
                    if (exclusive) busy=false;
                    tell(client(),"Ошибка файла: " + ex.getMessage());
                });
            }
        });
    }
    private static void boot() {
        async(() -> {
            Options o = new Options(); String warning="";
            Files.createDirectories(BLUEPRINT_DIR);
            if (Files.isRegularFile(SETTINGS)) {
                try { o = GSON.fromJson(readJsonObject(SETTINGS),Options.class); o.normalize(); }
                catch (Exception ex) { o = new Options(); warning="Настройки повреждены, применены стандартные."; }
            }
            JsonObject root=null;
            Resume r=null;
            try {
                if (Files.isRegularFile(RESUME_FILE)) {
                    root=readJsonObject(RESUME_FILE);
                    if (root.has("bits")) r=GSON.fromJson(root,Resume.class);
                    else if (root.has("origin") && root.has("world") && root.has("blueprintHash")) {
                        BlockPos p=readPos(root.getAsJsonObject("origin"));
                        r=new Resume(root.get("blueprintHash").getAsString(),root.get("world").getAsString(),
                                p.getX(),p.getY(),p.getZ(),0,false,Integer.MIN_VALUE,Integer.MAX_VALUE,"",0);
                    }
                }
            } catch (Exception ex) { warning="Не удалось прочитать прогресс. Потребуется привязка G."; }
            Blueprint b = null;
            if (Files.isRegularFile(ACTIVE_BLUEPRINT)) b=readBlueprint(readJsonObject(ACTIVE_BLUEPRINT));
            else if (root!=null && root.has("blueprint")) b=readBlueprint(root.getAsJsonObject("blueprint"));
            return new Boot(o,b,b==null ? "" : fingerprint(b),r,warning);
        }, data -> {
            options=data.options;
            if (data.blueprint!=null && !data.blueprint.blocks.isEmpty()) {
                Resume r=data.resume;
                if (r != null && data.hash.equals(r.blueprintHash) && r.world!=null && r.bits!=null
                        && r.bits.length()<=4096 && Math.abs((long)r.x)<=30_000_000 && Math.abs((long)r.z)<=30_000_000
                        && Math.abs((long)r.y)<=MAX_BLUEPRINT_OFFSET) {
                    Job restored=new Job(data.blueprint,data.hash,new BlockPos(r.x,r.y,r.z),r.world,r.turns,r.mirror,r.lo,r.hi);
                    try {
                        BitSet bits=BitSet.valueOf(Base64.getDecoder().decode(r.bits));
                        if (bits.length()<=restored.size()) restored.done.or(bits);
                    } catch (IllegalArgumentException ignored) { /* Initial scan rebuilds the bitset. */ }
                    restored.count=restored.done.cardinality();
                    restored.supports=Math.max(0,r.supports);
                    if (restored.size()>0) install(restored);
                }
                if (job==null) install(new Job(data.blueprint,data.hash,data.blueprint.savedOrigin,"",0,false,Integer.MIN_VALUE,Integer.MAX_VALUE));
                status="Восстановлен " + job.base.name + " • " + job.count + "/" + job.size();
                dirty=false;
            }
            if (!data.warning.isBlank()) tell(client(),data.warning);
            refreshFiles();
        },true);
    }
    private static void checkpoint(boolean force) {
        if (job==null || busy || IO.isShutdown() || (!dirty && !force)) return;
        Job j=job;
        Resume snapshot=new Resume(j.hash,j.world,j.origin.getX(),j.origin.getY(),j.origin.getZ(),
                j.turn,j.mirror,j.lo,j.hi,Base64.getEncoder().encodeToString(j.done.toByteArray()),j.supports);
        dirty=false; lastWrite=tick;
        IO.execute(() -> {
            try { writeJsonAtomically(RESUME_FILE,GSON.toJsonTree(snapshot).getAsJsonObject()); }
            catch (Exception ex) {
                System.err.println("[AutoBuild] " + ex);
                callbacks.add(() -> {
                    if (job!=j) return;
                    dirty=true;
                    if (running) stopControls(client());
                    tell(client(),"Ошибка сохранения прогресса: " + ex.getMessage());
                });
            }
        });
    }
    private static void changedOptions() {
        Options copy=options.copy();
        Ghosts.clear();
        Nav.clear();
        async(() -> { writeJsonAtomically(SETTINGS,GSON.toJsonTree(copy).getAsJsonObject()); return true; }, x -> {},false);
    }
    private static void refreshFiles() {
        async(() -> {
            Files.createDirectories(BLUEPRINT_DIR);
            try (Stream<Path> paths=Files.list(BLUEPRINT_DIR)) {
                return paths.filter(p -> !Files.isSymbolicLink(p) && Files.isRegularFile(p)
                            && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                        .sorted(Comparator.comparingLong(AutoBuild::lastModified).reversed().thenComparing(Path::toString)).toList();
            }
        }, list -> { files=list; fileRevision++; },false);
    }
    private static void archive(MinecraftClient c,Path file) {
        if (!editable(c) || !files.contains(file)) return;
        async(() -> {
            Path dir=BLUEPRINT_DIR.resolve("archive");
            Files.createDirectories(dir);
            return Files.move(file,dir.resolve(System.currentTimeMillis()+"-"+file.getFileName()));
        }, p -> { refreshFiles(); tell(c,"Чертёж перемещён в blueprints/archive. Активная копия сохранена."); },true);
    }
    private static void load(MinecraftClient c, Path file) {
        if (!editable(c) || !files.contains(file)) return;
        BlockPos at=c.player.getBlockPos().toImmutable();
        String key=activeWorld;
        long epoch=session;
        async(() -> {
            if (Files.isSymbolicLink(file)) throw new IOException("Ссылка вместо файла");
            Blueprint read=readBlueprint(readJsonObject(file));
            if (read.blocks.isEmpty()) throw new IOException("Пустой чертёж");
            String name=file.getFileName().toString();
            Blueprint b=new Blueprint(name.substring(0,name.length()-5),read.savedOrigin,read.blocks);
            String hash=fingerprint(b);
            writeJsonAtomically(ACTIVE_BLUEPRINT,blueprintToJson(b));
            return new Loaded(b,hash);
        }, result -> {
            if (job==null || !result.hash.equals(job.hash) || !key.equals(job.world)) {
                install(new Job(result.blueprint,result.hash,at,key,0,false,Integer.MIN_VALUE,Integer.MAX_VALUE));
            }
            checkpoint(true);
            if (epoch==session) tell(c,"Открыт " + result.blueprint.name + " • G — привязка, B — старт.");
        },true);
    }

    private static void markSelection(MinecraftClient client, boolean first) {
        if (client.player == null || client.world == null) return;
        String world = currentWorldKey(client);
        if (!world.equals(selectionWorldKey)) {
            selectionOne = selectionTwo = null;
            selectionWorldKey = world;
        }
        BlockPos marked = client.player.getBlockPos().toImmutable();
        if (first) {
            selectionOne = marked;
            tell(client, "Позиция 1: " + coords(marked));
        } else {
            selectionTwo = marked;
            tell(client, "Позиция 2: " + coords(marked));
        }
    }

    private static void capture(MinecraftClient client,String requested) {
        if (!editable(client)) return;
        if (client.world == null || selectionOne == null || selectionTwo == null
                || !currentWorldKey(client).equals(selectionWorldKey)) {
            tell(client, "Сначала отметь две точки: F6 и F7.");
            return;
        }

        BlockPos min = new BlockPos(
                Math.min(selectionOne.getX(), selectionTwo.getX()),
                Math.min(selectionOne.getY(), selectionTwo.getY()),
                Math.min(selectionOne.getZ(), selectionTwo.getZ()));
        BlockPos max = new BlockPos(
                Math.max(selectionOne.getX(), selectionTwo.getX()),
                Math.max(selectionOne.getY(), selectionTwo.getY()),
                Math.max(selectionOne.getZ(), selectionTwo.getZ()));

        long sizeX = (long) max.getX() - min.getX() + 1L;
        long sizeY = (long) max.getY() - min.getY() + 1L;
        long sizeZ = (long) max.getZ() - min.getZ() + 1L;
        long volume = sizeX > MAX_SELECTION_BLOCKS || sizeY > MAX_SELECTION_BLOCKS || sizeZ > MAX_SELECTION_BLOCKS
                ? (long) MAX_SELECTION_BLOCKS + 1L : sizeX * sizeY * sizeZ;
        if (volume > MAX_SELECTION_BLOCKS) {
            tell(client, "Выделение слишком большое: максимум " + MAX_SELECTION_BLOCKS + " блоков.");
            return;
        }

        List<BlueprintBlock> captured = new ArrayList<>();
        for (BlockPos pos : BlockPos.iterate(min, max)) {
            if (!client.world.isChunkLoaded(pos)) {
                tell(client, "Выделение пересекает незагруженный чанк около " + coords(pos)
                        + ". Подойди ближе, дождись загрузки и сохрани чертёж снова.");
                return;
            }
            BlockState state = client.world.getBlockState(pos);
            if (!state.isAir()) {
                captured.add(new BlueprintBlock(
                        pos.getX() - selectionOne.getX(),
                        pos.getY() - selectionOne.getY(),
                        pos.getZ() - selectionOne.getZ(),
                        state));
            }
        }
        if (captured.isEmpty()) {
            tell(client, "В выделении нет блоков для чертежа.");
            return;
        }
        String id = requested.isBlank() ? "build-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
                : requested.strip();
        if (!id.matches("[\\p{L}\\p{N} _-]{1,48}")) {
            tell(client,"Имя до 48 знаков. Разрешены буквы, цифры, пробел, _ и -.");
            return;
        }
        BlockPos saved=selectionOne;
        String key=selectionWorldKey;
        async(() -> {
            sortBlueprintBlocks(captured);
            Blueprint source=new Blueprint(id,saved,captured);
            Files.createDirectories(BLUEPRINT_DIR);
            Path file=BLUEPRINT_DIR.resolve(id+".json");
            if (Files.exists(file)) throw new IOException("Имя уже занято. Выбери другое.");
            JsonObject data=blueprintToJson(source);
            String hash=fingerprint(source);
            writeJsonAtomically(file,data);
            writeJsonAtomically(ACTIVE_BLUEPRINT,data);
            return new Loaded(source,hash);
        }, result -> {
            install(new Job(result.blueprint,result.hash,saved,key,0,false,Integer.MIN_VALUE,Integer.MAX_VALUE));
            checkpoint(true);
            refreshFiles();
            tell(client,"Сохранён " + id + " • " + job.size() + " позиций. G — привязка.");
        },true);
    }

    private static long lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException ignored) {
            return Long.MIN_VALUE;
        }
    }

    private static final class Inventory {
        static int original=-1, work=-1;
        static ItemStack generated=ItemStack.EMPTY;
        static final Item[] FILL = {Items.COBBLESTONE,Items.COBBLED_DEEPSLATE,Items.DIRT,Items.STONE,
                Items.NETHERRACK,Items.ANDESITE,Items.DIORITE,Items.GRANITE};
        static boolean unchanged(MinecraftClient c) {
            return work<0 || (creative(c) && ItemStack.areEqual(c.player.getInventory().getStack(work),generated));
        }
        static void restore(MinecraftClient c) {
            if (c.player!=null) {
                PlayerInventory inv=c.player.getInventory();
                if (work>=0 && c.interactionManager!=null && unchanged(c)) {
                    c.interactionManager.clickCreativeStack(ItemStack.EMPTY,36+work);
                    inv.setStack(work,ItemStack.EMPTY);
                }
                if (original>=0) inv.setSelectedSlot(original);
            }
            work=original=-1;
            generated=ItemStack.EMPTY;
        }
        static int find(MinecraftClient c, Item item) {
            PlayerInventory inv=c.player.getInventory();
            int slots=!creative(c) && options.supply ? 36 : 9;
            for (int i=0;i<slots;i++) {
                ItemStack stack=inv.getStack(i);
                if (!stack.isEmpty() && stack.isOf(item)) return i;
            }
            return -1;
        }
        static int empty(PlayerInventory inv) {
            for (int i=0;i<9;i++) if (inv.getStack(i).isEmpty()) return i;
            return -1;
        }
        static ItemStack sample(MinecraftClient c, Item item) {
            if (!(item instanceof BlockItem)) return ItemStack.EMPTY;
            int slot=find(c,item);
            if (slot>=0) return c.player.getInventory().getStack(slot);
            if (creative(c) && (work>=0 || empty(c.player.getInventory())>=0)) return new ItemStack(item);
            return ItemStack.EMPTY;
        }
        // 1 = equipped, 0 = wait a tick after a normal inventory change, -1 = unavailable.
        static int equip(MinecraftClient c, Item item) {
            PlayerInventory inv=c.player.getInventory();
            int slot=find(c,item);
            if (slot>=0 && slot<9) {
                if (inv.getSelectedSlot()!=slot) { inv.setSelectedSlot(slot); return 0; }
                return 1;
            }
            if (creative(c)) {
                if (!unchanged(c)) return -1;
                if (work<0) work=empty(inv);
                if (work<0) return -1;
                generated=new ItemStack(item);
                c.interactionManager.clickCreativeStack(generated.copy(),36+work);
                inv.setStack(work,generated.copy());
                inv.setSelectedSlot(work);
                return 0;
            }
            if (slot<9 || !options.supply || c.player.currentScreenHandler!=c.player.playerScreenHandler
                    || !c.player.currentScreenHandler.getCursorStack().isEmpty()) return -1;
            int to=empty(inv);
            if (to<0) to=inv.getSelectedSlot();
            // The player handler maps inventory slots 9..35 directly. SWAP preserves the displaced stack.
            c.interactionManager.clickSlot(c.player.playerScreenHandler.syncId,slot,to,SlotActionType.SWAP,c.player);
            inv.setSelectedSlot(to);
            return 0;
        }
        static BlockState filler(MinecraftClient c) {
            for (Item item:FILL) if (!sample(c,item).isEmpty() && item instanceof BlockItem b)
                return b.getBlock().getDefaultState();
            return null;
        }
    }

    private record Material(String name, int need, int have, int missing) {}
    private static List<Material> materials(MinecraftClient c) {
        Map<Item,Integer> needed=new HashMap<>(), have=new HashMap<>();
        if (job==null || c.player==null || c.world==null) return List.of();
        for (int i=0;i<36;i++) {
            ItemStack stack=c.player.getInventory().getStack(i);
            if (!stack.isEmpty()) have.merge(stack.getItem(),stack.getCount(),Integer::sum);
        }
        for (int i=0;i<job.size();i++) {
            Cell cell=job.cells.get(i);
            if (cell.child && job.mate[i]>=0) continue;
            int amount=cell.twice ? 2 : 1;
            if (bound() && c.world.isChunkLoaded(cell.pos)) {
                BlockState s=c.world.getBlockState(cell.pos);
                if (matches(s,cell.state)) continue;
                if (cell.twice && s.isOf(cell.state.getBlock())) amount=1;
            } else if (job.done.get(i)) continue;
            needed.merge(cell.item,amount,Integer::sum);
        }
        List<Material> rows=new ArrayList<>();
        needed.forEach((item,n) -> {
            int stock=have.getOrDefault(item,0);
            String name=item==Items.AIR ? "Нет предмета для установки" : new ItemStack(item).getName().getString();
            rows.add(new Material(name,n,stock,creative(c) && item instanceof BlockItem ? 0 : Math.max(0,n-stock)));
        });
        rows.sort(Comparator.comparingInt(Material::missing).reversed().thenComparing(Material::name));
        return rows;
    }

    private record Target(int index,BlockPos pos,BlockState wanted,boolean support) {
        Item item() { return wanted.getBlock().asItem(); }
    }
    private record Pending(Target action,long time,boolean firstSlab) {}
    private static Target target, fallback;
    private static Pending pending;
    private static GameMode runMode;
    private static boolean scanning,finalPass;
    private static int scanIndex,unloaded,selected=-1,searchIndex,elapsed,completedThisRun,stalledRounds,extraSupports;
    private static int stairConflict;
    private static long retrySearch,scanAfter,taskStart,lastJump=-100,orderAt;
    private static String issue="", lastObstacle="";
    private static void start(MinecraftClient c) {
        if (running) { tell(c,"Стройка уже идёт. H — пауза."); return; }
        if (busy || job==null) { tell(c,busy ? "Подожди загрузку." : "Выбери чертёж через F9."); return; }
        if (!bound()) { tell(c,"Проверь мир и нажми G у точки привязки. Прежняя точка " + coords(job.origin)); return; }
        runMode=c.interactionManager.getCurrentGameMode();
        if (runMode!=GameMode.CREATIVE && runMode!=GameMode.SURVIVAL) { tell(c,"Нужен режим выживания или творчества."); return; }
        Inventory.original=c.player.getInventory().getSelectedSlot();
        Arrays.fill(job.defer,0L);
        Arrays.fill(job.failures,0);
        Nav.clear();
        running=true;
        elapsed=completedThisRun=stalledRounds=extraSupports=0;
        lastObstacle="";
        retrySearch=nextAction=tick;
        target=null; pending=null;
        resetSearch();
        beginScan(false);
        tell(c,"Старт • " + (creative(c)?"Креатив":"Выживание") + " • сверяю " + job.size() + " позиций.");
    }
    private static void stopControls(MinecraftClient c) {
        running=false;
        releaseNavigationKeys(c);
        Nav.clear();
        Inventory.restore(c);
        target=null; pending=null; scanning=false;
        resetSearch();
    }
    private static void pause(MinecraftClient c,String reason) {
        stopControls(c);
        checkpoint(true);
        tell(c,reason);
    }
    private static void resetSearch() {
        searchIndex=0;
        selected=-1;
        fallback=null;
        issue="";
    }
    private static void beginScan(boolean verify) {
        finalPass=verify;
        scanning=true;
        scanIndex=unloaded=0;
        stairConflict=-1;
        scanAfter=tick+(verify ? 15 : 0);
        status=verify ? "Проверяю постройку…" : "Сверяю позиции…";
    }
    private static void scan(MinecraftClient c) {
        if (tick<scanAfter) return;
        int end=Math.min(job.size(),scanIndex+256);
        for (; scanIndex<end; scanIndex++) {
            Cell a=job.cells.get(scanIndex);
            if (!c.world.isInBuildLimit(a.pos)) { job.mark(scanIndex,false); continue; }
            if (!c.world.isChunkLoaded(a.pos)) { unloaded++; continue; }
            BlockState actual=c.world.getBlockState(a.pos);
            boolean ok=matches(actual,a.state);
            job.mark(scanIndex,ok);
            // Corners change as neighbouring stairs appear. Check them after the pass.
            if (ok && stairConflict<0 && wrongCorner(actual,a.state)) stairConflict=scanIndex;
        }
        if (scanIndex<job.size()) return;
        scanning=false;
        if (job.complete()) {
            if (stairConflict>=0) {
                job.mark(stairConflict,false);
                pause(c,"Форма ступеней не совпала у " + coords(job.cells.get(stairConflict).pos) + ". Проверь соседние ступени и нажми B.");
            } else if (unloaded>0) pause(c,"Проверены загруженные позиции. Вне загруженных чанков " + unloaded + ". Нажми B для сверки.");
            else pause(c,"Готово. Совпало " + job.size() + " позиций, опор " + job.supports + ".");
            return;
        }
        if (finalPass) tell(c,"Есть расхождения. Возвращаюсь к пропущенным блокам.");
        resetSearch();
    }
    private static boolean wrongCorner(BlockState actual,BlockState expected) {
        return expected.getBlock() instanceof StairsBlock && actual.isOf(expected.getBlock())
                && !propertyValueName(actual,"shape").equals(propertyValueName(expected,"shape"));
    }
    private static boolean matches(BlockState actual,BlockState expected) {
        return actual.equals(expected) || (actual.isOf(expected.getBlock())
                && unsupportedPlacementState(expected)==null && matchesBlueprintState(actual,expected));
    }
    private static boolean stacking(BlockState now,BlockState wanted) {
        return doubled(wanted) && now.isOf(wanted.getBlock()) && !doubled(now);
    }
    private static boolean canOccupy(MinecraftClient c,BlockPos pos) {
        return c.world.isInBuildLimit(pos) && c.world.isChunkLoaded(pos) && c.world.getBlockState(pos).isReplaceable();
    }
    private static boolean readyPair(MinecraftClient c,int i) {
        int second=job.mate[i];
        if (second==-2) return false;
        if (second<0) return true;
        Cell mate=job.cells.get(second);
        return canOccupy(c,mate.pos) && unsupportedPlacementState(mate.state)==null;
    }
    private static void blocked(int i,String why,int delay) {
        job.defer[i]=tick+delay;
        if (issue.isEmpty()) lastObstacle=issue=why + " • " + coords(job.cells.get(i).pos);
    }
    private static void drop(MinecraftClient c,String why) {
        int i=target.index;
        releaseNavigationKeys(c); Nav.cancel();
        pending=null; target=null;
        resetSearch();
        int n=++job.failures[i];
        blocked(i,why,Math.min(180,30*n));
        status=issue;
        if (n>=3) {
            job.failedAtCount[i]=job.count;
            job.defer[i]=Long.MAX_VALUE;
        }
    }
    private static void select(Target t) {
        selected=t.index;
        target=t;
        taskStart=tick;
        fallback=null;
        status=t.support ? "Устанавливаю опору" : "Цель " + coords(t.pos);
    }
    private static void choose(MinecraftClient c) {
        if (tick<retrySearch) return;
        if (job.complete()) { beginScan(true); return; }
        BlockPos here=c.player.getBlockPos();
        if (searchIndex==0 || !here.equals(job.orderedFrom) && tick-orderAt>10) {
            job.order(here);
            orderAt=tick;
            searchIndex=job.sortedStart; fallback=null;
        }
        Vec3d eye=c.player.getEyePos();
        double reach=c.player.getBlockInteractionRange()+2.3;
        int examined=0,probes=0;
        long deadline=System.nanoTime()+2_000_000L;
        while (searchIndex<job.size() && examined++<512 && probes<4) {
            if (examined>1 && System.nanoTime()>deadline) return;
            int i=(int)(job.nearest[searchIndex++] & 0xffffL);
            if (job.done.get(i)) {
                if (searchIndex==job.sortedStart+1) job.sortedStart++;
                continue;
            }
            if (job.defer[i]==Long.MAX_VALUE && job.failedAtCount[i]!=job.count) {
                job.defer[i]=0; job.failures[i]=0;
            }
            if (tick<job.defer[i]) continue;
            Cell a=job.cells.get(i);
            if (!c.world.isInBuildLimit(a.pos)) { blocked(i,"За пределами мира",200); continue; }
            if (!c.world.isChunkLoaded(a.pos)) { blocked(i,"Чанк не загружен",55); continue; }
            BlockState actual=c.world.getBlockState(a.pos);
            if (matches(actual,a.state)) { job.mark(i,true); continue; }
            if (a.child || !readyPair(c,i)) { blocked(i,"Проверь обе половины двери или кровати и границы слоя",60); continue; }
            if (!actual.isReplaceable() && !stacking(actual,a.state)) { blocked(i,"Клетка занята",80); continue; }
            String unsupported=unsupportedPlacementState(a.state);
            if (unsupported!=null) { blocked(i,"Нужно вручную: " + unsupported,180); continue; }
            ItemStack stack=Inventory.sample(c,a.item);
            if (stack.isEmpty()) {
                blocked(i,creative(c) ? "Нужен свободный слот или подходящий предмет" :
                        "Нет блока " + a.state.getBlock().getName().getString(),50);
                continue;
            }
            boolean nearby=eye.squaredDistanceTo(Vec3d.ofCenter(a.pos))<=reach*reach;
            if (fallback!=null && !nearby && Vec3d.ofCenter(here).squaredDistanceTo(Vec3d.ofCenter(a.pos))>(reach+2)*(reach+2)) break;
            Target t=new Target(i,a.pos,a.state,false);
            if (nearby) {
                probes++;
                if (findAim(c,t,eye,stack)!=null && !occupiesPlayer(c,t,playerPosition(c))) { select(t); return; }
            }
            if (fallback!=null) continue;
            boolean missingFloor=a.state.getBlock() instanceof DoorBlock && c.world.getBlockState(a.pos.down()).isAir();
            if (!stacking(actual,a.state) && (missingFloor || !hasNeighbor(c,a.pos)) && options.supports) {
                Target base=findSupport(c,i);
                if (base!=null) { fallback=base; continue; }
                blocked(i,"Для опоры нужен свободный путь к поверхности и материал",40);
                continue;
            }
            if (options.walk || options.jump && nearby) fallback=t;
            else blocked(i,"Не видно нужной грани",40);
        }
        if (job.complete()) { beginScan(true); return; }
        if (fallback!=null && (searchIndex>=job.size() || (probes<4 && examined<=512))) {
            select(fallback);
            return;
        }
        if (searchIndex<job.size()) return;
        if (fallback!=null) { select(fallback); return; }
        String reason=lastObstacle.isEmpty() ? "Нет доступной позиции" : lastObstacle;
        // A temporary obstruction should not stop other work. Expire backoffs, then revisit the queue.
        if (++stalledRounds>=6) {
            pause(c,reason + ". Осталось " + (job.size()-job.count) + ". Исправь место и нажми B.");
            return;
        }
        status=reason + " • повторю поиск";
        retrySearch=tick+40;
        resetSearch();
    }
    private static boolean hasNeighbor(MinecraftClient c,BlockPos p) {
        for (Direction side:SIDES) {
            BlockPos s=p.offset(side);
            if (!c.world.isChunkLoaded(s) || !c.world.isInBuildLimit(s)) continue;
            BlockState state=c.world.getBlockState(s);
            if (!state.isReplaceable() && !state.getOutlineShape(c.world,s).isEmpty()) return true;
        }
        return false;
    }
    private static Target findSupport(MinecraftClient c,int i) {
        if (!options.supports || extraSupports>=Math.max(16,job.size()*3)) return null;
        BlockState fill=Inventory.filler(c);
        if (fill==null) return null;
        BlockPos origin=job.cells.get(i).pos;
        // Prefer a one-block attachment, otherwise construct a short column from the ground up.
        for (int pass=0;pass<2;pass++) {
            for (Direction dir:SIDES) {
                if (job.cells.get(i).state.getBlock() instanceof DoorBlock && dir!=Direction.DOWN) continue;
                BlockPos p=origin.offset(dir);
                for (int d=0;d<(pass==0?1:6);d++,p=p.down()) {
                    if (p.equals(origin) || job.reserved.contains(p) || !canOccupy(c,p) || !c.world.getBlockState(p).isAir()) break;
                    if (hasNeighbor(c,p)) return new Target(i,p,fill,true);
                }
            }
        }
        return null;
    }
    private static void settled(MinecraftClient c,boolean support,boolean partial) {
        int i=target.index;
        if (support) { job.supports++; extraSupports++; dirty=true; }
        else if (!partial) {
            if (!job.done.get(i)) completedThisRun++;
            job.mark(i,true);
            if (job.mate[i]>=0) {
                if (!job.done.get(job.mate[i])) completedThisRun++;
                job.mark(job.mate[i],true);
            }
        }
        job.failures[i]=0; job.defer[i]=0;
        stalledRounds=0;
        pending=null; target=null;
        releaseNavigationKeys(c);
        Nav.clear();
        resetSearch();
        Ghosts.invalidate();
        if (job.complete()) beginScan(true);
    }
    private static void awaitPlacement(MinecraftClient c) {
        Target t=pending.action;
        long age=tick-pending.time;
        if (age<6) return;
        if (c.world.isChunkLoaded(t.pos)) {
            BlockState s=c.world.getBlockState(t.pos);
            boolean full=matches(s,t.wanted);
            if (full && !t.support && job.mate[t.index]>=0) {
                Cell other=job.cells.get(job.mate[t.index]);
                full=c.world.isChunkLoaded(other.pos) && matches(c.world.getBlockState(other.pos),other.state);
            }
            boolean partial=pending.firstSlab && stacking(s,t.wanted);
            if (full || partial) { settled(c,t.support,partial); return; }
        }
        if (age>=24) drop(c,"Не подтверждена установка");
    }
    private static void build(MinecraftClient c) {
        if (scanning) { scan(c); return; }
        elapsed++;
        if (pending!=null) { awaitPlacement(c); return; }
        if (tick<nextAction) return;
        if (target==null) { choose(c); return; }
        Target t=target;
        if (tick-taskStart>600 || !c.world.isChunkLoaded(t.pos)) { drop(c,"Позиция временно недоступна"); return; }
        BlockState actual=c.world.getBlockState(t.pos);
        if (matches(actual,t.wanted)) {
            if (!t.support && job.mate[t.index]>=0) {
                Cell partner=job.cells.get(job.mate[t.index]);
                if (!c.world.isChunkLoaded(partner.pos) || !matches(c.world.getBlockState(partner.pos),partner.state)) {
                    drop(c,"Нет второй половины"); return;
                }
            }
            settled(c,t.support,false); return;
        }
        if (t.support && (!options.supports || !actual.isAir() || job.reserved.contains(t.pos))
                || !t.support && (!readyPair(c,t.index) || !actual.isReplaceable() && !stacking(actual,t.wanted))) {
            drop(c,"Место занято"); return;
        }
        int slot=Inventory.equip(c,t.item());
        if (slot<0) { drop(c,"Нет подходящего материала"); return; }
        if (slot==0) { releaseNavigationKeys(c); return; }
        ItemStack held=c.player.getMainHandStack();
        Vec3d eye=c.player.getEyePos(), feet=playerPosition(c);
        Aim aim=occupiesPlayer(c,t,feet) ? null : findAim(c,t,eye,held);
        if (aim==null) {
            if (c.player.isInLava() || c.player.isTouchingWater()) {
                pause(c,"Движение в жидкости остановлено. Выйди на сушу и нажми B."); return;
            }
            if (options.jump && !flying(c) && canJumpHere(c,t,feet,eye,held)) {
                releaseNavigationKeys(c);
                Nav.cancel();
                if (c.player.isOnGround() && tick-lastJump>=14) { c.player.jump(); lastJump=tick; }
                return;
            }
            if (!flying(c) && !c.player.isOnGround() && !Nav.following()) return;
            if (options.walk && Nav.step(c,t,held)) return;
            if (!t.support && options.supports && !hasNeighbor(c,t.pos)) {
                Target support=findSupport(c,t.index);
                if (support!=null) { select(support); return; }
            }
            drop(c,"Нет пути к видимой грани"); return;
        }
        releaseNavigationKeys(c);
        Nav.cancel();
        if (!turnTo(c,aim)) return;
        HitResult hit=c.player.raycast(c.player.getBlockInteractionRange(),1.0F,false);
        if (!(hit instanceof BlockHitResult bh) || hit.getType()!=HitResult.Type.BLOCK
                || !bh.getBlockPos().equals(aim.block) || bh.getSide()!=aim.side || !predict(c,t,held,bh)) return;
        if (!c.interactionManager.interactBlock(c.player,Hand.MAIN_HAND,bh).isAccepted()) {
            drop(c,"Игра отклонила действие"); return;
        }
        pending=new Pending(t,tick,doubled(t.wanted) && !stacking(actual,t.wanted));
        nextAction=tick+options.interval;
        status=t.support ? "Проверяю опору" : "Проверяю установку";
    }
    private static String eta() {
        if (job==null || !running || scanning) return "—";
        double per=completedThisRun<2 ? options.interval+3 : (double)elapsed/completedThisRun;
        long seconds=(long)Math.ceil((job.size()-job.count)*per/20.0);
        return String.format(Locale.ROOT,"~%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60);
    }

    private record Aim(BlockPos block,Direction side,float yaw,float pitch) {}
    // Try the centre, then opposite halves and corners. Door hinges depend on lateral hit coordinates.
    private static final double[][] SAMPLES={{.5,.5},{.22,.25},{.78,.75},{.22,.75},{.78,.25},
            {.5,.82},{.5,.18},{.12,.5},{.88,.5}};
    private static boolean intersects(Box box,BlockPos p) {
        return box.intersects(p.getX(),p.getY(),p.getZ(),p.getX()+1.0,p.getY()+1.0,p.getZ()+1.0);
    }
    private static boolean occupiesPlayer(MinecraftClient c,Target t,Vec3d feet) {
        Box player=c.player.getBoundingBox().offset(feet.x-c.player.getX(),feet.y-c.player.getY(),feet.z-c.player.getZ());
        if (intersects(player,t.pos)) return true;
        int mate=job.mate[t.index];
        return !t.support && mate>=0 && intersects(player,job.cells.get(mate).pos);
    }
    private static boolean canJumpHere(MinecraftClient c, Target t, Vec3d feet, Vec3d eye, ItemStack held) {
        if (!c.player.isOnGround() || c.player.isTouchingWater() || c.player.isInLava()
                || t.pos.getY()<c.player.getBlockY() || !c.world.isSpaceEmpty(c.player,c.player.getBoundingBox().offset(0,1.2,0))) return false;
        return !occupiesPlayer(c,t,feet.add(0,1.15,0)) && findAim(c,t,eye.add(0,1.15,0),held)!=null;
    }
    private static boolean predict(MinecraftClient c,Target t,ItemStack held,BlockHitResult hit) {
        if (!(held.getItem() instanceof BlockItem item) || !held.isOf(t.item())) return false;
        ItemPlacementContext raw=new ItemPlacementContext(c.player,Hand.MAIN_HAND,held,hit);
        ItemPlacementContext ctx=item.getPlacementContext(raw);
        if (ctx==null || !ctx.canPlace() || !t.pos.equals(ctx.getBlockPos())) return false;
        BlockState s=t.wanted.getBlock().getPlacementState(ctx);
        if (s==null || !s.isOf(t.wanted.getBlock()) || !s.canPlaceAt(c.world,t.pos)) return false;
        if (doubled(t.wanted)) {
            boolean second=stacking(c.world.getBlockState(t.pos),t.wanted);
            return second ? matches(s,t.wanted) : !doubled(s);
        }
        return matches(s,t.wanted);
    }
    private static double axis(double low,double high,int normal,double fraction) {
        return low+(high-low)*(normal>0 ? .9999 : normal<0 ? .0001 : fraction);
    }
    private static Vec3d point(BlockPos p,Box b,Direction face,double u,double v) {
        return new Vec3d(p.getX()+axis(b.minX,b.maxX,face.getOffsetX(),u),
                p.getY()+axis(b.minY,b.maxY,face.getOffsetY(),v),
                p.getZ()+axis(b.minZ,b.maxZ,face.getOffsetZ(),face.getOffsetY()!=0?v:u));
    }
    private static Aim findAim(MinecraftClient c,Target t,Vec3d eye,ItemStack stack) {
        double reach=c.player.getBlockInteractionRange();
        if (eye.squaredDistanceTo(Vec3d.ofCenter(t.pos))>(reach+1)*(reach+1)) return null;
        boolean second=stacking(c.world.getBlockState(t.pos),t.wanted);
        boolean precise=t.wanted.getBlock() instanceof DoorBlock || t.wanted.getBlock() instanceof BedBlock
                || t.wanted.getBlock() instanceof StairsBlock || t.wanted.getBlock() instanceof SlabBlock
                || getHorizontalFacing(t.wanted)!=null || t.wanted.contains(Properties.ROTATION);
        float oldYaw=c.player.getYaw(), oldPitch=c.player.getPitch();
        int rays=0;
        try {
            for (Direction side:SIDES) {
                BlockPos base=second ? t.pos : t.pos.offset(side);
                Direction face=side.getOpposite();
                if (!c.world.isInBuildLimit(base) || !c.world.isChunkLoaded(base)) continue;
                BlockState state=c.world.getBlockState(base);
                if (state.isAir() || !second && state.isReplaceable()) continue;
                if (second && face!=("bottom".equals(propertyValueName(state,"type"))?Direction.UP:Direction.DOWN)) continue;
                for (Box b:state.getOutlineShape(c.world,base).getBoundingBoxes()) {
                    for (int k=0;k<(precise?SAMPLES.length:3);k++) {
                        Vec3d p=point(base,b,face,SAMPLES[k][0],SAMPLES[k][1]);
                        if (eye.squaredDistanceTo(p)>reach*reach) continue;
                        if ((eye.x-p.x)*face.getOffsetX()+(eye.y-p.y)*face.getOffsetY()
                                +(eye.z-p.z)*face.getOffsetZ()<.001) continue;
                        if (++rays>60) return null;
                        BlockHitResult hit=c.world.raycast(new RaycastContext(eye,p,RaycastContext.ShapeType.OUTLINE,
                                RaycastContext.FluidHandling.NONE,c.player));
                        if (hit.getType()!=HitResult.Type.BLOCK || !hit.getBlockPos().equals(base) || hit.getSide()!=face) continue;
                        float yaw=placementYaw(eye,p),pitch=placementPitch(eye,p);
                        // Let the block's own rules choose facing, axis, hinge and half.
                        c.player.setYaw(yaw); c.player.setPitch(pitch);
                        if (predict(c,t,stack,hit)) return new Aim(base,face,yaw,pitch);
                    }
                }
            }
            return null;
        } finally {
            c.player.setYaw(oldYaw); c.player.setPitch(oldPitch);
        }
    }
    private static boolean turnTo(MinecraftClient c,Aim aim) {
        float dy=MathHelper.wrapDegrees(aim.yaw-c.player.getYaw()), dp=aim.pitch-c.player.getPitch();
        float yaw=c.player.getYaw()+MathHelper.clamp(dy,-14f,14f);
        c.player.setYaw(yaw);
        c.player.setHeadYaw(yaw);
        c.player.setPitch(c.player.getPitch()+MathHelper.clamp(dp,-14f,14f));
        // Let normal client movement transmit the final facing before the use action.
        return Math.abs(dy)<.12 && Math.abs(dp)<.12;
    }

    private record RouteKey(BlockPos from,BlockPos to,BlockState wanted,boolean jump,boolean flying) {}
    private record Route(List<BlockPos> path,long validUntil) {}
    private record Node(BlockPos pos,double cost,double score) {}
    private static final class Nav {
        static final LinkedHashMap<RouteKey,Route> cache=new LinkedHashMap<>(32,.75f,true);
        static Search search;
        static List<BlockPos> path=List.of();
        static RouteKey route;
        static int step;
        static long bestTick;
        static double closest;
        static boolean following() { return step<path.size(); }
        static void cancel() { search=null; route=null; path=List.of(); step=0; }
        static void clear() { cancel(); cache.clear(); }
        static void store(RouteKey key,List<BlockPos> result) {
            cache.put(key,new Route(result,tick+(result.isEmpty()?35:100)));
            while (cache.size()>48) cache.remove(cache.keySet().iterator().next());
        }
        static void use(RouteKey key,List<BlockPos> next) {
            route=key; path=next; step=0; bestTick=tick; closest=Double.POSITIVE_INFINITY;
        }
        static boolean step(MinecraftClient c,Target t,ItemStack held) {
            boolean flight=flying(c);
            if (route!=null && route.flying!=flight) { releaseNavigationKeys(c); cancel(); }
            if (c.player.isTouchingWater() || c.player.isInLava()) {
                pause(c,"Автоходьба остановлена в жидкости."); return true;
            }
            if (!following()) {
                releaseNavigationKeys(c);
                if (!flight && !c.player.isOnGround()) return false;
                RouteKey key=new RouteKey(c.player.getBlockPos().toImmutable(),t.pos,t.wanted,options.jump,flight);
                Route cached=cache.get(key);
                if (cached!=null && cached.validUntil>=tick) {
                    if (cached.path.isEmpty()) return false;
                    use(key,cached.path);
                } else {
                    if (search==null || !key.equals(search.key)) search=new Search(key);
                    List<BlockPos> result=search.advance(c,t,held);
                    if (result==null) { status="Ищу маршрут • " + search.closed.size(); return true; }
                    search=null;
                    store(key,result);
                    if (result.isEmpty()) return false;
                    use(key,result);
                }
            }
            while (following() && reachedWaypoint(c,path.get(step))) {
                step++; closest=Double.POSITIVE_INFINITY; bestTick=tick;
            }
            if (!following()) {
                releaseNavigationKeys(c);
                cancel();
                // Recheck the real eye position after coming to rest.
                return true;
            }
            BlockPos p=path.get(step);
            if (flight ? !freeForFlight(c,p) : !isWalkableNode(c,p) || p.getY()>c.player.getBlockY() && !options.jump) {
                cache.remove(route); cancel(); releaseNavigationKeys(c); return true;
            }
            Vec3d goal=new Vec3d(p.getX()+.5,p.getY(),p.getZ()+.5);
            double distance=playerPosition(c).squaredDistanceTo(goal);
            if (distance<closest-.015) { closest=distance; bestTick=tick; }
            if (tick-bestTick>36) { cache.remove(route); cancel(); releaseNavigationKeys(c); return false; }
            double dx=goal.x-c.player.getX(),dz=goal.z-c.player.getZ(),dy=goal.y-c.player.getY();
            boolean lateral=!flight || dx*dx+dz*dz>.09;
            float angle=lateral ? placementYaw(c.player.getEyePos(),goal) : c.player.getYaw();
            float diff=MathHelper.wrapDegrees(angle-c.player.getYaw());
            float yaw=c.player.getYaw()+MathHelper.clamp(diff,-20f,20f);
            c.player.setYaw(yaw); c.player.setHeadYaw(yaw);
            navigationKeysCaptured=true;
            boolean forward=lateral && Math.abs(diff)<28;
            c.options.forwardKey.setPressed(forward);
            c.options.sprintKey.setPressed(false);
            c.options.jumpKey.setPressed(flight ? dy>.18 :
                    forward && options.jump && p.getY()>c.player.getBlockY() && c.player.isOnGround());
            if (flight) {
                verticalKeysCaptured=true;
                c.options.sneakKey.setPressed(dy<-.18);
            }
            status=(flight?"Лечу к точке ":"Иду к точке ") + coords(p);
            return true;
        }
        // Incremental bounded A*. World reads and ray casts stay on the client thread.
        static final class Search {
            final RouteKey key;
            final PriorityQueue<Node> open=new PriorityQueue<>(Comparator.comparingDouble(Node::score));
            final Map<BlockPos,Double> cost=new HashMap<>();
            final Map<BlockPos,BlockPos> parent=new HashMap<>();
            final Set<BlockPos> closed=new HashSet<>();
            Search(RouteKey key) {
                this.key=key;
                open.add(new Node(key.from,0,0)); cost.put(key.from,0d);
            }
            double estimate(BlockPos p,double reach) {
                double d=Math.sqrt(Vec3d.ofCenter(p).squaredDistanceTo(Vec3d.ofCenter(key.to)));
                return Math.max(0,d-reach-3.5)/Math.sqrt(2);
            }
            List<BlockPos> advance(MinecraftClient c,Target t,ItemStack held) {
                int budget=96,tests=0;
                long deadline=System.nanoTime()+2_000_000L;
                double reach=c.player.getBlockInteractionRange();
                while (!open.isEmpty() && closed.size()<3500) {
                    if (budget--<=0 || tests>=5 || budget<95 && System.nanoTime()>deadline) return null;
                    Node node=open.poll();
                    BlockPos p=node.pos;
                    if (!closed.add(p)) continue;
                    Vec3d feet=new Vec3d(p.getX()+.5,p.getY(),p.getZ()+.5);
                    Vec3d eye=feet.add(0,c.player.getEyePos().y-c.player.getY(),0);
                    if (!p.equals(key.from) && eye.squaredDistanceTo(Vec3d.ofCenter(t.pos))<=(reach+2.2)*(reach+2.2)) {
                        tests++;
                        boolean direct=!occupiesPlayer(c,t,feet) && findAim(c,t,eye,held)!=null;
                        boolean jumping=!direct && !key.flying && key.jump && p.getY()<=t.pos.getY()
                                && freeForFlight(c,p.up()) && !occupiesPlayer(c,t,feet.add(0,1.15,0))
                                && findAim(c,t,eye.add(0,1.15,0),held)!=null;
                        if (direct || jumping) {
                            List<BlockPos> result=new ArrayList<>();
                            for (BlockPos back=p;!back.equals(key.from);back=parent.get(back)) result.add(back);
                            Collections.reverse(result);
                            return List.copyOf(result);
                        }
                    }
                    if (key.flying) {
                        for (Direction side:SIDES) {
                            BlockPos next=p.offset(side);
                            if (closed.contains(next) || Math.abs(next.getX()-key.from.getX())>40
                                    || Math.abs(next.getZ()-key.from.getZ())>40 || Math.abs(next.getY()-key.from.getY())>40) continue;
                            double g=node.cost+1;
                            if (g>=cost.getOrDefault(next,Double.POSITIVE_INFINITY) || !freeForFlight(c,next)) continue;
                            cost.put(next,g); parent.put(next,p);
                            open.add(new Node(next,g,g+estimate(next,reach)));
                        }
                        continue;
                    }
                    for (Direction side:HORIZONTAL_DIRECTIONS) {
                        for (int dy=key.jump?1:0;dy>=-1;dy--) {
                            BlockPos next=p.offset(side).add(0,dy,0);
                            if (Math.abs(next.getX()-key.from.getX())>40 || Math.abs(next.getZ()-key.from.getZ())>40
                                    || Math.abs(next.getY()-key.from.getY())>12 || closed.contains(next)) continue;
                            double g=node.cost+1+(dy>0?.45:dy<0?.25:0);
                            double previous=cost.getOrDefault(next,Double.POSITIVE_INFINITY);
                            if (g>=previous || !isWalkableNode(c,next)) continue;
                            if (dy!=0) {
                                BlockPos clearance=(dy>0?p:next).add(0,2,0);
                                if (!c.world.getBlockState(clearance).getCollisionShape(c.world,clearance).isEmpty()) continue;
                            }
                            BlockState floor=c.world.getBlockState(next.down());
                            if (floor.isOf(Blocks.ICE) || floor.isOf(Blocks.PACKED_ICE) || floor.isOf(Blocks.BLUE_ICE)) g+=.8;
                            if (g>=previous) continue;
                            cost.put(next,g); parent.put(next,p);
                            open.add(new Node(next,g,g+estimate(next,reach)));
                        }
                    }
                }
                return List.of();
            }
        }
    }

    private static boolean verticalKeysCaptured;
    private static boolean freeForFlight(MinecraftClient c,BlockPos feet) {
        if (!c.world.isInBuildLimit(feet) || !c.world.isInBuildLimit(feet.up()) || !c.world.isChunkLoaded(feet)) return false;
        if (!c.world.getBlockState(feet).isAir() || !c.world.getBlockState(feet.up()).isAir()) return false;
        return c.world.isSpaceEmpty(c.player,c.player.getBoundingBox().offset(
                feet.getX()+.5-c.player.getX(),feet.getY()-c.player.getY(),feet.getZ()+.5-c.player.getZ()));
    }
    private static boolean isWalkableNode(MinecraftClient client, BlockPos feet) {
        if (client.world == null || client.player == null
                || !client.world.isInBuildLimit(feet) || !client.world.isInBuildLimit(feet.up())
                || !client.world.isInBuildLimit(feet.down()) || !client.world.isChunkLoaded(feet) || !client.world.isChunkLoaded(feet.up())
                || !client.world.isChunkLoaded(feet.down())) return false;

        BlockPos floorPos = feet.down();
        BlockState floor = client.world.getBlockState(floorPos);
        if (floor.isOf(Blocks.MAGMA_BLOCK) || floor.isOf(Blocks.CACTUS)
                || floor.isOf(Blocks.CAMPFIRE) || floor.isOf(Blocks.SOUL_CAMPFIRE)
                || !floor.getFluidState().isEmpty()
                || !floor.isSideSolidFullSquare(client.world, floorPos, Direction.UP)) return false;

        BlockState feetState = client.world.getBlockState(feet);
        BlockState headState = client.world.getBlockState(feet.up());
        if (feetState.isOf(Blocks.LAVA) || headState.isOf(Blocks.LAVA)
                || feetState.isOf(Blocks.CACTUS) || headState.isOf(Blocks.CACTUS)
                || feetState.isOf(Blocks.FIRE) || headState.isOf(Blocks.FIRE)
                || feetState.isOf(Blocks.SOUL_FIRE) || headState.isOf(Blocks.SOUL_FIRE)
                || feetState.isOf(Blocks.MAGMA_BLOCK) || headState.isOf(Blocks.MAGMA_BLOCK)
                || feetState.isOf(Blocks.SWEET_BERRY_BUSH) || headState.isOf(Blocks.SWEET_BERRY_BUSH)
                || !feetState.getFluidState().isEmpty() || !headState.getFluidState().isEmpty()) return false;

        Box playerBox = client.player.getBoundingBox();
        double dx = feet.getX() + 0.5 - client.player.getX();
        double dy = feet.getY() - client.player.getY();
        double dz = feet.getZ() + 0.5 - client.player.getZ();
        return client.world.isSpaceEmpty(client.player, playerBox.offset(dx, dy, dz));
    }

    private static boolean reachedWaypoint(MinecraftClient client, BlockPos waypoint) {
        double dx = client.player.getX() - (waypoint.getX() + 0.5);
        double dz = client.player.getZ() - (waypoint.getZ() + 0.5);
        return dx * dx + dz * dz <= 0.16
                && Math.abs(client.player.getY() - waypoint.getY()) <= (flying(client)?.32:.65);
    }

    private static Vec3d playerPosition(MinecraftClient client) {
        return new Vec3d(client.player.getX(), client.player.getY(), client.player.getZ());
    }

    private static void releaseNavigationKeys(MinecraftClient client) {
        if (!navigationKeysCaptured) return;
        if (client != null) {
            client.options.forwardKey.setPressed(false);
            client.options.jumpKey.setPressed(false);
            client.options.sprintKey.setPressed(false);
            if (verticalKeysCaptured) client.options.sneakKey.setPressed(false);
            if (client.currentScreen == null && client.isWindowFocused() && client.player != null) {
                KeyBinding.updatePressedStates();
            }
        }
        navigationKeysCaptured = verticalKeysCaptured = false;
    }

    private static Direction getHorizontalFacing(BlockState state) {
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getEntries().entrySet()) {
            String name = entry.getKey().getName();
            if (("facing".equals(name) || "horizontal_facing".equals(name))
                    && entry.getValue() instanceof Direction direction
                    && direction.getAxis().isHorizontal()) {
                return direction;
            }
        }
        return null;
    }

    private static String propertyValueName(BlockState state, String propertyName) {
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getEntries().entrySet()) {
            if (propertyName.equals(entry.getKey().getName())) {
                return String.valueOf(entry.getValue()).toLowerCase(Locale.ROOT);
            }
        }
        return "";
    }

    private static boolean matchesBlueprintState(BlockState actual, BlockState expected) {
        if (!actual.isOf(expected.getBlock())) return false;

        // Compare placement-critical state properties by their serialized property name.
        // This includes block-local properties such as StairsBlock.FACING/HALF, which are
        // not necessarily the same Property instances as the shared Properties constants.
        Map<Property<?>, Comparable<?>> actualEntries = actual.getEntries();
        for (Map.Entry<Property<?>, Comparable<?>> entry : expected.getEntries().entrySet()) {
            String name = entry.getKey().getName();
            if (!isPlacementCriticalProperty(expected, name)) continue;
            if (!entry.getValue().equals(actualEntries.get(entry.getKey()))) return false;
        }
        return true;
    }

    private static String unsupportedPlacementState(BlockState expected) {
        if ("true".equals(propertyValueName(expected, "open"))) return "open=true";
        if ("true".equals(propertyValueName(expected, "signal_fire"))) return "signal_fire=true";
        if ("true".equals(propertyValueName(expected, "occupied"))) return "occupied=true";

        String age = propertyValueName(expected, "age");
        if (!age.isBlank()) {
            try {
                if (Integer.parseInt(age) > 0) return "age=" + age;
            } catch (NumberFormatException ignored) {
                // Non-numeric properties named age are not expected in vanilla block states.
            }
        }
        for (String property : List.of("layers", "candles", "pickles", "eggs")) {
            String value = propertyValueName(expected, property);
            if (!value.isBlank()) {
                try {
                    if (Integer.parseInt(value) > 1) return property + "=" + value;
                } catch (NumberFormatException ignored) {
                    // Keep the remaining state validation conservative.
                }
            }
        }
        return null;
    }

    private static boolean isPlacementCriticalProperty(BlockState expected, String name) {
        if (expected.getBlock() instanceof SlabBlock && "type".equals(name)) return true;
        return switch (name) {
            case "facing", "horizontal_facing", "hopper_facing", "axis", "vertical_direction", "rotation",
                    "half", "block_half", "double_block_half", "part", "hinge",
                    "waterlogged", "face", "attachment", "layers", "candles", "pickles", "eggs" -> true;
            default -> false;
        };
    }

    private static float placementYaw(Vec3d eye, Vec3d target) {
        double dx = target.x - eye.x;
        double dz = target.z - eye.z;
        return (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
    }

    private static float placementPitch(Vec3d eye, Vec3d target) {
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return (float) -Math.toDegrees(Math.atan2(dy, horizontal));
    }

    private record Ghost(int index,BlockPos pos,VoxelShape shape,int color) {}
    private static final class Ghosts {
        static final int CAP=3000;
        static List<Ghost> visible=List.of();
        static final List<Ghost> next=new ArrayList<>();
        static final List<Long> chunks=new ArrayList<>();
        static long refreshAt;
        static Vec3d center;
        static int bucket,index;
        static boolean updating;
        static void clear() {
            visible=List.of(); next.clear(); chunks.clear(); updating=false; center=null; refreshAt=0;
        }
        static void invalidate() { refreshAt=0; }
        static void begin(Vec3d camera) {
            center=camera; bucket=index=0;
            next.clear(); chunks.clear(); updating=true;
            int cx=((int)Math.floor(camera.x))>>4,cz=((int)Math.floor(camera.z))>>4;
            int r=(options.distance+15)/16;
            // Expand in chunk rings so the cap favours nearby terrain.
            for (int ring=0;ring<=r;ring++)
                for (int x=-ring;x<=ring;x++) for (int z=-ring;z<=ring;z++) {
                    if (Math.max(Math.abs(x),Math.abs(z))!=ring) continue;
                    long key=chunkKey(cx+x,cz+z);
                    if (job.chunks.containsKey(key)) chunks.add(key);
                }
        }
        static void update(MinecraftClient c) {
            Vec3d camera=c.gameRenderer.getCamera().getCameraPos();
            if (center==null || center.squaredDistanceTo(camera)>64 || !updating && tick>=refreshAt) begin(camera);
            if (!updating) return;
            int budget=512;
            double radius2=(double)options.distance*options.distance;
            while (bucket<chunks.size() && next.size()<CAP && budget>0) {
                List<Integer> ids=job.chunks.get(chunks.get(bucket));
                if (index==ids.size()) { index=0; bucket++; continue; }
                int i=ids.get(index++); budget--;
                Cell cell=job.cells.get(i); BlockPos pos=cell.pos;
                if (center.squaredDistanceTo(Vec3d.ofCenter(pos))>radius2
                        || !c.world.isInBuildLimit(pos) || !c.world.isChunkLoaded(pos)) continue;
                BlockState s=c.world.getBlockState(pos);
                boolean ok=matches(s,cell.state) && !wrongCorner(s,cell.state);
                if (ok && !options.green) continue;
                boolean obstructed=!ok && !s.isReplaceable() && !stacking(s,cell.state);
                int color=ok ? 0xFF52D688 : obstructed ? 0xFFFF5252 : 0xFF53C7F5;
                VoxelShape shape=cell.state.getOutlineShape(c.world,pos);
                next.add(new Ghost(i,pos,shape.isEmpty()?VoxelShapes.fullCube():shape,color));
            }
            if (bucket>=chunks.size() || next.size()>=CAP) {
                visible=List.copyOf(next); updating=false; refreshAt=tick+8;
            }
        }
    }
    private static void renderGhosts(WorldRenderContext context) {
        MinecraftClient c=client();
        if (!bound() || !options.ghosts || c.world==null || c.player==null || context==null
                || context.consumers()==null || context.matrices()==null || Ghosts.visible.isEmpty()) return;
        MatrixStack matrices=context.matrices();
        VertexConsumer lines=context.consumers().getBuffer(RenderLayers.lines());
        Vec3d camera=c.gameRenderer.getCamera().getCameraPos();
        double limit=(double)options.distance*options.distance;
        matrices.push();
        try {
            matrices.translate(-camera.x,-camera.y,-camera.z);
            for (Ghost g:Ghosts.visible) {
                BlockPos p=g.pos;
                double x=p.getX()+.5-camera.x,y=p.getY()+.5-camera.y,z=p.getZ()+.5-camera.z;
                if (x*x+y*y+z*z>limit) continue;
                int color=g.index==selected && g.color==0xFF53C7F5 ? 0xFFFFC247 : g.color;
                VertexRendering.drawOutline(matrices,lines,g.shape,p.getX(),p.getY(),p.getZ(),color,1.5F);
            }
        } finally { matrices.pop(); }
    }

    private static JsonObject readJsonObject(Path path) throws IOException {
        long size = Files.size(path);
        if (size > MAX_BLUEPRINT_FILE_BYTES) {
            throw new IllegalArgumentException("JSON-файл слишком большой (лимит 8 МиБ): " + path.getFileName());
        }
        JsonElement parsed = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("Ожидался JSON-объект в файле " + path.getFileName());
        }
        return parsed.getAsJsonObject();
    }

    private static JsonObject blueprintToJson(Blueprint data) {
        JsonObject root = new JsonObject();
        root.addProperty("format", 1);
        root.addProperty("name", data.name);
        root.add("origin", posToJson(data.savedOrigin));
        JsonArray blocks = new JsonArray();
        for (BlueprintBlock block : data.blocks) {
            JsonObject item = new JsonObject();
            item.addProperty("x", block.x);
            item.addProperty("y", block.y);
            item.addProperty("z", block.z);
            JsonElement encoded = BlockState.CODEC.encodeStart(JsonOps.INSTANCE, block.state)
                    .result().orElse(null);
            if (encoded == null || encoded.isJsonNull()) {
                throw new IllegalStateException("Не удалось сериализовать состояние блока: "
                        + block.state.getBlock().getName().getString());
            }
            item.add("state", encoded);
            blocks.add(item);
        }
        root.add("blocks", blocks);
        return root;
    }

    private static Blueprint readBlueprint(JsonObject root) {
        BlockPos origin = readPos(root.getAsJsonObject("origin"));
        String name = root.has("name") ? root.get("name").getAsString() : "imported";
        JsonArray array = root.getAsJsonArray("blocks");
        List<BlueprintBlock> blocks = new ArrayList<>();
        Set<String> seenCoordinates = new HashSet<>();
        if (array != null) {
            if (array.size() > MAX_SELECTION_BLOCKS) {
                throw new IllegalArgumentException("Чертёж превышает лимит " + MAX_SELECTION_BLOCKS + " блоков");
            }
            for (JsonElement element : array) {
                JsonObject item = element.getAsJsonObject();
                JsonElement encodedState = item.get("state");
                if (encodedState == null || encodedState.isJsonNull()) {
                    throw new IllegalArgumentException("В чертеже у одного из блоков отсутствует состояние.");
                }
                DataResult<BlockState> decoded = BlockState.CODEC.parse(JsonOps.INSTANCE, encodedState);
                BlockState state = decoded.result().orElse(null);
                if (state == null) {
                    throw new IllegalArgumentException("В чертеже найдено неизвестное или повреждённое состояние блока.");
                }
                if (state.isAir()) continue;
                int x = item.get("x").getAsInt();
                int y = item.get("y").getAsInt();
                int z = item.get("z").getAsInt();
                if (Math.abs((long) x) > MAX_BLUEPRINT_OFFSET
                        || Math.abs((long) y) > MAX_BLUEPRINT_OFFSET
                        || Math.abs((long) z) > MAX_BLUEPRINT_OFFSET) {
                    throw new IllegalArgumentException("Смещение блока выходит за допустимые границы мира.");
                }
                String coordinateKey = x + ":" + y + ":" + z;
                if (!seenCoordinates.add(coordinateKey)) {
                    throw new IllegalArgumentException("В чертеже повторяются координаты блока: " + coordinateKey);
                }
                blocks.add(new BlueprintBlock(x, y, z, state));
                if (blocks.size() > MAX_SELECTION_BLOCKS) {
                    throw new IllegalArgumentException("Чертёж превышает лимит " + MAX_SELECTION_BLOCKS + " блоков");
                }
            }
        }
        sortBlueprintBlocks(blocks);
        return new Blueprint(name, origin, blocks);
    }

    private static void sortBlueprintBlocks(List<BlueprintBlock> blocks) {
        // First build the main structure, then wall/ceiling attachments that need it as support.
        blocks.sort(Comparator.comparingInt((BlueprintBlock block) -> isAttachmentBlock(block.state) ? 1 : 0)
                .thenComparingInt(BlueprintBlock::y)
                .thenComparingInt(AutoBuild::structuralPriority)
                .thenComparingInt(BlueprintBlock::x)
                .thenComparingInt(BlueprintBlock::z));
    }

    private static boolean isAttachmentBlock(BlockState state) {
        var block = state.getBlock();
        if (block instanceof WallTorchBlock || block instanceof LadderBlock
                || block instanceof WallSignBlock || block instanceof WallHangingSignBlock
                || block instanceof TripwireHookBlock || block instanceof VineBlock
                || block instanceof GlowLichenBlock) {
            return true;
        }
        String face = propertyValueName(state, "face");
        if (!face.isEmpty()) return true;
        return "true".equals(propertyValueName(state, "hanging"));
    }

    private static int structuralPriority(BlueprintBlock block) {
        String part = propertyValueName(block.state, "part");
        String half = propertyValueName(block.state, "half");
        String doubleHalf = propertyValueName(block.state, "double_block_half");
        String blockHalf = propertyValueName(block.state, "block_half");
        if ("foot".equals(part) || "lower".equals(half)
                || "lower".equals(doubleHalf) || "lower".equals(blockHalf)
                || "bottom".equals(half) || "bottom".equals(blockHalf)) return 0;
        if ("head".equals(part) || "upper".equals(half)
                || "upper".equals(doubleHalf) || "upper".equals(blockHalf)
                || "top".equals(half) || "top".equals(blockHalf)) return 1;
        return 0;
    }

    private static String fingerprint(Blueprint data) {
        try {
            byte[] input = GSON.toJson(blueprintToJson(data)).getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static JsonObject posToJson(BlockPos pos) {
        JsonObject json = new JsonObject();
        json.addProperty("x", pos.getX());
        json.addProperty("y", pos.getY());
        json.addProperty("z", pos.getZ());
        return json;
    }

    private static BlockPos readPos(JsonObject json) {
        if (json == null) return BlockPos.ORIGIN;
        return new BlockPos(json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt());
    }

    private static void writeJsonAtomically(Path target, JsonObject json) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        byte[] bytes=GSON.toJson(json).getBytes(StandardCharsets.UTF_8);
        if (bytes.length>MAX_BLUEPRINT_FILE_BYTES) throw new IOException("Файл больше 8 МиБ. Выдели меньшую область.");
        Files.write(temporary, bytes);
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String currentWorldKey(MinecraftClient client) {
        String dimension = client.world == null ? "unknown" : client.world.getRegistryKey().getValue().toString();
        MinecraftServer integratedServer = client.getServer();
        if (integratedServer != null) {
            Path folder = integratedServer.getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
            return "singleplayer-folder:" + folder.getFileName() + "|" + dimension;
        }
        if (client.getCurrentServerEntry() != null) {
            return "server:" + client.getCurrentServerEntry().address + "|" + dimension;
        }
        return "unknown|" + dimension;
    }

    private static final class Panel extends Screen {
        private static final String[] TABS={"Стройка","Слои","Файлы","Запасы","Опции"};
        int tab,page,left,top,w,h,body,step,bh,rows,revision;
        String name="",from="",to="";
        Path confirm;
        Job displayed;
        List<Material> stock=List.of();
        Panel(int tab) { super(Text.literal("AutoBuild")); this.tab=tab; }
        private void refresh() { clearChildren(); init(); }
        private void tab(int next) {
            tab=next; page=0; confirm=null;
            if (next==2) refreshFiles();
            refresh();
        }
        @Override public void tick() {
            if (displayed!=job || tab==2 && fileRevision!=revision) refresh();
        }
        private String fit(String s,int width) {
            return textRenderer.getWidth(s)<=width ? s : textRenderer.trimToWidth(s,Math.max(1,width-10))+"…";
        }
        private void button(String text,int x,int y,int width,Runnable action) {
            addDrawableChild(ButtonWidget.builder(Text.literal(fit(text,width-7)),b -> action.run())
                    .dimensions(x,y,width,bh).build());
        }
        private void pair(int row,String a,Runnable first,String b,Runnable second) {
            int half=(w-20)/2;
            button(a,left+8,body+row*step,half,first);
            button(b,left+12+half,body+row*step,half,second);
        }
        private void field(int x,int y,int width,String label,String value,Consumer<String> onChange) {
            TextFieldWidget f=new TextFieldWidget(textRenderer,x,y,width,bh,Text.literal(label));
            f.setMaxLength(48); f.setText(value); f.setChangedListener(onChange);
            addDrawableChild(f);
        }
        private void toggle(Runnable r) {
            if (busy) return;
            r.run(); changedOptions(); refresh();
        }
        private static int cycle(int value,int min,int max,int by) {
            return value+by>max ? min : value+by;
        }
        @Override protected void init() {
            w=Math.min(450,width-10); h=Math.min(326,height-10);
            left=(width-w)/2; top=(height-h)/2;
            step=Math.clamp((h-115)/4,14,24);
            bh=step-3;
            body=top+69;
            rows=Math.max(1,(h-112)/step-2);
            revision=fileRevision;
            if (displayed!=job) { from=to=""; page=0; displayed=job; }
            int tabW=(w-16)/TABS.length;
            for (int i=0;i<TABS.length;i++) {
                int n=i;
                button(TABS[i],left+8+i*tabW,top+43,tabW-2,() -> tab(n));
            }
            if (tab==0) {
                pair(0,"Старт / продолжить",() -> {
                    if (!running) start(client);
                    if (running) client.setScreen(null);
                },"Пауза и запись",() -> pause(client,"Пауза."));
                pair(1,"Угол 1 [F6]",() -> markSelection(client,true),"Угол 2 [F7]",() -> markSelection(client,false));
                pair(2,"Сохранить [F8]",() -> capture(client,""),"Точка здесь [G]",() -> anchor(client));
                pair(3,"Фантомы • "+onOff(options.ghosts),() -> toggle(() -> options.ghosts=!options.ghosts),
                        "Материалы",() -> tab(3));
            } else if (tab==1 && job!=null) {
                if (from.isEmpty()) from=Integer.toString(job.lo);
                if (to.isEmpty()) to=Integer.toString(job.hi);
                pair(0,"Поворот "+(job.turn*90)+"° →",() -> {
                    changePlan(client,job.turn+1,job.mirror,job.lo,job.hi); refresh();
                },"Зеркало X • "+onOff(job.mirror),() -> {
                    changePlan(client,job.turn,!job.mirror,job.lo,job.hi); refresh();
                });
                int half=(w-20)/2;
                field(left+8,body+2*step,half,"От Y",from,s -> from=s);
                field(left+12+half,body+2*step,half,"До Y",to,s -> to=s);
                pair(3,"Применить слои",() -> {
                    try {
                        changePlan(client,job.turn,job.mirror,Integer.parseInt(from.strip()),Integer.parseInt(to.strip()));
                        refresh();
                    } catch (NumberFormatException ex) { tell(client,"Введи два целых значения Y."); }
                },"Все слои",() -> { changePlan(client,job.turn,job.mirror,job.min,job.max); refresh(); });
            } else if (tab==2) {
                field(left+8,body,w-121,"Имя нового чертежа",name,s -> name=s);
                button("Сохранить как",left+w-109,body,101,() -> capture(client,name));
                paging(files.size());
                for (int row=0;row<rows;row++) {
                    int i=page*rows+row;
                    if (i>=files.size()) break;
                    Path file=files.get(i);
                    int y=body+(row+1)*step;
                    button(file.getFileName().toString(),left+8,y,w-96,() -> load(client,file));
                    button(file.equals(confirm) ? "Подтвердить" : "В архив",left+w-84,y,76,() -> {
                        if (file.equals(confirm)) { archive(client,file); confirm=null; }
                        else { confirm=file; refresh(); }
                    });
                }
            } else if (tab==3) {
                stock=materials(client);
                paging(stock.size());
            } else if (tab==4) {
                pair(0,"Автоходьба • "+onOff(options.walk),() -> toggle(() -> options.walk=!options.walk),
                        "Прыжки • "+onOff(options.jump),() -> toggle(() -> options.jump=!options.jump));
                pair(1,"Опоры • "+onOff(options.supports),() -> toggle(() -> options.supports=!options.supports),
                        "Из рюкзака • "+onOff(options.supply),() -> toggle(() -> options.supply=!options.supply));
                pair(2,"Радиус • "+options.distance,() -> toggle(() -> options.distance=cycle(options.distance,16,96,16)),
                        "Зелёные • "+onOff(options.green),() -> toggle(() -> options.green=!options.green));
                pair(3,"Интервал • "+options.interval+" т.",() -> toggle(() -> options.interval=cycle(options.interval,5,30,1)),
                        "По умолчанию",() -> toggle(() -> options=new Options()));
            }
            button("Закрыть",left+w-82,top+h-bh-8,74,() -> client.setScreen(null));
        }
        private void paging(int count) {
            int pages=Math.max(1,(count+rows-1)/rows);
            page=Math.clamp(page,0,pages-1);
            int y=body+(rows+1)*step;
            int side=(w-24)/3;
            button("← Назад",left+8,y,side,() -> { page=Math.floorMod(page-1,pages); confirm=null; refresh(); });
            button((page+1)+" / "+pages+" ↻",left+12+side,y,side,() -> { if(tab==2)refreshFiles(); refresh(); });
            button("Далее →",left+16+2*side,y,side,() -> { page=(page+1)%pages; confirm=null; refresh(); });
        }
        private void label(DrawContext g,String text,int x,int y,int max,int color) {
            g.drawTextWithShadow(textRenderer,Text.literal(fit(text,max)),x,y,color);
        }
        @Override public void render(DrawContext g,int mouseX,int mouseY,float delta) {
            g.fill(0,0,width,height,0x88040912);
            g.fill(left,top,left+w,top+h,0xFA15202E);
            g.fill(left,top,left+w,top+2,0xFF52D5E8);
            int x=left+9;
            String title="AutoBuild  •  "+(creative(client)?"Креатив":"Выживание")+"  •  "+
                    (busy?"Загрузка":running?"Ожидание закрытия меню":"Пауза");
            label(g,title,x,top+7,w-18,0xFFFFFFFF);
            String summary=job==null ? "Выбери чертёж в разделе «Файлы»" :
                    job.count+"/"+job.size()+"   "+eta()+"   •   "+job.base.name+"   •   Опоры "+job.supports;
            label(g,summary,x,top+21,w-18,0xFFD8E5EF);
            g.fill(x,top+34,left+w-9,top+38,0xFF0B121B);
            if (job!=null && job.size()>0) g.fill(x,top+34,x+(w-18)*job.count/job.size(),top+38,0xFF55D4AE);
            int tx=left+8+tab*((w-16)/TABS.length);
            g.fill(tx,top+43+bh,tx+(w-16)/TABS.length-2,top+45+bh,0xFF52D5E8);
            if (tab==1) {
                String hint=job==null ? "Сначала загрузи чертёж" : "От Y до Y относительно G • диапазон "+job.min+" … "+job.max;
                label(g,hint,x,body+step+3,w-18,0xFFE7F1FF);
            } else if (tab==2 && files.isEmpty()) {
                label(g,"Нет файлов. Для сохранения отметь F6 и F7.",x,body+step+2,w-18,0xFFC6DAEA);
            } else if (tab==3) {
                int numbers=left+w-132;
                label(g,"Осталось по плану",x,body+3,w-150,0xFF88DFFF);
                label(g,"Надо / Есть / Нет",numbers,body+3,124,0xFF88DFFF);
                if (stock.isEmpty()) label(g,"Материалы не требуются",x,body+step+2,w-18,0xFF70D692);
                for (int r=0;r<rows && page*rows+r<stock.size();r++) {
                    Material a=stock.get(page*rows+r);
                    int y=body+(r+1)*step+3;
                    int color=a.missing>0 ? 0xFFFF978A : 0xFF93E4BE;
                    label(g,a.name,x,y,w-150,color);
                    label(g,a.need+" / "+a.have+" / "+a.missing,numbers,y,124,color);
                }
            }
            int span=w-102;
            String line=textRenderer.trimToWidth(status,span);
            label(g,line,x,top+h-32,span,0xFFFFCD79);
            if (line.length()<status.length()) label(g,status.substring(line.length()).stripLeading(),x,top+h-20,span,0xFFFFCD79);
            super.render(g,mouseX,mouseY,delta);
        }
        @Override public boolean shouldPause() { return false; }
    }
}
