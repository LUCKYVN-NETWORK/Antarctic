<div align="center">
  <br />
  <img src="public/images/antarctic.png" alt="Antarctic Logo" width="150" />
  <h1>Antarctic</h1>
  <p><strong>A modern, low-latency Paper <code>1.12.2</code> overhaul engineered for Java 21+</strong></p>

  <p>
    <a href="https://www.minecraft.net/"><img src="https://img.shields.io/badge/Minecraft-1.12.2-38bdf8?style=for-the-badge&logo=minecraft&logoColor=white" alt="Minecraft 1.12.2" /></a>
    <a href="https://adoptium.net/"><img src="https://img.shields.io/badge/Java-21%2B-6366f1?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 21+" /></a>
    <a href="https://gradle.org/"><img src="https://img.shields.io/badge/Gradle-8.14.3-8b5cf6?style=for-the-badge&logo=gradle&logoColor=white" alt="Gradle 8.14.3" /></a>
    <a href="LICENSE.md"><img src="https://img.shields.io/badge/License-GPL--3.0_%7C_MIT-10b981?style=for-the-badge" alt="License" /></a>
  </p>

  <p>
    <a href="#architecture--highlights">Highlights</a> &nbsp;&bull;&nbsp;
    <a href="#benchmarks">Benchmarks</a> &nbsp;&bull;&nbsp;
    <a href="#quick-start--building-from-source">Quick Start</a> &nbsp;&bull;&nbsp;
    <a href="#sample-jvm-tuning">JVM Tuning</a> &nbsp;&bull;&nbsp;
    <a href="#configuration">Configuration</a> &nbsp;&bull;&nbsp;
    <a href="https://github.com/LUCKYVN-NETWORK/Antarctic/wiki">Wiki</a> &nbsp;&bull;&nbsp;
    <a href="#branches">Branches</a>
  </p>
</div>

---

**Antarctic** is a high-performance Paper `1.12.2` server fork rebuilt for **Java 21+**. It targets main-thread tick latency, heap allocation churn, and legacy concurrency bottlenecks using lock-free data structures, cache-friendly primitive pipelines, and simulation-tested vanilla parity — while preserving `1.12.2` client, Anvil storage, and Bukkit/Paper plugin compatibility.

> [!IMPORTANT]
> **Java 21+ Required:** Unlike vanilla and upstream Paper `1.12.2`, Antarctic is compiled with `--release 21` and **requires Java 21 or newer (Java 21+)** at runtime. Older JVMs (Java 8, 11, 17) are not supported.

---

## Architecture & Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>&#9889; Zero-Alloc Hot Paths &amp; Networking</h3>
      <p>Eliminates per-tick heap churn across core loops: lock-free dense <code>DataWatcher</code> arrays, supplier-dispatched <code>EnumProtocol</code>, pooled Netty framing &amp; zlib codecs, cached <code>FastVoxelCache</code> collision shapes, zero-alloc bitmask crafting, and shared latency broadcasts.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#129521; Worldgen, Chunks &amp; Lighting</h3>
      <p>Accelerates chunk generation and loading with thread-local <code>IntCache</code> &amp; <code>PooledBlockPosition</code>, non-atomic <code>FastRandom</code>, pooled Anvil <code>Inflater</code> streams, palette-LUT light cell packing, and optional asynchronous bulk relight with border verification.</p>
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>&#128293; Physics, Redstone &amp; Entities</h3>
      <p>Combines an intrusive-heap <code>ChunkIndexedTreeSet</code>, wave-BFS fluid propagation, O(1) chunk-indexed <code>EntityTracker</code> queries, flat-array <code>PathfinderGoalSelector</code>, optional <strong>Alternate Current</strong> redstone, and optimized powered-rail propagation.</p>
    </td>
    <td width="50%" valign="top">
      <h3>&#128737; Vanilla Parity &amp; Java 21+ Runtime</h3>
      <p>Attempts to preserve vanilla movement, suffocation, redstone, and mob-spawning logic as faithfully as possible through automated logic simulations, with virtual-thread auth/chat executors (<code>ReentrantLock</code>), TOML tuning, and exploit hardening.</p>
    </td>
  </tr>
</table>

---

## Benchmarks

