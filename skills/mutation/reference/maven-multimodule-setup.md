# Setup flow — Maven (multi-module)

Goal: take one module of a multi-module Maven reactor from "no PiTest" to "first mutation run completes successfully" inside one conversation.

`PomEditor.java` assumes a single, self-contained `pom.xml`. It has no idea about parent/child inheritance, `<pluginManagement>`, reactor build order, or where a shared plugin config should live — all of which vary by project. Scripting that reliably is the same problem as scripting a Gradle multi-project build, so this flow works the same way `reference/gradle-setup.md` does: you (the AI) read the actual pom.xml files and draft the edit yourself, not a script.

## Preflight

You should already have run `java Doctor.java "$PWD"` (the SKILL.md requires it on every invocation). Confirm:

- `build_system == "maven"`
- The `modules` check is present (`<modules>` found in the root pom) — that's what routes you here instead of `setup.md`.
- The *Licence* section of `setup.md` applies here too.

Ask the user which module they want mutation testing on (list the `<module>` entries from the root pom). Then re-run Doctor from the reactor root, scoped to that module: `java Doctor.java "$PWD" --module <module>`. Doctor examines the module's own pom.xml and follows its `<parent>` chain on disk, so it sees PiTest whether it is declared in the module or managed in a parent. Confirm `supported: true` and `pitest.status == "missing"` before continuing. If it's `configured` or `warn`, PiTest is already declared somewhere in that chain — use `adopt.md` instead of this flow.

## Versions — keep these in lockstep with the Maven and Gradle flows

`PomEditor.java`'s `VERSIONS` map is the source of truth. As of this writing:

| Component | Coordinate | Version |
|---|---|---|
| PiTest Maven plugin | `org.pitest:pitest-maven` | `1.25.3` |
| PiTest JUnit 5 plugin | `org.pitest:pitest-junit5-plugin` | `1.2.3` |
| ArcMutate agent plugin | `com.arcmutate:pitest-agent-plugin` | `0.0.7` |

Grep `PomEditor.java` for `VERSIONS` to confirm they haven't drifted since this doc was written.

## The flow

1. Read the target module's own `pom.xml`. Then walk up its `<parent>` chain (follow `<relativePath>` if set, otherwise the default `../pom.xml`) and read each parent pom too. You're looking for two things:
   - Does a parent already declare `<pluginManagement>` entries for other plugins, with the child poms referencing them **without** a `<version>`? That's a signal this reactor centralizes plugin versions in the parent.
   - Does a parent already manage `pitest-maven` in particular (maybe a stale/older config)? If so, this isn't a fresh setup — use `adopt.md`, bearing in mind that the parent already governs this.

2. Decide where the edit goes, based on what you found — don't default to one without checking:
   - **Centralized convention already in use**: add the full `pitest-maven` block (version + `pitest-junit5-plugin` + `pitest-agent-plugin` dependencies, same shape as `PomEditor.java` produces — see its `buildPitestPluginLines`) to the parent's `<pluginManagement><plugins>`, and add a version-less `<plugin>` reference (just groupId/artifactId) to the module's own `<build><plugins>`.
   - **No strong existing convention** (most projects): add the full block directly to the module's own `pom.xml`, in exactly the shape `setup.md`'s single-module flow uses. The module doesn't need to know it's part of a reactor for this to work — it's still just one pom.xml gaining a `<build><plugins><plugin>` entry.

3. Show the user the exact before/after for whichever file(s) you're touching (module pom, and parent pom if you're centralizing), quoting the relevant existing lines then the proposed new lines, with a one-sentence explanation of why you picked that placement. There's no unified-diff script here — do this narratively, same rigor as a diff.

4. Ask explicitly: *"Want me to apply this?"* Wait for an unambiguous yes — never interpret silence or "looks fine" as approval.

5. On confirmation, apply the edit(s) with the Edit tool.

6. Run the sanity check **from the reactor root**, not the module directory — Maven needs the root to resolve the reactor and build any sibling modules the target module depends on:
   ```
   mvn -B -pl <module> -am test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true
   ```
   Use whatever identifier the root pom's `<modules>` entry uses for `<module>` (relative path, e.g. `services/billing`). `-am` ("also make") builds required upstream modules first; it's a harmless no-op if the target module has no reactor dependencies.

7. If the sanity check fails, translate the error the same way `setup.md` does, plus these multi-module-specific cases:
   - **Parent pluginManagement version conflict** — if a parent already pins `pitest-maven` below the minimum version, that's a separate upgrade conversation; don't silently override an inherited version.
   - **`-pl` doesn't resolve** — Maven matches `-pl` against the module's path or `groupId:artifactId`; use the exact string from the root pom's `<modules>` list.
   - **Missing upstream artifact** — if `-am` doesn't fully resolve a sibling dependency (e.g. it's normally pulled from a repo, not built locally), the user may need `mvn install` on the sibling first; surface this plainly rather than retrying blindly.

8. On success, re-run `java Doctor.java "$PWD" --module <module> --style guided` (the preflight check, plus the guided output style for a project new to mutation testing) before saying anything to the user. Doctor will now see PiTest configured — in the module's own pom.xml, or through the parent's `<pluginManagement>` if you centralized — and add a `module=<module>` line to `.arcmutate_configured` at the reactor root. That is what lets future skill invocations see which modules are set up and skip straight past the setup check. If Doctor reports `warn` instead (it could not determine the version), no marker is written; that's fine, it just means Doctor runs again next session. Then tell the user setup is complete and offer the natural next step: *"PiTest is wired up for `<module>`. Want to run a first mutation pass on your latest changes?"* Note in `recent.md`/`gradual.md` runs, this module still needs the `-pl <module> -am` scoping run from the reactor root.

## Hard rules

- Never edit a pom.xml (module or parent) without explicit user yes — show the before/after first.
- Never centralize into a shared parent unless that's already the codebase's own pattern for other plugins; when in doubt, localize in the module.
- This flow configures and mutation-tests **one module at a time**. Reactor-wide mutation runs spanning multiple modules in a single pass are out of scope — if the user wants that later, treat it as a new, separate request rather than something to fold in here.
