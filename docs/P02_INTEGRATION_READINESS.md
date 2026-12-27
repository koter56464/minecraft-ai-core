# P0.2 integration decision for develop

Reviewed 2026-12-13. **Accepted for experimental develop. Natural Survival remains unaccepted. RELEASE_ACCEPTANCE is open.** No stable release or profile installation is covered.

| Checkpoint | Identity |
| --- | --- |
| Previous develop | `8a4e8918698ff29c43382a464118b02f9c773d59` |
| Submitted p0.2/execution-contracts | `8ffdb68e90b32591f136069cba71a176c641611e` |
| Submitted JAR SHA-256 | `19168da80ff16f769dc8d3eed587adfcbed86448824e8e64bc4facb3437d9e49` |
| Review code and tests | `13dd5d37cc6b46e36622b2bc8e7f0ffbc2b333e3` |
| Reviewed mcaicore-0.4.0-dev.jar SHA-256 | `576272c50c8b7127ed3ba268a7bf95e4de2299eddc53324a884f504c12130631` |
| Main, outside this integration | `57da5a50e8964d9aa63ac2f83bab2a430739fcf0` |

The review retains the Stage A, WP-1–3, P0 and P0.2 commits in ancestry. The separate unfinished shield/projectile work is excluded. The integration decision rests on the bounded execution contracts, the negative controls and the targeted regression results below. The end-to-end Survival goal was already open on develop. Its failures remain visible, with zero final item credit. No critical regression was identified in the exercised contracts. This review does not certify every world, input device or server.

## Corrections to the submitted checkpoint

The reporting unit is a build, scenario and outcome. The first recorded automated Paper attempt in the submitted matrix failed T01 at 14/15 with PICKUP_RETRY_EXHAUSTED. Later inventory growth cannot repair a failed terminal or prove return. The second Paper run (48,342 events) closed at 16:21:59 local time. The SP matrix ended in failure at 16:28:41, including VEIN and SEAM with 69 and 56 routes. The final execution source and class in the submitted checkout were written at 16:31:09 and 16:31:12. The later SP tail passed StationaryMining, PreviewLifecycle and MovingHuntSmoothness. Those artifacts do not establish a single simultaneous 19-case and 12-suite pass on 8ffdb68.

The hands-on Paper log has the following **historical** player marks. Run IDs are UTC on 2026-12-13. Build identities come from the recorded JAR hashes.

| Start | Build | Events | Positive marks | Negative marks |
| --- | --- | ---: | --- | --- |
| 11:07:33.992 | 828480a | 13,282 | None | None |
| 11:13:49.943 | 828480a | 95,548 | T01–05, T08–10, T13 | T06, T07, T11, T12 |
| 12:22:45.533 | c0bfe8a | 43,210 | T01–06, T12 | T07, T11 |
| 12:47:11.119 | e49c67f | 9,082 | T07, T11 | None |

All listed cases have a positive mark on at least one historical build. **No hands-on verdict was obtained on 13dd5d3.** A check of all outgoing packets in the old automated Paper run also found one emergency cleanup ABORT at sequence 7052, immediately after lease end 7049. The original lease-only counter excluded it.

## Verification and impact of the last changes

The JDK 21 domain suite passed 208 tests with one existing disabled replay test in StageDPendingTest. Domain sources were unchanged after 83c1f39. The JDK 25 Fabric build and gametestClasses succeeded on 13dd5d3 with 173 tests passed. Total **381 passed, 1 skipped, 0 failures**. Ten offline Stage A tests passed. The v2 schema now names twelve previously emitted event kinds. Unknown kinds still fail verification. This accounts for 1,650 rejected envelopes in the historical 48,342-event run. No recordings were rewritten. Use the external build identity and diff, since BehaviorFlight still emits a fixed baseline of e77ffc5.

### Broad checks on 7b4eefa

Commit `7b4eefa10927901e2052245a439e71b002e0b7d2` produced JAR SHA-256 `16fcc03ea17f7362acad33eecfaba85069bf77633ed01797ca27310ecefc0962`. This includes the submitted ore refresh and stance changes and the review fixes for pickup retries, hurdle safety, rejoining after food and hunger cooldown.