> [!NOTE]
> **Simulation Disclaimer:** These measurements reflect controlled synthetic simulations of `dev` against pinned upstream Paper `1.12.2` and **Leaf `1.21.11`** (both Stock and our Proprietary gamemode config) on identical hardware and JDK 21. They are **not** indicative of real-world production performance. Cross-version note: `1.21.11` generates `384`-block Overworld terrain with 3D noise biomes and Brain AI vs `1.12.2`'s `256`-block terrain and goal-selector AI.

<div align="center">
  <img src="public/images/benchmarks/legend-banner.svg" alt="Benchmark Series Legend" width="100%" />
</div>

<table>
  <tr>
    <td width="50%" align="center">
      <img src="public/images/benchmarks/chunk-loading.svg" alt="Chunk Loading &amp; Generation Benchmark" width="100%" />
    </td>
    <td width="50%" align="center">
      <img src="public/images/benchmarks/high-entities.svg" alt="High Entity Count Benchmark" width="100%" />
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="public/images/benchmarks/high-items.svg" alt="High Item Count Benchmark" width="100%" />
    </td>
    <td width="50%" align="center">
      <img src="public/images/benchmarks/high-physics.svg" alt="High Physics Updates Benchmark" width="100%" />
    </td>
  </tr>
</table>

<details>
<summary><strong>Detailed Aggregated Telemetry &amp; Scaling Methodology</strong></summary>
<br />

- **Host &amp; Runtime:** AMD Ryzen 7 7435HS (8C / 16T) &middot; OpenJDK `21.0.13` (Zulu) &middot; `-Xms4G -Xmx4G -XX:+UseG1GC`
- **Protocol:** 2&times; fresh-JVM headless runs per build (Paper `1.12.2`, Leaf `1.21.11` Stock, Leaf `1.21.11` Proprietary, Antarctic Default, Antarctic Opt-in TOML) executing an identical Bukkit scaling-drift plugin (`seed 1337`) across 5 incremental load checkpoints per scenario.
- **Measurement:** Pure active server tick CPU time via `getTickTimes()` / `MinecraftServer.h[]` (excludes idle tick sleep) and heap allocation via `ThreadMXBean.getThreadAllocatedBytes()`. Leaf `1.21.11` reports all-thread JVM allocation (`5.383 GB` Stock / `5.388 GB` Proprietary; `0.118`–`0.120 GB` main-thread) to capture off-thread worker churn.
- **Deltas &amp; Parity:** Table percentage deltas compare Antarctic against **Paper `1.12.2`**; chart header pills compare Antarctic Opt-in against **Leaf `1.21.11` Proprietary**. Mob survival at `3,000` mobs: `2,924` / `2,748` / `2,742` / `2,925` / `2,926` alive (`6.09`–`7.30` blocks average travel).
- **Opt-in TOML Profile:** `redstone.implementation = "alternate-current"`, `rails.optimize-powered-rails = true`, `lighting.async-bulk-relight = true`.

| Scenario (Peak Scale) | Metric | Paper `1.12.2` | Leaf `1.21.11` (Stock) | Leaf `1.21.11` (Prop.) | Antarctic (Default) | Antarctic (Opt-in) |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: |
| **Chunk Gen &amp; Load** *(25 &rarr; 625 chunks, r=12)* | Total Gen Time (`s`) | `4.72` | `12.17` | `11.90` | `3.21` (`-32.0%`) | `3.38` (`-28.4%`) |
| | Anvil Reload (`ms` / `625c`) | `898.1` | `N/A*` | `N/A*` | `324.1` (`-63.9%`) | `333.5` (`-62.9%`) |
| | Heap Alloc (`GB`) | `1.493` | `5.383` *(all)* | `5.388` *(all)* | `0.396` (`-73.5%`) | `0.392` (`-73.7%`) |
| **High Entities** *(600 &rarr; 3,000 active mobs)* | Mean MSPT (`ms`) | `58.44` | `33.94` | `42.75` | `36.82` (`-37.0%`) | `37.08` (`-36.5%`) |
| | P95 MSPT (`ms`) | `73.00` | `42.73` | `55.79` | `47.01` (`-35.6%`) | `46.49` (`-36.3%`) |
| | Heap Alloc (`MB/tick`) | `14.62` | `4.74` *(all)* | `4.91` *(all)* | `0.73` (`-95.0%`) | `0.71` (`-95.1%`) |
| **High Items** *(600 &rarr; 3,000 active items)* | Mean MSPT (`ms`) | `18.41` | `6.87` | `7.82` | `5.75` (`-68.8%`) | `5.84` (`-68.3%`) |
| | P95 MSPT (`ms`) | `25.06` | `8.26` | `10.49` | `8.48` (`-66.2%`) | `8.73` (`-65.2%`) |
| | Heap Alloc (`MB/tick`) | `3.96` | `2.15` *(all)* | `2.13` *(all)* | `0.27` (`-93.2%`) | `0.24` (`-93.9%`) |
| **High Physics** *(1&times; &rarr; 16&times; lag machines)* | Mean MSPT (`ms`) | `84.23` | `32.02` | `35.43` | `47.48` (`-43.6%`) | `23.60` (`-72.0%`) |
| | P95 MSPT (`ms`) | `184.76` | `55.18` | `64.91` | `126.19` (`-31.7%`) | `36.00` (`-80.5%`) |
| | Heap Alloc (`MB/tick`) | `42.51` | `27.82` *(all)* | `28.20` *(all)* | `12.12` (`-71.5%`) | `2.79` (`-93.4%`) |

