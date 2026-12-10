# Refusal phrasings

When the doctor reports an unsupported project state, use these phrasings (or close variants in the same tone). Be specific, be brief, offer at least one concrete next step. Never let the user feel rejected — the project shape is just outside this v1's scope, not wrong.

## No pom.xml or build.gradle(.kts)

> "I don't see a pom.xml or build.gradle(.kts) in this directory. This skill supports Maven and Gradle — is your build file in a subdirectory?"

**Next step**: ask where the build file lives, and re-run detection scoped to that subdirectory.

## Java < 17

> "Your project targets Java [VERSION]. PiTest itself works fine on older Java; this skill is currently scoped to Java 17+. Two paths forward: bump `maven.compiler.release` (Maven) or `sourceCompatibility`/the Java toolchain (Gradle) to 17, if your codebase supports it — or run PiTest manually using its own docs. I can help with the upgrade if you want."

**Next step**: offer Java upgrade help, or point at PiTest's manual setup docs.

## Java version unknown

> "I can't tell what Java version your project targets — there's no `maven.compiler.release`/equivalent in `<properties>` (Maven) or `sourceCompatibility`/toolchain declaration (Gradle). It might be set via a parent POM or a convention plugin. What Java version is this project using?"

**Next step**: ask the user directly. If they say 17+, proceed; if older, route to the Java <17 refusal.

## JUnit 4

> "Your project's tests use JUnit 4. This skill is scoped to JUnit 5. If you're open to migrating, I can help — the JUnit Vintage engine lets you move test by test; otherwise PiTest's own docs cover running it against JUnit 4."

**Next step**: offer migration help, or point at PiTest's docs. (If the project has both JUnit 4 and JUnit 5, Doctor treats it as JUnit 5 and this refusal does not apply.)

## Spock

> "Your project's tests use Spock. This skill is scoped to JUnit 5 tests written in Java, so I can't set this one up for you; PiTest's own docs cover what's possible with Spock."

**Next step**: point at PiTest's docs.

## TestNG

> "Your project uses TestNG. PiTest supports TestNG with the right plugin variant, but this skill is scoped to JUnit 5. If you're open to migrating, I can help; otherwise PiTest's own docs cover the TestNG setup."

**Next step**: offer migration help, or point at PiTest's TestNG docs.

## PiTest already configured

> "PiTest is already configured in your [pom.xml / build.gradle]. v1 of this skill doesn't auto-upgrade existing configurations because it can't safely make assumptions about your customisations. Two options: I can show you what the skill *would* add to a fresh project (so you can manually merge what you want), or you can keep your current setup and I'll work alongside it for triage and TDD."

**Next step**: offer the fresh-diff-for-manual-merge or proceed-as-is.

## PiTest configured only inside a Maven profile

> "PiTest is declared in your pom.xml, but only inside a profile, so it doesn't apply to a normal build. I can add it to the main `<build>` section so mutation testing works without activating that profile — want to see the change?"

**Next step**: offer the hand-edit (show the before/after, wait for a yes). `PomEditor.java` refuses poms that already mention pitest-maven, so this one is done by you.

## PiTest below the minimum version

> "PiTest is configured, but at version [VERSION]; this skill needs [MINIMUM] or later. Want me to show you the version bump?"

**Next step**: offer the one-line version change as an Edit, shown first. If the version is managed in a parent pom, say so — that's the file to change.

## pom.xml cannot be parsed

> "I couldn't parse your pom.xml — [WHERE_FROM_DOCTOR]. PiTest can't run until Maven can parse the pom. Want me to look at the file and suggest a fix?"

Doctor reports where the problem is (a line and column) or that the pom contains a DOCTYPE declaration, which the scripts refuse to process. It deliberately does not repeat text from the file.

**Next step**: offer to debug the pom.xml directly. (Gradle build files are scripts, not data, so there's no equivalent "malformed" state Doctor can detect statically — a broken `build.gradle` just surfaces as a failed dry-run later, per `gradle-setup.md`.)

## Kotlin project

Doctor refuses a Kotlin project only when the Arcmutate Kotlin plugin (`com.arcmutate:pitest-kotlin-plugin`) is not configured. With the plugin in place, Kotlin projects are handled like any other.

> "I can see Kotlin in this project (Kotlin sources, `kotlin-stdlib`, or the Kotlin Maven/Gradle plugin). Mutating Kotlin well needs the Arcmutate Kotlin plugin — without it, compiler-generated code shows up as 'mutants' that aren't really yours. This skill's setup doesn't add that plugin for you yet. Once `com.arcmutate:pitest-kotlin-plugin` is configured alongside PiTest (arcmutate.com has the instructions), I can take it from there."

**Next step**: point at the Arcmutate Kotlin plugin docs. If the user asks you to add it, treat it as an ordinary hand-edit of the build file: look up the current version rather than guessing one, show the before/after, wait for a yes.

## Default package

> "Some of your source files are in the default package — they sit directly under `src/main/java` with no package declaration. PiTest targets classes using package patterns like `com.example.*`, so it can't reach code with no package name. The fix is straightforward: add a `package` statement to each affected file and move it into the matching directory. Want me to find the affected files and show you the changes?"

**Next step**: offer to identify the affected files and apply the `package` declaration + directory move. If the user declines, explain they can still run PiTest manually against named-package classes once the default-package code is moved.

## Hard rules for refusals

- Never use stack traces in user-facing messages. Translate.
- Always offer at least one concrete next action.
- Tone: helpful colleague, not gatekeeper.
- Never imply the user did something wrong — describe the project shape neutrally and explain the v1 scope limitation.
- After a refusal, if the user asks to proceed anyway, you may attempt limited support (e.g., walking them through a manual PiTest setup) but be honest that you're outside the skill's tested scope.
