# Java Mutation Testing Skill for Claude Code

Mutation testing for Maven or Gradle + Java + JUnit 5 projects, driven from Claude Code. Ask Claude to "check my test quality" or "run mutation testing" and this skill takes over: it sets up [pitest](https://pitest.org), runs mutation analysis and surfaces surviving mutants one at a time in plain English — with the missing test suggested as an inline edit.

No prior mutation-testing knowledge required. The skill explains what a "mutant" is the first time it matters and gets out of the way after that.

The skill is fast and token efficient and can be used on large codebases thanks to intelligent mutant selection, git integration and a gradual mutation approach.

## What it does

Mutation testing ensures your tests are strong and helps reduce code bloat by highlighting code that might be redundant because changes to it cannot be detected by any possible test.

When claude is working on a change, mutation analysis is limited to only the code within that change. When you're making improvements to a codebase, mutation testing is kept efficient via a gradual approach which analyses a few mutants at time, remembering the results from previous runs. 

## Requirements

- Maven or Gradle
- Java 17+
- JUnit 5
- Claude Code
- An Arcmutate Pro licence

Kotlin projects are supported once the Arcmutate Kotlin plugin (`com.arcmutate:pitest-kotlin-plugin`) is configured in the build; the skill's setup does not add that plugin for you.

## Install

In Claude Code, run these **two** commands:

1. Register this repo as a marketplace source:
   ```
   /plugin marketplace add GroupCDG-Labs/mutation-skill
   ```
2. Install the plugin from that source:
   ```
   /plugin install arcmutate@mutation-skill
   ```

Both steps are required for plugins hosted on third-party GitHub repos — the first registers the repo so Claude Code knows where to fetch from, the second installs the plugin itself.

Once installed, the `arcmutate` plugin contains the `mutation` skill, which auto-activates whenever you ask Claude about mutation testing, test quality, or PiTest. You can also invoke it manually with `/arcmutate:mutation`.

To update: `/plugin update arcmutate`. To uninstall: `/plugin uninstall arcmutate`.

## Usage

Open Claude Code in a Maven or Gradle project and ask any of:

- *"Set up mutation testing"*
- *"Check the quality of my tests"*
- *"Are there any test gaps in the code I just changed?"*

The skill auto-invokes when these patterns appear; you don't need to call it by name.

## Modes

Mutation testing can be run in two different modes, both designed to work efficiently even in large projects.

### Recent Mode

In recent mode only uncommitted lines of code are analysed or, if there is no uncommitted code, the changes in the last commit are used.

### Gradual Mode

In gradual mode the whole codebase is examined for mutants, but only a few are examined at a time. The most interesting mutants are examined first and their results stored, when mutation testing is run again additional mutants will be examined. Only the most interesting surviving mutants are shown to the AI, which may be a mixture of old mutants and new mutants.

If gradual mode is run repeatedly, eventually all mutants will be analysed.

## Already using PiTest?

The skill adopts an existing configuration rather than replacing it. It reads your PiTest and Arcmutate settings, leaves mutators, targets, thresholds and features exactly as they are, and proposes one addition: the `pitest-agent-plugin` dependency that the recent and gradual modes need (plus, on Gradle, the `extraFeatures` property wiring). You approve the diff before anything is written.

Projects adopted this way get the **expert** output style: no tutorial, PiTest's own mutator names, and every survivor from the run in one table. Projects the skill sets up from scratch get the **guided** style: one survivor at a time, explained in plain English. Ask for the other style at any point; the choice is recorded in `.arcmutate_configured`.

## How it works

1. `Doctor.java` reports project state (build system, Java version, test framework, Kotlin/Spring detection, pitest config). It does not check for a licence; a missing licence shows up when PiTest first runs.
2. If supported, for single-module Maven `PomEditor.java` proposes a `pom.xml` diff for the pitest plugin and waits for your approval. It only inserts at `project/build/plugins`, re-parses its own result before writing, and refuses to apply if the pom has changed since you saw the diff. For multi-module Maven and for Gradle, Claude reads the relevant build file(s) itself (the target module's `pom.xml` and its parent chain, or `build.gradle`/`build.gradle.kts`) and proposes the equivalent change directly — these shapes vary too much project to project for a single script to handle safely.
3. PiTest runs via `mvn test-compile org.pitest:pitest-maven:mutationCoverage` (Maven) or `./gradlew pitest` (Gradle), scoped to your git diff.
4. The skill surfaces one survivor in plain English and offers a fix as an Edit.

Once a project is set up, Doctor writes a small `.arcmutate_configured` file in the project root recording the build system, the output style and, for multi-module builds, which modules are set up. The skill reads it to skip the checks next time. It contains nothing machine-specific, so you can commit it or ignore it as you prefer; delete it to force a fresh check.

## Manual Setup

If you prefer, you can configure pitest yourself for your build. Ensure to configure the [pitest-agent-plugin](https://central.sonatype.com/artifact/com.arcmutate/pitest-agent-plugin). The skill checks for both of the requirements below before it will run, and offers to add whatever is missing.

For gradle builds, the config must accept a property called `extraFeatures` that is used to set to pitest's `features` configuration.

## Layout

```
.
├── .claude-plugin/
│   ├── plugin.json                   # plugin manifest
│   └── marketplace.json              # marketplace listing
├── README.md
├── skills/
│   └── mutation/                     # the skill itself
│       ├── SKILL.md
│       ├── reference/                # on-demand docs
│       └── scripts/                  # Doctor.java, PomEditor.java, Equivalent.java
└── tests/
    └── RunTests.java                 # tests for the scripts (not part of the installed skill's behaviour)
```

## Development

The scripts are single-file Java programs with no build tool. To test them, from the repository root:

```
java tests/RunTests.java
```

This launches each script the way the skill does, against fixture projects in a temp directory. It also checks that the versions quoted in the reference docs match `PomEditor.java`. CI runs it on Java 17 and 21, on Linux and Windows.

## Privacy

All analysis runs locally via Maven/Gradle and pitest. The skill does not send your code or results anywhere, and it is instructed never to post them to external services. Your build tool downloads PiTest and the Arcmutate plugins from your configured repositories in the usual way.

The scripts treat build files as untrusted input: they refuse XML with a DOCTYPE, never follow parent poms outside the repository, and only echo version-like values from a build file back to Claude.

## Contributing

Issues and PRs welcome at [https://github.com/GroupCDG-Labs/mutation-skill](https://github.com/GroupCDG-Labs/mutation-skill). For pitest itself, see [pitest.org](https://pitest.org). For the commercial layer with Kotlin support, Spring-aware operators, and PR comment integration, see [arcmutate.com](https://www.arcmutate.com).

## License

Apache License 2.0. See [LICENSE](LICENSE).
