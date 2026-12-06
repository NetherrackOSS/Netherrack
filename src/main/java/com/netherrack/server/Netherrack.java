package com.netherrack.server;

import com.netherrack.api.plugin.PluginLoadOrder;
import com.netherrack.server.command.AvailableCommands;
import com.netherrack.server.command.BanCommand;
import com.netherrack.server.command.BanListCommand;
import com.netherrack.server.command.ClearCommand;
import com.netherrack.server.command.CommandManager;
import com.netherrack.server.command.ConsoleCommandSender;
import com.netherrack.server.command.DeopCommand;
import com.netherrack.server.command.DifficultyCommand;
import com.netherrack.server.command.GamemodeCommand;
import com.netherrack.server.command.GameruleCommand;
import com.netherrack.server.command.GiveCommand;
import com.netherrack.server.command.HelpCommand;
import com.netherrack.server.command.KickCommand;
import com.netherrack.server.command.KillCommand;
import com.netherrack.server.command.OpCommand;
import com.netherrack.server.command.PardonCommand;
import com.netherrack.server.command.PluginsCommand;
import com.netherrack.server.command.ReloadCommand;
import com.netherrack.server.command.StopCommand;
import com.netherrack.server.command.SummonCommand;
import com.netherrack.server.command.TimeCommand;
import com.netherrack.server.command.TpCommand;
import com.netherrack.server.command.VersionCommand;
import com.netherrack.server.command.WeatherCommand;
import com.netherrack.server.command.WhitelistCommand;
import com.netherrack.server.crafting.Recipes;
import com.netherrack.server.entity.ItemEntities;
import com.netherrack.server.entity.MobEntities;
import com.netherrack.server.entity.TntEntities;
import com.netherrack.server.network.ChunkViews;
import com.netherrack.server.network.NetherNetServer;
import com.netherrack.server.network.TripwireSensor;
import com.netherrack.server.player.BanEntry;
import com.netherrack.server.player.BanList;
import com.netherrack.server.player.GameModes;
import com.netherrack.server.player.Permission;
import com.netherrack.server.player.Permissions;
import com.netherrack.server.player.Player;
import com.netherrack.server.player.PlayerData;
import com.netherrack.server.player.PlayerIdentities;
import com.netherrack.server.player.PlayerManager;
import com.netherrack.server.player.PlayerSurvival;
import com.netherrack.server.player.Whitelist;
import com.netherrack.server.network.SessionDisconnect;
import com.netherrack.server.plugin.EventBridge;
import com.netherrack.server.plugin.PluginManagerImpl;
import com.netherrack.server.setup.Lang;
import com.netherrack.server.setup.SetupWizard;
import com.netherrack.server.util.AnsiSupport;
import com.netherrack.server.util.Console;
import com.netherrack.server.util.LoggingConfig;
import com.netherrack.server.util.Logger;
import com.netherrack.server.util.NettyLogBridge;
import com.netherrack.server.util.Scheduler;
import com.netherrack.server.world.LiquidFlow;
import com.netherrack.server.world.World;
import com.netherrack.server.world.WorldManager;

