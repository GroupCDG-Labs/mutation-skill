# Refusal phrasings

When the doctor reports an unsupported project state, use these phrasings (or close variants in the same tone). Be specific, be brief, offer at least one concrete next step. Never let the user feel rejected — the project shape is just outside this v1's scope, not wrong.

## No pom.xml

> "I don't see a pom.xml in this directory. PiTest is a Maven plugin — is this a Maven project? If it's Gradle, mutation testing via PiTest works there too but isn't covered by this skill yet. If your pom.xml lives in a subdirectory, point me there."

**Next step**: ask whether it's Gradle or whether the pom is in a subdirectory.

## Multi-module project

> "This is a multi-module Maven project — I see a `<modules>` element in your pom. v1 of this skill supports single-module only; cross-module mutation testing has its own coordination problems we haven't tackled yet. Pick one of the submodules and I can work inside it. Which one are you focused on?"

**Next step**: ask which submodule, then re-run detection scoped to that subdirectory.

## Java < 17

> "Your project targets Java [VERSION]. PiTest itself works fine on older Java; this skill is currently scoped to Java 17+. Two paths forward: bump `maven.compiler.release` to 17 (if your codebase supports it), or run PiTest manually using its own docs. I can help with the upgrade if you want."

**Next step**: offer Java upgrade help, or point at PiTest's manual setup docs.

## Java version unknown

> "I can't tell what Java version your project targets — there's no `maven.compiler.release` or equivalent in `<properties>`. It might be set via your `<parent>` POM. What Java version is this project using?"

**Next step**: ask the user directly. If they say 17+, proceed; if older, route to the Java <17 refusal.

## TestNG

> "Your project uses TestNG. PiTest supports TestNG with the right plugin variant, but this skill is scoped to JUnit 5. If you're open to migrating, I can help; otherwise PiTest's own docs cover the TestNG setup."

**Next step**: offer migration help, or point at PiTest's TestNG docs.

## pitest-maven already configured

> "PiTest is already configured in your pom.xml. v1 of this skill doesn't auto-upgrade existing configurations because it can't safely make assumptions about your customisations. Two options: I can show you the diff that the skill *would* produce on a fresh project (so you can manually merge what you want), or you can keep your current setup and I'll work alongside it for triage and TDD."

**Next step**: offer the fresh-diff-for-manual-merge or proceed-as-is.

## pom.xml is malformed

> "I tried to parse your pom.xml and got a syntax error: `[ERROR_FROM_DOCTOR]`. PiTest can't run until Maven can parse the pom. Want me to look at the file and suggest a fix?"

**Next step**: offer to debug the pom.xml directly.

## Kotlin project

> "I can see Kotlin in this project (Kotlin sources, `kotlin-stdlib`, or the Kotlin Maven plugin). Vanilla PiTest mutates Kotlin bytecode but produces a lot of noise — compiler-generated bridge methods, null-check synthetics, and inline-function artefacts all show up as 'mutants' that aren't really yours. **ArcMutate** (arcmutate.com — built by the same team behind PiTest) has first-class Kotlin support: it filters that noise, handles `inline`/`suspend` correctly, and understands Kotlin-specific return types. There's a free trial license. Do you want me to walk through enabling it, or would you rather proceed with vanilla anyway and accept the noise?"

**Next step**: offer ArcMutate setup; if declined, proceed with vanilla but warn that survivor lists will need extra triage care.

## Gradle project (Maven build absent)

> "This looks like a Gradle project (I see `build.gradle` or `build.gradle.kts`). PiTest and the arcmutate agent-plugin work with Gradle via the community-maintained `info.solidsoft.pitest` plugin. This skill currently only supports maven.

**Next step**: pointer to ArcMutate's Gradle setup.

## Default package

> "Some of your source files are in the default package — they sit directly under `src/main/java` with no package declaration. PiTest targets classes using package patterns like `com.example.*`, so it can't reach code with no package name. The fix is straightforward: add a `package` statement to each affected file and move it into the matching directory. Want me to find the affected files and show you the changes?"

**Next step**: offer to identify the affected files and apply the `package` declaration + directory move. If the user declines, explain they can still run PiTest manually against named-package classes once the default-package code is moved.

## Hard rules for refusals

- Never use stack traces in user-facing messages. Translate.
- Always offer at least one concrete next action.
- Tone: helpful colleague, not gatekeeper.
- Never imply the user did something wrong — describe the project shape neutrally and explain the v1 scope limitation.
- After a refusal, if the user asks to proceed anyway, you may attempt limited support (e.g., walking them through a manual PiTest setup) but be honest that you're outside the skill's tested scope.
