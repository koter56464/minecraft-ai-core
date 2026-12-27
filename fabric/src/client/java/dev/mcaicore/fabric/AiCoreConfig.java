package dev.mcaicore.fabric;

import dev.mcaicore.FabricAdapterPolicy;
import dev.mcaicore.SurvivalGuard;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import org.slf4j.Logger;

/**
 * Single persistent configuration model for Minecraft AI Core, backed by {@code config/mcaicore.properties}.
 *
 * <p>Reuses the existing {@code mcaicore.properties} profile file and projects {@link C4ExecutionSettings}
 * without introducing a parallel configuration system. Supports strict value validation, schema migration
 * from unversioned v1 files, recovery from malformed or outdated files, and atomic persistence.
 */
public record AiCoreConfig(
        int configVersion,
        UiMode uiMode,
        boolean autonomyEnabled,
        boolean backgroundAutonomy,
        boolean openScreenAutonomy,
        boolean baritoneAllowSprint,
        boolean baritoneSprintAscends,
        boolean baritoneSprintInWater,
        boolean baritoneSprintJumping,
        boolean survivalGuardEnabled,
        boolean autoEatEnabled,
        int autoEatFoodThreshold,
        int lowHealthRetreatThreshold,
        int lowAirThreshold,
        boolean protectCriticalTool,
        boolean hostileThreatRetreat,
        boolean protectStructures,
        int eatTimeoutTicks,
        boolean hudEnabled,
        HudPosition hudPosition,
        boolean hudDetailed,
        int hudBackgroundOpacity) {

    public static final int CURRENT_VERSION = 2;
    public static final String FILE_NAME = "mcaicore.properties";
    public static final String BACKUP_FILE_NAME = "mcaicore.properties.corrupt.bak";

    public static final int MIN_EAT_FOOD_THRESHOLD = 2;
    public static final int MAX_EAT_FOOD_THRESHOLD = 19;
    public static final int DEFAULT_EAT_FOOD_THRESHOLD = 12;

    public static final int MIN_LOW_HEALTH_THRESHOLD = 2;
    public static final int MAX_LOW_HEALTH_THRESHOLD = 16;
    public static final int DEFAULT_LOW_HEALTH_THRESHOLD = 6;

    public static final int MIN_LOW_AIR_THRESHOLD = 30;
    public static final int MAX_LOW_AIR_THRESHOLD = 150;
    public static final int DEFAULT_LOW_AIR_THRESHOLD = 120;

    public static final int MIN_EAT_TIMEOUT_TICKS = 20;
    public static final int MAX_EAT_TIMEOUT_TICKS = 200;
    public static final int DEFAULT_EAT_TIMEOUT_TICKS = FabricAdapterPolicy.MAX_EAT_TICKS;

    public static final int MIN_HUD_OPACITY = 0;
    public static final int MAX_HUD_OPACITY = 100;
    public static final int DEFAULT_HUD_OPACITY = 65;

    public enum UiMode {
        SIMPLE("Simple"),
        ADVANCED("Advanced");

        private final String label;

        UiMode(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum HudPosition {
        TOP_LEFT("Top Left"),
        TOP_RIGHT("Top Right"),
        BOTTOM_LEFT("Bottom Left"),
        BOTTOM_RIGHT("Bottom Right");

        private final String label;

        HudPosition(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum LoadStatus {
        CREATED_DEFAULT,
        LOADED_CLEAN,
        MIGRATED_LEGACY,
        RECOVERED_INVALID_VALUES,
        RECOVERED_CORRUPT_FILE
    }

    public record LoadResult(
            AiCoreConfig config,
            AiCoreConfig fileConfig,
            boolean backgroundForced,
            boolean openScreenForced,
            LoadStatus status,
            int sourceVersion,
            List<String> recoveredKeys,
            Path filePath,
            Path backupPath) {
        public LoadResult {
            Objects.requireNonNull(config, "config");
            fileConfig = fileConfig == null ? config : fileConfig;
            Objects.requireNonNull(status, "status");
            recoveredKeys = List.copyOf(recoveredKeys == null ? List.of() : recoveredKeys);
        }

        public boolean neededRecoveryOrMigration() {
            return status == LoadStatus.MIGRATED_LEGACY
                    || status == LoadStatus.RECOVERED_INVALID_VALUES
                    || status == LoadStatus.RECOVERED_CORRUPT_FILE;
        }
    }

    public AiCoreConfig {
        configVersion = CURRENT_VERSION;
        uiMode = uiMode == null ? UiMode.SIMPLE : uiMode;
        autoEatFoodThreshold = Math.clamp(autoEatFoodThreshold, MIN_EAT_FOOD_THRESHOLD, MAX_EAT_FOOD_THRESHOLD);
        lowHealthRetreatThreshold = Math.clamp(lowHealthRetreatThreshold, MIN_LOW_HEALTH_THRESHOLD, MAX_LOW_HEALTH_THRESHOLD);
        lowAirThreshold = Math.clamp(lowAirThreshold, MIN_LOW_AIR_THRESHOLD, MAX_LOW_AIR_THRESHOLD);
        eatTimeoutTicks = Math.clamp(eatTimeoutTicks, MIN_EAT_TIMEOUT_TICKS, MAX_EAT_TIMEOUT_TICKS);
        hudPosition = hudPosition == null ? HudPosition.TOP_LEFT : hudPosition;
        hudBackgroundOpacity = Math.clamp(hudBackgroundOpacity, MIN_HUD_OPACITY, MAX_HUD_OPACITY);
    }

    public static AiCoreConfig defaults() {
        return new AiCoreConfig(
                CURRENT_VERSION,
                UiMode.SIMPLE,
                true,
                false,
                true,
                true,
                false,
                false,
                false,
                true,
                true,
                DEFAULT_EAT_FOOD_THRESHOLD,
                DEFAULT_LOW_HEALTH_THRESHOLD,
                DEFAULT_LOW_AIR_THRESHOLD,
                true,
                true,
                true,
                DEFAULT_EAT_TIMEOUT_TICKS,
                true,
                HudPosition.TOP_LEFT,
                false,
                DEFAULT_HUD_OPACITY);
    }

    public C4ExecutionSettings executionSettings() {
        return new C4ExecutionSettings(backgroundAutonomy, openScreenAutonomy);
    }

    public SurvivalGuard.Policy survivalPolicy() {
        return survivalPolicy(autonomyEnabled && autoEatEnabled);
    }

    public SurvivalGuard.Policy survivalPolicy(boolean allowProactiveFoodAcquisition) {
        return new SurvivalGuard.Policy(
                survivalGuardEnabled,
                autoEatEnabled,
                autoEatFoodThreshold,
                lowHealthRetreatThreshold,
                lowAirThreshold,
                protectCriticalTool,
                hostileThreatRetreat,
                allowProactiveFoodAcquisition);
    }

    BaritoneSettingsScope.SprintSettings baritoneSprintSettings() {
        return new BaritoneSettingsScope.SprintSettings(
                baritoneAllowSprint,
                baritoneSprintAscends,
                baritoneSprintInWater,
                baritoneSprintJumping);
    }

    public AiCoreConfig withUiMode(UiMode next) {
        return new AiCoreConfig(configVersion, next, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withAutonomyEnabled(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, next, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withBackgroundAutonomy(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, next, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withOpenScreenAutonomy(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, next,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withBaritoneAllowSprint(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                next, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withBaritoneSprintAscends(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, next, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withBaritoneSprintInWater(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, next, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withBaritoneSprintJumping(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, next,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withSurvivalGuardEnabled(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                next, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withAutoEatEnabled(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, next, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withAutoEatFoodThreshold(int next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, next, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withLowHealthRetreatThreshold(int next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, next,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withLowAirThreshold(int next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                next, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withProtectCriticalTool(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, next, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withHostileThreatRetreat(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, next, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withProtectStructures(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, next, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withEatTimeoutTicks(int next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, next, hudEnabled, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withHudEnabled(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, next, hudPosition,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withHudPosition(HudPosition next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, next,
                hudDetailed, hudBackgroundOpacity);
    }

    public AiCoreConfig withHudDetailed(boolean next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                next, hudBackgroundOpacity);
    }

    public AiCoreConfig withHudBackgroundOpacity(int next) {
        return new AiCoreConfig(configVersion, uiMode, autonomyEnabled, backgroundAutonomy, openScreenAutonomy,
                baritoneAllowSprint, baritoneSprintAscends, baritoneSprintInWater, baritoneSprintJumping,
                survivalGuardEnabled, autoEatEnabled, autoEatFoodThreshold, lowHealthRetreatThreshold,
                lowAirThreshold, protectCriticalTool, hostileThreatRetreat, protectStructures, eatTimeoutTicks, hudEnabled, hudPosition,
                hudDetailed, next);
    }

    /** Loads and validates configuration without modifying disk. */
    public static LoadResult load(Path configDirectory, Logger log) {
        Path file = configDirectory.resolve(FILE_NAME);
        Properties properties = new Properties();
        boolean filePresent = false;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
            filePresent = true;
        } catch (NoSuchFileException absent) {
            return applySystemOverrides(defaults(), LoadStatus.CREATED_DEFAULT,
                    CURRENT_VERSION, List.of(), file, null);
        } catch (IOException | IllegalArgumentException invalid) {
            if (log != null) log.warn("MCAICORE config malformed or unreadable at {}; falling back to safe defaults", file, invalid);
            return applySystemOverrides(defaults(), LoadStatus.RECOVERED_CORRUPT_FILE,
                    0, List.of("FILE_UNREADABLE"), file, null);
        }

        List<String> recovered = new ArrayList<>();
        AiCoreConfig d = defaults();

        String rawVersion = properties.getProperty("configVersion");
        int sourceVersion;
        boolean migrated = false;
        if (rawVersion == null || rawVersion.isBlank()) {
            sourceVersion = 1;
            migrated = true;
        } else {
            Integer parsedVersion = parseStrictInt(rawVersion);
            if (parsedVersion == null || parsedVersion < 1) {
                sourceVersion = 0;
                recovered.add("configVersion");
            } else if (parsedVersion < CURRENT_VERSION) {
                sourceVersion = parsedVersion;
                migrated = true;
            } else if (parsedVersion > CURRENT_VERSION) {
                sourceVersion = parsedVersion;
                recovered.add("configVersion");
            } else {
                sourceVersion = CURRENT_VERSION;
            }
        }

        UiMode uiMode = parseEnum(properties, "uiMode", UiMode.class, d.uiMode(), recovered);
        boolean autonomyEnabled = parseBoolean(properties, "autonomyEnabled", d.autonomyEnabled(), recovered);
        boolean backgroundAutonomy = parseBoolean(properties, "backgroundAutonomy", d.backgroundAutonomy(), recovered);
        boolean openScreenAutonomy = parseBoolean(properties, "openScreenAutonomy", d.openScreenAutonomy(), recovered);

        boolean allowSprint = parseBoolean(properties, "baritone.allowSprint", d.baritoneAllowSprint(), recovered);
        boolean sprintAscends = parseBoolean(properties, "baritone.sprintAscends", d.baritoneSprintAscends(), recovered);
        boolean sprintInWater = parseBoolean(properties, "baritone.sprintInWater", d.baritoneSprintInWater(), recovered);
        boolean sprintJumping = parseBoolean(properties, "baritone.sprintJumping", d.baritoneSprintJumping(), recovered);

        boolean survivalGuardEnabled = parseBoolean(properties, "survivalGuard.enabled", d.survivalGuardEnabled(), recovered);
        boolean autoEatEnabled = parseBoolean(properties, "survivalGuard.autoEatEnabled", d.autoEatEnabled(), recovered);
        int autoEatThreshold = parseIntRange(properties, "survivalGuard.autoEatFoodThreshold",
                d.autoEatFoodThreshold(), MIN_EAT_FOOD_THRESHOLD, MAX_EAT_FOOD_THRESHOLD, recovered);
        int lowHealthThreshold = parseIntRange(properties, "survivalGuard.lowHealthRetreatThreshold",
                d.lowHealthRetreatThreshold(), MIN_LOW_HEALTH_THRESHOLD, MAX_LOW_HEALTH_THRESHOLD, recovered);
        int lowAirThreshold = parseIntRange(properties, "survivalGuard.lowAirThreshold",
                d.lowAirThreshold(), MIN_LOW_AIR_THRESHOLD, MAX_LOW_AIR_THRESHOLD, recovered);
        boolean protectCriticalTool = parseBoolean(properties, "survivalGuard.protectCriticalTool",
                d.protectCriticalTool(), recovered);
        boolean hostileThreatRetreat = parseBoolean(properties, "survivalGuard.hostileThreatRetreat",
                d.hostileThreatRetreat(), recovered);
        boolean protectStructures = parseBoolean(properties, "protection.enabled",
                d.protectStructures(), recovered);
        int eatTimeoutTicks = parseIntRange(properties, "survivalGuard.eatTimeoutTicks",
                d.eatTimeoutTicks(), MIN_EAT_TIMEOUT_TICKS, MAX_EAT_TIMEOUT_TICKS, recovered);

        boolean hudEnabled = parseBoolean(properties, "hud.enabled", d.hudEnabled(), recovered);
        HudPosition hudPosition = parseEnum(properties, "hud.position", HudPosition.class, d.hudPosition(), recovered);
        boolean hudDetailed = parseBoolean(properties, "hud.detailed", d.hudDetailed(), recovered);
        int hudOpacity = parseIntRange(properties, "hud.backgroundOpacity",
                d.hudBackgroundOpacity(), MIN_HUD_OPACITY, MAX_HUD_OPACITY, recovered);

        AiCoreConfig loaded = new AiCoreConfig(
                CURRENT_VERSION,
                uiMode,
                autonomyEnabled,
                backgroundAutonomy,
                openScreenAutonomy,
                allowSprint,
                sprintAscends,
                sprintInWater,
                sprintJumping,
                survivalGuardEnabled,
                autoEatEnabled,
                autoEatThreshold,
                lowHealthThreshold,
                lowAirThreshold,
                protectCriticalTool,
                hostileThreatRetreat,
                protectStructures,
                eatTimeoutTicks,
                hudEnabled,
                hudPosition,
                hudDetailed,
                hudOpacity);

        LoadStatus status = !recovered.isEmpty()
                ? LoadStatus.RECOVERED_INVALID_VALUES
                : migrated ? LoadStatus.MIGRATED_LEGACY
                : filePresent ? LoadStatus.LOADED_CLEAN : LoadStatus.CREATED_DEFAULT;

        if (log != null && status != LoadStatus.LOADED_CLEAN) {
            log.warn("MCAICORE config load status={} sourceVersion={} recoveredKeys={} path={}",
                    status, sourceVersion, recovered, file);
        }
        return applySystemOverrides(loaded, status, sourceVersion, recovered, file, null);
    }

    /**
     * Loads config on client startup. If the file was corrupt, backs it up before rewriting
     * normalized safe defaults; if migrated or recovered, persists the repaired config cleanly.
     */
    public static LoadResult loadAndRecover(Path configDirectory, Logger log) {
        LoadResult result = load(configDirectory, log);
        Path backupPath = null;
        if (result.status() == LoadStatus.RECOVERED_CORRUPT_FILE && Files.exists(result.filePath())) {
            Path backup = configDirectory.resolve(BACKUP_FILE_NAME);
            try {
                Files.copy(result.filePath(), backup, StandardCopyOption.REPLACE_EXISTING);
                backupPath = backup;
                if (log != null) log.warn("MCAICORE backed up malformed config to {}", backup);
            } catch (IOException ex) {
                if (log != null) log.warn("MCAICORE failed to back up malformed config {}", result.filePath(), ex);
            }
        }
        if (result.neededRecoveryOrMigration()) {
            try {
                result.fileConfig().save(configDirectory, log);
            } catch (IOException ex) {
                if (log != null) log.warn("MCAICORE failed to persist recovered config to {}", result.filePath(), ex);
            }
        }
        return new LoadResult(result.config(), result.fileConfig(),
                result.backgroundForced(), result.openScreenForced(),
                result.status(), result.sourceVersion(),
                result.recoveredKeys(), result.filePath(), backupPath);
    }

    /** Persists configuration atomically in deterministic key order. */
    public void save(Path configDirectory, Logger log) throws IOException {
        Objects.requireNonNull(configDirectory, "configDirectory");
        Files.createDirectories(configDirectory);
        Path target = configDirectory.resolve(FILE_NAME);
        Path temp = configDirectory.resolve(FILE_NAME + ".tmp");

        Map<String, String> entries = toOrderedMap();
        StringBuilder out = new StringBuilder(512);
        out.append("# Minecraft AI Core configuration (schema v").append(CURRENT_VERSION).append(")\n");
        for (var entry : entries.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
        }
        try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
            writer.write(out.toString());
        }
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) { }
            if (log != null) log.warn("MCAICORE failed to save config to {}", target, ex);
            throw ex;
        }
    }

    Map<String, String> toOrderedMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("configVersion", Integer.toString(CURRENT_VERSION));
        map.put("uiMode", uiMode.name());
        map.put("autonomyEnabled", Boolean.toString(autonomyEnabled));
        map.put("backgroundAutonomy", Boolean.toString(backgroundAutonomy));
        map.put("openScreenAutonomy", Boolean.toString(openScreenAutonomy));
        map.put("baritone.allowSprint", Boolean.toString(baritoneAllowSprint));
        map.put("baritone.sprintAscends", Boolean.toString(baritoneSprintAscends));
        map.put("baritone.sprintInWater", Boolean.toString(baritoneSprintInWater));
        map.put("baritone.sprintJumping", Boolean.toString(baritoneSprintJumping));
        map.put("survivalGuard.enabled", Boolean.toString(survivalGuardEnabled));
        map.put("survivalGuard.autoEatEnabled", Boolean.toString(autoEatEnabled));
        map.put("survivalGuard.autoEatFoodThreshold", Integer.toString(autoEatFoodThreshold));
        map.put("survivalGuard.lowHealthRetreatThreshold", Integer.toString(lowHealthRetreatThreshold));
        map.put("survivalGuard.lowAirThreshold", Integer.toString(lowAirThreshold));
        map.put("survivalGuard.protectCriticalTool", Boolean.toString(protectCriticalTool));
        map.put("survivalGuard.hostileThreatRetreat", Boolean.toString(hostileThreatRetreat));
        map.put("protection.enabled", Boolean.toString(protectStructures));
        map.put("survivalGuard.eatTimeoutTicks", Integer.toString(eatTimeoutTicks));
        map.put("hud.enabled", Boolean.toString(hudEnabled));
        map.put("hud.position", hudPosition.name());
        map.put("hud.detailed", Boolean.toString(hudDetailed));
        map.put("hud.backgroundOpacity", Integer.toString(hudBackgroundOpacity));
        return map;
    }

    private static LoadResult applySystemOverrides(AiCoreConfig fileConfig, LoadStatus status, int sourceVersion,
                                                   List<String> recoveredKeys, Path filePath, Path backupPath) {
        AiCoreConfig effective = fileConfig;
        boolean backgroundForced = Boolean.getBoolean(C4ExecutionSettings.BACKGROUND_PROPERTY);
        if (backgroundForced) {
            effective = effective.withBackgroundAutonomy(true);
        }
        String openScreenOverride = System.getProperty(C4ExecutionSettings.OPEN_SCREEN_PROPERTY);
        boolean openScreenForced = openScreenOverride != null;
        if (openScreenForced) {
            Boolean parsed = parseStrictBoolean(openScreenOverride);
            effective = effective.withOpenScreenAutonomy(parsed != null && parsed);
        }
        return new LoadResult(effective, fileConfig, backgroundForced, openScreenForced,
                status, sourceVersion, recoveredKeys, filePath, backupPath);
    }

    private static boolean parseBoolean(Properties properties, String key, boolean defaultValue, List<String> recovered) {
        String raw = properties.getProperty(key);
        if (raw == null) return defaultValue;
        Boolean parsed = parseStrictBoolean(raw);
        if (parsed == null) {
            recovered.add(key);
            return defaultValue;
        }
        return parsed;
    }

    private static Boolean parseStrictBoolean(String raw) {
        String trimmed = raw.strip().toLowerCase(Locale.ROOT);
        if ("true".equals(trimmed)) return Boolean.TRUE;
        if ("false".equals(trimmed)) return Boolean.FALSE;
        return null;
    }

    private static int parseIntRange(Properties properties, String key, int defaultValue,
                                     int min, int max, List<String> recovered) {
        String raw = properties.getProperty(key);
        if (raw == null) return defaultValue;
        Integer parsed = parseStrictInt(raw);
        if (parsed == null) {
            recovered.add(key);
            return defaultValue;
        }
        if (parsed < min || parsed > max) {
            recovered.add(key);
            return Math.clamp(parsed, min, max);
        }
        return parsed;
    }

    private static Integer parseStrictInt(String raw) {
        try {
            return Integer.valueOf(raw.strip());
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static <E extends Enum<E>> E parseEnum(Properties properties, String key, Class<E> enumType,
                                                   E defaultValue, List<String> recovered) {
        String raw = properties.getProperty(key);
        if (raw == null) return defaultValue;
        try {
            return Enum.valueOf(enumType, raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            recovered.add(key);
            return defaultValue;
        }
    }
}
