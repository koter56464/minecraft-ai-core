# Third-party software

KOTER56464 licenses the original code under the [MIT License](LICENSE). The Gradle 9.8.1 wrapper JAR and launcher scripts retain their upstream terms. The wrapper JAR matches the official checksum. [Gradle license](licenses/Gradle-LICENSE.txt) · [Gradle notices](licenses/Gradle-NOTICE.txt) · [Wrapper checksum](https://services.gradle.org/distributions/gradle-9.8.1-wrapper.jar.sha256)

| Component | Role | Upstream terms |
| --- | --- | --- |
| Minecraft Java Edition, Mojang and Microsoft | Game supplied by the player | [Minecraft EULA](https://www.minecraft.net/eula) |
| Fabric Loader and Fabric API, FabricMC contributors | Runtime dependencies | [Loader, Apache-2.0](https://github.com/FabricMC/fabric-loader/blob/master/LICENSE), [API, Apache-2.0](https://github.com/FabricMC/fabric-api/blob/26.3/LICENSE) |
| Fabric Loom, FabricMC contributors | Build plugin | [MIT](https://github.com/FabricMC/fabric-loom/blob/dev/1.19/LICENSE) |
| Baritone, cabaletta and contributors | Separately installed Fabric navigation mod | [LGPL-3.0](https://github.com/cabaletta/baritone/blob/v1.20.0/LICENSE) |
| AltoClef, Copyright (c) 2020 Adris Jautakas | Adapted food acquisition and moving-target navigation in `FoodSurvivalExecutor` | [MIT notice](licenses/AltoClef-LICENSE.txt) |
| MCP Fabric, denfry and contributors | Local planner and command bridge | [MIT](https://github.com/denfry/mcpfabric/blob/main/LICENSE) |
| JUnit Jupiter | Automated tests | [EPL-2.0](https://github.com/junit-team/junit-framework/blob/main/LICENSE.md) |

Install the game and runtime mods separately from their publishers. Their respective terms apply to those components.

The AltoClef reference revision is [af22e3b](https://github.com/gaucho-matrero/altoclef/tree/af22e3bc2f03dde45da703f5f7535baae18ea486).
The adaptation uses the food search and scoring approach from [CollectFoodTask](https://github.com/gaucho-matrero/altoclef/blob/af22e3bc2f03dde45da703f5f7535baae18ea486/src/main/java/adris/altoclef/tasks/resources/CollectFoodTask.java)
and the distance and heuristic logic from [GoalFollowEntity](https://github.com/gaucho-matrero/altoclef/blob/af22e3bc2f03dde45da703f5f7535baae18ea486/src/main/java/adris/altoclef/util/baritone/GoalFollowEntity.java).
AI Core publishes immutable client-tick snapshots for Baritone. AltoClef is not a runtime dependency.
The Fabric binary and sources JARs include the full copyright and permission notice in `META-INF/AltoClef-LICENSE.txt`.
