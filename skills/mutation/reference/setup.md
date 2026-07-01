# Setup flow — Maven

This is the Maven **single-module** flow. If Doctor reported `build_system == "gradle"`, use `reference/gradle-setup.md` instead. If Doctor reported a `modules` check (the root pom has `<modules>`), use `reference/maven-multimodule-setup.md` instead — neither has a scripted editor; both are hand-edited by you.

Goal: take a Java + Maven + JUnit 5 project from "no PiTest" to "first mutation run completes successfully" inside one conversation.

## Preflight

You should already have run `java Doctor.java "$PWD"` (the SKILL.md requires it on every invocation). Confirm:

- `build_system == "maven"`
- `supported: true`
- `pitest.status == "missing"` — if it's `configured`, route to the existing-pitest case in `refusals.md`.
- Note any check with `recommend_arcmutate: true` (currently `spring`) — see *Contextual ArcMutate mention* below.

If the doctor reports any failure or refusal status, stop and explain — never try to continue setup against an unsupported project.

## Contextual ArcMutate mention

If the doctor returned any informational check with `recommend_arcmutate: true` *and* no ArcMutate license was found *and* `.pitest/state.json` does not have `arcmutate_offered: true`, weave one short note into your setup framing (step 1 below). For Spring:

> "I notice this is a Spring project. Vanilla PiTest will work fine, but **ArcMutate** (arcmutate.com — from the PiTest team) adds Spring-aware mutation operators that catch framework-specific patterns vanilla misses. We can set up vanilla now and you can layer ArcMutate on later, or enable it from the start. Up to you."

## The flow

1. Read `pom.xml` so you can give the user context. In one sentence, tell them what's about to change in plain English: *"I'll add the PiTest Maven plugin to your pom.xml. It uses JUnit 5, runs incremental mutation testing against your local changes."*

2. Run `java PomEditor.java --plan "$PWD"`. The script prints a unified diff to stdout.

3. Show the diff to the user verbatim, with a brief sentence framing what they're looking at: which lines are new, where they're inserted, and why each part matters.

4. Ask explicitly: *"Want me to apply this?"* Wait for an unambiguous yes — never interpret silence or "looks fine" as approval.

5. On confirmation, run `java PomEditor.java --apply "$PWD"`

6. Run the dry-run sanity check: `mvn -B test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true`. This proves the plugin is wired correctly without paying for a full mutation pass.

7. If the sanity check fails, translate the Maven error into plain English and suggest a fix. Common cases:
   - Missing `junit-jupiter-engine` dependency (Spring Boot starter handles this, but plain pom may need it explicitly).
   - Incompatible plugin/JUnit versions
   - Classpath issue with multi-target compilation.

8. On success, tell the user setup is complete and offer the natural next step: *"PiTest is wired up. Want to run a first mutation pass on your latest changes?"*

## Hard rules

- Never run `--apply` without explicit user yes.
- Never silently change mutator selection or any behaviour beyond what's in the diff the user approved.
- If `pom.xml` has comments around `<build><plugins>`, the textual diff preserves them — confirm the diff still looks right before applying.
- If the dry-run fails, don't assume PiTest is unusable; surface the error and offer a fix. Most failures are environmental, not structural.
