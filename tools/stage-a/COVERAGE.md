# Stage A action coverage

Scope is the local client at production revision a9ae053. The counts below are from the separate 16-class run. The ASM probe counted invocations independently of recorder hooks. Counts are by class and called method, aggregated over the listed source lines. A zero is an unexercised tap. A return from a method is only a local return. A call may request cleanup or a change that is already in effect.

## Direct calls

| Class and call | Hook lines | Coverage | Calls |
|---|---|---|---:|
| `C4FabricExecution.clickBlock` | [457](../../fabric/src/client/java/dev/mcaicore/fabric/C4FabricExecution.java#L457) | true | 93 |
| `C4FabricExecution.onPlayerDamageBlock` | [461](../../fabric/src/client/java/dev/mcaicore/fabric/C4FabricExecution.java#L461) | true | 1171 |
| `C4FabricExecution.resetBlockRemoving` | [1033](../../fabric/src/client/java/dev/mcaicore/fabric/C4FabricExecution.java#L1033) | true | 93 |
| `C4FabricExecution.setSelectedSlot` | [988](../../fabric/src/client/java/dev/mcaicore/fabric/C4FabricExecution.java#L988) | instrumented, unexercised | 0 |
| `ClientCraftingExecutor.closeContainer` | [108](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L108) | true | 6 |
| `ClientCraftingExecutor.handleContainerInput` | [115](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L115), [122](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L122), [373](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L373), [427](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L427) | true | 91 |
| `ClientCraftingExecutor.lookAt` | [163](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L163), [387](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L387) | true | 9 |
| `ClientCraftingExecutor.setSelectedSlot` | [363](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L363), [376](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L376) | true | 3 |
| `ClientCraftingExecutor.setXRot` | [407](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L407) | true | 11 |
| `ClientCraftingExecutor.setYRot` | [404](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L404) | true | 11 |
| `ClientCraftingExecutor.useItemOn` | [167](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L167), [390](../../fabric/src/client/java/dev/mcaicore/fabric/ClientCraftingExecutor.java#L390) | true | 9 |
| `ClientSmeltingExecutor.closeContainer` | [130](../../fabric/src/client/java/dev/mcaicore/fabric/ClientSmeltingExecutor.java#L130) | true | 2 |
| `ClientSmeltingExecutor.lookAt` | [59](../../fabric/src/client/java/dev/mcaicore/fabric/ClientSmeltingExecutor.java#L59) | true | 2 |
| `ClientSmeltingExecutor.useItemOn` | [62](../../fabric/src/client/java/dev/mcaicore/fabric/ClientSmeltingExecutor.java#L62) | true | 2 |
| `FabricBaritonePort.cancel` | [222](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L222) | true | 64 |
| `FabricBaritonePort.cancelEverything` | [166](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L166), [175](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L175), [228](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L228) | true | 307 |
| `FabricBaritonePort.clearAllKeys` | [181](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L181), [238](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L238) | true | 307 |
| `FabricBaritonePort.forceCancel` | [170](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L170), [232](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L232) | instrumented, unexercised | 0 |
| `FabricBaritonePort.mine` | [210](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L210) | true | 10 |
| `FabricBaritonePort.onLostControl` | [162](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L162), [225](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L225) | true | 307 |
| `FabricBaritonePort.setGoalAndPath` | [149](../../fabric/src/client/java/dev/mcaicore/fabric/FabricBaritonePort.java#L149) | true | 152 |
| `FabricWorldPort.cancelEverything` | [1061](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1061), [1077](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1077), [1092](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1092) | true | 86 |
| `FabricWorldPort.clearAllKeys` | [627](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L627), [1064](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1064), [1081](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1081), [1101](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1101) | true | 86 |
| `FabricWorldPort.forceCancel` | [1096](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1096) | instrumented, unexercised | 0 |
| `FabricWorldPort.handleContainerInput` | [1253](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1253) | instrumented, unexercised | 0 |
| `FabricWorldPort.hold` | [1285](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1285) | true | 134 |
| `FabricWorldPort.release` | [1296](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1296) | true | 272 |
| `FabricWorldPort.releaseUsingItem` | [1301](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1301) | instrumented, unexercised | 0 |
| `FabricWorldPort.setDown` | [739](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L739), [916](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L916) | true | 92 |
| `FabricWorldPort.setGoalAndPath` | [956](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L956) | true | 5 |
| `FabricWorldPort.setInputForceState` | [1310](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1310), [1320](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1320) | instrumented, unexercised | 0 |
| `FabricWorldPort.setPaused` | [156](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L156), [501](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L501), [510](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L510), [522](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L522), [531](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L531), [564](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L564), [952](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L952) | true | 130 |
| `FabricWorldPort.setSelectedSlot` | [1271](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1271) | true | 200 |
| `FabricWorldPort.setYRot` | [913](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L913) | true | 82 |
| `FabricWorldPort.stopDestroyBlock` | [634](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L634) | instrumented, unexercised | 0 |
| `FabricWorldPort.useItem` | [1277](../../fabric/src/client/java/dev/mcaicore/fabric/FabricWorldPort.java#L1277) | true | 2 |
| `FoodSurvivalExecutor.clickBlock` | [715](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L715) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.lookAt` | [703](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L703), [756](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L756) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.onPlayerDamageBlock` | [719](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L719) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.resetBlockRemoving` | [1053](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L1053) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.setXRot` | [1040](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L1040) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.setYRot` | [1037](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L1037) | instrumented, unexercised | 0 |
| `FoodSurvivalExecutor.useItemOn` | [759](../../fabric/src/client/java/dev/mcaicore/fabric/FoodSurvivalExecutor.java#L759) | instrumented, unexercised | 0 |
| `MeleeExecutor.attack` | [137](../../fabric/src/client/java/dev/mcaicore/fabric/MeleeExecutor.java#L137) | true | 21 |
| `MeleeExecutor.lookAt` | [121](../../fabric/src/client/java/dev/mcaicore/fabric/MeleeExecutor.java#L121) | true | 61 |
| `MeleeExecutor.setSelectedSlot` | [103](../../fabric/src/client/java/dev/mcaicore/fabric/MeleeExecutor.java#L103) | true | 9 |
| `MeleeExecutor.swing` | [140](../../fabric/src/client/java/dev/mcaicore/fabric/MeleeExecutor.java#L140) | true | 21 |
| `UniversalGoalExecution.clickBlock` | [753](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L753), [918](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L918) | true | 33 |
| `UniversalGoalExecution.lookAt` | [739](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L739), [913](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L913) | true | 649 |
| `UniversalGoalExecution.onPlayerDamageBlock` | [758](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L758), [922](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L922) | true | 616 |
| `UniversalGoalExecution.resetBlockRemoving` | [1475](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1475) | true | 33 |
| `UniversalGoalExecution.setSelectedSlot` | [1364](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1364), [1385](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1385), [1394](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1394) | true | 649 |
| `UniversalGoalExecution.setXRot` | [1462](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1462) | true | 649 |
| `UniversalGoalExecution.setYRot` | [1459](../../fabric/src/client/java/dev/mcaicore/fabric/UniversalGoalExecution.java#L1459) | true | 649 |

54 call categories across 84 sites. The bytecode check matched all 7,129 observed invocations. C4FabricExecution.mine(long, int) is the private phase dispatcher. Its 3,183 calls matched 3,183 C4.tick mining decisions. FabricBaritonePort.mine is the separate Baritone effect. The 464 guard.perform events are higher-level calls outside this ASM count.

## Additional boundaries and gaps

| Entry | Coverage | Recorded evidence and boundary |
|---|---|---|
| ControlManager.dispatch | true | Plan, verdict, attempt or denial, ordinary return. Unit tested. The client also uses direct calls outside dispatch. |
| ControlManager humanStop, humanRelease, humanCancel, onHumanInput, Guard acquisition and release | partial | Owner transitions and revocations at transition construction. A noop may have no event. This does not measure OS delivery. |
| ControlManager.acquireMining, CoreEngine.tryStartMining and legacy task lifecycle | false | No external ID for a standalone domain token. Stop, pause, replan and Guard calls can be seen downstream at the Fabric adapter. |
| C3DevCommands.execute, delayed start, hotkey, renew and stop | partial | Accepted external leases and engine terminals. No raw command, no full ingress rejection history. |
| C4Commands, C4Sequence, C4OakMission.start, tick, cancellation, emergency mailbox | partial | Task lease, rejection notifications, actual phase, Guard/HUMAN transition, tree exclusions, approach, wait cause, stable HOME and receipt terminal. Individual remote mailbox and planner choices are uncovered. |
| NativeBaritoneNavigator startLeg, follow, tick, cancelSafe, cancelHard | partial | Goal count, bounded destinations, advisory events, pathing, calculation, submission, cancellation and settlement. No Baritone search trace or inferred internal motion decisions. |
| SurvivalGuard.tickLocked and performGuardStep | true | Actual ordered rule inputs, latch, plan, overridden action, owner changes and adapter effects. Separate offline rule check. |
| UniversalGoalMission.start, suspension, recovery, cancellation, ResourceDependencyPlanner | partial | Plan result and execution, lease changes, step kind, gather and outcome. Recursive planner alternatives and the entire candidate read set are unavailable. |
| UniversalGoalExecution gather, excavation, interaction, HOME and pickup | partial | Direct effects above, unfiltered input category, provisional executor verdict and inventory. No hidden ore map. |
| FoodSurvivalCoordinator, FoodSurvivalExecutor, Guard food key | partial | Policy inputs, latch, cooldown, yield and acquisition, candidate categories, attacks and station interactions. Full food search list and exact native key edges are unavailable. |
| MeleeExecutor.tryAttack, defend, attackLocked | partial | Initial validity rejection, final validated attack, aim, slot, swing and later observed damage or disappearance. Some early returns lack individual reason codes. Damage authorship is unknown. |
| ClientCraftingExecutor, ClientSmeltingExecutor | partial | Menu calls, selected slot, orientation, container use, counts and applied slot notifications. Local QUICK_MOVE is not independent confirmation. |
| WorldKnowledgeStore station revalidation, protection filters | partial | Table revalidation, nearby station cells and C4 candidate rejection. Persistent zone edits, station eviction and every filter read are uncovered. |
| ClientPacketListener packet application, BreakPacketSendMixin | partial | Applied acknowledgements, block notifications, take, position, slot, menu and inventory, outgoing action sequence. No universal packet attribution or complete resync history. |
| MinecraftAiCoreClient.observeLocalInput, GUI, focus, hotkeys and player life | partial | Gameplay binding edges outside GUI, sampled effective keys, screen class category and focus, death, reconnection, dimension changes. No text, no full mouse stream. |
| MinecraftAiCoreClient GUI setScreen, GuiController config, local HOME edits, C3 GUI commands | false | Effects on sampled state only. Explicit F8, F9 and mission cancellation can produce control events. |
| BaritoneSettingsScope, BaritonePauseProcess.onTick, C4AttackRetentionMixin | false | Individual setting writes, upstream process internals, retained attack and final key synthesis are outside the invocation counter. |
| External MCP controller, manual Baritone commands, arbitrary third-party effects | false | Revocations may be observed. Their effect calls are outside the mod. |
| DevNavHarnessBridge and laboratory setup commands | false | Not production autonomous actions. Test server evidence remains outside the recorder. |

The counter does not establish that every caller had a valid lease. Direct call authorization is UNAVAILABLE unless a specific check was observed. In the 16-class run 29 calls have HUMAN in scope. These include cleanup, notably ClientSmeltingExecutor.stop closing the owned menu at sequence 46460 after HUMAN_STOP at 46457. This is a Stage B review item.
