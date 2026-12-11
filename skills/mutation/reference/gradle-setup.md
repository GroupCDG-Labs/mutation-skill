# Setup flow — Gradle

Goal: take a Java + Gradle + JUnit 5 project from "no PiTest" to "first mutation run completes successfully" inside one conversation.

There is no `GradleEditor.java` script, and there isn't going to be one. Gradle build files are Groovy or Kotlin scripts — the plugin block, the `pitest {}` extension, and where dependencies live all vary project to project in ways a deterministic tool can't safely generalize across. This flow works because you (the AI) read the actual `build.gradle`/`build.gradle.kts` and draft the edit yourself, the same way you'd do any other hand-edit — not because there's a hidden script doing the parsing.

## Preflight

You should already have run `java Doctor.java "$PWD"` (add `--module <subproject>` once you know which subproject is the target). Confirm:

- `build_system == "gradle"`
- `supported: true`
- `pitest.status == "missing"` — if it's `configured` or `warn`, PiTest is already there: use `adopt.md` instead of this flow. Doctor only reads the target build file and the version catalog, so a plugin applied from a convention plugin or a root `subprojects {}` block can still show as `missing` — read the root build file and `buildSrc`/`build-logic` before proposing to add it.
- The *Licence* section of `setup.md` applies here too.
- Note the `modules` check — if it's present, this project has subprojects declared in `settings.gradle(.kts)`. Ask which module the user wants mutation testing on before proceeding, and treat that module's `build.gradle` as the target file for everything below (root `build.gradle` only if they want it applied project-wide, e.g. via `subprojects {}` — read the root file first to see whether that pattern is already in use before proposing it).

## Versions — keep these in lockstep with the Maven flow

`PomEditor.java`'s `VERSIONS` map is the source of truth. As of this writing:

| Component | Coordinate | Version |
|---|---|---|
| PiTest core | (configured via `pitestVersion`) | `1.25.3` |
| PiTest JUnit 5 plugin | `org.pitest:pitest-junit5-plugin` | `1.2.3` |
| ArcMutate agent plugin | `com.arcmutate:pitest-agent-plugin` | `0.0.7` |
| info.solidsoft.pitest Gradle plugin | `id("info.solidsoft.pitest")` | `1.19.0` |

Before using these, grep `PomEditor.java` for `VERSIONS` to confirm they haven't drifted since this doc was written — the Maven versions are the ones that matter; the Gradle plugin wrapper version is the only one specific to this flow, and is fine to bump independently if a dry run shows it's out of date.

The minimum acceptable PiTest core version is `Doctor.java`'s `MIN_PITEST` constant (currently `1.25.1`) — same minimum Doctor enforces for Maven.

## The flow

1. Read the target `build.gradle`/`build.gradle.kts` (and `settings.gradle(.kts)` if relevant) so you can give the user context. In one sentence, tell them what's about to change: *"I'll add the PiTest Gradle plugin to your build.gradle. It uses JUnit 5, and wires up a Gradle property so we can pass extra features on the command line the same way we do for Maven."*

2. Draft the edit. Match the project's existing style (4-space vs tab indent, trailing semicolons if Kotlin DSL, single vs double quotes in Groovy). Two illustrative shapes — adapt, don't paste blindly:

   **Groovy (`build.gradle`):**
   ```groovy
   plugins {
       id 'info.solidsoft.pitest' version '1.19.0'
   }

   pitest {
       pitestVersion = '1.25.3'
       junit5PluginVersion = '1.2.3'
       features = (project.findProperty('extraFeatures') ?: '')
           .split(',').collect { it.trim() }.findAll { it }
   }

   dependencies {
       pitest 'com.arcmutate:pitest-agent-plugin:0.0.7'
   }
   ```

   **Kotlin DSL (`build.gradle.kts`):**
   ```kotlin
   plugins {
       id("info.solidsoft.pitest") version "1.19.0"
   }

   pitest {
       pitestVersion.set("1.25.3")
       junit5PluginVersion.set("1.2.3")
       features.set(
           (project.findProperty("extraFeatures") as String? ?: "")
               .split(",").map { it.trim() }.filter { it.isNotEmpty() }
       )
   }

   dependencies {
       pitest("com.arcmutate:pitest-agent-plugin:0.0.7")
   }
   ```

   The `features` wiring is the Gradle equivalent of Maven's `-DextraFeatures="+recent,+agent"`: it reads a `-P` project property at invocation time so `recent.md`/`gradual.md` can pass features on the command line without editing the build file per run. If the project already has a `pitest {}` block or a `plugins {}` block, merge into the existing block rather than adding a second one.

   Note: the exact property-assignment syntax (`=` vs `.set(...)`) depends on whether the installed plugin version exposes `Property<T>` fields or plain fields, and that's not something you can know for certain without trying it — see step 5.

3. Show the user the exact before/after (quote the relevant existing lines, then the proposed new lines) with a brief sentence on what's new and why. There's no unified-diff script for Gradle files — do this narratively, the same rigor as a diff, just in prose plus code blocks.

4. Ask explicitly: *"Want me to apply this?"* Wait for an unambiguous yes — never interpret silence or "looks fine" as approval.

5. On confirmation, apply the edit with the Edit tool.

6. Run the sanity check. Gradle's `pitest` task has no direct equivalent to Maven's `-Dpit.dryRun=true`, so first confirm the build compiles and the plugin is wired up:
   - `./gradlew testClasses` (or `gradle testClasses` if no wrapper) — confirms compilation.
   - Then a real (small) run: `./gradlew pitest -PextraFeatures="+recent,+agent"` — this both proves the wiring and does useful work, since `+recent`/`+agent` scope it to uncommitted changes rather than the whole codebase. Treat this as the sanity check; there's no cheaper dry-run path here.

7. If the sanity check fails, translate the Gradle/PiTest error into plain English and suggest a fix. Common cases beyond the Maven equivalents in `setup.md`:
   - `features`/`pitestVersion` assignment syntax mismatch (`Property` vs plain field) for the installed plugin version — read the actual error, adjust `=` to `.set(...)` or vice versa, re-run.
   - Missing `junit5PluginVersion` support in very old plugin versions — bump the `info.solidsoft.pitest` plugin version.
   - Test task not configured with `useJUnitPlatform()` — add it inside `tasks.test { }` / `tasks.named<Test>("test") { }`.

8. On success, re-run `java Doctor.java "$PWD" --style guided` — adding `--module <subproject>` if you scoped the edit to a subproject's own build file — before saying anything to the user. Doctor will now see PiTest configured and write `.arcmutate_configured` in `$PWD` (with a `module=<subproject>` line when scoped), which is what lets future skill invocations against this project (or module) skip straight past the setup check. Then tell the user setup is complete and offer the natural next step: *"PiTest is wired up. Want to run a first mutation pass on your latest changes?"*

## Hard rules

- Never edit `build.gradle`/`build.gradle.kts` without explicit user yes — show the before/after first.
- Never silently change mutator selection or any behaviour beyond what's discussed.
- If the sanity check fails on the first try, don't assume PiTest is unusable on Gradle — most failures here are plugin-version/API-shape mismatches, not structural problems. Iterate once or twice against the real error before telling the user this needs manual attention.
