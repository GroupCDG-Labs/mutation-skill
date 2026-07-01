import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.*;

/**
 * Insert the PiTest Maven plugin block into pom.xml.
 *
 * Two modes:
 *   --plan    print a unified diff to stdout (no file changes)
 *   --apply   write the file (use ONLY after user has approved the diff)
 *
 * Usage:
 *   java PomEditor.java --plan  [PROJECT_ROOT]
 *   java PomEditor.java --apply [PROJECT_ROOT]
 *
 * Exit codes: 0 success, 2 error
 */
public class PomEditor {


    static Map<String,String> VERSIONS = Map.of(
        "pitest_maven", "1.25.3",
        "pitest_junit5_plugin", "1.2.3",
        "arcmutate", "0.0.6");

    public static void main(String[] args) {
        boolean plan = false, apply = false;
        String projectRootStr = ".";

        for (var arg : args) {
            switch (arg) {
                case "--plan"      -> plan = true;
                case "--apply"     -> apply = true;
                default            -> projectRootStr = arg;
            }
        }

        if (!plan && !apply) {
            System.err.println("ERROR: one of --plan or --apply is required");
            System.exit(2); return;
        }

        var projectRoot = Path.of(projectRootStr).toAbsolutePath().normalize();
        var pomPath     = projectRoot.resolve("pom.xml");

        if (!Files.exists(pomPath)) {
            System.err.println("ERROR: no pom.xml at " + pomPath);
            System.exit(2); return;
        }

        String pomText;
        try { pomText = Files.readString(pomPath); }
        catch (IOException e) {
            System.err.println("ERROR: cannot read pom.xml: " + e.getMessage());
            System.exit(2); return;
        }

        try {
            var doc = parseXml(pomPath);
            if (hasExistingPitest(doc.getDocumentElement())) {
                System.err.println(
                    "ERROR: pitest-maven plugin already configured. Manual upgrade required for v1.");
                System.exit(2); return;
            }
        } catch (Exception e) {
            System.err.println("ERROR: pom.xml is not valid XML: " + e.getMessage());
            System.exit(2); return;
        }

        String newText;
        try { newText = insertIntoPom(pomText); }
        catch (Exception e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(2); return;
        }

        if (plan) {
            System.out.print(unifiedDiff(
                splitLines(pomText), splitLines(newText),
                "pom.xml", "pom.xml (proposed)"));
        } else {
            try {
                Files.writeString(pomPath, newText);
                System.out.println("Wrote " + pomPath);
            } catch (IOException e) {
                System.err.println("ERROR: cannot write pom.xml: " + e.getMessage());
                System.exit(2);
            }
        }
    }

    // ── POM insertion ──────────────────────────────────────────────────────────

    record Insertion(String mode, int lineIndex, String indent) {}

    static Insertion findInsertion(String pomText) {
        var lines = splitLines(pomText);

        int buildOpen = -1, buildClose = -1;
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            if (line.matches(".*<build\\b.*") && !line.contains("<build/>")) {
                buildOpen = i; break;
            }
        }
        if (buildOpen >= 0) {
            int depth = 0;
            for (int j = buildOpen; j < lines.size(); j++) {
                depth += countMatches(lines.get(j), "<build\\b");
                depth -= countMatches(lines.get(j), "</build\\s*>");
                if (depth == 0 && lines.get(j).matches(".*</build\\s*>.*")) {
                    buildClose = j; break;
                }
            }
        }

