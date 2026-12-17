# Changes in the tested build

[Verification](README.md) · 35 commits from `c6d7242` through `42bb75b`, oldest first.

- [`3e13954`](https://github.com/koter56464/minecraft-ai-core/commit/3e13954af67ff00f13203fe9b1462eebf5a7e780) fix(home): descend natural canopy layers on revalidated one-step survey legs
- [`87979ea`](https://github.com/koter56464/minecraft-ai-core/commit/87979eab733ecb57e913feeba04a30d1683cbee3) fix(return): settle after cancellation and reconnect with closer dry waypoints
- [`37ba565`](https://github.com/koter56464/minecraft-ai-core/commit/37ba5655565a65432b0667aeda138587dadc99b1) perf(tick): avoid duplicate anchor probes and inventory maps for scalar counts
- [`505cb10`](https://github.com/koter56464/minecraft-ai-core/commit/505cb108978e5b4c7b841613a119fa02028d6a17) fix(expedition): resupply between shallow cuts and reserve delayed high-tier wear
- [`69978eb`](https://github.com/koter56464/minecraft-ai-core/commit/69978ebfb14bf231ceff7524e9c693b2d04c598f) feat(recipes): resolve diamond equipment and TNT from vanilla ingredients
- [`d81cd82`](https://github.com/koter56464/minecraft-ai-core/commit/d81cd827365a14e69b88f7f4cdf5bd20ca84479d) feat(goals): run optional supply and equipment actions inside the verified goal lease
- [`c73156e`](https://github.com/koter56464/minecraft-ai-core/commit/c73156ee64b55d7e220e0dbd531ec0c49f5c115d) feat(expedition): bind named single-chest grants and equip verified outputs across goal leases
- [`c175ce0`](https://github.com/koter56464/minecraft-ai-core/commit/c175ce098c4122815efb1f3289ad41a7d190cd70) feat(input): isolate bow use and cancel drawing without firing on takeover
- [`58445e1`](https://github.com/koter56464/minecraft-ai-core/commit/58445e12ea114d5e5e392017e54d4451631b1f74) test(expedition): verify empty start, selective supply, 23 ore and four worn outputs on server
- [`b61da3d`](https://github.com/koter56464/minecraft-ai-core/commit/b61da3d681e095e9c0da63a40491ba5b6e46af96) test(guard): verify live Nether return across lava, fire, cliffs and magma cubes
- [`f25a596`](https://github.com/koter56464/minecraft-ai-core/commit/f25a596cf84bb00b7c864dcb4a4173d7f5f34023) feat(supply): acquire gunpowder by ranged hunting and Baritone pickup under the goal lease
- [`9df6a0a`](https://github.com/koter56464/minecraft-ai-core/commit/9df6a0ab371240c306a1d49158c30bf99b62ede7) perf(gather): share the scan slice and skip unreachable cubes before world lookups
- [`0fc0c90`](https://github.com/koter56464/minecraft-ai-core/commit/0fc0c90c0b57f7dc75a2e69d48c3fe00ad25fed8) perf(food): derive availability from the same fresh nutrition reading
- [`fc7ced2`](https://github.com/koter56464/minecraft-ai-core/commit/fc7ced2ea128418a23a44a1e7fdfb8019f542f23) fix(hunt): widen unsafe gaps on dry Baritone legs and aim across elevation changes
- [`14b67cc`](https://github.com/koter56464/minecraft-ai-core/commit/14b67ccc1e74fe7b86c63bd5b2994bd26e9c1874) fix(craft): revalidate a remembered public table after gathering beyond the local scan
- [`d1b1e7c`](https://github.com/koter56464/minecraft-ai-core/commit/d1b1e7c87eb583e5bbb0f757296a6f4765e0f889) fix(home): recheck both canopy supports while traversing the air above a lower leaf
- [`1157fb8`](https://github.com/koter56464/minecraft-ai-core/commit/1157fb86291d0d6a49659d566f86bf101cb33ee1) test(combat): require vanilla creeper kills, mined sand, worn armor and three confirmed TNT
- [`737f189`](https://github.com/koter56464/minecraft-ai-core/commit/737f1892177f8dc2e46c8dea0b2686da77136513) test(runner): select three compiled milestones independently of fast
- [`53f9234`](https://github.com/koter56464/minecraft-ai-core/commit/53f9234642239a643035892043a1348f70e3f1fc) fix(home): descend loaded crown terraces and prune only supported natural leaf columns
- [`bf44689`](https://github.com/koter56464/minecraft-ai-core/commit/bf446892942061d5e406e249acc85fb92beeede6) fix(food): provision remote starter quarries and keep unreachable prey backoff across leases
- [`0cb7652`](https://github.com/koter56464/minecraft-ai-core/commit/0cb765239d256a78e7cb4aca32a804dd42707a7d) fix(budget): verify a shorter dry surface return before charging old exploration mileage
- [`dc35fed`](https://github.com/koter56464/minecraft-ai-core/commit/dc35fede5e6a6e8e21987b2855c36057192a47c9) fix(return): allow verified stairs out of short pits after a failed direct route
- [`60074cf`](https://github.com/koter56464/minecraft-ai-core/commit/60074cfdb23efafbbebe5fea4585f8c4d3ebd9bb) fix(gather): rejoin higher verified stairs after a long safety retreat
- [`6cb780f`](https://github.com/koter56464/minecraft-ai-core/commit/6cb780fcb17cff424b2100d0596a01cf41b075bc) fix(mining): price missing ore and exposed shafts before long descents
- [`b77afd3`](https://github.com/koter56464/minecraft-ai-core/commit/b77afd31153287e1d6f6fc98b9425b2a96b03a89) fix(pickup): try a reversible stair when a short drop has no pillar exit
- [`a1921aa`](https://github.com/koter56464/minecraft-ai-core/commit/a1921aa2210c963648de2c7626048935ccc95c51) fix(pickup): follow airborne drops through transient overlap on a verified ledge
- [`701dce7`](https://github.com/koter56464/minecraft-ai-core/commit/701dce7bb3a17d241d3bcec04b66216ced9c07a9) fix(return): retain dry supply detours for the HOME fallback
- [`051a41d`](https://github.com/koter56464/minecraft-ai-core/commit/051a41dd17a1e3aabedd75b4443638ea9c8880ec) fix(pickup): retire a loop-blocked drop within the replacement budget
- [`a4740c8`](https://github.com/koter56464/minecraft-ai-core/commit/a4740c8258126381536219823f743ef725a9ebf2) fix(food): make one verified early HOME return when surface resupply fails
- [`d0e3668`](https://github.com/koter56464/minecraft-ai-core/commit/d0e3668652d95ced10063e98b1afb35d7929690c) fix(hunt): prioritize closing threats and keep safe lateral retreat lanes
- [`9268557`](https://github.com/koter56464/minecraft-ai-core/commit/9268557eef2a8d8efa96e8b82381b96575a33dee) fix(worksite): leave shallow pockets after exhausting safe station sites
- [`bd516b0`](https://github.com/koter56464/minecraft-ai-core/commit/bd516b055c8f2a00929fdb6d5fbf6ecdd7fe4855) fix(food): turn back while current travel is affordable but another search is not
- [`c738350`](https://github.com/koter56464/minecraft-ai-core/commit/c738350385f0a878067c92db75cfcf2206723a91) perf(navigation): prefilter out-of-reach interaction rays before probing terrain
- [`4dd0432`](https://github.com/koter56464/minecraft-ai-core/commit/4dd0432c634c34f7d8c462d6991ffd80ab43ef71) fix(craft): revalidate the last table stance when centre rays miss a visible face
- [`42bb75b`](https://github.com/koter56464/minecraft-ai-core/commit/42bb75baa0a3108149768e38aa16e57d81c4a3c7) fix(hunt): stop pickup on newly visible creepers and use longer dry retreats