> \* **Leaf `1.21.11` Reload:** Deferred chunk unloading kept the 625 generated chunks resident in memory during synchronous `unloadChunk`, so cold disk reload is omitted (`N/A*`).

</details>

---

## Quick Start &amp; Building from Source

- **Runtime Requirement:** **Java 21+** (`java -jar Antarctic-b<year>.<month>.jar`). Older Java versions (8 / 11 / 17) will fail to start.
- **Build Prerequisites:** **JDK 21+** (`JAVA_HOME`), **JDK 8** (`JAVA8_HOME`, first-time `setupSources` decompile/remap only), **Git**, **Python 3**, and **Bash** (Git Bash on Windows).

```bash
# 1. Clone the repository (dev branch)
git clone https://github.com/LUCKYVN-NETWORK/Antarctic.git
cd Antarctic

# 2. Decompile upstream Paper 1.12.2 and apply Antarctic patches
./gradlew setupSources

# 3. Build the standalone runnable server JAR
./gradlew buildServerJar
```

The runnable server archive is emitted to `Antarctic-Server/build/libs/Antarctic-b<year>.<month>.jar` (stamped with the build version, e.g. `Antarctic-b2026.12.jar`).

<details>
<summary><strong>Contributor Patch Workflow</strong></summary>
<br />

```bash
# Re-apply patches cleanly from antarctic-upstream
./gradlew applyPatches

# Export committed inner-repo changes back into Antarctic-API/ and Antarctic-Server/ patch folders
./gradlew rebuildPatches

# Verify patch round-trip and full test suites
bash scripts/test-patches.sh
./gradlew :Antarctic-API:test :Antarctic-Server:test
```

</details>

---

## Sample JVM Tuning

Recommended production runtime: **Amazon Corretto 21** (Java 21+) with **Generational ZGC** for sub-millisecond GC pauses under high player and plugin load.

```bash
java -Xms24G -Xmx24G \
  -XX:+UseZGC -XX:+ZGenerational \
  -XX:+AlwaysPreTouch \
  -XX:+DisableExplicitGC \
  -XX:+PerfDisableSharedMem \
  -jar Antarctic.jar nogui
```

| Flag | Purpose |
| :--- | :--- |
| `-Xms24G -Xmx24G` | Lock min/max heap to eliminate runtime heap resizing jitter (scale to host RAM while leaving OS and Netty/zlib off-heap headroom). |
| `-XX:+UseZGC -XX:+ZGenerational` | Enable Java 21 Generational ZGC for low-latency concurrent collection across young and old generations. |
| `-XX:+AlwaysPreTouch` | Pre-fault and zero-page heap memory at startup instead of taking page-fault stalls during gameplay. |
| `-XX:+DisableExplicitGC` | Prevent plugins or libraries calling `System.gc()` from triggering stop-the-world GC pauses. |
| `-XX:+PerfDisableSharedMem` | Disable `/tmp/hsperfdata` shared-memory stat updates to avoid disk/filesystem I/O stalls during GC/safepoints. |

