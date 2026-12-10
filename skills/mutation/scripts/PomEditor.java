import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;
import org.xml.sax.*;

/**
 * Insert the PiTest Maven plugin block into a single-module pom.xml.
 *
 * Two modes:
 *   --plan    print a unified diff to stdout and the pom's sha256 to stderr (no file changes)
 *   --apply   write the file (use ONLY after the user has approved the diff). Requires the
 *             sha256 printed by --plan, so what gets written is exactly what was shown.
 *
 * Usage:
 *   java PomEditor.java --plan  [PROJECT_ROOT]
 *   java PomEditor.java --apply --expect-sha256 <HASH> [PROJECT_ROOT]
 *
 * The plugin is only ever inserted at project/build/plugins. The result is re-parsed and
 * checked before anything is printed or written; if the check fails nothing is written.
 *
 * Exit codes: 0 success, 2 error
 */
public class PomEditor {

    static Map<String,String> VERSIONS = Map.of(
        "pitest_maven", "1.25.3",
        "pitest_junit5_plugin", "1.2.3",
        "arcmutate", "0.0.7");

    /** A failure with a message that is safe to show as-is. */
    static class Fail extends RuntimeException {
        Fail(String message) { super(message); }
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Fail f) {
            System.err.println("ERROR: " + f.getMessage());
            System.exit(2);
        } catch (Exception e) {
            System.err.println("ERROR: unexpected failure (" + e.getClass().getSimpleName() + "); nothing was written");
            System.exit(2);
        }
    }

    static void run(String[] args) throws Exception {
        boolean plan = false, apply = false;
        String projectRootStr = ".";
        String expected = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--plan"  -> plan = true;
                case "--apply" -> apply = true;
                case "--expect-sha256" -> {
                    if (i + 1 >= args.length) throw new Fail("--expect-sha256 needs a value");
                    expected = args[++i];
                }
                default -> {
                    if (args[i].startsWith("--")) throw new Fail("unknown option " + args[i]);
                    projectRootStr = args[i];
                }
            }
        }

        if (plan == apply) throw new Fail("exactly one of --plan or --apply is required");
        if (apply && expected == null)
            throw new Fail("--apply requires --expect-sha256 <hash> (the pom-sha256 value printed by --plan)");

        var projectRoot = Path.of(projectRootStr).toAbsolutePath().normalize();
        var pomPath     = projectRoot.resolve("pom.xml");
        if (!Files.isRegularFile(pomPath)) throw new Fail("no pom.xml at " + pomPath);

        byte[] bytes;
        try { bytes = Files.readAllBytes(pomPath); }
        catch (IOException e) { throw new Fail("cannot read pom.xml"); }

        var charset = declaredCharset(bytes);
        var pomText = decode(bytes, charset);
        var sha     = sha256(bytes);

        Document doc;
        try { doc = parseXml(bytes); }
        catch (Exception e) { throw new Fail("pom.xml cannot be parsed: " + describe(e)); }

        if (pitestCount(doc.getDocumentElement()) > 0)
            throw new Fail("pitest-maven plugin already configured. Manual upgrade required for v1.");

        var newText = insertIntoPom(pomText);
        validate(newText, charset);

        if (plan) {
            System.out.print(unifiedDiff(
                splitLines(pomText), splitLines(newText),
                "pom.xml", "pom.xml (proposed)"));
            System.out.flush();
            System.err.println("pom-sha256: " + sha);
            return;
        }

        if (!expected.equalsIgnoreCase(sha))
            throw new Fail("pom.xml has changed since the plan was shown (sha256 mismatch). Run --plan again and show the new diff.");

        try { writeAtomically(pomPath, newText.getBytes(charset)); }
        catch (IOException e) { throw new Fail("cannot write pom.xml"); }
        System.out.println("Wrote " + pomPath);
    }

    // ── Reading and writing ────────────────────────────────────────────────────

    /** The encoding named in the XML declaration, or UTF-8 when there is none. */
    static Charset declaredCharset(byte[] bytes) {
        var head = new String(bytes, 0, Math.min(bytes.length, 200), StandardCharsets.ISO_8859_1);
        var m = Pattern.compile("<\\?xml[^>]*?encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']").matcher(head);
        if (!m.find()) return StandardCharsets.UTF_8;
        try { return Charset.forName(m.group(1)); }
        catch (Exception e) { throw new Fail("pom.xml declares an encoding this tool cannot handle; edit it by hand"); }
    }

    static String decode(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new Fail("pom.xml is not valid " + charset.name() + "; edit it by hand");
        }
    }

    static String sha256(byte[] bytes) throws Exception {
        var sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /** Write via a temp file in the same directory so a failure never leaves a half-written pom. */
    static void writeAtomically(Path pomPath, byte[] content) throws IOException {
        var target = pomPath.toRealPath();
        var tmp = Files.createTempFile(target.getParent(), "pom", ".tmp");
        try {
            Files.write(tmp, content);
            try { Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(target)); }
            catch (UnsupportedOperationException | IOException ignored) { /* non-POSIX file system */ }
            try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // ── POM insertion ──────────────────────────────────────────────────────────

    /** One element tag in the pom text. start/end are character offsets; depth 1 is the root. */
    record Tag(String name, boolean close, boolean selfClosing, int start, int end, int depth, String path) {}

    enum Mode { APPEND_TO_PLUGINS, CREATE_PLUGINS_IN_BUILD, CREATE_BUILD_IN_PROJECT }

    record Insertion(Mode mode, int closeTagStart, String indentUnit) {}

    /**
     * Find every element tag with its exact offset, skipping comments, CDATA and processing
     * instructions. The text has already been accepted by a real XML parser, so this only
     * has to locate tags, not validate them.
     */
    static List<Tag> scanTags(String s) {
        var tags  = new ArrayList<Tag>();
        var stack = new ArrayDeque<String>();
        int i = 0, n = s.length();
        while (true) {
            int lt = s.indexOf('<', i);
            if (lt < 0) break;
            if (s.startsWith("<!--", lt))      { i = skipPast(s, "-->", lt + 4); continue; }
            if (s.startsWith("<![CDATA[", lt)) { i = skipPast(s, "]]>", lt + 9); continue; }
            if (s.startsWith("<?", lt))        { i = skipPast(s, "?>",  lt + 2); continue; }
            if (s.startsWith("<!", lt))
                throw new Fail("pom.xml contains a DOCTYPE or similar declaration; edit it by hand");

            boolean close = s.startsWith("</", lt);
            int nameStart = lt + (close ? 2 : 1);
            int j = nameStart;
            while (j < n && !Character.isWhitespace(s.charAt(j)) && s.charAt(j) != '>' && s.charAt(j) != '/') j++;
            var name = s.substring(nameStart, j);
            int colon = name.indexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);

            char quote = 0;
            for (; j < n; j++) {
                char c = s.charAt(j);
                if (quote != 0)                  { if (c == quote) quote = 0; }
                else if (c == '"' || c == '\'')  quote = c;
                else if (c == '>')               break;
            }
            if (j >= n) throw new Fail("pom.xml has an unterminated tag; edit it by hand");
            boolean selfClosing = !close && s.charAt(j - 1) == '/';

            if (close) {
                if (stack.isEmpty()) throw new Fail("pom.xml has an unbalanced closing tag; edit it by hand");
                tags.add(new Tag(name, true, false, lt, j + 1, stack.size(), String.join("/", stack)));
                stack.removeLast();
            } else {
                stack.addLast(name);
                tags.add(new Tag(name, false, selfClosing, lt, j + 1, stack.size(), String.join("/", stack)));
                if (selfClosing) stack.removeLast();
            }
            i = j + 1;
        }
        return tags;
    }

    static int skipPast(String s, String terminator, int from) {
        int idx = s.indexOf(terminator, from);
        if (idx < 0) throw new Fail("pom.xml has an unterminated comment or section; edit it by hand");
        return idx + terminator.length();
    }

    /** Only the top-level project/build/plugins is ever a target — never a profile or pluginManagement. */
    static Insertion findInsertion(String pomText) {
        var tags = scanTags(pomText);
        Tag projectClose = null, buildClose = null, pluginsClose = null;
        for (var tag : tags) {
            boolean build   = tag.path().equals("project/build");
            boolean plugins = tag.path().equals("project/build/plugins");
            if (tag.selfClosing() && (build || plugins))
                throw new Fail("pom.xml has a self-closing <" + (build ? "build" : "plugins")
                    + "/> element. Expand it to an open/close pair, or edit the pom by hand.");
            if (!tag.close()) continue;
            if (plugins && pluginsClose == null)                      pluginsClose = tag;
            if (build && buildClose == null)                          buildClose = tag;
            if (tag.path().equals("project") && projectClose == null) projectClose = tag;
        }
        if (projectClose == null)
            throw new Fail("pom.xml root element is not <project>; edit it by hand");

        var unit = indentUnit(pomText, tags);
        if (pluginsClose != null) return new Insertion(Mode.APPEND_TO_PLUGINS, pluginsClose.start(), unit);
        if (buildClose != null)   return new Insertion(Mode.CREATE_PLUGINS_IN_BUILD, buildClose.start(), unit);
        return new Insertion(Mode.CREATE_BUILD_IN_PROJECT, projectClose.start(), unit);
    }

    /** One level of indentation as this pom writes it: how far <project>'s children sit from <project>. */
    static String indentUnit(String pomText, List<Tag> tags) {
        String rootIndent = null;
        for (var tag : tags) {
            if (tag.close()) continue;
            var prefix = linePrefix(pomText, tag.start());
            if (tag.depth() == 1) { rootIndent = prefix.isBlank() ? prefix : ""; continue; }
            if (tag.depth() == 2 && rootIndent != null && prefix.isBlank()
                    && prefix.length() > rootIndent.length() && prefix.startsWith(rootIndent)) {
                return prefix.substring(rootIndent.length());
            }
        }
        return "    ";
    }

    /** The text between the start of the line and the given offset. */
    static String linePrefix(String text, int pos) {
        return text.substring(text.lastIndexOf('\n', pos - 1) + 1, pos);
    }

    static String insertIntoPom(String pomText) {
        var ins  = findInsertion(pomText);
        var eol  = pomText.contains("\r\n") ? "\r\n" : "\n";
        var unit = ins.indentUnit();
        int pos  = ins.closeTagStart();

        var prefix      = linePrefix(pomText, pos);
        boolean ownLine = prefix.isBlank();
        var closeIndent = ownLine ? prefix : leadingWs(prefix);
        var inner       = closeIndent + unit;

        var block = new ArrayList<String>();
        switch (ins.mode()) {
            case APPEND_TO_PLUGINS -> block.addAll(buildPitestPluginLines(inner, unit));
            case CREATE_PLUGINS_IN_BUILD -> {
                block.add(inner + "<plugins>");
                block.addAll(buildPitestPluginLines(inner + unit, unit));
                block.add(inner + "</plugins>");
            }
            case CREATE_BUILD_IN_PROJECT -> {
                block.add(inner + "<build>");
                block.add(inner + unit + "<plugins>");
                block.addAll(buildPitestPluginLines(inner + unit + unit, unit));
                block.add(inner + unit + "</plugins>");
                block.add(inner + "</build>");
            }
        }

        // Closing tag on its own line: put the block on the lines above it.
        // Closing tag sharing a line with other markup: break the line just before it.
        if (ownLine) {
            int lineStart = pos - prefix.length();
            return pomText.substring(0, lineStart) + String.join(eol, block) + eol + pomText.substring(lineStart);
        }
        return pomText.substring(0, pos) + eol + String.join(eol, block) + eol + closeIndent + pomText.substring(pos);
    }

    static List<String> buildPitestPluginLines(String ind, String unit) {
        var v  = VERSIONS;
        var i1 = ind + unit;
        var i2 = i1 + unit;
        var i3 = i2 + unit;
        return List.of(
            ind + "<plugin>",
            i1  + "<groupId>org.pitest</groupId>",
            i1  + "<artifactId>pitest-maven</artifactId>",
            i1  + "<version>" + v.get("pitest_maven") + "</version>",
            i1  + "<dependencies>",
            i2  + "<dependency>",
            i3  + "<groupId>org.pitest</groupId>",
            i3  + "<artifactId>pitest-junit5-plugin</artifactId>",
            i3  + "<version>" + v.get("pitest_junit5_plugin") + "</version>",
            i2  + "</dependency>",
            i2  + "<dependency>",
            i3  + "<groupId>com.arcmutate</groupId>",
            i3  + "<artifactId>pitest-agent-plugin</artifactId>",
            i3  + "<version>" + v.get("arcmutate") + "</version>",
            i2  + "</dependency>",
            i1  + "</dependencies>",
            ind + "</plugin>");
    }

    /**
     * Re-parse the proposed pom with a real XML parser and confirm there is exactly one
     * pitest-maven plugin and that it sits at project/build/plugins. Anything else is refused.
     */
    static void validate(String newText, Charset charset) {
        Document doc;
        try { doc = parseXml(newText.getBytes(charset)); }
        catch (Exception e) {
            throw new Fail("the proposed pom.xml would not be well-formed; nothing was written. Edit the pom by hand.");
        }
        var root = doc.getDocumentElement();
        var all  = root.getElementsByTagName("*");
        boolean placed = false;
        for (int i = 0; i < all.getLength(); i++) {
            var n = all.item(i);
            if (isPitestPlugin(n)) placed = "project/build/plugins".equals(pathTo(n.getParentNode()));
        }
        if (pitestCount(root) != 1 || !placed)
            throw new Fail("could not place the plugin at project/build/plugins safely; nothing was written. Edit the pom by hand.");
    }

    /** Slash-separated local names from the document element down to the given node. */
    static String pathTo(Node node) {
        var parts = new ArrayDeque<String>();
        for (Node n = node; n != null && n.getNodeType() == Node.ELEMENT_NODE; n = n.getParentNode())
            parts.addFirst(ln(n));
        return String.join("/", parts);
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
            sb.append("@@ -").append(oldStart + 1).append(",").append(oldLen)
              .append(" +").append(newStart + 1).append(",").append(newLen).append(" @@\n");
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

    /** A pom never needs a DOCTYPE, so refuse one outright rather than try to neutralise it. */
    static Document parseXml(byte[] bytes) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(null);
        builder.setEntityResolver((pub, sys) -> new InputSource(new StringReader("")));
        return builder.parse(new ByteArrayInputStream(bytes));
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

    static boolean isPitestPlugin(Node n) {
        if (n.getNodeType() != Node.ELEMENT_NODE || !"plugin".equals(ln(n))) return false;
        var plugin = (Element) n;
        return "org.pitest".equals(text(findChild(plugin, "groupId")))
            && "pitest-maven".equals(text(findChild(plugin, "artifactId")));
    }

    static int pitestCount(Element root) {
        var all = root.getElementsByTagName("*");
        int count = 0;
        for (int i = 0; i < all.getLength(); i++)
            if (isPitestPlugin(all.item(i))) count++;
        return count;
    }

    // ── Utilities ──────────────────────────────────────────────────────────────

    /** Split for display in the diff; line endings are dropped so CRLF files diff cleanly. */
    static List<String> splitLines(String text) {
        return new ArrayList<>(Arrays.asList(text.split("\r?\n", -1)));
    }

    static String leadingWs(String line) {
        var m = Pattern.compile("^[ \\t]*").matcher(line);
        return m.find() ? m.group() : "";
    }
}
