package dev.mcaicore.fabric;

import dev.mcaicore.C4OakMission;
import dev.mcaicore.ControlManager;
import dev.mcaicore.ControlOwner;
import dev.mcaicore.CoreEngine;
import dev.mcaicore.GuardPlan;
import java.util.List;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Narrow client-thread bridge between the in-game GUI/HUD and Minecraft AI Core subsystems.
 * Decouples screen widgets and HUD rendering from internal client wiring for deterministic testing.
 */
public interface AiCoreGuiController {

    record ActionResult(boolean ok, String message) {
        public static ActionResult success(String message) {
            return new ActionResult(true, Objects.requireNonNullElse(message, "OK"));
        }

        public static ActionResult rejected(String message) {
            return new ActionResult(false, Objects.requireNonNullElse(message, "Rejected"));
        }
    }

    record LiveSnapshot(
            boolean inWorld,
            ControlOwner owner,
            ControlManager.HumanHold hold,
            long controlEpoch,
            CoreEngine.Status engineStatus,
            CoreEngine.GuardMode guardMode,
            GuardPlan.Action guardAction,
            String guardReason,
            boolean seekAirLatch,
            boolean threatPresent,
            boolean paused,
            boolean windowActive,
            boolean inputReady,
            boolean humanInputReady,
            boolean autonomousReady,
            boolean autonomousScreen,
            boolean bridgeEstopAvailable,
            String connectionCapability,
            boolean emergencyKeyHeld,
            boolean baritoneGoalActive,
            boolean baritonePathing,
            boolean baritoneIssued,
            boolean baritoneLiveAllowSprint,
            String baritoneScopeOwner,
            String activeTaskId,
            String targetBlockId,
            int progressConfirmed,
            int progressTarget,
            C4OakMission.Phase c4Phase,
            String c4Reason,
            boolean c4SequenceActive,
            String c4SequenceId,
            int c4SequenceQueued,
            long c4SessionConfirmedTotal,
            boolean missionCancellable,
            String lastTaskOutcome,
            String lastTaskReason,
            String lastStartRejection,
            String homeCoords,
            boolean homeVerified,
            boolean atHome,
            boolean returnHomeRequested,
            List<String> recentTrace,
            boolean canReleaseControl,
            boolean canSetHome,
            boolean canReturnHome,
            String universalGoalSummary,
            String knowledgeSummary) {

        public LiveSnapshot {
            owner = owner == null ? ControlOwner.NONE : owner;
            hold = hold == null ? ControlManager.HumanHold.NONE : hold;
            engineStatus = engineStatus == null ? CoreEngine.Status.IDLE : engineStatus;
            guardMode = guardMode == null ? CoreEngine.GuardMode.NONE : guardMode;
            guardAction = guardAction == null ? GuardPlan.Action.NONE : guardAction;
            guardReason = guardReason == null ? "NONE" : guardReason;
            connectionCapability = connectionCapability == null ? "CLIENT_ONLY" : connectionCapability;
            baritoneScopeOwner = baritoneScopeOwner == null ? "NONE" : baritoneScopeOwner;
            c4Phase = c4Phase == null ? C4OakMission.Phase.IDLE : c4Phase;
            recentTrace = List.copyOf(recentTrace == null ? List.of() : recentTrace);
        }

        public String missionSummary() {
            if (universalGoalSummary != null && !universalGoalSummary.isBlank()) {
                return universalGoalSummary;
            }
            if (c4SequenceActive) {
                String seq = c4SequenceId == null ? "SEQ" : c4SequenceId;
                return "C4 Seq " + seq + " [" + c4Phase + "] "
                        + progressConfirmed + "/" + Math.max(progressTarget, C4OakMission.REQUIRED)
                        + " (queued " + c4SequenceQueued + ")";
            }
            if (c4Phase != C4OakMission.Phase.IDLE && (activeTaskId != null || c4Phase == C4OakMission.Phase.SUCCEEDED
                    || c4Phase == C4OakMission.Phase.FAILED || c4Phase == C4OakMission.Phase.CANCELLED)) {
                int target = progressTarget > 0 ? progressTarget : C4OakMission.REQUIRED;
                return "C4 Oak [" + c4Phase + "] " + progressConfirmed + "/" + target
                        + (c4Reason != null && !c4Reason.isBlank() ? " (" + c4Reason + ")" : "");
            }
            if (activeTaskId != null) {
                String block = targetBlockId == null ? "task" : targetBlockId.replace("minecraft:", "");
                return "Mining " + block + " " + progressConfirmed + "/" + progressTarget;
            }
            if (lastTaskOutcome != null && !lastTaskOutcome.isBlank()) {
                return "Idle (last: " + lastTaskOutcome
                        + (lastTaskReason != null && !lastTaskReason.isBlank() ? " / " + lastTaskReason : "") + ")";
            }
            return "Idle";
        }
    }

    AiCoreConfig config();

    AiCoreConfig.LoadResult configLoadResult();

    LiveSnapshot snapshot();

    ActionResult updateConfig(UnaryOperator<AiCoreConfig> updater);

    ActionResult resetDefaults();

    ActionResult setHome();

    ActionResult returnHome();

    ActionResult cancelMission();

    ActionResult emergencyStop();

    ActionResult releaseControl();
}