- **Paper 26.3 loopback, 19/19 expected outcomes**, run `c8837de892ad484eac80977149605e09`. The closed journal has 47,859 events, 22 paired leases, zero routeLoop incidents and one LONG_CAPTURE. The sole outgoing ABORT was unbound cleanup at sequence 7033 in T09, the same tick as USER_EMERGENCY_STOP at 7030. No in-lease ABORT occurred.
- Twelve goals reached the original HOME with matching server counts and HEURISTIC_CLIENT_CORRELATED, each with zero strict units. T01 returned 15 logs from 15 breaks (399 ticks, 11 routes). T12 took 65 ticks and two routes. T07 returned 12 coal with one meal (49 + 252 ticks). T11 passed the direct hurdle check (156 ticks, four routes). T13 had one eat, one burn and three smelts. The independent Paper observer was used only for testing.
- Six expected rejections or cancellations covered full inventory, outside HOME, denied break, unrelated pickup after a denied break, teleport and human stop. T02 other ended SERVER_BREAK_ROLLBACK despite one coal in inventory. The remaining case, T06, had hunting, eating and HOME with hunger 14, with a FOOD terminal of COMPLETED_UNCONFIRMED. No strict item proof is claimed.
- **Integrated Singleplayer, 11 targeted classes passed**, run `26cc2fb322dc48e7a2b59fa0119eb81e`. LateFoodRecovery, HomeBoundary, FoodAcquisition, SurvivalBlockers, UniversalGoalRecovery, CraftingWorkstation, GatherMerge, TerracePickup, StationaryMining, PreviewLifecycle and P0Acceptance ran together. The 12 P0 cases and 11 stationary cases include VEIN and SEAM at six routes each. GuardTraversal, HumanControl and MovingHuntSmoothness retain earlier evidence only.
- The closed SP journal has 82,310 events and 68 paired leases. All 18 successful goal terminals carried SERVER_VERIFIED for the required quantity. The remaining terminal records comprised 17 cancellations, six failures, two path failures and four unconfirmed completions. Six ABORT packets coincided with takeover, stop or GUI cancellation. A STOP_ALL_MOVEMENT routeLoop incident at 34267 had no owner, token or leg and preceded disconnect. One LONG_CAPTURE was recorded.

### Changes after the broad checks

Full-matrix reruns were avoided. In the complete broad records, pickup rejection and common-stone gather decisions identified T03 variant 4 (Paper sequence 16891) and SP sessions 10, 12 and 35 (sequences 36395, 43766 and 72694). This identifies observed triggers. Other paths remain possible. The later production edits are confined to GatherDrops, PickupTerrain and UniversalGoalExecution.

| Target and code | Result and boundary |
| --- | --- |
| Lost drops, bdf570f | Rejected origins and landings now exclude the same pocket for that step. The red fixture broke three pit blocks for one diamond. It also used a wrong spawn-as-HOME assertion. After checking the actual first safe HOME, only one pit block was cut and an accessible spare paid one. Paper T03 deep and scaffold both passed again (4,291 events). |
| Lost batches, b9fbe1a | Three losses from one outstanding batch previously consumed all retries. Count failed collections between cuts and drain each replacement individually. After the initial loss at most two further failed replacement collections are allowed. A single diamond and a batch of three coal were recovered in the focused run (6,295 events). |
| V5B and delayed food, runtime b9fbe1a | A focused test selector exercised V5B and delayed supply (5,174 events). No premature goal resume during a 60-tick foodless interval. After the supplied meal the final craft and strict HOME check passed in 204 ticks. |
| Common stone, 13dd5d3 | Filter unsupported or obstructed contact before cutting cobblestone or cobbled deepslate. QuarryContact and CraftingWorkstation passed (10,284 events). Both red and green returned three cobblestone. The server measured zero of three inaccessible blocks intact before and three intact after. The filter can skip viable positions. |
| TerracePickup, 13dd5d3 | Closed run `b5b0178e3a6249a58ddecc3b0b6475b6`, 3,582 events. The displaced log was taken during GOAL_EXPLORE_CHUNK after Guard, with the original entity gone, one log at HOME and strict mission output. This does not demonstrate a direct GOAL_PICKUP descent. The client receipt remains INDETERMINATE. The integrated mission ledger retains a previously linked entity across leases. Offline confirmedUnits alone is zero here and cannot reconstruct that cross-lease proof. |
| T03 variant 4, 13dd5d3 | Closed run `8d08e07234ff4bafb0bb640e4cafa350`, 2,996 events. The four-block fall was rejected, the server saw two breaks and one pickup, and the player returned to (8,100,8) with one diamond. Zero strict credit, 240 ticks and three routes. |

The saved diffs for the batch, delayed-supply and quarry runs match the committed changes to b9fbe1a, 1dd5844 and 13dd5d3 byte for byte. The delayed-supply run also used a test-only selector. The intermediate runtime JAR digests were `38aab2dfd7071c9f8bb007a529cef61a88408aec19895188800dd63c6a7a9063` on bdf570f and `46b564932fba568dbfd1ea78e6580c0a7f2579a8980d485a17c3b37fb24ac70c` on b9fbe1a and 1dd5844. The last two rows and the last two natural attempts used the clean 13dd5d3 checkout. **The broad results are not a full rerun on the final JAR.**

## Diamond pickaxe investigation

The target is `/mcaicore goal diamond_pickaxe 1 48` from empty inventory on seed `5567601237584859178`, Normal difficulty. The unchanged acceptance budget is 18,000 active world ticks. The test checks the first recorded safe HOME, grounded server position, survival, exactly one diamond pickaxe and one iron pickaxe, zero raw iron, confirmed delta one and released control. Observation beyond the budget cannot pass. HOME may differ from spawn.

