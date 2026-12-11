import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.*;

/**
 * Detect mutation-testing readiness of a Maven or Gradle Java project.
 * Emits JSON describing project state. Dumb-and-honest: no user-facing prose.
 *
 * Usage: java Doctor.java [PROJECT_ROOT] [--module RELATIVE_PATH] [--style guided|expert]
 *
 * With --module, the module's own build file is the one examined (and, for Maven, its
 * local parent chain), while the marker file is still written in PROJECT_ROOT.
 *
 * When the project is supported, PiTest is configured and everything the run modes need is
 * in place (the Arcmutate agent plugin; on Gradle also the extraFeatures property wiring),
 * writes PROJECT_ROOT/.arcmutate_configured:
 *
 *   build_system=maven
 *   style=expert                 (how results are presented: guided or expert)
 *   module=services/billing      (one line per module set up via --module; absent otherwise)
 *
 * The style is whatever --style says; otherwise whatever the marker already says; otherwise
 * expert for a project that had PiTest configured before the skill ever wrote a marker.
 * The skill passes --style guided after setting a project up from scratch.
 *
 * Text taken from build files is untrusted. Only values restricted to a version-safe
 * character set are ever echoed into the output.
 *
 * Exit codes:
 *   0  always (even for unsupported projects)
 *   2  bad arguments or fatal internal error
 */
public class Doctor {

    static final int MIN_JAVA = 17;
    static final String MIN_PITEST = "1.25.1";
    static final String MARKER = ".arcmutate_configured";
    static final String KOTLIN_PLUGIN = "pitest-kotlin-plugin";
    static final String AGENT_PLUGIN = "pitest-agent-plugin";
    static final int MAX_PARENT_DEPTH = 5;

    /** root: where the skill was invoked. target: the directory whose build file is examined. */
    record Scope(Path root, Path target, String module, Path boundary, String style) {}

    public static void main(String[] args) {
        try {
            String rootArg = ".", module = null, style = null;
            for (int i = 0; i < args.length; i++) {
                if (args[i].equals("--module")) {
                    if (i + 1 >= args.length) throw new IllegalArgumentException("--module needs a value");
                    module = args[++i];
                } else if (args[i].equals("--style")) {
                    if (i + 1 >= args.length || !STYLES.contains(args[i + 1]))
                        throw new IllegalArgumentException("--style must be guided or expert");
                    style = args[++i];
                } else if (args[i].startsWith("--")) {
                    throw new IllegalArgumentException("unknown option " + args[i]);
                } else {
                    rootArg = args[i];
                }
            }
            var scope = scope(Path.of(rootArg).toAbsolutePath().normalize(), module, style);
            System.out.println(toJson(detect(scope), 0));
        } catch (IllegalArgumentException e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(2);
        } catch (Exception e) {
            System.err.println("ERROR: unexpected failure (" + e.getClass().getSimpleName() + ")");
            System.exit(2);
        }
    }

    static final List<String> STYLES = List.of("guided", "expert");

