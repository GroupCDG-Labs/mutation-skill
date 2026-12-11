# Setup flow — Maven

This is the Maven **single-module** flow. If Doctor reported `build_system == "gradle"`, use `reference/gradle-setup.md` instead. If Doctor reported a `modules` check (the root pom has `<modules>`), use `reference/maven-multimodule-setup.md` instead — neither has a scripted editor; both are hand-edited by you.

Goal: take a Java + Maven + JUnit 5 project from "no PiTest" to "first mutation run completes successfully" inside one conversation.

## Preflight

Run `java Doctor.java "$PWD"` (setup means there is no `.arcmutate_configured` marker yet, so SKILL.md will already have had you do this). Confirm:

- `build_system == "maven"`
- `supported: true`
- `pitest.status == "missing"` — if it's `configured` or `warn`, PiTest is already there: use `adopt.md` instead of this flow.

If the doctor reports any failure or refusal status, stop and explain — never try to continue setup against an unsupported project.

## Licence

The plugin block includes Arcmutate's `pitest-agent-plugin`, which needs an Arcmutate licence to run. Doctor does not look for a licence. If the dry-run or the first real run fails with a licence error, say so plainly and point the user at [arcmutate.com](https://www.arcmutate.com) — don't retry.

If Doctor returned a `spring` check, mention once, in passing, that Arcmutate also has a Spring plugin with Spring-aware mutation operators. Don't add it unasked.

## The flow

1. Read `pom.xml` so you can give the user context. In one sentence, tell them what's about to change in plain English: *"I'll add the PiTest Maven plugin to your pom.xml, with the JUnit 5 and Arcmutate agent plugins it needs to mutation-test just your recent changes."*

2. Run `java PomEditor.java --plan "$PWD"`. The script prints a unified diff to stdout and, on stderr, a line `pom-sha256: <hash>`. Keep the hash for step 5.

   If the script exits with an error instead (a self-closing `<build/>`, an unusual encoding, a DOCTYPE), tell the user why in one line and offer to make the edit by hand, with the same show-then-approve discipline as `maven-multimodule-setup.md`.

3. Show the diff to the user verbatim, with a brief sentence framing what they're looking at: which lines are new, where they're inserted, and why each part matters.

4. Ask explicitly: *"Want me to apply this?"* Wait for an unambiguous yes — never interpret silence or "looks fine" as approval.

5. On confirmation, run `java PomEditor.java --apply --expect-sha256 <hash> "$PWD"` with the hash from step 2. If it reports that the pom has changed since the plan, go back to step 2 and show the new diff — do not apply something the user has not seen.

6. Run the dry-run sanity check: `mvn -B test-compile org.pitest:pitest-maven:mutationCoverage -Dpit.dryRun=true`. This proves the plugin is wired correctly without paying for a full mutation pass.

7. If the sanity check fails, translate the Maven error into plain English and suggest a fix. Common cases:
   - Missing `junit-jupiter-engine` dependency (Spring Boot starter handles this, but plain pom may need it explicitly).
   - Incompatible plugin/JUnit versions
   - Classpath issue with multi-target compilation.
   - Missing or expired Arcmutate licence (see *Licence* above).

8. On success, re-run `java Doctor.java "$PWD" --style guided` so it writes `.arcmutate_configured` with the guided output style (this project is new to mutation testing), then tell the user setup is complete and offer the natural next step: *"PiTest is wired up. Want to run a first mutation pass on your latest changes?"*

## Hard rules

- Never run `--apply` without explicit user yes.
- Never silently change mutator selection or any behaviour beyond what's in the diff the user approved.
- `PomEditor.java` inserts text and leaves every existing line — comments included — exactly as it was. The diff should therefore contain only added lines. The one exception is a closing tag that shared its line with other markup (`<build><plugins></plugins></build>`): that line is shown split in two, with nothing lost. If the diff removes or alters anything else, stop and tell the user.
- If the dry-run fails, don't assume PiTest is unusable; surface the error and offer a fix. Most failures are environmental, not structural.
