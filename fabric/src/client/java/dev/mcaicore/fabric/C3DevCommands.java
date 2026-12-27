package dev.mcaicore.fabric;

import com.mojang.brigadier.arguments.StringArgumentType;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.StatusSnapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

/** Commands run after the next clock/input sample, with one slot for a delayed start. */
final class C3DevCommands {
    enum Action { START, RENEW, STOP }
    private enum StartSource { LOCAL_F6, DEV_CMD }
    private record Request(Action action, String block, int count, int radius, int delay,
                           Long epoch, String taskId, String reason) { }
    record GoalRequest(String itemId, int count, int radius) { }
    record KitRequest(String kitName, int minEnchantLevel, int radius) { }
    private record Pending(Request request, FabricClientCommandSource source, String sessionId, long due) { }

    private final Supplier<StatusSnapshot> snapshots;
    private final Supplier<C3Diagnostics.Position> positions;
    private final Logger log;
    private final C3Diagnostics diagnostics = new C3Diagnostics();
    private Pending delayedStart;
    private Pending immediate;
    private Runnable openGuiAction = () -> { };
    private BiFunction<GoalRequest, FabricClientCommandSource, String> goalHandler;
    private BiFunction<KitRequest, FabricClientCommandSource, String> kitHandler;
    private Function<String, String> homeHandler;
    void setHomeHandler(Function<String, String> fn) { homeHandler = fn; }
    private Function<String, String> planHandler;
    private Function<String, String> protectHandler;
    private Supplier<String> knowledgeHandler;

    C3DevCommands(Supplier<StatusSnapshot> snapshots, Supplier<C3Diagnostics.Position> positions, Logger log) {
        this.snapshots = snapshots;
        this.positions = positions;
        this.log = log;
    }

    void setOpenGuiAction(Runnable openGuiAction) {
        this.openGuiAction = openGuiAction != null ? openGuiAction : () -> { };
    }

    void setKitHandler(BiFunction<KitRequest, FabricClientCommandSource, String> kitHandler) {
        this.kitHandler = kitHandler;
    }

    void setAutonomyHandlers(BiFunction<GoalRequest, FabricClientCommandSource, String> goalHandler,
                             Function<String, String> planHandler,
                             Function<String, String> protectHandler,
                             Supplier<String> knowledgeHandler) {
        this.goalHandler = goalHandler;
        this.planHandler = planHandler;
        this.protectHandler = protectHandler;
        this.knowledgeHandler = knowledgeHandler;
    }

    boolean hasPendingCommands() {
        return immediate != null || delayedStart != null;
    }