> [!TIP]
> **Production Reference (Skyblock):** Benched on a **120-plugin** Skyblock server with **220 concurrent players**, achieving **`~19.81` TPS average** and **`19.53` TPS 95th percentile**.

> [!NOTE]
> **`jdk.incubator.vector` is not used:** Antarctic does not currently call the Java Vector API (`jdk.incubator.vector`), so `--add-modules=jdk.incubator.vector` is intentionally omitted.

---

## Configuration

Antarctic ships with strict `1.12.2` vanilla defaults in **`antarctic.toml`** (**45 modules / 145 keys**), supports `--antarctic` / `--antarctic-settings` CLI path overrides, hot-reloads via `/antarctic reload` (with transactional validation rollback), and automatically migrates legacy `antarctic.yml` files on first boot.

Full documentation is maintained in the **[Antarctic Configuration Wiki](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki)**:

| Category | Wiki Page | Key Highlights |
| :--- | :--- | :--- |
| `[optimizations.*]` *(23)* | [**Optimizations**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Optimizations) | `physics`, `redstone` (`"vanilla"` \| `"eigencraft"` \| `"alternate-current"`), `rails`, `lighting` (`defer-light-updates`, `async-bulk-relight`), `chunk-memory`, `mob-spawning`, `dab`, `farm-ai-culling`, `entity-physics-guard`, `redstone-guard` |
| `[gameplay.*]` *(9)* | [**Gameplay**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Gameplay) | `spawner-settings`, `collisions`, `knockback`, `death-item-drop-knockback`, `merge-checks`, `player`, `tripwire`, `world`, `chunk-overload-dupe` |
| `[fixes.*]` *(5)* | [**Fixes &amp; Security**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Fixes-and-Security) | `log4j-exploit`, `books`, `map-decorations`, `piston-duplication`, `vanilla-bug-fix` (MC-301114 `CombatTracker`) |
| `[concurrency.*]` &amp; `[network.*]` *(3)* | [**Concurrency &amp; Network**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Concurrency-and-Network) | `virtual-threads` (`authenticator`, `chat-executor`, `bukkit-async-scheduler`, `profile-lookup`), `async-playerdata-saving`, `deflate` |
| `[misc.*]` *(5)* | [**Misc**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Misc) | `rebrand`, `privacy`, `disable-world-data-saving`, `tps`, `vanilla-username-check` |
| Full Template | [**Full Default `antarctic.toml`**](https://github.com/LUCKYVN-NETWORK/Antarctic/wiki/Full-Default-Config) | Complete copy-pasteable default `antarctic.toml` |

---

## Branches &amp; Project State

Both branches are currently synced at **[`b2026.12`](https://github.com/LUCKYVN-NETWORK/Antarctic/releases/tag/b2026.12)** (Java `21+`, Netty `4.1.141.Final`, Log4j `2.17.2` + native Log4j protection, 45-module `antarctic.toml`, and verified `1.12.2` plugin parity across Citizens, Shopkeepers, ProtocolLib, PacketEvents, and ViaVersion):

| Branch | State | Role |
| :--- | :--- | :--- |
| **[`dev`](https://github.com/LUCKYVN-NETWORK/Antarctic/tree/dev)** *(default)* | Synced at `b2026.12` | Active development, audited backports, and performance engineering. Target all PRs here. |
| **[`main`](https://github.com/LUCKYVN-NETWORK/Antarctic/tree/main)** | Synced at `b2026.12` | Production-verified snapshots and release builds. |

---

## License &amp; Credits

- Licensed under **[GPL-3.0](LICENSE.md)** (inheriting Paper, Spigot, and CraftBukkit) with designated components under **[MIT](LICENSE.md#the-mit-license-mit)**.
- Built on the shoulders of [PaperMC](https://papermc.io/), [SpigotMC](https://www.spigotmc.org/), [Alternate Current](https://github.com/SpaceWalkerRS/alternate-current), [Dionysus](https://github.com/nopjmp/Dionysus), [Pufferfish](https://github.com/pufferfish-gg/Pufferfish), [Leaf](https://github.com/Winds-Studio/Leaf), and [FlamePaper](https://github.com/2LStudios-MC/FlamePaper).