        if (buildOpen >= 0 && buildClose >= 0) {
            int pluginsOpen = -1, pluginsClose = -1;
            for (int k = buildOpen; k <= buildClose; k++) {
                var line = lines.get(k);
                if (pluginsOpen < 0 && line.matches(".*<plugins\\b.*") && !line.contains("<plugins/>"))
                    pluginsOpen = k;
                if (pluginsOpen >= 0 && line.matches(".*</plugins\\s*>.*")) {
                    pluginsClose = k; break;
                }
            }
            if (pluginsOpen >= 0 && pluginsClose >= 0) {
                return new Insertion("append_to_plugins", pluginsClose,
                    leadingWs(lines.get(pluginsClose)) + "    ");
            }
            return new Insertion("create_plugins_in_build", buildClose,
                leadingWs(lines.get(buildClose)) + "    ");
        }

        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).matches(".*</project\\s*>.*"))
                return new Insertion("create_build_in_project", i,
                    leadingWs(lines.get(i)) + "    ");
        }

        throw new RuntimeException("pom.xml has no </project> closing tag — file appears malformed");
    }

    static String insertIntoPom(String pomText) {
        var ins   = findInsertion(pomText);
        var lines = new ArrayList<>(splitLines(pomText));

        switch (ins.mode()) {
            case "append_to_plugins" -> {
                lines.addAll(ins.lineIndex(), buildPitestPluginLines(ins.indent()));
            }
            case "create_plugins_in_build" -> {
                var outerIndent = ins.indent().length() >= 4
                    ? ins.indent().substring(0, ins.indent().length() - 4) : "";
                var wrapped = new ArrayList<String>();
                wrapped.add(outerIndent + "<plugins>");
                wrapped.addAll(buildPitestPluginLines(ins.indent()));
                wrapped.add(outerIndent + "</plugins>");
                lines.addAll(ins.lineIndex(), wrapped);
            }
            case "create_build_in_project" -> {
                var pluginIndent = ins.indent() + "    ";
                var pluginBlockIndent = ins.indent() + "        ";
                var wrapped = new ArrayList<String>();
                wrapped.add(ins.indent() + "<build>");
                wrapped.add(pluginIndent + "<plugins>");
                wrapped.addAll(buildPitestPluginLines(pluginBlockIndent));
                wrapped.add(pluginIndent + "</plugins>");
                wrapped.add(ins.indent() + "</build>");
                lines.addAll(ins.lineIndex(), wrapped);
            }
        }

        var result = String.join("\n", lines);
        if (pomText.endsWith("\n") && !result.endsWith("\n")) result += "\n";
        return result;
    }

    static List<String> buildPitestPluginLines(String ind) {
        var v = VERSIONS;
        var sb = new StringBuilder();
        sb.append(ind).append("<plugin>\n");
        sb.append(ind).append("    <groupId>org.pitest</groupId>\n");
        sb.append(ind).append("    <artifactId>pitest-maven</artifactId>\n");
        sb.append(ind).append("    <version>").append(v.get("pitest_maven")).append("</version>\n");
        sb.append(ind).append("    <dependencies>\n");
        sb.append(ind).append("        <dependency>\n");
        sb.append(ind).append("            <groupId>org.pitest</groupId>\n");
        sb.append(ind).append("            <artifactId>pitest-junit5-plugin</artifactId>\n");
        sb.append(ind).append("            <version>").append(v.get("pitest_junit5_plugin")).append("</version>\n");
        sb.append(ind).append("        </dependency>");
        
        sb.append("\n");

        sb.append(ind).append("        <dependency>\n");
        sb.append(ind).append("            <groupId>com.arcmutate</groupId>\n");
        sb.append(ind).append("            <artifactId>pitest-agent-plugin</artifactId>\n");
        sb.append(ind).append("            <version>").append(v.get("arcmutate")).append("</version>\n");
        sb.append(ind).append("        </dependency>");
       
        sb.append("\n");
        sb.append(ind).append("    </dependencies>\n");
        sb.append(ind).append("</plugin>");
        return new ArrayList<>(Arrays.asList(sb.toString().split("\n", -1)));
    }

    // ── Unified diff ───────────────────────────────────────────────────────────

    static String unifiedDiff(List<String> a, List<String> b, String fromFile, String toFile) {
        var edits = lcsEdits(a, b);
        var hunks = buildHunks(edits, 3);
        if (hunks.isEmpty()) return "";

        var sb = new StringBuilder();
        sb.append("--- ").append(fromFile).append("\n");
        sb.append("+++ ").append(toFile).append("\n");

        for (var hunk : hunks) {
            int oldLen = 0, newLen = 0, oldStart = Integer.MAX_VALUE, newStart = Integer.MAX_VALUE;
            for (var e : hunk) {
                if (e[0] != 2 && e[1] >= 0) { oldLen++; oldStart = Math.min(oldStart, e[1]); }
                if (e[0] != 1 && e[2] >= 0) { newLen++; newStart = Math.min(newStart, e[2]); }
            }
            sb.append(String.format("@@ -%d,%d +%d,%d @@%n",
                oldStart + 1, oldLen, newStart + 1, newLen));
            for (var e : hunk) {
                var prefix   = e[0] == 0 ? " " : e[0] == 1 ? "-" : "+";
                var lineList = e[0] == 2 ? b : a;
                var lineIdx  = e[0] == 2 ? e[2] : e[1];
                sb.append(prefix).append(lineList.get(lineIdx)).append("\n");
            }
        }
        return sb.toString();
    }

    /** Returns list of [type, oldIdx, newIdx]: 0=equal 1=delete 2=insert */
    static List<int[]> lcsEdits(List<String> a, List<String> b) {
        int m = a.size(), n = b.size();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = m - 1; i >= 0; i--)
            for (int j = n - 1; j >= 0; j--)
                dp[i][j] = a.get(i).equals(b.get(j))
                    ? dp[i+1][j+1] + 1
                    : Math.max(dp[i+1][j], dp[i][j+1]);

        var edits = new ArrayList<int[]>();
        int i = 0, j = 0;
        while (i < m || j < n) {
            if (i < m && j < n && a.get(i).equals(b.get(j))) {
                edits.add(new int[]{0, i, j}); i++; j++;
            } else if (j < n && (i >= m || dp[i][j+1] >= dp[i+1][j])) {
                edits.add(new int[]{2, -1, j}); j++;
            } else {
                edits.add(new int[]{1, i, -1}); i++;
            }
        }
        return edits;
    }

    static List<List<int[]>> buildHunks(List<int[]> edits, int ctx) {
        var changed = new ArrayList<Integer>();
        for (int i = 0; i < edits.size(); i++)
            if (edits.get(i)[0] != 0) changed.add(i);
        if (changed.isEmpty()) return List.of();

        var ranges = new ArrayList<int[]>();
        int s = Math.max(0, changed.get(0) - ctx);
        int e = Math.min(edits.size() - 1, changed.get(0) + ctx);
        for (int k = 1; k < changed.size(); k++) {
            int next    = changed.get(k);
            int nextEnd = Math.min(edits.size() - 1, next + ctx);
            if (next - e > ctx * 2 + 1) { ranges.add(new int[]{s, e}); s = Math.max(0, next - ctx); }
            e = nextEnd;
        }
        ranges.add(new int[]{s, e});

        var hunks = new ArrayList<List<int[]>>();
        for (var r : ranges) hunks.add(edits.subList(r[0], r[1] + 1));
        return hunks;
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

    static String text(Element e) {
        if (e == null) return null;
        var t = e.getTextContent();
        return (t != null && !t.isBlank()) ? t.strip() : null;
    }

    static boolean hasExistingPitest(Element root) {
        var all = root.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            var n = all.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && "plugin".equals(ln(n))) {
                var plugin = (Element) n;
                if ("org.pitest".equals(text(findChild(plugin, "groupId")))
                        && "pitest-maven".equals(text(findChild(plugin, "artifactId"))))
                    return true;
            }
        }
        return false;
    }

    // ── Utilities ──────────────────────────────────────────────────────────────

    static List<String> splitLines(String text) {
        return new ArrayList<>(Arrays.asList(text.split("\n", -1)));
    }

    static int countMatches(String line, String regex) {
        var m = Pattern.compile(regex).matcher(line);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    static String leadingWs(String line) {
        var m = Pattern.compile("^\\s*").matcher(line);
        return m.find() ? m.group() : "";
    }
}
