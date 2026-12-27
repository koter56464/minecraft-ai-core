# Behavioral flight recorder v2

Opt in with JVM argument `-Dmcaicore.flight=true`. The default is off. A run is local to one client process under `<game directory>/mcaicore-flight/<run>/`. The mod never uploads recordings. Keep local runs private. The optional v1 navigation file switch remains `mcaicore.navTelemetry`. Its JSON shape and filenames have not changed. Its asynchronous path transfers the entire sealed incident to the writer.

## Replay

Python 3.11+ with only the standard library. Run from this directory. Use a fresh export path.

```powershell
python replay.py $run --out summary.json
python replay.py $run --at 200
python replay.py $run --chain 200
python replay.py $run --center 200 --export incident.jsonl
python replay.py $legacyIncident --export legacy-redacted.json
python verify.py $run
python viewer.py replay.html incident.jsonl
python test_replay.py
```

Open replay.html in a current desktop browser with DecompressionStream support. Multiple redacted incident files with distinct generic names can be embedded in one viewer. The base filename becomes visible. Use the event list, search and parent links to inspect each decision and its recorded state. The viewer stays local. Only load exports from a trusted source.

Select a Reconciled event for an observation-to-outcome chain. The reader checks the manifest, SHA-256, gzip CRC, per-run order, parent direction and frame revisions. The structural checker additionally verifies the event envelope, observation and decision references, lease IDs, matching action ends and integrated proof boundary. Use `--calls ticks.csv.calls` with the summary for independently counted API calls. The checker returns nonzero for an incomplete tail. Do not treat a partial recording as a complete run. An altered manifest is outside the integrity trust boundary.

The incident file begins with a header carrying state at the first exported row, including that row. Subsequent lines preserve selected event numbers and timing. Apply later deltas after the first row. External references may be outside the window. An allowlist removes unknown fields and replaces unknown strings. Entity and run aliases are salted per export. Positions are relative to the first recorded foot block for each reset. Raw v1 remains local. The shareable v1 projection is lossy.

## Wire contract

See [event-v2.schema.json](event-v2.schema.json) and [coverage](COVERAGE.md). Each sealed segment is UTF-8 JSONL in gzip level 1. The manifest contains the schema, random run alias, UTC anchor, configured limits, ordered segment names, tick and inclusive sequence bounds, compressed sizes, SHA-256 digests, incident windows, peak queue use, drops, failure and clean-close flag. Open output has a .partial suffix. A missing close, writer failure or unindexed tail means unknown coverage beyond the last validated row. Independently readable gzip members can require an earlier frame for replay. A lost sequence interval is represented by RecordingGap at its first sequence with payload.through inclusive. Capture failures carry a count instead. Ignore state until a new keyframe.

One client producer. seq doubles as producer sequence. monoNs is elapsed nanoseconds since recorder creation. tick is the most recently sampled client tick, worldTick the last observed active core tick. Asynchronous client callbacks between samples may share that tick. Never join on time. scope.sessionRef changes at session rotation, generation denotes a loaded world instance and life advances on respawn or world replacement. Zero in scope means no binding. Null references are not applicable. UNKNOWN means unresolved. UNAVAILABLE means no observation at the relevant boundary. Record confidence in the typed outcome, not in absence of evidence.

LeaseBound allocates separate local numbers for the external task and engine token supplied together at issuance. Numbers are run-local. The external string is discarded. The original engine token remains only in the producer to check receipt equality. A resumed universal goal can have several leases. Food uses its own mission ID. Route leg numbers are diagnostic and scoped to the run. The native leg ID, when present, stays in payload. MissionEnded and LeaseEnded are separate. A missing terminal means unfinished or unobserved, never automatic failure or success.

WorldKeyframe and WorldDelta use revision and payload.baseRevision. All changed fields replace their prior value. Arrays under rows replace the entire sampled set. Absent cells are unknown. Cells use player-relative offsets, collision top, coarse material class, support and hazard flags, not complete voxel shapes. The sample checks at most 11 local cells, 128 candidate entities, 24 visible actors, 64 inventory slots and 32 effects. Inventory slot -1 is the carried stack. Keys are the effective gameplay mask in ascending bit order of forward, back, left, right, jump, sneak, attack, use and sprint. Physical bindings have separate edges outside GUI. Movement is in blocks, velocity in blocks per tick, orientation in degrees, health in game units. Unfiltered ore hints, loaded-tree searches and unfiltered hostiles are identified by category. No hidden ore map or server oracle is added to the controller.

Observed links to a frame. Perceived and DecisionPlanned record rule evidence. For an attempt, decisionId points to a plan issued before the call. actionId and attemptId are the single invocation's sequence. ActionEnded means ordinary return only. Unmatched attempts may include exceptions. Missing authorization is UNAVAILABLE. Never infer permission from execution. RoutePublished means submitted to the adapter. Advisory callbacks and path status are not internal reasoning. Block notifications and local predictions are not proof of authorship.

