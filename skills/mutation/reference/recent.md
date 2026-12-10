# Run flow — recent changes

Goal: run mutation testing for recent changes and surface ONE actionable surviving mutant with full framing.

This is a very efficient way to ensure new code is well tested.

## Preflight

- The project (or module) must be set up: `.arcmutate_configured` covers it, or Doctor shows `pitest.status == "configured"` (or `warn` for a version it could not determine — see SKILL.md).
- The project must compile cleanly (`mvn test-compile` for Maven, `./gradlew testClasses` for Gradle). If it doesn't, PiTest can't run; surface the compile error to the user first.

## The default flow

1. Run the mutation pass from the user's project root, per `build_system`:
   - Maven: `mvn -q -Dverbosity=SILENT -DextraFeatures="+recent,+agent" test-compile org.pitest:pitest-maven:mutationCoverage`
   - Gradle: `./gradlew -q pitest -PextraFeatures="+recent,+agent"` (use `gradle` instead of `./gradlew` if there's no wrapper in the project)

2. The pitest-agent-plugin will analyse any uncommitted changes, or the changes in the last commit if no uncommitted ones are present.

3. Pitest will write details of (up to) 30 interesting mutants to stdout preceded by <--, along with the test classes that cover them (if any)

4. Surface ONE actionable surviving mutant — use the **Picking the one mutant** and **Framing pattern** sections in SKILL.md. The full list is held back until the user asks.

5. If no mutations are possible for the current changes, that is ok. Let the user know and take no further action.

Framing: see **Framing pattern** in SKILL.md.

## Things never to do

- Dump the full survivor list on first contact.
- Tell the user "open `target/pit-reports/.../index.html`" — the chat is the primary interface.

## When the user wants more

If they ask "what else?" or "show me everything," return the full list — but still with framing:

- Group by source file.
- For each file, show line, brief description, status badge (SURVIVED / NO_COVERAGE).
