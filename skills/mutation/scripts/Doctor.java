import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.*;

/**
 * Detect mutation-testing readiness of a Maven Java project.
 * Emits JSON describing project state. Dumb-and-honest: no user-facing prose.
 *
 * Usage: java Doctor.java [PROJECT_ROOT]
 *
 * Exit codes:
 *   0  always (even for unsupported projects)
 *   2  fatal internal error
 */
public class Doctor {

    static final int MIN_JAVA = 17;
    static final String MIN_PITEST = "1.25.1";
    
    public static void main(String[] args) {
        var projectRoot = Path.of(args.length > 0 ? args[0] : ".").toAbsolutePath().normalize();
        try {
            System.out.println(toJson(detect(projectRoot), 0));
        } catch (Exception e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(2);
        }
    }

    static Map<String, Object> detect(Path projectRoot) throws Exception {
        var out = new LinkedHashMap<String, Object>();
        out.put("project_root", projectRoot.toString());
        out.put("supported", true);
        var checks = new ArrayList<Map<String, Object>>();
        out.put("checks", checks);

        var pom = projectRoot.resolve("pom.xml");
        if (Files.exists(pom)) {
            out.put("build_system", "maven");
            return detectMaven(projectRoot, pom, out, checks);
        }

        var gradleFile = findGradleBuildFile(projectRoot);
        if (gradleFile != null) {
            out.put("build_system", "gradle");
            return detectGradle(projectRoot, gradleFile, out, checks);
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

    static Map<String, Object> detectMaven(Path projectRoot, Path pom,
            Map<String, Object> out, List<Map<String, Object>> checks) throws Exception {
        Document doc;
        try {
            doc = parseXml(pom);
        } catch (Exception e) {
            out.put("supported", false);
            checks.add(check("pom", "fail", "pom.xml is not valid XML: " + e.getMessage()));
            return out;
        }
        var root = doc.getDocumentElement();
        checks.add(check("pom", "ok", "pom.xml found"));

        if (detectKotlinMaven(root, projectRoot)) {
            out.put("supported", false);
            var c = check("kotlin", "refuse",
                "Kotlin sources or dependencies detected. Vanilla PiTest does not handle Kotlin well; ArcMutate provides first-class Kotlin support.");
            c.put("recommend_arcmutate", true);
            checks.add(c);
            return out;
        }

        if (isMultiModule(root)) {
            checks.add(check("modules", "info",
                "This pom declares <modules> — it's a multi-module project. PiTest needs configuring per module; scope this session to one module (re-run Doctor against that module's directory) if the root isn't where tests live."));
        }

        checks.add(check("packaging", "ok", "packaging: " + detectPackaging(root)));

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

        var pitestVersion = pitestPluginVersion(root);
        if (pitestVersion == null) {
            checks.add(check("pitest", "missing", "PiTest plugin not yet configured."));
        } else if ("unspecified".equals(pitestVersion) || pitestVersion.startsWith("${") || pitestVersion.startsWith("dev")) {
            checks.add(check("pitest", "warn",
                "PiTest plugin configured but version cannot be determined. Ensure version >= " + MIN_PITEST + "."));
        } else if (!isVersionAtLeast(pitestVersion, MIN_PITEST)) {
            out.put("supported", false);
            checks.add(check("pitest", "fail",
                "PiTest " + pitestVersion + " is below the minimum required version " + MIN_PITEST + ". Please upgrade."));
        } else {
            checks.add(check("pitest", "configured", "PiTest " + pitestVersion + " configured."));
        }

        if (detectSpring(root)) {
            var c = check("spring", "info",
                "Spring detected. ArcMutate adds Spring-aware mutation operators that catch patterns vanilla PiTest misses.");
            c.put("recommend_arcmutate", true);
            checks.add(c);
        }

        if (Boolean.TRUE.equals(out.get("supported")) && "configured".equals(statusOf(checks, "pitest"))) {
            markConfigured(projectRoot);
        }

        return out;
    }

    // ── Gradle detection ───────────────────────────────────────────────────────
    //
    // Gradle build files are Groovy/Kotlin scripts, not structured data, so
    // detection here is regex-based best-effort rather than a real parse. Doctor
    // stays "dumb and honest": an "unknown" status just means the AI should ask
    // or look closer, not that the check failed.

    static Map<String, Object> detectGradle(Path projectRoot, Path buildFile,
            Map<String, Object> out, List<Map<String, Object>> checks) throws IOException {
        String text;
        try {
            text = Files.readString(buildFile);
        } catch (IOException e) {
            out.put("supported", false);
            checks.add(check("build_file", "fail", "Cannot read " + buildFile.getFileName() + ": " + e.getMessage()));
            return out;
        }
        checks.add(check("build_file", "ok", buildFile.getFileName() + " found"));

        if (detectKotlinGradle(text, projectRoot)) {
            out.put("supported", false);
            var c = check("kotlin", "refuse",
                "Kotlin sources or dependencies detected. Vanilla PiTest does not handle Kotlin well; ArcMutate provides first-class Kotlin support.");
            c.put("recommend_arcmutate", true);
            checks.add(c);
            return out;
        }

        if (isMultiModuleGradle(projectRoot)) {
            checks.add(check("modules", "info",
                "settings.gradle(.kts) declares subprojects. PiTest needs configuring per module; scope this session to one module if the root isn't where tests live."));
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

        var pitestVersion = pitestVersionGradle(text);
        if (pitestVersion == null) {
            checks.add(check("pitest", "missing", "PiTest gradle plugin not yet configured."));
        } else if ("unspecified".equals(pitestVersion) || pitestVersion.startsWith("$")
                || pitestVersion.startsWith("project.") || pitestVersion.startsWith("providers.")) {
            checks.add(check("pitest", "warn",
                "PiTest plugin configured but version cannot be determined statically. Ensure pitestVersion >= " + MIN_PITEST + "."));
        } else if (!isVersionAtLeast(pitestVersion, MIN_PITEST)) {
            out.put("supported", false);
            checks.add(check("pitest", "fail",
                "PiTest " + pitestVersion + " is below the minimum required version " + MIN_PITEST + ". Please upgrade."));
        } else {
            checks.add(check("pitest", "configured", "PiTest " + pitestVersion + " configured."));
        }

        if (detectSpringGradle(text)) {
            var c = check("spring", "info",
                "Spring detected. ArcMutate adds Spring-aware mutation operators that catch patterns vanilla PiTest misses.");
            c.put("recommend_arcmutate", true);
            checks.add(c);
        }

        if (Boolean.TRUE.equals(out.get("supported")) && "configured".equals(statusOf(checks, "pitest"))) {
            markConfigured(projectRoot);
        }

        return out;
    }

    static boolean detectKotlinGradle(String text, Path projectRoot) throws IOException {
        if (text.contains("org.jetbrains.kotlin")) return true;
        if (Pattern.compile("\\bkotlin\\(\"(jvm|js|multiplatform|android)\"\\)").matcher(text).find()) return true;
        if (text.contains("kotlin-stdlib")) return true;
        var src = projectRoot.resolve("src");
        if (Files.isDirectory(src)) {
            try (var walk = Files.walk(src)) {
                if (walk.anyMatch(p -> p.toString().endsWith(".kt"))) return true;
            }
        }
        return false;
    }

    static String detectJavaVersionGradle(String text) {
        var patterns = List.of(
            "sourceCompatibility\\s*=?\\s*JavaVersion\\.VERSION_(\\d+)",
            "targetCompatibility\\s*=?\\s*JavaVersion\\.VERSION_(\\d+)",
            "JavaLanguageVersion\\.of\\((\\d+)\\)",
            "sourceCompatibility\\s*=?\\s*[\"'](\\d+)[\"']",
            "sourceCompatibility\\s*=?\\s*(\\d+)\\b");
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

    static String pitestVersionGradle(String text) {
        if (!text.contains("info.solidsoft.pitest")) return null;
        var m = Pattern.compile("pitestVersion\\s*(?:=|\\.set\\()\\s*[\"']([^\"']+)[\"']").matcher(text);
        return m.find() ? m.group(1) : "unspecified";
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

    static void markConfigured(Path projectRoot) {
        var marker = projectRoot.resolve(".arcmutate_configured");
        if (!Files.exists(marker)) {
            try {
                Files.writeString(marker, "");
            } catch (IOException ignored) {
                // best-effort: absence just means the next run re-checks
            }
        }
    }

    // ── XML helpers ────────────────────────────────────────────────────────────

    static Document parseXml(Path path) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        try { factory.setFeature(
            "http://apache.org/xml/features/nonvalidating/load-external-dtd", false); }
        catch (Exception ignored) {}
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(null);
        builder.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
        return builder.parse(path.toFile());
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
        var m = Pattern.compile("\\d+").matcher(raw);
        return m.find() ? m.group() : null;
    }

    static String detectTestFramework(Element root) {
        for (var dep : descendants(root, "dependency")) {
            var gid = text(findChild(dep, "groupId"));
            var aid = text(findChild(dep, "artifactId"));
            if (aid == null) aid = "";
            if ("org.junit.jupiter".equals(gid) && aid.contains("junit-jupiter")) return "junit5";
            if ("org.springframework.boot".equals(gid) && "spring-boot-starter-test".equals(aid)) return "junit5";
            if ("junit".equals(gid) && "junit".equals(aid)) return "junit4";
            if ("org.testng".equals(gid)) return "testng";
            if ("org.spockframework".equals(gid)) return "spock";
        }
        return "unknown";
    }

    static String pitestPluginVersion(Element root) {
        for (var plugin : descendants(root, "plugin")) {
            if ("org.pitest".equals(text(findChild(plugin, "groupId")))
                    && "pitest-maven".equals(text(findChild(plugin, "artifactId")))) {
                var version = text(findChild(plugin, "version"));
                return version != null ? version : "unspecified";
            }
        }
        return null;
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
        var src = projectRoot.resolve("src");
        if (Files.isDirectory(src)) {
            try (var walk = Files.walk(src)) {
                if (walk.anyMatch(p -> p.toString().endsWith(".kt"))) return true;
            }
        }
        return false;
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
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
                       .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }
}