The original Fabric consistent settings disable structures, time progression, weather progression and mob spawning. The ordinary test sets the GameTest JVM property `mcaicore.test.ordinarySurvival=true` to turn off consistent settings and checks the rules on the server. `mcaicore.test.observeAfterLimit=true` only extends diagnostic observation. An identical seed or settings digest does not guarantee identical spawn coordinates, available food or actions.

| Run | Result |
| --- | --- |
| Submitted log | Final craft started, three diamonds mined, a second iron pickaxe made. Food interrupted at world tick 17,800 with hunger 12 and no clean reserve. The harness disconnected at 18,072. No completed craft, final inventory or HOME proof. A second iron pick also puts the exact inventory assertion at risk. |
| 8ffdb68 with diagnostic observation | Still suspended at the budget. At elapsed 18,384 the mission cancelled with ENVIRONMENTAL_RECOVERY_TIMEOUT. Server inventory had two diamonds, two iron pickaxes and no diamond pickaxe. The extra diagnostic spawn equality check would be invalid for this HOME. Cancellation and missing output independently establish failure. |
| 16fcc03e JAR, consistent | **One complete earlier pass** in 12,903 ticks at (-9,81,-6) with no food interruption. The journal closed with 161,499 events. The first three-cobblestone step spawned 26 drops from distinct breaks. That waste prompted the lost-drop fixes. |
| 16fcc03e JAR, ordinary | Six HOSTILE_THREAT interruptions during an iron step, then low health. Recovery timed out at 4,559 ticks with 3.5 health, hunger 16, no pickaxe and the player near HOME. |
| bdf570f and b9fbe1a, consistent | Failed after 607 and 755 ticks with PICKUP_REPLACEMENT_LIMIT on stone. The first exposed batch accounting. The second exposed an obstructed collection site. |
| 13dd5d3, consistent | The first stone step took three breaks for three items. At 4,897 ticks, food interrupted the diamond step with hunger 12 and zero reserve. Sixteen exploration legs, five NO_REACHABLE_FOOD outcomes and 986 observed cooldown ticks with hunger latched. Cancellation at 7,298 ticks, hunger 9, no diamonds or diamond pickaxe and no return. A CALC_FAILED routeLoop incident earlier in the iron step did not prevent reaching the diamond step. |
| 13dd5d3, ordinary | NO_NEARBY_SAFE_HOME at 20 ticks. Spawn (-8,92,5) was on oak leaves with soil at Y=79 in that column. The anchor search covers ±8 horizontally and ±4 vertically. No HOME, no gathering and no output. |

**Diagnosis.** The original trace ends during food search. Its counterfactual outcome is unknown. A longer budget alone is insufficient in the reproduced failure. The default minimum reserve is zero and the refill target is 16. The recipe plan does not budget food for travel or tool wear for the route. A later eight-stone ingredient step also ran with 23 already in inventory on both the original and revised runtimes. The available inventory can change after the recipe plan is built.

Two separate recovery defects were demonstrated. First, food exhaustion cleared the hunger latch. The original diagnostic trace resumed at hunger 8 with no clean food and later suspended again, restarting the timeout. A failing domain test and a controlled delayed-supply run now cover this. Second, a food trip reached X=65 within HOME radius 96 but beyond the previous step envelope of 56. This failed with PLAYER_OUTSIDE_TRAVEL_BOUNDS in a controlled final-craft scenario. The repaired case retraced under a new lease and passed at 626 ticks, versus 210 for nearby food. The old natural trace does not prove that second defect occurred there. The final consistent run also shows exhausted searches retained across short retries. No food availability or complete natural recovery is guaranteed.

GameTest assertion failures leave **sealed prefixes with unknown tails**. A complete build exit, server result and closed recording are distinguished from a valid prefix. The final consistent and ordinary prefixes have 81,561 and 2,784 events respectively. Neither is counted as a pass.

## Focused engineering risk review

- Human control and Guard retain priority. Rejoin is bounded to 1,200 ticks under a fresh token and validated footing inside HOME. F8 during rejoin stopped the operation and F9 did not revive it. The direct hurdle checks the owner and live corridor, protected travel, headroom and hazards before issuing movement. No changes to the authority order or independent background and screen opt-ins were required.
- Pickup path failures are scoped to the linked drop. Retry arrival is limited to the validated landing or contact set. Arrival, a rejected drop and a predicted inventory gain cannot establish strict output. The rejected-break and unrelated-pickup controls were retained.
- The review added no runtime dependencies, threads, network services or LLM calls. The pinned Baritone remains the route executor. Scope includes simulated control and local shutdown only. Physical rebinding, real focus and GUI input, remote high-latency Paper, long-session performance and ordinary-world reliability remain open.
