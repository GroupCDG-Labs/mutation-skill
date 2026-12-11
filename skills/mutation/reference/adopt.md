# Adopt flow — PiTest is already configured

Use this when Doctor shows `pitest` as `configured` (or `warn` for a version it could not determine) but something the run modes need is missing:

- `agent: missing` — the build has no `com.arcmutate:pitest-agent-plugin`, which provides `+recent`, `+gradual` and `+agent`.
- `extra_features: missing` (Gradle only) — the build does not read the `extraFeatures` project property, so `-PextraFeatures=...` would be silently ignored and `./gradlew pitest` would run whatever the build already defines — possibly the whole codebase. **Never run the mutation commands on a Gradle build in this state.**

If both checks are `ok`, there is nothing to adopt: Doctor has already written the marker. Go straight to the run flows.

Someone configured PiTest here on purpose and knows what they are doing. Use the expert style from SKILL.md throughout this flow: no tutorial, no explanation of what a mutant is.

## The one rule

Their configuration is theirs. Read it, respect it, and add only what is missing. Do not change, reorder or "tidy" mutators, target classes or tests, exclusions, thresholds, features, history or report settings, other Arcmutate plugins, or any version. If Doctor says the PiTest version is below the minimum, that is a separate conversation (see `refusals.md`), not something to fold into this change.

## The flow

1. Read the existing configuration and say back what you found, in two or three lines: PiTest version and where it is declared (this build file, a parent pom's `<pluginManagement>`, a convention plugin), mutators and features in use, target classes, thresholds, other Arcmutate plugins. This tells the user what the runs will respect, and shows you are not about to overwrite it.

2. Say what is missing and why it is needed, in one sentence. For example: *"The recent and gradual modes come from Arcmutate's agent plugin, which isn't in the build yet. Adding it is one dependency on the pitest-maven plugin; nothing else changes."*

3. Draft the change.

   **Maven, pitest-maven declared in this pom's main `<build>`** (plugins or pluginManagement): run `java PomEditor.java --add-agent --plan "$PWD"`. It prints a diff that adds a single `<dependency>` to the existing declaration (plus a `<dependencies>` wrapper if there was none) and, on stderr, `pom-sha256: <hash>`. If the pom declares pitest-maven in both places, the script uses the declaration that already has `<dependencies>`.

   **Maven, declared somewhere else** (a parent pom, a module of a reactor): `PomEditor.java` only edits the pom in the directory you give it. Either run it against the directory of the pom that carries the declaration, or make the edit by hand: the same `<dependency>` block, in the `<dependencies>` of the existing pitest-maven declaration. Take the version from `PomEditor.java`'s `VERSIONS` map (`arcmutate`).

   **Gradle**: edit by hand. Two additions, each only if Doctor reported it missing:
   - The dependency, in the build's existing `dependencies` block, in the style the file already uses — the coordinate and version are in the examples in `gradle-setup.md`.
   - The `extraFeatures` wiring. If the build has no `features` setting, use the shape in `gradle-setup.md`. If it already sets `features`, keep every existing entry and append the property's values to them — for example, in Groovy:
     ```groovy
     features = ['+auto_threads'] + (project.findProperty('extraFeatures') ?: '')
         .split(',').collect { it.trim() }.findAll { it }
     ```
     The existing entries stay exactly as they were, first in the list.

4. Show the diff (or, for a hand-edit, the exact before/after) and ask explicitly: *"Want me to apply this?"* Wait for an unambiguous yes.

5. Apply: `java PomEditor.java --add-agent --apply --expect-sha256 <hash> "$PWD"`, or the Edit tool for a hand-edit. If the script says the pom changed since the plan, plan again and show the new diff.

6. Sanity-check without paying for a real run: Maven — `mvn -B test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true` (add `-pl <module> -am` from the reactor root for a module). Gradle — `./gradlew testClasses`, then the small `+recent` run described in `gradle-setup.md`.

   If the run complains about a feature — unknown, duplicated, or conflicting with one they already set — show the error and stop. Do not edit their feature list to make it pass without asking.

7. Re-run Doctor (`java Doctor.java "$PWD"`, with `--module <path>` if scoped). Do **not** pass `--style`: with no marker yet, Doctor records `style=expert`, which is right for a project that had PiTest before this skill arrived. Then offer the first run.

## Hard rules

- Never change anything in an existing PiTest configuration beyond the additions above.
- Never run `--apply`, or make a hand-edit, without an explicit yes to the change as shown.
- Never run the mutation commands on a Gradle build whose `extra_features` check is `missing`.
- If the configuration lives in a file shared by many modules (a parent pom, a root build file, a convention plugin), say so before proposing the change — the user may want it scoped differently.
