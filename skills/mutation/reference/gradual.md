# Run flow — gradual, whole project

Goal: run mutation testing, picking out the most interesting mutants across the whole project and surface ONE actionable surviving mutant with full framing.

Although the whole project is in scope, only a few mutants will be processed at a time.

This is a very efficient way to run mutation testing when the goal is to improve existing code.

## Preflight

- The project (or module) must be set up: `.arcmutate_configured` covers it, or Doctor shows `pitest.status == "configured"` (or `warn` for a version it could not determine — see SKILL.md).
- The project must compile cleanly (`mvn test-compile` for Maven, `./gradlew testClasses` for Gradle). If it doesn't, PiTest can't run; surface the compile error to the user first.

## The default flow

1. Run the mutation pass from the user's project root, per `build_system`:
   - Maven: `mvn -q -Dverbosity=SILENT -DextraFeatures="+gradual,+agent" test-compile org.pitest:pitest-maven:mutationCoverage`
   - Gradle: `./gradlew -q pitest -PextraFeatures="+gradual,+agent"` (use `gradle` instead of `./gradlew` if there's no wrapper in the project)

2. The pitest-agent-plugin will keep track of already analysed mutants, and select new ones to analyse. Only the most interesting ones will be reported.

3. Pitest will write details of (up to) 30 interesting mutants to stdout preceded by <--, along with the test classes that cover them (if any)

4. Surface ONE actionable surviving mutant — use the **Picking the one mutant** and **Framing pattern** sections in SKILL.md. The full list is held back until the user asks.

5. If there are no new mutants left to analyse and no survivors to report, that is ok — it means the whole project has been covered. Let the user know and take no further action.

Framing: see **Framing pattern** in SKILL.md.

## Things never to do

- Dump the full survivor list on first contact.
- Tell the user "open `target/pit-reports/.../index.html`" — the chat is the primary interface.

## When the user wants more

If they ask "what else?" or "show me everything," return the full list — but still with framing:

- Group by source file.
- For each file, show line, brief description, status badge (SURVIVED / NO_COVERAGE).