C4 drop-to-attempt matching by block within a lease is contextual. An integrated pickup requires the existing receipt and inventory evidence. The offline verifiedMining projection requires AGENT, the active LeaseBound pair and epoch, each contiguous ProofObserved in the batch, and an exact inventory Reconciled match. Proof rows with zero drop reference have no recorded entity-to-attempt chain. They can support verified integrated credit without identifying a specific click. Missing proof or reconciliation leaves credit uncertain. Gaps and life boundaries discard pending matches. UniversalGoal take plus absent block remains INDETERMINATE even if the executor credits it. The two signals can describe the same item. Never add uncertain credit to verified units. Inventory delta covers sampled slots and can miss the final post-lease sync. The offline rewardV1 vector reports verified units and executor success separately. No online feedback. Guard replay checks the evaluated branch using recorded latch state. Food replay checks the decision reason given recorded cooldown and latch. Neither reconstructs all unobserved policy history. C4 replay reconstructs phase, waits, route and pickup evidence. Each phase transition entry stores tick, sequence, phase and cumulative credit. The alternatives counters summarize actual food candidate results and C4 exclusions. An unexplained stationary tick is not proof of waste.

## Operating limits

Properties use prefix `mcaicore.flight.`. Defaults for events, bytes, segmentBytes, seconds, quota, before and after are 8192, 8388608, 8388608, 30, 536870912, 10 and 5 respectively. Byte capacity is a conservative weight budget, not a heap profiler. Rotation uses uncompressed line bytes or elapsed time assessed at append. Important lifecycle events also seal. Quota applies to compressed data, excluding the manifest. The writer reserves queue capacity for high-priority events, keeps prior segments, records incident windows against continuous history and stops on quota or disk failure. It does not evict earlier segments. Incident coverage can be lost when storage is exhausted. An unavailable writer can only report a HUD warning when disk output itself fails.

The producer owns observation state. It transfers new fields and immutable scalar/list records, never Minecraft objects. Pending drains are coalesced on the existing Minecraft noncritical I/O pool. Shutdown requests a final drain and waits at most 1.2 seconds for v2 and 0.5 seconds for v1. Recording is downstream of existing control. No observer grants an action, changes the control epoch, or supplies a decision. A denied or missing hook cannot prevent a human stop.

## Reproduction

Use an isolated checkout with the dependencies and JDKs from AGENTS.md. Do not run these commands against a player profile. The default unfiltered Gradle client suite is the acceptance test. For a test JVM flag use a temporary Gradle init script adding `jvmArgs("-Dmcaicore.flight=true")` to runClientGameTest after evaluation. Loom recreates its test directory. Copy evidence before another run. Commands below use Windows PowerShell 7, JDK 25 on PATH, cached ASM 9.10.1 and paths without spaces for the lab scripts.

```powershell
# From the repository root. Expected red until the underlying defects are fixed.
.\fabric\gradlew.bat -p fabric --offline -I tools/stage-a/probes.gradle test --tests '*ZoneProbe' --tests '*ExposureProbe'
# Additional cases in a separate disposable build. Each output must be new.
.\tools\stage-a\run.ps1 -Label remaining -Evidence $ev
.\tools\stage-a\run.ps1 -Label life -Evidence $ev -Cases FlightLifecycle
.\tools\stage-a\oak-series.ps1 -Evidence $oak
python tools/stage-a/benchmark.py $oak
python tools/stage-a/natural.py $fullLog
python tools/stage-a/termination/check.py $builtModJar $gsonJar $newEmptyPath
python tools/stage-a/paper_lab.py $existingDisposableAuditPaper $newOutput
```

The termination test runs a separate synthetic JVM with only the built mod, Gson and fixture on its classpath. Specify a destination that does not exist. The child exits abruptly with code 29 after a sealed override and an unsealed row. The parent requires the prefix and an explicit unknown tail.

The timing agent adapts the supplied audit probe. It counts calls independently at bytecode invocation sites and times ordinary returns. Nested method times overlap. Its private C4 mine dispatcher count is compared separately to phase decisions. Oak runs alternate A B B A A B, four existing scenarios per JVM. Paired bootstrap intervals are descriptive. Trials in one JVM share warm-up and are not independent. The independent integrated ledger checks entity, item, token, epoch, count and cumulative credit. The external task totals are compared only as a multiset. The reader reports per-pair differences and a sensitivity analysis excluding the first mission of each JVM. Paper needs the audit's EULA-accepted 26.3 server, cached libraries and Player0 allowlist. It creates fresh loopback-only worlds with no original saves, uses separate server logs and preserves the red PaperOther assertion. The natural analyzer returns success only on the unmodified test's success marker. It also accepts the supplied game.log to reproduce the audit timeline.