    void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> {
            var root = literal("mcaicore");
            root.then(literal("gui").executes(ctx -> {
                openGuiAction.run();
                return 1;
            }));
            root.then(literal("home")
                    .then(literal("set").executes(ctx -> runInfoCommand(homeHandler, "set", ctx.getSource())))
                    .then(literal("status").executes(ctx -> runInfoCommand(homeHandler, "status", ctx.getSource()))));
            root.then(literal("goal")
                    .then(argument("args", StringArgumentType.greedyString()).executes(ctx ->
                            submitGoal(StringArgumentType.getString(ctx, "args"), ctx.getSource()))));
            root.then(literal("kit")
                    .then(argument("args", StringArgumentType.greedyString()).executes(ctx ->
                            submitKit(StringArgumentType.getString(ctx, "args"), ctx.getSource()))));
            root.then(literal("plan")
                    .then(argument("args", StringArgumentType.greedyString()).executes(ctx ->
                            runInfoCommand(planHandler, StringArgumentType.getString(ctx, "args"), ctx.getSource()))));
            root.then(literal("protect")
                    .executes(ctx -> runInfoCommand(protectHandler, "", ctx.getSource()))
                    .then(argument("args", StringArgumentType.greedyString()).executes(ctx ->
                            runInfoCommand(protectHandler, StringArgumentType.getString(ctx, "args"), ctx.getSource()))));
            root.then(literal("knowledge").executes(ctx -> {
                String msg = knowledgeHandler == null ? "Knowledge store unavailable" : knowledgeHandler.get();
                report(ctx.getSource(), msg);
                return 1;
            }));
            for (Action action : Action.values()) {
                root.then(literal(action.name().toLowerCase(java.util.Locale.ROOT))
                        .executes(ctx -> submit(action, "", ctx.getSource()))
                        .then(argument("args", StringArgumentType.greedyString()).executes(ctx ->
                                submit(action, StringArgumentType.getString(ctx, "args"), ctx.getSource()))));
            }
            dispatcher.register(root.then(literal("status").executes(ctx -> {
                report(ctx.getSource(), "status " + snapshots.get() + " " + positionText(positions.get()));
                return 1;
            })));
        });
    }

    int submit(Action action, String args, FabricClientCommandSource source) {
        Request request = null;
        try {
            request = parse(action, args);
            StatusSnapshot snapshot = snapshots.get();
            if (snapshot == null || !snapshot.inWorld()) throw new IllegalArgumentException("No active world");
            request = new Request(request.action(), request.block(), request.count(), request.radius(),
                    request.delay(), request.epoch() == null ? snapshot.controlEpoch() : request.epoch(),
                    request.taskId(), request.reason());
            var pending = new Pending(request, source, snapshot.sessionId(),
                    snapshot.activeWorldTick() + request.delay());
            if (request.delay() > 0) {
                if (delayedStart != null) throw new IllegalArgumentException("Delayed start slot is occupied");
                delayedStart = pending;
                report(source, "start scheduled activeWorldTick=" + pending.due());
            } else {
                if (immediate != null) throw new IllegalArgumentException("Command pending on the next tick");
                immediate = pending;
            }
            return 1;
        } catch (IllegalArgumentException ex) {
            if (action == Action.START) {
                logStartNotDispatched(StartSource.DEV_CMD, request, snapshots.get(), ex.getMessage());
            }
            source.sendError(Component.literal("MCAICORE " + ex.getMessage()));
            return 0;
        }
    }

    void tick(CoreEngine engine, Runnable onStart) {
        if (immediate != null) {
            var pending = immediate;
            immediate = null;
            execute(engine, pending.request(), pending.source(), pending.sessionId(), StartSource.DEV_CMD, onStart);
        }
        var snapshot = engine.statusSnapshot();
        if (delayedStart != null && !snapshot.paused() && snapshot.activeWorldTick() >= delayedStart.due()) {
            var pending = delayedStart;
            delayedStart = null;
            execute(engine, pending.request(), pending.source(), pending.sessionId(), StartSource.DEV_CMD, onStart);
        }
    }

    void observePause(StatusSnapshot before, boolean paused, long clientTick) {
        String marker = diagnostics.pauseTransition(paused, before.activeWorldTick(), clientTick);
        if (marker != null) log.info("MCAICORE {} sessionId={} utc={}", marker, before.sessionId(), Instant.now());
    }

    void observeStopPositions(StatusSnapshot clock, boolean manualMovementDown) {
        if (!clock.paused()) {
            var due = diagnostics.dueStops(clock.activeWorldTick());
            if (due.isEmpty()) return;
            var snapshot = snapshots.get();
            var position = positions.get();
            for (var stop : due) {
                String delta = position == null || stop.before() == null ? "NOT_VERIFIED" : position.deltaFrom(stop.before());
                log.info("MCAICORE stop_position_after sessionId={} taskId={} acceptedEpoch={} controlEpoch={} "
                                + "activeWorldTick={} elapsedWorldTicks={} activeTaskId={} manualMovementActive={} "
                                + "baritone={} {} deltaXYZ={}",
                        stop.sessionId(), stop.taskId(), stop.acceptedEpoch(), snapshot.controlEpoch(),
                        snapshot.activeWorldTick(), snapshot.activeWorldTick() - stop.stopTick(),
                        snapshot.activeTaskId(), manualMovementDown, snapshot.baritone(), positionText(position), delta);
            }
        }
    }

    void reset() {
        delayedStart = null;
        immediate = null;
        diagnostics.reset();
    }

    void invalidatePending(long controlEpoch, String reason) {
        logInvalidated(immediate, controlEpoch, reason);
        logInvalidated(delayedStart, controlEpoch, reason);
        immediate = null;
        delayedStart = null;
    }

    private void logInvalidated(Pending pending, long controlEpoch, String reason) {
        if (pending == null) return;
        var request = pending.request();
        log.info("MCAICORE pending_invalidated action={} taskId={} requestedEpoch={} controlEpoch={} reason={}",
                request.action(), request.taskId(), request.epoch(), controlEpoch, reason);
    }

    void suppressedHotkey(StatusSnapshot snapshot, String reason) {
        logStartNotDispatched(StartSource.LOCAL_F6, null, snapshot, reason);
    }

    void hotkey(CoreEngine engine, Runnable onStart) {
        execute(engine, new Request(Action.START, "minecraft:stone", 1, 8, 0, null, null, null),
                null, engine.statusSnapshot().sessionId(), StartSource.LOCAL_F6, onStart);
    }

    private void execute(CoreEngine engine, Request request, FabricClientCommandSource source,
                         String sessionId, StartSource startSource, Runnable onStart) {
        var snapshot = engine.statusSnapshot();
        long epoch = request.epoch() == null ? snapshot.controlEpoch() : request.epoch();
        String task = request.taskId();
        if (task == null) {
            task = request.action() == Action.START ? UUID.randomUUID().toString() : snapshot.activeTaskId();
        }
        String command = UUID.randomUUID().toString();
        C3Diagnostics.Position before = null;
        if (request.action() == Action.STOP) {
            before = positions.get();
            logStopPosition("stop_position_before", task, snapshots.get(), before);
        }
        var result = switch (request.action()) {
            case START -> engine.startExternalTask(sessionId, epoch, command, task,
                    request.block(), request.count(), request.radius());
            case RENEW -> engine.renewExternalTask(sessionId, epoch, command, task);
            case STOP -> engine.stopExternalTask(sessionId, epoch, command, task, request.reason());
        };
        if (result.accepted() && request.action() == Action.START && engine.currentToken() != null) onStart.run();
        var after = engine.statusSnapshot();
        if (result.accepted() && request.action() == Action.STOP) {
            var live = snapshots.get();
            logStopPosition("stop_position_accepted", task, live, positions.get());
            diagnostics.acceptedStop(live.sessionId(), task, live.controlEpoch(), live.activeWorldTick(), before);
        }
        if (request.action() != Action.START && after.controlEpoch() != snapshot.controlEpoch()) {
            invalidatePending(after.controlEpoch(), String.valueOf(after.lastTaskOutcome()));
        }
        report(source, request.action().name().toLowerCase(java.util.Locale.ROOT) + " outcome="
                + (result.accepted() ? "ACCEPTED" : result.rejection())
                + " retryable=" + result.retryable() + " taskId=" + task
                + " requestedEpoch=" + epoch + " controlEpoch=" + after.controlEpoch()
                + (result.requires() == null ? "" : " requires=" + result.requires())
                + (request.action() == Action.START ? " source=" + startSource + " expectedEpoch=" + epoch : ""));
    }

    private void logStartNotDispatched(StartSource source, Request request, StatusSnapshot snapshot, String reason) {
        log.info("MCAICORE dev start outcome=NOT_DISPATCHED retryable=NOT_APPLICABLE taskId={} "
                        + "expectedEpoch={} controlEpoch={} source={} reason={}",
                request == null ? null : request.taskId(), request == null ? null : request.epoch(),
                snapshot == null ? null : snapshot.controlEpoch(), source, reason);
    }

    private void logStopPosition(String marker, String task, StatusSnapshot snapshot, C3Diagnostics.Position position) {
        log.info("MCAICORE {} sessionId={} taskId={} controlEpoch={} activeWorldTick={} baritone={} {}",
                marker, snapshot.sessionId(), task, snapshot.controlEpoch(), snapshot.activeWorldTick(),
                snapshot.baritone(), positionText(position));
    }

    private static String positionText(C3Diagnostics.Position position) {
        return position == null ? "position=NOT_VERIFIED" : position.toString();
    }

    private int submitKit(String rawArgs, FabricClientCommandSource source) {
        if (kitHandler == null) {
            source.sendError(Component.literal("MCAICORE kit handler unavailable"));
            return 0;
        }
        try {
            KitRequest req = parseKitArgs(rawArgs);
            String result = kitHandler.apply(req, source);
            if (result != null && !result.isBlank()) {
                if (result.startsWith("ERROR:")) {
                    source.sendError(Component.literal("MCAICORE " + result.substring("ERROR:".length()).strip()));
                    return 0;
                }
                report(source, result);
            }
            return 1;
        } catch (IllegalArgumentException ex) {
            source.sendError(Component.literal("MCAICORE " + ex.getMessage()));
            return 0;
        }
    }

    static KitRequest parseKitArgs(String rawArgs) {
        String[] parts = rawArgs == null || rawArgs.isBlank() ? new String[0] : rawArgs.strip().split("\\s+");
        if (parts.length < 1 || parts.length > 3) {
            throw new IllegalArgumentException("Usage: /mcaicore kit <diamond_armor|diamond_full> [minLevel] [radius]");
        }
        String kit = parts[0];
        int level = parts.length >= 2 ? parsePositiveInt(parts[1], "minLevel", 0, 30) : 30;
        int radius = parts.length >= 3 ? parsePositiveInt(parts[2], "radius", 8, 48) : 48;
        return new KitRequest(kit, level, radius);
    }

    private int submitGoal(String rawArgs, FabricClientCommandSource source) {
        if (goalHandler == null) {
            source.sendError(Component.literal("MCAICORE goal handler unavailable"));
            return 0;
        }
        try {
            GoalRequest req = parseGoalArgs(rawArgs);
            String result = goalHandler.apply(req, source);
            if (result != null && !result.isBlank()) {
                if (result.startsWith("ERROR:")) {
                    source.sendError(Component.literal("MCAICORE " + result.substring("ERROR:".length()).strip()));
                    return 0;
                }
                report(source, result);
            }
            return 1;
        } catch (IllegalArgumentException ex) {
            source.sendError(Component.literal("MCAICORE " + ex.getMessage()));
            return 0;
        }
    }

    private int runInfoCommand(Function<String, String> handler, String rawArgs, FabricClientCommandSource source) {
        if (handler == null) {
            source.sendError(Component.literal("MCAICORE command unavailable"));
            return 0;
        }
        String result = handler.apply(rawArgs == null ? "" : rawArgs.strip());
        if (result != null && result.startsWith("ERROR:")) {
            source.sendError(Component.literal("MCAICORE " + result.substring("ERROR:".length()).strip()));
            return 0;
        }
        report(source, result == null ? "OK" : result);
        return 1;
    }

    static GoalRequest parseGoalArgs(String rawArgs) {
        String[] parts = rawArgs == null || rawArgs.isBlank() ? new String[0] : rawArgs.strip().split("\\s+");
        if (parts.length < 1 || parts.length > 3) {
            throw new IllegalArgumentException("Usage: /mcaicore goal <item> [count] [radius]");
        }
        String item = parts[0];
        int count = parts.length >= 2 ? parsePositiveInt(parts[1], "count", 1, 64) : 1;
        int radius = parts.length >= 3 ? parsePositiveInt(parts[2], "radius", 4, 48) : 24;
        return new GoalRequest(item, count, radius);
    }

    private static int parsePositiveInt(String raw, String name, int min, int max) {
        try {
            int val = Integer.parseInt(raw);
            if (val < min || val > max) {
                throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
            }
            return val;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid " + name + ": " + raw);
        }
    }

    private void report(FabricClientCommandSource source, String message) {
        log.info("MCAICORE dev {}", message);
        if (source != null) source.sendFeedback(Component.literal("MCAICORE " + message));
    }

    private static Request parse(Action action, String args) {
        var positional = new ArrayList<String>();
        Map<String, String> flags = new HashMap<>();
        String[] parts = args.isBlank() ? new String[0] : args.strip().split("\\s+");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (!part.startsWith("--")) {
                positional.add(part);
                continue;
            }
            boolean allowed = part.equals("--epoch") || part.equals("--task")
                    || (action == Action.START && (part.equals("--radius") || part.equals("--delay")));
            if (!allowed || i + 1 == parts.length || parts[i + 1].startsWith("--")
                    || flags.putIfAbsent(part, parts[++i]) != null) {
                throw new IllegalArgumentException("Invalid or repeated option " + part);
            }
        }
        if ((action == Action.START && positional.size() != 2)
                || (action == Action.RENEW && !positional.isEmpty())) {
            throw new IllegalArgumentException("Expected start <blockId> <count>, or renew with optional flags");
        }
        int delay = Integer.parseInt(flags.getOrDefault("--delay", "0"));
        if (delay < 0) throw new IllegalArgumentException("--delay must be non-negative");
        return new Request(action, action == Action.START ? positional.getFirst() : null,
                action == Action.START ? Integer.parseInt(positional.getLast()) : 0,
                Integer.parseInt(flags.getOrDefault("--radius", "8")), delay,
                flags.containsKey("--epoch") ? Long.valueOf(flags.get("--epoch")) : null, flags.get("--task"),
                action == Action.STOP ? String.join(" ", positional) : null);
    }
}