import java.nio.file.Files;
import org.cloudburstmc.protocol.bedrock.data.GameType;
import org.jline.reader.UserInterruptException;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Netherrack {

    public static final String VERSION = VersionInfo.VERSION;

    /** 20 ticks a second. */
    private static final long TICK_MILLIS = 50;
    private static final int TPS_SAMPLE_TICKS = 20;
    private static final long AUTOSAVE_SECONDS = 30;

    private final ServerConfig config;
    private final NetherrackConfig settings;
    private final NetherNetServer netherNetServer;
    private final PlayerManager playerManager = new PlayerManager(this);
    private final WorldManager worldManager;
    private final CommandManager commandManager;
    private final PluginManagerImpl pluginManager;
    private World world;
    private ItemEntities itemEntities;
    private MobEntities mobEntities;
    private TntEntities tntEntities;
    private LiquidFlow liquidFlow;
    private ChunkViews chunkViews;
    private TripwireSensor tripwires;
    private final Scheduler scheduler = new Scheduler();
    private final java.util.concurrent.atomic.AtomicLong lastTickMillis =
            new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
    private final java.util.concurrent.atomic.AtomicReference<long[]> recentTickNanos =
            new java.util.concurrent.atomic.AtomicReference<>(new long[TPS_SAMPLE_TICKS]);
    private final java.util.concurrent.atomic.AtomicInteger recentTickCount =
            new java.util.concurrent.atomic.AtomicInteger();
    private ScheduledExecutorService titleUpdater;
    private Map<String, String> wizardSettings = Map.of();
    private Permissions permissions;
    private Whitelist whitelist;
    private BanList bans;
    private PlayerIdentities playerIdentities;
    private ScheduledExecutorService ticker;
    private ScheduledExecutorService autosave;
    private boolean worldClosed;
    private volatile boolean running = true;
    private final java.util.concurrent.atomic.AtomicBoolean stopping = new java.util.concurrent.atomic.AtomicBoolean();

    public Netherrack() {
        this.config = new ServerConfig(Path.of("server.properties"));
        this.settings = new NetherrackConfig(NetherrackConfig.FILE);
        this.netherNetServer = new NetherNetServer(config);
        this.worldManager = new WorldManager(config, settings);

        this.commandManager = new CommandManager();
        commandManager.register(new StopCommand());
        commandManager.register(new SummonCommand());
        commandManager.register(new VersionCommand());
        commandManager.register(new HelpCommand());
        commandManager.register(new GamemodeCommand());
        commandManager.register(new DifficultyCommand());
        commandManager.register(new GameruleCommand());
        commandManager.register(new TimeCommand());
        commandManager.register(new WeatherCommand());
        commandManager.register(new OpCommand());
        commandManager.register(new DeopCommand());
        commandManager.register(new KillCommand());
        commandManager.register(new KickCommand());
        commandManager.register(new TpCommand());
        commandManager.register(new GiveCommand());
        commandManager.register(new ClearCommand());
        commandManager.register(new ReloadCommand());
        commandManager.register(new PluginsCommand());
        commandManager.register(new WhitelistCommand());
        commandManager.register(new BanCommand());
        commandManager.register(new PardonCommand());
        commandManager.register(new BanListCommand());

        this.pluginManager = new PluginManagerImpl(this, Path.of("plugins"));
    }

    public ServerConfig getConfig() {
        return config;
    }

    public PlayerManager getPlayerManager() {
        return playerManager;
    }

    public Permissions getPermissions() {
        return permissions;
    }

    public Whitelist getWhitelist() {
        return whitelist;
    }

    public BanList getBans() {
        return bans;
    }

    /** The Nukkit-style per-player identity files plugins use for offline player lookups. */
    public PlayerIdentities getPlayerIdentities() {
        return playerIdentities;
    }

    /** The matching ban, if this player is banned. Expired entries are discarded as they're read. */
    public BanEntry banFor(String name, String xuid, String uuid) {
        return bans == null ? null : bans.matching(name, xuid, uuid);
    }

    /** Nukkit's ban wording, with the stored reason appended when there is one. */
    public String getBanMessage(String reason) {
        String message = settings.getString("messages.server-ban");
        if (message == null || message.isBlank()) {
            message = "You are banned!";
        }
        return reason == null || reason.isBlank() ? message : message + " Reason: " + reason;
    }

    /** Whether only whitelisted players and operators may join right now. */
    public boolean isWhitelistEnabled() {
        return config.getBoolean("white-list", false);
    }

    public void setWhitelistEnabled(boolean enabled) {
        config.setBoolean("white-list", enabled);
    }

    /** Re-reads whitelist.json, so hand-edited entries take effect with /whitelist reload. */
    public void reloadWhitelist() {
        whitelist.reload();
    }

    /** Whether clients must authenticate with Xbox Live, as Nukkit's xbox-auth setting does. */
    public boolean isOnlineMode() {
        return config.getBoolean("online-mode", true);
    }

    /**
     * Operators always pass, and an empty XUID is fine for offline accounts: the whitelist entry
     * may be by gamertag or UUID instead.
     */
    public boolean isWhitelisted(String name, String xuid, String uuid) {
        if (!isWhitelistEnabled()) {
            return true;
        }
        if (permissions != null && permissions.of(xuid) == Permission.OPERATOR) {
            return true;
        }
        return whitelist != null && whitelist.contains(name, xuid, uuid);
    }

    /** The disconnect reason for a login without Xbox Live authentication when it is required. */
    public String getOnlineModeMessage() {
        String message = settings.getString("messages.server-online-mode");
        return message == null || message.isBlank()
                ? "You must be signed into Xbox Live to join this server!" : message;
    }

    /** The disconnect reason from netherrack.yml, with a safe fallback for older configs. */
    public String getWhitelistMessage() {
        String message = settings.getString("messages.server-whitelist");
        return message == null || message.isBlank() ? "You are not whitelisted on this server!" : message;
    }

    /**
     * The command level operators get: op-permission-level from server.properties, 0 to 4.
     * See Command.getPermissionLevel() - at 4, operators may also stop the server.
     */
    public int getOpPermissionLevel() {
        return Math.max(0, Math.min(4, config.getInt("op-permission-level", 2)));
    }

    /** The command level that goes with a permission. */
    public int commandLevelFor(Permission permission) {
        return permission == Permission.OPERATOR ? getOpPermissionLevel() : 0;
    }

    /**
     * Gives an online player a permission, telling their client what they may now do -
     * including which commands to suggest.
     */
    public void applyPermission(Player player, Permission permission) {
        player.setPermission(permission, commandLevelFor(permission));
        player.sendAbilities();
        player.getSession().sendPacket(AvailableCommands.forPlayer(commandManager, this, player));
    }

    public ItemEntities getItemEntities() {
        return itemEntities;
    }

    public MobEntities getMobEntities() {
        return mobEntities;
    }

    /** Lit TNT in the world, including the fuses ticked and the blasts they set off. */
    public TntEntities getTntEntities() {
        return tntEntities;
    }

    /** Water and lava settling back into holes left by blocks, buckets and explosions. */
    public LiquidFlow getLiquidFlow() {
        return liquidFlow;
    }

    /** Things to do some ticks from now, like a pressed button popping back out. */
    public Scheduler getScheduler() {
        return scheduler;
    }

    public ChunkViews getChunkViews() {
        return chunkViews;
    }

    /** The furthest players may see, in chunks: view-distance from server.properties. */
    public int getViewDistance() {
        return Math.max(1, config.getInt("view-distance", 32));
    }

    public CommandManager getCommandManager() {
        return commandManager;
    }

    public PluginManagerImpl getPluginManager() {
        return pluginManager;
    }

    /** The loaded world, or null during the early part of startup. */
    public World getWorld() {
        return world;
    }

    public static void main(String[] args) {
        // Turn on Windows' virtual-terminal processing before anything logs.
        AnsiSupport.init();
        // Read the logging sections next, so even the first line the server prints uses them.
        // A missing netherrack.yml leaves the built-in defaults in place until the normal
        // config load writes the file later in startup.
        Logger.configure(LoggingConfig.from(NetherrackConfig.readQuietly(NetherrackConfig.FILE)));
        NettyLogBridge.install();
        new Netherrack().start();
    }

    private void start() {
        Logger.openLogFile(Path.of("logs", "latest.log"));
        boolean firstRun = !Files.exists(Path.of("server.properties"));

        // Printed before a language is known either way, same as the wizard's own first
        // screen - there's nothing to translate it into yet.
        Logger.info("Starting Netherrack server version " + VERSION);

        String language = Lang.DEFAULT_CODE;
        if (firstRun) {
            Logger.info("First-time setup detected. Launching setup wizard...");
            SetupWizard.Result setup = new SetupWizard().run();
            if (setup == null) {
                Logger.error("Setup wizard did not accept the license. Startup has been cancelled.");
                System.exit(1);
                return;
            }
            language = setup.language();
            wizardSettings = setup.settings();
        }

        // Set before config.load() too, so messages like "server.properties not found"
        // (logged from inside that call, on a first run) are already in the right language.
        Lang.current = new Lang(language);

        config.load(language, wizardSettings);
        Lang.current = new Lang(config.get("language", language));
        Lang lang = Lang.current;
        settings.load(config);

        permissions = Permissions.load(Permissions.FILE, defaultPermission());
        whitelist = Whitelist.load(Whitelist.FILE);
        bans = BanList.load(BanList.FILE);
        playerIdentities = PlayerIdentities.load(PlayerIdentities.DIRECTORY);

        if (!isOnlineMode()) {
            Logger.warn(lang.get("server.xbox_auth_disabled"));
        }
        NettyLogBridge.setDebug(settings.getBoolean("logs.debug"));
        if (NettyLogBridge.isDebug()) {
            Logger.warn(lang.get("server.debug_enabled"));
        }

        // STARTUP plugins get their callbacks here, before the world and listener exist. Their
        // jars are read once; the POSTWORLD callbacks come after those are ready below.
        pluginManager.discover();
        pluginManager.callOnLoad(PluginLoadOrder.STARTUP);

        String ip = config.get("server-ip", "0.0.0.0");
        int port = config.getInt("server-port", 19132);
        String levelName = config.get("level-name", "Bedrock level");
        int maxPlayers = config.getInt("max-players", 20);

        sleep(150);
        Logger.info(lang.get("server.preparing_level", levelName));
        try {
            world = worldManager.loadOrCreate(levelName);
        } catch (Exception e) {
            // Running on without the world's storage would lose everything players build.
            Logger.error(lang.get("server.level_unreadable", levelName, e.getMessage()));
            System.exit(1);
            return;
        }
        // Listening at the world level catches every hole left behind, whether it came from
        // TNT, a bucket, a broken block or a plugin, without each caller wiring up fluids.
        // The listeners go on before the spawn chunk is loaded, so saved water and lava get
        // their first update as the chunk comes in rather than sitting still after a restart.
        liquidFlow = new LiquidFlow(world, playerManager);
        world.setBlockChangeListener(liquidFlow::onBlockChanged);
        world.setChunkLoadListener(liquidFlow::onChunkLoaded);
        world.getChunk(world.getSpawnX() >> 4, world.getSpawnZ() >> 4);
        // Ctrl+C or closing the console window still saves the world.
        Runtime.getRuntime().addShutdownHook(new Thread(this::closeWorld, "World save"));
        startAutosave();

        sleep(150);
        Logger.info(lang.get("server.opening", ip, port));
        itemEntities = new ItemEntities(this, world, playerManager);
        mobEntities = new MobEntities(this, world, playerManager);
        mobEntities.load();
        tntEntities = new TntEntities(this, world, playerManager);
        chunkViews = new ChunkViews(world);
        // The recipes load now rather than at a first player's join, so nobody waits for
        // the file's parsing, and the operator sees the count before anyone connects.
        Recipes.get();
        tripwires = new TripwireSensor(world, playerManager);
        startTicking();
        startTerminalTitle();
        netherNetServer.start(world, playerManager, this);
        // Signaling is bound now, so report the build from here on - the same details /version
        // gives, followed by the license the server is distributed under.
        Logger.info(lang.get("server.version_info", VERSION, VersionInfo.GIT_COMMIT));
        Logger.info(lang.get("server.license_notice"));

        sleep(150);
        Logger.info(lang.get("server.early_build"));

        sleep(300);
        Logger.info(lang.get("server.preparing_spawn"));

        sleep(300);
        Logger.info(lang.get("server.thread_running"));
        Logger.info(lang.get("server.done", maxPlayers));

        pluginManager.callOnLoad(PluginLoadOrder.POSTWORLD);
        pluginManager.enableAll();
        // Fired after onEnable() so listeners registered there hear the server is ready.
        EventBridge.serverStart(this);

        runConsoleLoop();
    }

    /**
     * Runs the commands typed at the console, one line at a time. Ctrl+C at the prompt stops
     * the server as the stop command does. If the console's input runs out, as piped input
     * can, the server runs on without it.
     */
    private void runConsoleLoop() {
        Console.open(AnsiSupport.getTerminal());
        while (running) {
            String line;
            try {
                line = Console.readLine();
            } catch (UserInterruptException e) {
                shutdown();
                return;
            } catch (RuntimeException e) {
                Logger.error("Console loop terminated: " + e.getMessage());
                return;
            }
            if (line == null) {
                Logger.warn(Lang.current.get("server.console_closed"));
                return;
            }
            commandManager.dispatch(this, ConsoleCommandSender.INSTANCE, line.trim());
        }
    }

    /**
     * Stops the server. Safe to call from any thread, and more than once: the stopping itself
     * always runs on its own thread, never the caller's. That matters when a player's /stop
     * arrives on a network thread - closing the server channel waits on that same thread to
     * close the player's connection, so stopping from it would wait on itself forever (the
     * player gets kicked and the server never stops, and a second /stop from the console
     * then waits on the same stuck close).
     */
    public void shutdown() {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        Thread thread = new Thread(this::stopServer, "main");
        thread.start();
    }

    private void stopServer() {
        Logger.info(Lang.current.get("server.stopping"));
        EventBridge.serverStop(this);
        // Players see why they were let go, rather than losing the connection.
        String message = settings.getString("messages.server-shutdown");
        for (Player player : List.copyOf(playerManager.getPlayers())) {
            SessionDisconnect.disconnect(player.getSession(), message);
        }
        sleep(200);
        try {
            netherNetServer.stop();
        } catch (RuntimeException e) {
            Logger.error("Error closing the network listener: " + e);
        }
        pluginManager.disableAll();
        ticker.shutdownNow();
        closeWorld();
        Logger.info(Lang.current.get("server.closed"));
        running = false;
        System.exit(0);
    }

    /**
     * Saves the world and closes its storage, once: on stopping the server, or from the
     * shutdown hook when the process is ended some other way.
     */
    private synchronized void closeWorld() {
        if (world == null || worldClosed) {
            return;
        }
        worldClosed = true;
        if (autosave != null) {
            autosave.shutdownNow();
        }
        if (titleUpdater != null) {
            titleUpdater.shutdownNow();
        }
        Logger.info(Lang.current.get("server.saving_level", config.get("level-name", "Bedrock level")));
        savePlayers();
        if (mobEntities != null) {
            mobEntities.save();
        }
        world.saveLevelDat();
        world.close();
    }

    /** Saves every player still online, where they are and what they have. */
    private void savePlayers() {
        for (Player player : playerManager.getPlayers()) {
            world.savePlayer(player.getUuid(), PlayerData.save(player));
        }
    }

    /** Writes what's changed in the world every so often, so a crash loses little. */
    private void startAutosave() {
        autosave = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "World autosave");
            thread.setDaemon(true);
            return thread;
        });
        autosave.scheduleWithFixedDelay(() -> {
            try {
                savePlayers();
                if (mobEntities != null) {
                    mobEntities.save();
                }
                int saved = world.save();
                world.saveLevelDat();
                if (saved > 0) {
                    Logger.debug("Autosave wrote " + saved + " chunks.");
                }
            } catch (Exception e) {
                Logger.error("Error during autosave: " + e);
            }
        }, AUTOSAVE_SECONDS, AUTOSAVE_SECONDS, TimeUnit.SECONDS);
    }

    /** The game mode players join in, and "default" stands for: "gamemode" in server.properties. */
    public GameType getDefaultGameMode() {
        String configured = config.get("gamemode", "survival");
        GameType gameMode = GameModes.parse(configured);
        if (gameMode == null) {
            Logger.warn("Unknown gamemode \"" + configured + "\" in server.properties, using survival.");
            return GameType.SURVIVAL;
        }
        return gameMode;
    }

    /** The world's difficulty: 0 peaceful, 1 easy, 2 normal, 3 hard. */
    public int getDifficulty() {
        return world != null ? world.getDifficulty() : parseDifficulty(config.get("difficulty", "normal"));
    }

    public void setDifficulty(int difficulty) {
        int clamped = Math.max(0, Math.min(3, difficulty));
        config.set("difficulty", difficultyName(clamped));
        if (world != null) {
            world.setDifficulty(clamped);
        }
    }

    public static int parseDifficulty(String value) {
        if (value == null) {
            return 2;
        }
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "peaceful", "p", "0" -> 0;
            case "easy", "e", "1" -> 1;
            case "normal", "n", "2" -> 2;
            case "hard", "h", "3" -> 3;
            default -> 2;
        };
    }

    public static String difficultyName(int difficulty) {
        return switch (difficulty) {
            case 0 -> "peaceful";
            case 1 -> "easy";
            case 2 -> "normal";
            case 3 -> "hard";
            default -> "normal";
        };
    }

    /** default-player-permission-level from server.properties: what players without a permissions.json entry get. */
    private Permission defaultPermission() {
        String configured = config.get("default-player-permission-level", "member");
        Permission permission = Permission.fromName(configured);
        if (permission == null) {
            Logger.warn("Unknown default-player-permission-level \"" + configured
                    + "\" in server.properties, using member. Expected visitor, member or operator.");
            return Permission.MEMBER;
        }
        return permission;
    }

    /**
     * Runs the world 20 times a second, as vanilla does: everything that changes on its
     * own over time, such as dropped items falling and being picked up, TNT fuses burning
     * down, tripwire pressed by the players walking through it, players getting the chunks
     * around them as they move, and the players and items in those chunks appearing to them.
     * A tick that throws is logged and the next one runs anyway - an uncaught exception would
     * otherwise stop the schedule for good.
     */
    private void recordTick(long nanos) {
        lastTickMillis.set(System.currentTimeMillis());
        long[] samples = recentTickNanos.get();
        int index = recentTickCount.getAndIncrement() % TPS_SAMPLE_TICKS;
        samples[index] = nanos;
    }

    private double getTicksPerSecond() {
        long[] samples = recentTickNanos.get();
        int count = Math.min(recentTickCount.get(), TPS_SAMPLE_TICKS);
        if (count == 0) {
            return 20.0;
        }
        long total = 0;
        for (int i = 0; i < count; i++) {
            total += samples[i];
        }
        if (total <= 0) {
            return 20.0;
        }
        double averageNanos = (double) total / count;
        double tps = 1_000_000_000.0 / Math.max(averageNanos, TICK_MILLIS * 1_000_000.0);
        return Math.min(20.0, tps);
    }

    private double getTickLoadPercent() {
        long[] samples = recentTickNanos.get();
        int count = Math.min(recentTickCount.get(), TPS_SAMPLE_TICKS);
        if (count == 0) {
            return 0.0;
        }
        long total = 0;
        for (int i = 0; i < count; i++) {
            total += samples[i];
        }
        double averageMillis = ((double) total / count) / 1_000_000.0;
        return Math.max(0.0, (averageMillis / TICK_MILLIS) * 100.0);
    }

    private void startTerminalTitle() {
        if (!isWindows()) {
            return;
        }
        titleUpdater = Executors.newSingleThreadScheduledExecutor(runnable -> new Thread(runnable, "Terminal title"));
        titleUpdater.scheduleAtFixedRate(() -> {
            try {
                updateTerminalTitle();
            } catch (RuntimeException e) {
                Logger.debug("Could not update terminal title: " + e.getMessage());
            }
        }, 0, 1, TimeUnit.SECONDS);
    }

    private void updateTerminalTitle() {
        int online = playerManager.getPlayers().size();
        int max = config.getInt("max-players", 20);
        Runtime runtime = Runtime.getRuntime();
        long used = runtime.totalMemory() - runtime.freeMemory();
        long maxMemory = runtime.maxMemory();
        int memoryPercent = maxMemory > 0 ? (int) Math.round((used * 100.0) / maxMemory) : 0;
        double tps = getTicksPerSecond();
        double load = getTickLoadPercent();
        String title = String.format(java.util.Locale.ROOT,
                "Netherrack v%s | Online: %d/%d | Memory: %d%% | TPS: %.1f | Load: %.2f%%",
                VERSION, online, max, memoryPercent, tps, load);
        System.out.print("\u001B]0;" + title + "\u0007");
        System.out.flush();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private void startTicking() {
        ticker = Executors.newSingleThreadScheduledExecutor(runnable -> new Thread(runnable, "Server tick"));
        ticker.scheduleAtFixedRate(() -> {
            long start = System.nanoTime();
            try {
                // Chunks first, so what's shown below goes by the chunks clients have now.
                chunkViews.tick();
                scheduler.tick();
                liquidFlow.tick();
                tripwires.tick();
                itemEntities.tick();
                mobEntities.tick();
                tntEntities.tick();
                for (Player player : playerManager.getPlayers()) {
                    PlayerSurvival survival = player.getSurvival();
                    if (survival != null) {
                        survival.tick(world);
                    }
                }
                playerManager.updateVisibility();
                playerManager.updateEquipment();
            } catch (Exception e) {
                Logger.error("Error during the server tick: " + e);
            } finally {
                recordTick(System.nanoTime() - start);
            }
        }, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
