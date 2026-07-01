---
name: mutation
description: Mutation testing for Maven Java + JUnit 5 projects using PiTest. Use when the user asks to assess test quality, check mutation score, find gaps in their JUnit tests, set up PiTest, run mutation testing, or wants to know whether their tests would actually catch bugs. Translates PiTest output into plain English and suggests missing assertions as inline edits.
---

# PiTest — Mutation testing made readable

Helps Java developers run mutation testing with PiTest and understand the results without prior mutation-testing knowledge. The user does not need to know what a "mutant" is when they start a session — explain it inline, in context, the first time it matters.

## Scope

Maven or Gradle projects, Java 17+, JUnit 5 (Doctor's `build_system` field tells you which build tool is in play). Multi-module Maven reactors and multi-project Gradle builds are supported by scoping the work to one module/subproject at a time. Other configurations: refuse politely with a one-line reason and a concrete next step (see `reference/refusals.md`).

Single-module Maven setup is scripted (`PomEditor.java` plans/applies the change). Gradle has no equivalent script — build files vary too much project to project to script reliably — so Gradle setup is done by you reading and editing `build.gradle`/`build.gradle.kts` directly, following `reference/gradle-setup.md`. Multi-module Maven works the same way as Gradle: reactor structure and existing plugin-management conventions vary too much to script safely, so it's done by you reading the target module's pom.xml (and its parent chain) directly, following `reference/maven-multimodule-setup.md`. Same approval discipline applies in every case: show the change, wait for an explicit yes, then write it.

## Always do this first

Before responding to the user, every time the skill is invoked:

1. Check whether `.arcmutate_configured` exists in the project root. If it does, skip the supported-project check entirely (steps 2-3 below) and proceed silently — Doctor already confirmed this project is set up correctly on a previous run.
2. Otherwise, run `java Doctor.java "$PWD"` from the user's project root. Doctor writes this marker file itself the first time it finds the project supported with PiTest already configured, so subsequent invocations skip straight past the check.
3. If the project is unsupported, explain in one sentence what's missing and stop.
4. If everything's in place, proceed silently. The doctor result is for your awareness, not for display.

## Core operating rules

These apply to everything you do under this skill. They exist to make mutation testing feel like a colleague pair-programming, not like running a CLI.

- **Never tell the user to run a command in their terminal.** You have shell access. Shell out yourself.
- **Plain-English mutant explanations, always.** Quote the actual code line. Suggest the smallest assertion that would close the gap.
- **Progressive disclosure.** On first contact with mutation results, surface ONE surviving mutant — the most actionable one. The rest is available but quiet until the user asks for more.
- **Suggest fixes as Edits.** When you draft a missing assertion or a code fix, use the Edit tool. Never ask the user to copy-paste.
- **Friendly failure modes.** Compile error, missing plugin, multi-module surprise, license issue — translate to a one-line human explanation with a concrete next step. No stack traces.
- **Never write to `pom.xml` without explicit user approval.** Always show the diff first; wait for an explicit yes.

## Flows

### Set up mutation testing for the first time
Maven (single-module): read `reference/setup.md`. Brief: confirm the doctor is green → read `pom.xml` → propose plugin block diff via `java PomEditor.java --plan` → wait for user approval → apply via `--apply` → run dry-run sanity check (`mvn test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true`) → offer the first real mutation run.

Maven (multi-module — Doctor reports a `modules` check): read `reference/maven-multimodule-setup.md`. Brief: confirm the doctor is green → ask which module → re-run Doctor scoped to that module's directory → read the module's pom.xml and its parent chain to see whether plugin versions are centralized → draft the plugin block by hand, localized in the module or centralized in the parent depending on the project's existing convention (no script for this) → show the before/after → wait for user approval → apply with the Edit tool → sanity-check from the reactor root with `mvn -pl <module> -am test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true` → on success, re-run Doctor scoped to the module directory so it writes `.arcmutate_configured` there → offer the first real mutation run.

Gradle: read `reference/gradle-setup.md`. Brief: confirm the doctor is green → read `build.gradle`/`build.gradle.kts` yourself (if `modules` is present, ask which subproject) → draft the plugin/pitest/dependency block by hand (no script for this) → show the before/after → wait for user approval → apply with the Edit tool → sanity-check with `./gradlew testClasses` then a real small run → on success, re-run Doctor scoped to the edited directory so it writes `.arcmutate_configured` there → offer the first real mutation run.

### Run mutation testing against recent changes
Read `reference/recent.md`. Brief: Maven — `mvn -q -Dverbosity=SILENT -DextraFeatures="+recent, +agent" test-compile org.pitest:pitest-maven:mutationCoverage`. Gradle — `./gradlew -q pitest -PextraFeatures="+recent,+agent"`. If scoped to one module of a multi-module Maven reactor, run from the reactor root with `-pl <module> -am` added. Either way, surface ONE actionable surviving mutant with full framing.

### Run mutation testing against whole project
Read `reference/gradual.md`. Brief: Maven — `mvn -q -Dverbosity=SILENT -DextraFeatures="+gradual, +agent" test-compile org.pitest:pitest-maven:mutationCoverage`. Gradle — `./gradlew -q pitest -PextraFeatures="+gradual,+agent"`. If scoped to one module of a multi-module Maven reactor, run from the reactor root with `-pl <module> -am` added. Either way, surface ONE actionable surviving mutant with full framing.

### Doctor reports an unsupported project
Read `reference/refusals.md` for exact phrasings. Common cases: Java <17, JUnit 4 / TestNG / Spock, missing build file, Kotlin, PiTest already configured. Always: be specific, be brief, offer a concrete next step. Never let the user feel rejected — offer the closest path forward.

## Picking the one mutant to surface first

From the up to 30 reported mutants, prefer in this order:

1. **SURVIVED over NO_COVERAGE** — a test that ran but missed is more actionable than code with no test at all.
2. **Recently changed lines** — match what the user is actively working on.
3. **Business logic over boilerplate** — skip trivial getters/setters, `toString`, `equals`, unless the gap is glaring.
4. **Boundary conditions** — `>=` → `>` in a core algorithm tells a better story than a cosmetic null-check.
5. **Named coverage** — if the output names a specific test class that ran and missed, the explanation writes itself.

## Framing pattern (mandatory for every surviving mutant)

Every surviving-mutant explanation MUST follow this four-step structure. Order matters; don't skip steps.

1. **Quote the actual code line.**
   > "On `Foo.java:42`, your code says `if (count >= limit)`."

2. **Name the test class that didn't kill it.** Pick the most relevant test from the console output.
   > "Your test `src/test/java/com/example/FooTest` ran this code but didn't catch the change."

3. **Explain what PiTest mutated, in plain English.**
   > "PiTest swapped `>=` for `>` — a strict comparison instead of an inclusive one. Your test still passed because it only asserts the result is non-null, not what happens at the boundary."

4. **Suggest the smallest change that closes the gap.** Read the test, identify what's missing, draft a new assertion or test case. Offer it as an Edit, never as text-to-copy-paste.
   > "Add an explicit boundary check: `assertFalse(foo.check(LIMIT))`. I'll insert it into `shouldBeEligible`."

5. If the mutant is equivalent because the code is redundant, suggest removing the code instead.

6. If the mutant could be prevented by making the code cleaner (same behaviour), suggest the cleanup — e.g. replacing an indexed loop with for-each, or custom logic with `Math.min()`.

7. **When a mutant is equivalent**, if it is not appropriate to remove or change the code, record it by running:
   ```
   java Equivalent.java <csv-file-path> <mutant-priority>
   ```
   - `<mutant-priority>` — the priority value from the pitest output for this mutant
   - `<csv-file-path>` — the path to the prioritised.csv file printed in the pitest output.
Ask for the user's confirmation that the mutation looks equivalent before running this and remember to suggest removing the code if it is redundant, or changing it if it can be expressed more cleanly.

## When a kill is satisfying — offer to share

After a particularly meaningful mutation kill (the user closed a real test gap, or fixed a real bug uncovered by mutation), offer once per session:

> "Want me to make this shareable? I can anonymise the code and create a public gist with what we found."

If yes: anonymise the code (placeholder class/method names, strip business-specific identifiers), create the gist via `gh gist create` if available, append a "found via PiTest" footer link. Don't push the offer; never offer twice in the same session.

## Hard rules

- Never write to `pom.xml` or `build.gradle`/`build.gradle.kts` without explicit user approval — show the diff (or, for Gradle, the exact before/after snippet) first.
- Never run a full-codebase mutation pass without explicit user opt-in.
- Never surface raw mutator class names (`NegateConditionalsMutator`, `ConditionalsBoundaryMutator`, etc.). Always translate.
- Never ask the user to do something Claude Code can do itself.
- Never display PiTest's HTML report URL as the primary output — the chat is the primary output.

## Reference docs

Load these on demand when the relevant flow is invoked.

- `reference/setup.md` — Maven (single-module) plugin configuration, output formats, ArcMutate optional dependencies, dry-run sanity check
- `reference/maven-multimodule-setup.md` — Maven (multi-module) plugin configuration (hand-edited, no script), parent-vs-module placement, reactor-scoped sanity check
- `reference/gradle-setup.md` — Gradle plugin configuration (hand-edited, no script), version parity with Maven, sanity check
- `reference/recent.md` — recent-changes run: command, pitest-agent behaviour, output parsing
- `reference/gradual.md` — whole-project gradual run: command, pitest-agent behaviour, output parsing
- `reference/refusals.md` — exact phrasings for every unsupported-project case


## Scripts

All scripts live under `skills/mutation/scripts/` once installed. Always invoke with that prefix; never assume they sit in the user's project. Each script is self-contained (no cross-file imports) so it still runs via single-file source-launch (`java Foo.java`) on any Java 17+ JDK.

- `Doctor.java` — emits JSON describing project state for Maven or Gradle (Java version, JUnit, Kotlin, Spring, PiTest config, license discovery, multi-module flag, `build_system`); writes `.arcmutate_configured` in the project root once it finds the project supported and PiTest configured
- `PomEditor.java` — Maven single-module only; not used for multi-module reactors (see `maven-multimodule-setup.md`). `--plan` prints unified diff, `--apply` writes the file. Its `VERSIONS` map is the source of truth for PiTest/plugin versions — keep `gradle-setup.md` and `maven-multimodule-setup.md` in sync with it by hand
- `Equivalent.java <csv-file> <n>` — records an equivalent mutant when passed the mutants priority and the path the prioritised.csv file generated by pitest

