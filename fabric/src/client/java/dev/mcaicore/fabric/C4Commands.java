package dev.mcaicore.fabric;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.mcaicore.C4OakDiscovery;
import dev.mcaicore.C4OakMission;
import dev.mcaicore.C4Sequence;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import dev.mcaicore.C4TreeSearch;
import dev.mcaicore.StatusSnapshot;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;

/** Human starts through the client. MCP Fabric can read or answer one pending plan via command.run. */
final class C4Commands {
    private record Start(String session, long epoch, long deadline, boolean llm, int radius) { }
    private record Reply(String ticket, C4OakMission.Plan plan) { }
    record EmergencyStopRequest(String session, long epoch, String commandId) { }

    private static final int BRIDGE_LIMIT = 16;
    private static final int MAX_ESTOP_COMMAND_IDS = 1024;
    private static final long BRIDGE_WINDOW = TimeUnit.SECONDS.toNanos(1);
    private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,80}");
    private final ArrayDeque<C4Sequence.Request> sequenceMailbox = new ArrayDeque<>();
    private final ArrayDeque<EmergencyStopRequest> emergencyStopMailbox = new ArrayDeque<>();
    private final ArrayDeque<String> emergencyStopCommandOrder = new ArrayDeque<>();
    private final java.util.Set<String> emergencyStopCommandIds = new java.util.HashSet<>();
    private String emergencyStopSession;
    private long nextWindow;
    private int windowRequests;
    private C4Sequence sequence;
    private volatile C4Sequence.State sequenceState;
    private volatile String lastSequenceReply = "NONE";
    private volatile String lastEmergencyStopReply = "NONE";
    private volatile String lastStartRejection = "NONE";
    private volatile List<C4Sequence.Terminal> history = List.of();

    private final Supplier<StatusSnapshot> snapshots;
    private final Logger log;
    private final LongSupplier clock;
    private final BooleanSupplier authenticatedBridgeAvailable;
    private final java.util.function.Consumer<String> chatFeedback;
    private BooleanSupplier autonomyEnabled = () -> true;
    private Runnable openGuiAction = () -> { };
    private volatile C4OakMission.State published;
    private volatile Reply reply;
    private Start start;

    C4Commands(Supplier<StatusSnapshot> snapshots, Logger log) {
        this(snapshots, log, System::nanoTime, McpFabricBridgeProbe::isModAndBridgeAvailable, ignored -> { });
    }

    C4Commands(Supplier<StatusSnapshot> snapshots, Logger log, java.util.function.Consumer<String> chatFeedback) {
        this(snapshots, log, System::nanoTime, McpFabricBridgeProbe::isModAndBridgeAvailable, chatFeedback);
    }

    C4Commands(Supplier<StatusSnapshot> snapshots, Logger log, LongSupplier clock) {
        this(snapshots, log, clock, McpFabricBridgeProbe::isModAndBridgeAvailable, ignored -> { });
    }

    C4Commands(Supplier<StatusSnapshot> snapshots, Logger log, LongSupplier clock,
               BooleanSupplier authenticatedBridgeAvailable) {
        this(snapshots, log, clock, authenticatedBridgeAvailable, ignored -> { });
    }

    C4Commands(Supplier<StatusSnapshot> snapshots, Logger log, LongSupplier clock,
               BooleanSupplier authenticatedBridgeAvailable, java.util.function.Consumer<String> chatFeedback) {
        this.snapshots = snapshots;
        this.log = log;
        this.clock = clock;
        this.authenticatedBridgeAvailable = Objects.requireNonNull(authenticatedBridgeAvailable);
        this.chatFeedback = Objects.requireNonNull(chatFeedback);
    }

    void configureGuiHooks(BooleanSupplier autonomyEnabled, Runnable openGuiAction) {
        this.autonomyEnabled = autonomyEnabled != null ? autonomyEnabled : () -> true;
        this.openGuiAction = openGuiAction != null ? openGuiAction : () -> { };
    }

    C4OakMission.State latestMissionState() { return published; }

    C4Sequence.State latestSequenceState() { return sequenceState; }

    boolean hasPendingStart() { return start != null; }

    boolean cancelSequenceForGui(String reason) {
        if (sequence == null || !sequence.reserved()) return false;
        sequence.failClosed(reason);
        syncSequence();
        return true;
    }

    void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> {
            var root = literal("mcaicore-c4")
                    .then(literal("gui").executes(ctx -> {
                        openGuiAction.run();
                        return 1;
                    }))
                    .then(literal("oak").executes(ctx -> queue(ctx.getSource()::sendFeedback, false, C4TreeSearch.DEFAULT_RADIUS))
                            .then(argument("radius", IntegerArgumentType.integer(1, C4OakDiscovery.MAX_RADIUS))
                                    .executes(ctx -> queue(ctx.getSource()::sendFeedback, false, IntegerArgumentType.getInteger(ctx, "radius"))))
                            .then(literal("llm").executes(ctx -> queue(ctx.getSource()::sendFeedback, true, C4TreeSearch.DEFAULT_RADIUS))
                                    .then(argument("radius", IntegerArgumentType.integer(1, C4OakDiscovery.MAX_RADIUS))
                                            .executes(ctx -> queue(ctx.getSource()::sendFeedback, true, IntegerArgumentType.getInteger(ctx, "radius"))))))
                    .then(literal("status").executes(ctx -> {
                        ctx.getSource().sendFeedback(Component.literal(status()));
                        return 1;
                    }));
            dispatcher.register(root);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            if (environment.includeDedicated && !environment.includeIntegrated) return;
            var root = Commands.literal("mcaicore-c4-bridge")
                    .requires(source -> bridgeSourceAllowed(source.getServer().isDedicatedServer(), source.getEntity() != null))
                    .then(Commands.literal("status").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(status()), false);
                        return 1;
                    }))
                    .then(Commands.literal("emergency-stop-status").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal("ESTOP_STATUS=" + lastEmergencyStopReply), false);
                        return 1;
                    }))
                    .then(Commands.literal("emergency-stop")
                            .executes(ctx -> respondEmergencyStop(ctx.getSource(), offerEmergencyStop("")))
                            .then(Commands.argument("payload", StringArgumentType.greedyString()).executes(ctx ->
                                    respondEmergencyStop(ctx.getSource(), offerEmergencyStop(StringArgumentType.getString(ctx, "payload"))))))
                    .then(Commands.literal("sequence-status").executes(ctx -> {
                        ctx.getSource().sendSuccess(() -> Component.literal(sequenceStatusLine()), false);
                        return 1;
                    }))
                    .then(Commands.literal("sequence-history")
                            .then(Commands.argument("index", IntegerArgumentType.integer(0)).executes(ctx -> {
                                var records = history;
                                int index = IntegerArgumentType.getInteger(ctx, "index");
                                if (index >= records.size()) return 0;
                                ctx.getSource().sendSuccess(() -> Component.literal(records.get(index).toString()), false);
                                return 1;
                            })))
                    .then(Commands.literal("sequence")
                            .executes(ctx -> respond(ctx.getSource(), offerSequence("")))
                            .then(Commands.argument("payload", StringArgumentType.greedyString()).executes(ctx ->
                                    respond(ctx.getSource(), offerSequence(StringArgumentType.getString(ctx, "payload"))))));
            var ticket = Commands.argument("ticket", StringArgumentType.word());
            for (var plan : C4OakMission.Plan.values()) {
                ticket.then(Commands.literal(plan.name()).executes(ctx -> {
                    if (offer(StringArgumentType.getString(ctx, "ticket"), plan)) return 1;
                    ctx.getSource().sendFailure(Component.literal("C4 stale or answered plan ticket"));
                    return 0;
                }));
            }
            dispatcher.register(root.then(Commands.literal("plan").then(ticket)));
        });
    }

    private static int respond(net.minecraft.commands.CommandSourceStack source, String result) {
        if ("QUEUED_FOR_VALIDATION".equals(result)) {
            source.sendSuccess(() -> Component.literal(result), false);
            return 1;
        }
        source.sendFailure(Component.literal(result));
        return 0;
    }

    private static int respondEmergencyStop(net.minecraft.commands.CommandSourceStack source, String result) {
        if ("QUEUED_FOR_EMERGENCY_STOP".equals(result)) {
            source.sendSuccess(() -> Component.literal(result), false);
            return 1;
        }
        source.sendFailure(Component.literal(result));
        return 0;
    }

    static boolean bridgeSourceAllowed(boolean dedicatedServer, boolean hasEntity) {
        return !dedicatedServer && !hasEntity;
    }

    static EmergencyStopRequest parseEmergencyStop(String payload) {
        if (payload == null || payload.length() > 290) return null;
        var fields = payload.strip().split("\\s+");
        if (fields.length < 2 || fields.length > 3) return null;
        try {
            String session = fields[0];
            long epoch = fields.length == 3 ? Long.parseLong(fields[1]) : -1L;
            if (fields.length == 3 && epoch < 0) return null;
            String commandId = fields.length == 3 ? fields[2] : fields[1];
            if (!ID.matcher(session).matches() || !ID.matcher(commandId).matches()) return null;
            return new EmergencyStopRequest(session, epoch, commandId);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    synchronized String offerEmergencyStop(String payload) {
        var request = parseEmergencyStop(payload);
        if (request == null) return "REJECTED_SCHEMA";
        var state = sequenceState;
        if (state == null || state.session() == null) return "REJECTED_NOT_READY";
        if (!request.session().equals(state.session())) return "REJECTED_SESSION_MISMATCH";
        if (!state.session().equals(emergencyStopSession)) {
            emergencyStopSession = state.session();
            emergencyStopCommandIds.clear();
            emergencyStopCommandOrder.clear();
        }
        if (emergencyStopCommandIds.contains(request.commandId())) return "REJECTED_DUPLICATE_COMMAND";
        if (emergencyStopMailbox.size() >= BRIDGE_LIMIT) return "REJECTED_RATE_LIMIT";
        if (emergencyStopCommandIds.size() >= MAX_ESTOP_COMMAND_IDS && !emergencyStopCommandOrder.isEmpty()) {
            emergencyStopCommandIds.remove(emergencyStopCommandOrder.removeFirst());
        }
        emergencyStopCommandIds.add(request.commandId());
        emergencyStopCommandOrder.addLast(request.commandId());
        sequenceMailbox.clear();
        emergencyStopMailbox.addLast(request);
        lastEmergencyStopReply = "QUEUED:" + request.commandId();
        log.warn("MCAICORE C4 bridge_emergency_stop_queued commandId={} session={} requestedEpoch={}",
                request.commandId(), request.session(), request.epoch());
        return "QUEUED_FOR_EMERGENCY_STOP";
    }

    private synchronized List<EmergencyStopRequest> drainEmergencyStops() {
        if (emergencyStopMailbox.isEmpty()) return List.of();
        var requests = List.copyOf(emergencyStopMailbox);
        emergencyStopMailbox.clear();
        sequenceMailbox.clear();
        return requests;
    }

    boolean applyEmergencyStops(dev.mcaicore.ControlManager control, C4OakMission mission,
                                java.util.function.BooleanSupplier baritoneDriving,
                                Runnable stopAllMovement,
                                java.util.function.Consumer<dev.mcaicore.ControlManager.Transition> onTransition) {
        var requests = drainEmergencyStops();
        if (requests.isEmpty()) return false;
        start = null;
        for (var req : requests) {
            log.warn("MCAICORE C4 bridge_emergency_stop_applying commandId={} session={} requestedEpoch={}",
                    req.commandId(), req.session(), req.epoch());
        }
        var transition = control.humanStop("BRIDGE_ESTOP");
        if (transition.kind() == dev.mcaicore.ControlManager.TransitionKind.NOOP && baritoneDriving.getAsBoolean()) {
            stopAllMovement.run();
        }
        onTransition.accept(transition);
        if (transition.kind() == dev.mcaicore.ControlManager.TransitionKind.NOOP) {
            invalidate(mission, "BRIDGE_ESTOP");
            observeSequence();
        }
        var last = requests.getLast();
        long epoch = control.snapshot().controlEpoch();
        lastEmergencyStopReply = "APPLIED:" + last.commandId() + ":epoch=" + epoch;
        log.warn("MCAICORE C4 bridge_emergency_stop_completed commandId={} controlEpoch={} transition={}",
                last.commandId(), epoch, transition.kind());
        return true;
    }

    static boolean shouldReleaseLocalF9(boolean localF8Pressed, boolean bridgeStopApplied, boolean localF9Pressed) {
        return !localF8Pressed && !bridgeStopApplied && localF9Pressed;
    }

    boolean hasInternalEmergencyStopCapability(boolean integrated) {
        return integrated && sequence != null;
    }

    boolean isBridgeEmergencyStopAvailable(boolean integrated) {
        return hasInternalEmergencyStopCapability(integrated) && authenticatedBridgeAvailable.getAsBoolean();
    }

    String lastEmergencyStopReply() {
        return lastEmergencyStopReply;
    }

    synchronized String offerSequence(String payload) {
        long now = clock.getAsLong();
        if (windowRequests == 0 || now - nextWindow >= 0) {
            nextWindow = now + BRIDGE_WINDOW;
            windowRequests = 0;
        }
        if (windowRequests >= BRIDGE_LIMIT) return "REJECTED_RATE_LIMIT";
        windowRequests++;
        var request = parseSequence(payload);
        if (request == null) return "REJECTED_SCHEMA";
        var state = sequenceState;
        if (state == null) return "REJECTED_NOT_READY";
        if (!request.session().equals(state.session())) return "REJECTED_SESSION_MISMATCH";
        if (request.epoch() != state.controlEpoch()) return "REJECTED_STALE_EPOCH";
        if (sequenceMailbox.size() >= BRIDGE_LIMIT) return "REJECTED_RATE_LIMIT";
        sequenceMailbox.addLast(request);
        return "QUEUED_FOR_VALIDATION";
    }

    static C4Sequence.Request parseSequence(String payload) {
        if (payload.length() > 290) return null;
        var fields = payload.strip().split("\\s+");
        if (fields.length < 5 || fields.length > 6) return null;
        try {
            var action = C4Sequence.Action.valueOf(fields[0].toUpperCase(Locale.ROOT));
            if ((action == C4Sequence.Action.ENQUEUE) != (fields.length == 6)) return null;
            var request = new C4Sequence.Request(action, fields[1], Long.parseLong(fields[2]), fields[3], fields[4],
                    fields.length == 6 ? Integer.parseInt(fields[5]) : 0);
            return request.valid() ? request : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    synchronized void attach(C4Sequence newSequence) {
        sequence = newSequence;
        sequenceMailbox.clear();
        emergencyStopMailbox.clear();
        sequenceState = null;
        history = List.of();
        lastSequenceReply = "NONE";
        lastEmergencyStopReply = "NONE";
        lastStartRejection = "NONE";
    }

    void noteStartRejection(String reason) {
        dev.mcaicore.Flight.event("ActionDenied", "C4.start", "reason", dev.mcaicore.Flight.code(reason));
        lastStartRejection = reason == null || reason.isBlank() ? "NONE" : reason;
    }

    String lastStartRejection() {
        return lastStartRejection;
    }

    String sequenceStatusLine() {
        String rejection = lastStartRejection;
        return "SESSION_CONFIRMED_TOTAL=" + (sequenceState == null ? "UNAVAILABLE" :
                sequenceState.sessionConfirmedTotal()) + " " + sequenceState
                + " lastCommand=" + lastSequenceReply
                + ("NONE".equals(rejection) ? "" : " lastRejection=" + rejection);
    }

    private synchronized List<C4Sequence.Request> drainMailbox() {
        var requests = List.copyOf(sequenceMailbox);
        sequenceMailbox.clear();
        return requests;
    }

    void syncSequence() {
        if (sequence == null) return;
        var previous = sequenceState;
        var state = sequence.state();
        if (previous == null || !java.util.Objects.equals(previous.session(), state.session())
                || previous.terminalCount() != state.terminalCount()) {
            history = sequence.history();
        }
        sequenceState = state;
    }

    void suspendSequence() {
        sequenceState = null;
        drainMailbox();
        if (sequence != null) sequence.failClosed("CONTROL_UNAVAILABLE");
    }

    boolean sequenceReserved() { return sequence != null && sequence.reserved(); }

    boolean isSequenceTask(String taskId) {
        return sequence != null && sequence.isActiveTask(taskId);
    }

    void observeSequence() {
        if (sequence == null) return;
        sequence.observe();
        syncSequence();
    }

    private int queue(java.util.function.Consumer<Component> failureFeedback, boolean llm, int radius) {
        var snapshot = snapshots.get();
        String rejection = queue(snapshot, llm, radius);
        if (rejection != null) {
            if (failureFeedback != null) failureFeedback.accept(Component.literal("MCAICORE C4 start rejected: " + rejection));
            return 0;
        }
        return 1;
    }

    String queue(StatusSnapshot snapshot, boolean llm, int radius) {
        if (!autonomyEnabled.getAsBoolean()) return "AUTONOMY_DISABLED";
        if (snapshot == null || !snapshot.inWorld()) return "NOT_IN_WORLD";
        if (start != null) return "START_PENDING";
        if (sequence != null && sequence.reserved()) return "SEQUENCE_ACTIVE";
        start = new Start(snapshot.sessionId(), snapshot.controlEpoch(), snapshot.activeWorldTick() + 40, llm, radius);
        return null;
    }

    private synchronized boolean offer(String ticket, C4OakMission.Plan plan) {
        var state = published;
        if (state == null || !ticket.equals(state.ticket()) || reply != null) return false;
        reply = new Reply(ticket, plan);
        return true;
    }

    String status() {
        var state = published;
        return "MCAICORE C4 " + (state == null ? "IDLE" : state);
    }

    String submitSequence(C4Sequence.Request request, boolean integrated) {
        return submitSequence(request, integrated, null);
    }

    String submitSequence(C4Sequence.Request request, boolean integrated, C4InputReadiness input) {
        if (integrated) return sequence.submit(request, rejection -> logOpenRejection(rejection, input));
        String outcome = "REJECTED_NOT_READY";
        if (request.action() == C4Sequence.Action.OPEN) {
            logOpenRejection(new C4Sequence.OpenRejection("C4Commands.tick", "integrated", request.commandId(),
                    request.epoch(), outcome), input);
        }
        return outcome;
    }

    private void logOpenRejection(C4Sequence.OpenRejection rejection, C4InputReadiness input) {
        log.warn("MCAICORE C4 open_rejected branch={} predicate={} commandId={} controlEpoch={} result={} readiness=[{}] input=[{}]",
                rejection.branch(), rejection.predicate(), rejection.commandId(), rejection.controlEpoch(),
                rejection.result(), rejection.readiness(), input == null ? "UNKNOWN" : input.evidence());
    }

    void tick(C4OakMission mission, StatusSnapshot snapshot, boolean integrated, C4InputReadiness input) {
        if (sequence != null) {
            sequence.observe();
            for (var request : drainMailbox()) {
                String outcome = submitSequence(request, integrated, input);
                lastSequenceReply = request.commandId() + "=" + outcome;
                log.info("MCAICORE C4 sequence command={} result={}", request.commandId(), outcome);
            }
            if (sequence.reserved()) {
                start = null;
                sequence.tick();
                syncSequence();
                publish(mission.state());
                return;
            }
            syncSequence();
        }
        if (start != null) {
            var request = start;
            if (!integrated || !request.session().equals(snapshot.sessionId()) || request.epoch() != snapshot.controlEpoch()
                    || snapshot.activeWorldTick() >= request.deadline()) {
                start = null;
                String reason = !integrated ? "INTEGRATED_SERVER_REQUIRED"
                        : !request.session().equals(snapshot.sessionId()) ? "SESSION_MISMATCH"
                        : request.epoch() != snapshot.controlEpoch() ? "STALE_EPOCH"
                        : "INPUT_OR_PAUSE_TIMEOUT";
                log.warn("MCAICORE C4 start rejected: world, epoch or readiness ({})", reason);
                chatFeedback.accept("MCAICORE C4 start rejected: " + reason);
            } else if (snapshot.inputReady() && !snapshot.paused()) {
                start = null;
                if (!mission.start(request.session(), request.epoch(), request.llm(), request.radius())) {
                    log.warn("MCAICORE C4 start rejected: control busy, unsafe HOME or input ({})", lastStartRejection);
                } else {
                    lastStartRejection = "NONE";
                }
            }
        }
        var pending = reply;
        mission.tick(pending == null ? null : pending.ticket(), pending == null ? null : pending.plan());
        publish(mission.state());
    }

    void invalidate(C4OakMission mission, String reason) {
        start = null;
        drainMailbox();
        if (mission != null) {
            mission.cancel(reason);
            publish(mission.state());
        }
    }

    private synchronized void publish(C4OakMission.State state) {
        if (!state.equals(published)) log.info("MCAICORE C4 {}", state);
        if (reply != null && !reply.ticket().equals(state.ticket())) reply = null;
        published = state;
    }
}