    static Scope scope(Path root, String module, String style) throws IOException {
        var boundary = boundary(root);
        if (module == null) return new Scope(root, root, null, boundary, style);

        if (module.isBlank() || module.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("--module must be a relative path inside the project root");
        Path rel;
        try { rel = Path.of(module).normalize(); }
        catch (InvalidPathException e) { throw new IllegalArgumentException("--module is not a valid path"); }
        if (rel.isAbsolute() || rel.toString().isEmpty() || rel.startsWith(".."))
            throw new IllegalArgumentException("--module must be a relative path inside the project root");
        var target = root.resolve(rel);
        if (!Files.isDirectory(target) || !target.toRealPath().startsWith(root.toRealPath()))
            throw new IllegalArgumentException("--module must name a directory inside the project root");
        return new Scope(root, target, rel.toString().replace('\\', '/'), boundary, style);
    }

    /** Parent poms and version catalogs are only read inside the repository (or, failing that, one level up). */
    static Path boundary(Path root) {
        Path found = root.getParent() != null ? root.getParent() : root;
        for (Path p = root; p != null; p = p.getParent()) {
            if (Files.exists(p.resolve(".git"))) { found = p; break; }
        }
        try { return found.toRealPath(); } catch (IOException e) { return found; }
    }

    static Map<String, Object> detect(Scope scope) throws Exception {
        var out = new LinkedHashMap<String, Object>();
        out.put("project_root", scope.target().toString());
        if (scope.module() != null) out.put("module", scope.module());
        out.put("supported", true);
        var checks = new ArrayList<Map<String, Object>>();
        out.put("checks", checks);

        var pom = scope.target().resolve("pom.xml");
        if (Files.exists(pom)) {
            out.put("build_system", "maven");
            return detectMaven(scope, pom, out, checks);
        }

        var gradleFile = findGradleBuildFile(scope.target());
        if (gradleFile != null) {
            out.put("build_system", "gradle");
            return detectGradle(scope, gradleFile, out, checks);
        }

        out.put("supported", false);
        checks.add(check("build_file", "fail", "No pom.xml or build.gradle(.kts) in project root."));
        return out;
    }

    static Path findGradleBuildFile(Path projectRoot) {
        for (var name : List.of("build.gradle.kts", "build.gradle")) {
            var p = projectRoot.resolve(name);
            if (Files.exists(p)) return p;
        }
        return null;
    }

    // ── Maven detection ────────────────────────────────────────────────────────

    static Map<String, Object> detectMaven(Scope scope, Path pom,
            Map<String, Object> out, List<Map<String, Object>> checks) throws Exception {
        Document doc;
        try {
            doc = parseXml(pom);
        } catch (Exception e) {
            out.put("supported", false);
            checks.add(check("pom", "fail", "pom.xml cannot be parsed: " + describe(e)));
            return out;
        }
        var root = doc.getDocumentElement();
        var projectRoot = scope.target();
        checks.add(check("pom", "ok", "pom.xml found"));

        // This pom first, then whatever parents can be found on disk.
        var chain = pomChain(root, pom, scope.boundary());

        if (detectKotlinMaven(root, projectRoot)) {
            if (hasKotlinPluginMaven(chain)) {
                checks.add(check("kotlin", "ok", "Kotlin detected; Arcmutate Kotlin plugin configured."));
            } else {
                out.put("supported", false);
                checks.add(check("kotlin", "refuse",
                    "Kotlin sources or dependencies detected, but the Arcmutate Kotlin plugin (com.arcmutate:"
                    + KOTLIN_PLUGIN + ") is not configured. This skill's setup does not add it."));
                return out;
            }
        }

        if (isMultiModule(root)) {
            checks.add(check("modules", "info",
                "This pom declares <modules> — it's a multi-module project. PiTest needs configuring per module; scope this session to one module (re-run Doctor with --module <path>) if the root isn't where tests live."));
        }

        checks.add(check("packaging", "ok", "packaging: " + safe(detectPackaging(root))));

        var javaVer = detectJavaVersion(root);
        if (javaVer == null) {
            checks.add(check("java", "unknown",
                "Java version not declared in <properties>. May be set via <parent>."));
        } else if (Integer.parseInt(javaVer) < MIN_JAVA) {
            out.put("supported", false);
            checks.add(check("java", "fail",
                "Java " + javaVer + " declared. v1 requires Java " + MIN_JAVA + "+."));
        } else {
            checks.add(check("java", "ok", "Java " + javaVer));
        }

        var framework = detectTestFramework(root);
        switch (framework) {
            case "junit5"   -> checks.add(check("test_framework", "ok", "JUnit 5"));
            case "unknown"  -> checks.add(check("test_framework", "warn",
                                    "Test framework not detected in dependencies."));
            default         -> {
                out.put("supported", false);
                checks.add(check("test_framework", "fail",
                    "Detected " + framework + ". v1 supports JUnit 5 only."));
            }
        }

        if (hasDefaultPackageClasses(projectRoot)) {
            out.put("supported", false);
            checks.add(check("default_package", "fail",
                "Source files found directly under src/main/java (default package). PiTest cannot target classes with no package name."));
            return out;
        }

        checkPitestMaven(chain, out, checks);

        if (detectSpring(root)) {
            checks.add(check("spring", "info",
                "Spring detected. The Arcmutate Spring plugin adds Spring-aware mutation operators."));
        }

        if (Boolean.TRUE.equals(out.get("supported")) && "configured".equals(statusOf(checks, "pitest"))
                && "ok".equals(statusOf(checks, "agent"))) {
            markConfigured(scope, "maven", out);
        }

        return out;
    }

    /** Where a pitest-maven declaration sits, and the version written there (possibly null). */
    record PitestDecl(String where, String version, boolean agent) {}

    /**
     * PiTest is invoked by its full coordinates, so a declaration in either build/plugins or
     * build/pluginManagement applies — in this pom or an inherited one. A declaration that
     * only exists inside a profile does not apply unless that profile is active.
     */
    static void checkPitestMaven(List<Element> chain, Map<String, Object> out, List<Map<String, Object>> checks) {
        boolean active = false, profileOnly = false, agent = false;
        String version = null;
        for (var pomRoot : chain) {
            for (var where : List.of("build", "management")) {
                for (var decl : pitestDecls(pomRoot)) {
                    if (!where.equals(decl.where())) continue;
                    active = true;
                    agent |= decl.agent();      // Maven merges plugin dependencies across declarations
                    if (version == null) version = decl.version();
                }
            }
        }
        if (!active) {
            profileOnly = pitestDecls(chain.get(0)).stream().anyMatch(d -> "profile".equals(d.where()));
        }

        if (!active && !profileOnly) {
            checks.add(check("pitest", "missing", "PiTest plugin not yet configured."));
            return;
        }
        if (!active) {
            checks.add(check("pitest", "warn",
                "PiTest is only configured inside a Maven profile, so it does not apply unless that profile is active."));
            return;
        }

        var resolved = resolveProperty(version, chain);
        if (resolved == null || resolved.startsWith("${") || resolved.startsWith("dev")) {
            checks.add(check("pitest", "warn",
                "PiTest plugin configured but version cannot be determined. Ensure version >= " + MIN_PITEST + "."));
        } else if (!isVersionAtLeast(resolved, MIN_PITEST)) {
            out.put("supported", false);
            checks.add(check("pitest", "fail",
                "PiTest " + safe(resolved) + " is below the minimum required version " + MIN_PITEST + ". Please upgrade."));
        } else {
            checks.add(check("pitest", "configured", "PiTest " + safe(resolved) + " configured."));
        }

        if (agent) {
            checks.add(check("agent", "ok", "Arcmutate agent plugin configured."));
        } else {
            boolean parentUnread = findChild(chain.get(chain.size() - 1), "parent") != null;
            checks.add(check("agent", "missing",
                "PiTest is configured without the Arcmutate agent plugin (com.arcmutate:" + AGENT_PLUGIN
                + "), which the recent and gradual run modes need."
                + (parentUnread ? " A parent pom that is not on disk could not be checked." : "")));
        }
    }

    static List<PitestDecl> pitestDecls(Element root) {
        var result = new ArrayList<PitestDecl>();
        for (var plugin : descendants(root, "plugin")) {
            if (!"org.pitest".equals(text(findChild(plugin, "groupId")))
                    || !"pitest-maven".equals(text(findChild(plugin, "artifactId")))) continue;
            var path = pathBelowRoot(plugin.getParentNode(), root);
            String where = null;
            if (path.equals("build/plugins"))                         where = "build";
            else if (path.equals("build/pluginManagement/plugins"))   where = "management";
            else if (path.startsWith("profiles/profile/build/"))      where = "profile";
            if (where == null) continue;
            boolean agent = false;
            var deps = findChild(plugin, "dependencies");
            if (deps != null) {
                for (var dep : descendants(deps, "dependency"))
                    agent |= AGENT_PLUGIN.equals(text(findChild(dep, "artifactId")));
            }
            result.add(new PitestDecl(where, text(findChild(plugin, "version")), agent));
        }
        return result;
    }

    /** Slash-separated local names from just below the document element down to the given node. */
    static String pathBelowRoot(Node node, Element root) {
        var parts = new ArrayDeque<String>();
        for (Node n = node; n != null && n != root && n.getNodeType() == Node.ELEMENT_NODE; n = n.getParentNode())
            parts.addFirst(ln(n));
        return String.join("/", parts);
    }

    /** Resolve a single ${property} reference against <properties> in this pom or its local parents. */
    static String resolveProperty(String value, List<Element> chain) {
        if (value == null) return null;
        var m = Pattern.compile("^\\$\\{([^}]+)\\}$").matcher(value);
        if (!m.matches()) return value;
        for (var pomRoot : chain) {
            var props = findChild(pomRoot, "properties");
            if (props == null) continue;
            var v = text(findChild(props, m.group(1)));
            if (v != null) return v;
        }
        return value;
    }

    /**
     * This pom followed by its parents, for as far as they can be found on disk. Follows
     * <relativePath> (default ../pom.xml), never leaves the boundary directory, and stops
     * at the first parent that is missing, unreadable, or not the artifact the child names.
     */
    static List<Element> pomChain(Element root, Path pom, Path boundary) {
        var chain = new ArrayList<Element>();
        chain.add(root);
        var seen = new HashSet<Path>();
        var current = pom;
        var element = root;
        for (int depth = 0; depth < MAX_PARENT_DEPTH; depth++) {
            var parent = findChild(element, "parent");
            if (parent == null) break;
            var rel = "../pom.xml";
            var relEl = findChild(parent, "relativePath");
            if (relEl != null) {
                rel = relEl.getTextContent().strip();
                if (rel.isEmpty()) break;       // <relativePath/> means "do not look on disk"
            }
            try {
                var candidate = current.getParent().resolve(rel).normalize();
                if (Files.isDirectory(candidate)) candidate = candidate.resolve("pom.xml");
                if (!Files.isRegularFile(candidate)) break;
                var real = candidate.toRealPath();
                if (!real.startsWith(boundary) || !seen.add(real)) break;
                var parentRoot = parseXml(real).getDocumentElement();
                var wanted = text(findChild(parent, "artifactId"));
                if (wanted == null || !wanted.equals(text(findChild(parentRoot, "artifactId")))) break;
                chain.add(parentRoot);
                current = real;
                element = parentRoot;
            } catch (Exception e) {
                break;
            }
        }
        return chain;
    }

    static boolean hasKotlinPluginMaven(List<Element> chain) {
        for (var pomRoot : chain) {
            for (var name : List.of("dependency", "plugin")) {
                for (var el : descendants(pomRoot, name)) {
                    if (KOTLIN_PLUGIN.equals(text(findChild(el, "artifactId")))) return true;
                }
            }
        }
        return false;
    }

    // ── Gradle detection ───────────────────────────────────────────────────────
    //
    // Gradle build files are Groovy/Kotlin scripts, not structured data, so
    // detection here is regex-based best-effort rather than a real parse. Doctor
    // stays "dumb and honest": an "unknown" status just means the AI should ask
    // or look closer, not that the check failed.

    static Map<String, Object> detectGradle(Scope scope, Path buildFile,
            Map<String, Object> out, List<Map<String, Object>> checks) throws IOException {
        var projectRoot = scope.target();
        String text;
        try {
            text = Files.readString(buildFile);
        } catch (IOException e) {
            out.put("supported", false);
            checks.add(check("build_file", "fail", "Cannot read " + buildFile.getFileName() + "."));
            return out;
        }
        checks.add(check("build_file", "ok", buildFile.getFileName() + " found"));

        if (detectKotlinGradle(text, projectRoot)) {
            if (text.contains(KOTLIN_PLUGIN)) {
                checks.add(check("kotlin", "ok", "Kotlin detected; Arcmutate Kotlin plugin configured."));
            } else {
                out.put("supported", false);
                checks.add(check("kotlin", "refuse",
                    "Kotlin sources or dependencies detected, but the Arcmutate Kotlin plugin (com.arcmutate:"
                    + KOTLIN_PLUGIN + ") is not configured. This skill's setup does not add it."));
                return out;
            }
        }

        if (isMultiModuleGradle(projectRoot)) {
            checks.add(check("modules", "info",
                "settings.gradle(.kts) declares subprojects. PiTest needs configuring per module; scope this session to one module (re-run Doctor with --module <path>) if the root isn't where tests live."));
        }

        var javaVer = detectJavaVersionGradle(text);
        if (javaVer == null) {
            checks.add(check("java", "unknown",
                "Java version not declared via sourceCompatibility/toolchain in the build file."));
        } else if (Integer.parseInt(javaVer) < MIN_JAVA) {
            out.put("supported", false);
            checks.add(check("java", "fail",
                "Java " + javaVer + " declared. v1 requires Java " + MIN_JAVA + "+."));
        } else {
            checks.add(check("java", "ok", "Java " + javaVer));
        }

        var framework = detectTestFrameworkGradle(text);
        switch (framework) {
            case "junit5"   -> checks.add(check("test_framework", "ok", "JUnit 5"));
            case "unknown"  -> checks.add(check("test_framework", "warn",
                                    "Test framework not detected in the build file."));
            default         -> {
                out.put("supported", false);
                checks.add(check("test_framework", "fail",
                    "Detected " + framework + ". v1 supports JUnit 5 only."));
            }
        }

        if (hasDefaultPackageClasses(projectRoot)) {
            out.put("supported", false);
            checks.add(check("default_package", "fail",
                "Source files found directly under src/main/java (default package). PiTest cannot target classes with no package name."));
            return out;
        }

        var pitestVersion = pitestVersionGradle(text, scope);
        if (pitestVersion == null) {
            checks.add(check("pitest", "missing", "PiTest gradle plugin not yet configured."));
        } else if ("unspecified".equals(pitestVersion) || pitestVersion.startsWith("$")
                || pitestVersion.startsWith("project.") || pitestVersion.startsWith("providers.")) {
            checks.add(check("pitest", "warn",
                "PiTest plugin configured but version cannot be determined statically. Ensure pitestVersion >= " + MIN_PITEST + "."));
        } else if (!isVersionAtLeast(pitestVersion, MIN_PITEST)) {
            out.put("supported", false);
            checks.add(check("pitest", "fail",
                "PiTest " + safe(pitestVersion) + " is below the minimum required version " + MIN_PITEST + ". Please upgrade."));
        } else {
            checks.add(check("pitest", "configured", "PiTest " + safe(pitestVersion) + " configured."));
        }

        if (pitestVersion != null) {
            if (text.contains(AGENT_PLUGIN) || catalogText(scope).contains(AGENT_PLUGIN)) {
                checks.add(check("agent", "ok", "Arcmutate agent plugin configured."));
            } else {
                checks.add(check("agent", "missing",
                    "PiTest is configured without the Arcmutate agent plugin (com.arcmutate:" + AGENT_PLUGIN
                    + "), which the recent and gradual run modes need."));
            }
            if (text.contains("extraFeatures")) {
                checks.add(check("extra_features", "ok", "The build reads the extraFeatures project property."));
            } else {
                checks.add(check("extra_features", "missing",
                    "The build file does not read the extraFeatures project property, so -PextraFeatures would be ignored and a run would not be limited to recent or gradual mode."));
            }
        }

        if (detectSpringGradle(text)) {
            checks.add(check("spring", "info",
                "Spring detected. The Arcmutate Spring plugin adds Spring-aware mutation operators."));
        }

        if (Boolean.TRUE.equals(out.get("supported")) && "configured".equals(statusOf(checks, "pitest"))
                && "ok".equals(statusOf(checks, "agent")) && "ok".equals(statusOf(checks, "extra_features"))) {
            markConfigured(scope, "gradle", out);
        }

        return out;
    }

    static boolean detectKotlinGradle(String text, Path projectRoot) throws IOException {
        if (text.contains("org.jetbrains.kotlin")) return true;
        if (Pattern.compile("\\bkotlin\\(\"(jvm|js|multiplatform|android)\"\\)").matcher(text).find()) return true;
        if (text.contains("kotlin-stdlib")) return true;
        return hasKotlinSources(projectRoot);
    }

    static String detectJavaVersionGradle(String text) {
        var patterns = List.of(
            "sourceCompatibility\\s*=?\\s*JavaVersion\\.VERSION_(\\d{1,3})",
            "targetCompatibility\\s*=?\\s*JavaVersion\\.VERSION_(\\d{1,3})",
            "JavaLanguageVersion\\.of\\((\\d{1,3})\\)",
            "sourceCompatibility\\s*=?\\s*[\"'](\\d{1,3})[\"']",
            "sourceCompatibility\\s*=?\\s*(\\d{1,3})\\b");
        for (var p : patterns) {
            var m = Pattern.compile(p).matcher(text);
            if (m.find()) return m.group(1);
        }
        return null;
    }

    static String detectTestFrameworkGradle(String text) {
        if (Pattern.compile("org\\.junit\\.jupiter|junit-jupiter|useJUnitPlatform\\(\\)|spring-boot-starter-test")
                .matcher(text).find()) return "junit5";
        if (Pattern.compile("org\\.spockframework").matcher(text).find()) return "spock";
        if (Pattern.compile("org\\.testng").matcher(text).find()) return "testng";
        if (Pattern.compile("[\"']junit:junit[:\"']|name:\\s*[\"']junit[\"']").matcher(text).find()) return "junit4";
        return "unknown";
    }

    static boolean detectSpringGradle(String text) {
        return text.contains("org.springframework");
    }

    /** null when the plugin is not applied; "unspecified" when it is but no pitestVersion can be read. */
    static String pitestVersionGradle(String text, Scope scope) {
        if (!text.contains("info.solidsoft.pitest") && !appliedViaCatalog(text, scope)) return null;
        var m = Pattern.compile("pitestVersion\\s*(?:=|\\.set\\()\\s*[\"']([^\"']+)[\"']").matcher(text);
        return m.find() ? m.group(1) : "unspecified";
    }

    /**
     * True when the build file applies the plugin through a version-catalog alias, e.g.
     * alias(libs.plugins.pitest) with pitest = { id = "info.solidsoft.pitest", ... } in
     * gradle/libs.versions.toml (looked for from the build file's directory upwards).
     */
    static boolean appliedViaCatalog(String text, Scope scope) {
        var entry = Pattern.compile(
            "(?m)^\\s*([A-Za-z0-9_.-]+)\\s*=\\s*(?:\\{[^}\\n]*\\bid\\s*=\\s*)?\"info\\.solidsoft\\.pitest[\":]");
        var m = entry.matcher(catalogText(scope));
        while (m.find()) {
            var accessor = "libs.plugins." + m.group(1).replaceAll("[-_]", ".");
            if (Pattern.compile(Pattern.quote(accessor) + "\\b").matcher(text).find()) return true;
        }
        return false;
    }

    /** The nearest gradle/libs.versions.toml from the build file's directory upwards, or "" if none. */
    static String catalogText(Scope scope) {
        Path dir = scope.target();
        for (int depth = 0; dir != null && depth <= MAX_PARENT_DEPTH; depth++, dir = dir.getParent()) {
            try {
                if (!dir.toRealPath().startsWith(scope.boundary())) break;
                var catalog = dir.resolve("gradle").resolve("libs.versions.toml");
                if (Files.isRegularFile(catalog)) return Files.readString(catalog);
            } catch (IOException e) {
                break;
            }
        }
        return "";
    }

    static boolean isMultiModuleGradle(Path projectRoot) throws IOException {
        for (var name : List.of("settings.gradle", "settings.gradle.kts")) {
            var p = projectRoot.resolve(name);
            if (Files.exists(p)) {
                var text = Files.readString(p);
                if (Pattern.compile("include\\s*[(\"']").matcher(text).find()) return true;
            }
        }
        return false;
    }

    static String statusOf(List<Map<String, Object>> checks, String id) {
        for (var c : checks) {
            if (id.equals(c.get("id"))) return (String) c.get("status");
        }
        return null;
    }

    // ── Marker file ────────────────────────────────────────────────────────────

    /**
     * Record that this project (or this module of it) is set up, so the skill can skip
     * Doctor next time. Best-effort: if it cannot be written the next run simply re-checks.
     * Never writes through a symlink.
     */
    static void markConfigured(Scope scope, String buildSystem, Map<String, Object> out) {
        var marker = scope.root().resolve(MARKER);
        try {
            if (Files.isSymbolicLink(marker)) return;
            var modules = new LinkedHashSet<String>();
            String existing = null, style = null;
            if (Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) > 65536) return;
                existing = Files.readString(marker);
                for (var line : existing.split("\\R")) {
                    if (line.startsWith("module=") && line.length() > 7) modules.add(line.substring(7));
                    if (line.startsWith("style=") && STYLES.contains(line.substring(6))) style = line.substring(6);
                }
                // A marker with no style line was written by a version that only had guided output.
                if (style == null) style = "guided";
            }
            if (scope.style() != null) style = scope.style();
            // No marker yet and nothing said otherwise: PiTest was configured before this skill
            // set anything up, so whoever configured it does not need the guided walkthrough.
            if (style == null) style = "expert";
            if (scope.module() != null) modules.add(scope.module());

            var sb = new StringBuilder("build_system=").append(buildSystem).append("\n");
            sb.append("style=").append(style).append("\n");
            for (var m : modules) sb.append("module=").append(m).append("\n");
            if (!sb.toString().equals(existing)) Files.writeString(marker, sb.toString());
            out.put("output_style", style);
        } catch (IOException | RuntimeException ignored) {
            // best-effort: absence just means the next run re-checks
        }
    }

    // ── XML helpers ────────────────────────────────────────────────────────────

    /** A pom never needs a DOCTYPE, so refuse one outright rather than try to neutralise it. */
    static Document parseXml(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(null);
        builder.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
        return builder.parse(path.toFile());
    }

    /** Describe a parse failure without repeating any text taken from the file. */
    static String describe(Exception e) {
        if (e instanceof SAXParseException s) {
            if (String.valueOf(s.getMessage()).contains("DOCTYPE"))
                return "it contains a DOCTYPE declaration, which is not allowed";
            return "not well-formed XML at line " + s.getLineNumber() + ", column " + s.getColumnNumber();
        }
        return "not well-formed XML";
    }

    /** Limit text that came from a build file to a short, version-safe character set before echoing it. */
    static String safe(String s) {
        if (s == null) return null;
        var t = s.length() > 40 ? s.substring(0, 40) : s;
        return t.replaceAll("[^A-Za-z0-9._${}+\\-]", "?");
    }

    static String ln(Node n) {
        var local = n.getLocalName();
        return local != null ? local : n.getNodeName();
    }

    static Element findChild(Element parent, String name) {
        var children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            var n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && name.equals(ln(n)))
                return (Element) n;
        }
        return null;
    }

    static List<Element> descendants(Element root, String name) {
        var result = new ArrayList<Element>();
        var all = root.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            var n = all.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && name.equals(ln(n)))
                result.add((Element) n);
        }
        return result;
    }

    static String text(Element e) {
        if (e == null) return null;
        var t = e.getTextContent();
        return (t != null && !t.isBlank()) ? t.strip() : null;
    }

    // ── Detection logic ────────────────────────────────────────────────────────

    static String detectJavaVersion(Element root) {
        var props = findChild(root, "properties");
        if (props == null) return null;
        for (var tag : List.of("maven.compiler.release", "maven.compiler.target",
                               "maven.compiler.source", "java.version")) {
            var v = text(findChild(props, tag));
            if (v != null) return normalizeJavaVersion(v);
        }
        return null;
    }

    static String normalizeJavaVersion(String raw) {
        var m = Pattern.compile("\\d{1,3}").matcher(raw);
        return m.find() ? m.group() : null;
    }

    /** JUnit 5 wins if it is present at all — projects migrating from JUnit 4 usually list both. */
    static String detectTestFramework(Element root) {
        var found = new HashSet<String>();
        for (var dep : descendants(root, "dependency")) {
            var gid = text(findChild(dep, "groupId"));
            var aid = text(findChild(dep, "artifactId"));
            if (aid == null) aid = "";
            if ("org.junit.jupiter".equals(gid) && aid.contains("junit-jupiter")) found.add("junit5");
            if ("org.springframework.boot".equals(gid) && "spring-boot-starter-test".equals(aid)) found.add("junit5");
            if ("junit".equals(gid) && "junit".equals(aid)) found.add("junit4");
            if ("org.testng".equals(gid)) found.add("testng");
            if ("org.spockframework".equals(gid)) found.add("spock");
        }
        for (var framework : List.of("junit5", "spock", "testng", "junit4")) {
            if (found.contains(framework)) return framework;
        }
        return "unknown";
    }

    static boolean isVersionAtLeast(String version, String minimum) {
        var vParts = version.split("\\.");
        var mParts = minimum.split("\\.");
        int len = Math.max(vParts.length, mParts.length);
        for (int i = 0; i < len; i++) {
            int v = i < vParts.length ? parseVersionPart(vParts[i]) : 0;
            int m = i < mParts.length ? parseVersionPart(mParts[i]) : 0;
            if (v > m) return true;
            if (v < m) return false;
        }
        return true;
    }

    static int parseVersionPart(String part) {
        try {
            return Integer.parseInt(part.replaceAll("[^0-9].*", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean detectKotlinMaven(Element root, Path projectRoot) throws IOException {
        for (var dep : descendants(root, "dependency")) {
            var gid = text(findChild(dep, "groupId"));
            var aid = text(findChild(dep, "artifactId"));
            if ("org.jetbrains.kotlin".equals(gid)) return true;
            if (aid != null && aid.startsWith("kotlin-")) return true;
        }
        for (var plugin : descendants(root, "plugin")) {
            if ("kotlin-maven-plugin".equals(text(findChild(plugin, "artifactId")))) return true;
        }
        return hasKotlinSources(projectRoot);
    }

    static boolean hasKotlinSources(Path projectRoot) throws IOException {
        var src = projectRoot.resolve("src");
        if (!Files.isDirectory(src)) return false;
        try (var walk = Files.walk(src)) {
            return walk.anyMatch(p -> p.toString().endsWith(".kt"));
        } catch (UncheckedIOException e) {
            return false;
        }
    }

    static boolean hasDefaultPackageClasses(Path projectRoot) throws IOException {
        var srcMain = projectRoot.resolve("src/main/java");
        if (!Files.isDirectory(srcMain)) return false;
        try (var stream = Files.list(srcMain)) {
            return stream.anyMatch(p -> p.toString().endsWith(".java") && Files.isRegularFile(p));
        }
    }

    static boolean detectSpring(Element root) {
        for (var dep : descendants(root, "dependency")) {
            var gid = text(findChild(dep, "groupId"));
            if (gid != null && gid.startsWith("org.springframework")) return true;
        }
        return false;
    }

    static boolean isMultiModule(Element root) {
        return findChild(root, "modules") != null;
    }

    static String detectPackaging(Element root) {
        var p = text(findChild(root, "packaging"));
        return p != null ? p : "jar";
    }

    // ── JSON output ────────────────────────────────────────────────────────────

    static Map<String, Object> check(String id, String status, String message) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("status", status);
        m.put("message", message);
        return m;
    }

    @SuppressWarnings("unchecked")
    static String toJson(Object obj, int indent) {
        var pad   = "  ".repeat(indent);
        var child = "  ".repeat(indent + 1);
        if (obj == null) return "null";
        if (obj instanceof Boolean || obj instanceof Number) return obj.toString();
        if (obj instanceof String s) return jsonStr(s);
        if (obj instanceof List<?> list) {
            if (list.isEmpty()) return "[]";
            var sb = new StringBuilder("[\n");
            for (int i = 0; i < list.size(); i++) {
                sb.append(child).append(toJson(list.get(i), indent + 1));
                if (i < list.size() - 1) sb.append(",");
                sb.append("\n");
            }
            return sb.append(pad).append("]").toString();
        }
        if (obj instanceof Map<?,?> map) {
            if (map.isEmpty()) return "{}";
            var sb = new StringBuilder("{\n");
            var entries = new ArrayList<>(map.entrySet());
            for (int i = 0; i < entries.size(); i++) {
                var e = (Map.Entry<Object, Object>) entries.get(i);
                sb.append(child).append(jsonStr(e.getKey().toString()))
                  .append(": ").append(toJson(e.getValue(), indent + 1));
                if (i < entries.size() - 1) sb.append(",");
                sb.append("\n");
            }
            return sb.append(pad).append("}").toString();
        }
        return jsonStr(obj.toString());
    }

    static String jsonStr(String s) {
        var sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"'  -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default   -> { if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
        }
        return sb.append("\"").toString();
    }
}
