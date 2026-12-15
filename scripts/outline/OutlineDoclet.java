// @file_purpose Javadoc doclet used by scripts/outline.py: prints a compact outline (line ranges, visibility, signature, summary comment) of Java files
// @keywords outline doclet javadoc java signatures comments records private members line ranges
// Not part of the app build or jar: scripts/outline.py compiles it on demand into build/outline-doclet/.
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.LineMap;
import com.sun.source.util.DocTrees;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import jdk.javadoc.doclet.Doclet;
import jdk.javadoc.doclet.DocletEnvironment;
import jdk.javadoc.doclet.Reporter;

import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.util.Elements;
import javax.lang.model.type.TypeMirror;
import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class OutlineDoclet implements Doclet {
    private DocTrees trees;
    private Elements elements;
    private final Map<CompilationUnitTree, String[]> sources = new HashMap<>();
    private int maxComment = 140;

    @Override public void init(Locale locale, Reporter reporter) {}
    @Override public String getName() { return "Outline"; }
    @Override public SourceVersion getSupportedSourceVersion() { return SourceVersion.latest(); }

    @Override public Set<? extends Option> getSupportedOptions() {
        return Set.of(new Option() {
            public int getArgumentCount() { return 1; }
            public String getDescription() { return "max comment length"; }
            public Kind getKind() { return Kind.STANDARD; }
            public List<String> getNames() { return List.of("-maxcomment"); }
            public String getParameters() { return "n"; }
            public boolean process(String o, List<String> args) { maxComment = Integer.parseInt(args.get(0)); return true; }
        });
    }

    @Override public boolean run(DocletEnvironment env) {
        trees = env.getDocTrees();
        elements = env.getElementUtils();
        List<TypeElement> tops = new ArrayList<>();
        for (Element e : env.getSpecifiedElements()) {
            if (e instanceof TypeElement t && t.getNestingKind() == NestingKind.TOP_LEVEL) tops.add(t);
            if (e instanceof PackageElement p)
                for (Element c : p.getEnclosedElements()) if (c instanceof TypeElement t && env.isIncluded(t)) tops.add(t);
        }
        tops.sort(Comparator.comparing(t -> t.getQualifiedName().toString()));
        String lastFile = null;
        for (TypeElement t : tops) {
            TreePath p = trees.getPath(t);
            if (p == null) continue;
            CompilationUnitTree cu = p.getCompilationUnit();
            String file = cu.getSourceFile().getName();
            if (!file.equals(lastFile)) {
                String[] src = src(cu);
                long bytes = cu.getSourceFile().toUri().getPath() == null ? 0 : new java.io.File(cu.getSourceFile().toUri()).length();
                System.out.printf(Locale.ROOT, "%s  (%d lines, %.1f KB)%n", file, src.length - (src.length > 0 && src[src.length - 1].isEmpty() ? 1 : 0), bytes / 1024.0);
                lastFile = file;
            }
            currentTop = t.getSimpleName().toString();
            if (t.getSuperclass() instanceof javax.lang.model.type.DeclaredType dt)
                currentTop += "|" + dt.asElement().getSimpleName();
            printType(env, t, 0);
            System.out.println();
        }
        return true;
    }

    private String[] src(CompilationUnitTree cu) {
        return sources.computeIfAbsent(cu, c -> {
            try { return c.getSourceFile().getCharContent(true).toString().split("\n", -1); }
            catch (IOException ex) { return new String[0]; }
        });
    }

    private int[] lines(Element e) {
        TreePath p = trees.getPath(e);
        if (p == null) return null;
        CompilationUnitTree cu = p.getCompilationUnit();
        SourcePositions sp = trees.getSourcePositions();
        long s = sp.getStartPosition(cu, p.getLeaf()), en = sp.getEndPosition(cu, p.getLeaf());
        LineMap lm = cu.getLineMap();
        if (s < 0) return null;
        if (en < 0) en = endOf(cu, (int) s);
        return new int[]{(int) lm.getLineNumber(s), (int) lm.getLineNumber(en)};
    }

    private final Map<CompilationUnitTree, String> texts = new HashMap<>();

    /** javadoc keeps no end positions: find the end by matching braces (skips strings, chars, comments). */
    private int endOf(CompilationUnitTree cu, int start) {
        String t = texts.computeIfAbsent(cu, c -> String.join("\n", src(c)));
        int depth = 0, paren = 0;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '/' && i + 1 < t.length() && t.charAt(i + 1) == '/') { i = t.indexOf('\n', i); if (i < 0) break; continue; }
            if (c == '/' && i + 1 < t.length() && t.charAt(i + 1) == '*') { i = t.indexOf("*/", i + 2) + 1; if (i <= 0) break; continue; }
            if (c == '"' && t.startsWith("\"\"\"", i)) { i = t.indexOf("\"\"\"", i + 3) + 2; if (i <= 1) break; continue; }
            if (c == '"' || c == '\'') { for (i++; i < t.length() && t.charAt(i) != c; i++) if (t.charAt(i) == '\\') i++; continue; }
            if (c == '(') paren++;
            else if (c == ')') paren--;
            else if (paren > 0 && depth == 0) continue;
            else if (c == ';' && depth == 0) return i;
            else if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return start;
    }

    private static final Pattern BANNER = Pattern.compile("^\\s*//\\s*={5,}\\s*$");

    private void printType(DocletEnvironment env, TypeElement t, int depth) {
        int[] ln = lines(t);
        String ind = "  ".repeat(depth);
        StringBuilder sig = new StringBuilder();
        sig.append(vis(t)).append(' ').append(mods(t)).append(kind(t)).append(' ').append(t.getSimpleName());
        if (t.getKind() == ElementKind.RECORD) {
            List<String> comps = new ArrayList<>();
            for (RecordComponentElement rc : t.getRecordComponents()) comps.add(rc.getSimpleName().toString());
            sig.append('(').append(String.join(", ", comps)).append(')');
        }
        if (t.getSuperclass() != null && t.getSuperclass().getKind() != javax.lang.model.type.TypeKind.NONE) {
            String sc = simple(t.getSuperclass());
            if (!sc.equals("Object") && !sc.startsWith("Record") && !sc.startsWith("Enum")) sig.append(" extends ").append(sc);
        }
        if (!t.getInterfaces().isEmpty()) {
            List<String> is = new ArrayList<>();
            for (TypeMirror m : t.getInterfaces()) is.add(simple(m));
            sig.append(t.getKind().isInterface() ? " extends " : " implements ").append(String.join(", ", is));
        }
        System.out.println(line(ln, ind, sig.toString(), comment(t)));
        List<String> fields = new ArrayList<>(), consts = new ArrayList<>(), enumC = new ArrayList<>();
        for (Element m : t.getEnclosedElements()) {
            if (!env.isIncluded(m) || elements.getOrigin(m) != Elements.Origin.EXPLICIT) continue;
            if (m.getKind() == ElementKind.FIELD) {
                Set<Modifier> md = m.getModifiers();
                (md.contains(Modifier.STATIC) && md.contains(Modifier.FINAL) ? consts : fields).add(m.getSimpleName().toString());
            } else if (m.getKind() == ElementKind.ENUM_CONSTANT) enumC.add(m.getSimpleName().toString());
        }
        String ind2 = ind + "  ";
        String pad = " ".repeat(10);
        if (!enumC.isEmpty()) System.out.println(pad + ind2 + "values: " + String.join(", ", enumC));
        if (!consts.isEmpty()) System.out.println(pad + ind2 + "constants: " + String.join(", ", consts));
        if (!fields.isEmpty() && t.getKind() != ElementKind.RECORD) System.out.println(pad + ind2 + "fields: " + String.join(", ", fields));

        // section banners inside the type body
        TreeMap<Integer, String> banners = new TreeMap<>();
        TreePath tp = trees.getPath(t);
        if (tp != null && ln != null) {
            String[] src = src(tp.getCompilationUnit());
            for (int i = ln[0]; i < ln[1] - 2 && i + 2 < src.length; i++) {
                if (BANNER.matcher(src[i]).matches() && BANNER.matcher(src[i + 2]).matches() && src[i + 1].trim().startsWith("//")) {
                    banners.put(i + 1, src[i + 1].trim().substring(2).trim());
                    i += 2;
                }
            }
        }
        List<Element> members = new ArrayList<>();
        for (Element m : t.getEnclosedElements()) {
            if (!env.isIncluded(m) || elements.getOrigin(m) != Elements.Origin.EXPLICIT) continue;
            ElementKind k = m.getKind();
            if (k == ElementKind.METHOD || k == ElementKind.CONSTRUCTOR || m instanceof TypeElement) {
                if (lines(m) != null) members.add(m);
            }
        }
        members.sort(Comparator.comparingInt(m -> lines(m)[0]));
        for (Element m : members) {
            int start = lines(m)[0];
            while (!banners.isEmpty() && banners.firstKey() < start) {
                Map.Entry<Integer, String> b = banners.pollFirstEntry();
                System.out.printf("%9d %s-- %s --%n", b.getKey(), ind2, b.getValue());
            }
            if (m instanceof TypeElement nt) { printType(env, nt, depth + 1); continue; }
            ExecutableElement ex = (ExecutableElement) m;
            StringBuilder s = new StringBuilder();
            s.append(vis(ex)).append(' ').append(mods(ex));
            s.append(ex.getKind() == ElementKind.CONSTRUCTOR ? t.getSimpleName() : ex.getSimpleName());
            List<String> ps = new ArrayList<>();
            for (VariableElement v : ex.getParameters()) ps.add(simple(v.asType()) + " " + v.getSimpleName());
            String params = String.join(", ", ps);
            if (params.length() > 70) {
                ps.clear();
                for (VariableElement v : ex.getParameters()) ps.add(v.getSimpleName().toString());
                params = String.join(", ", ps);
            }
            s.append('(').append(params).append(')');
            if (ex.getKind() == ElementKind.METHOD && ex.getReturnType().getKind() != javax.lang.model.type.TypeKind.VOID)
                s.append(" : ").append(simple(ex.getReturnType()));
            if (!ex.getThrownTypes().isEmpty()) s.append(" throws");
            System.out.println(line(lines(ex), ind2, s.toString(), comment(ex)));
        }
        for (Map.Entry<Integer, String> b : banners.entrySet())
            System.out.printf("%9d %s-- %s --%n", b.getKey(), ind2, b.getValue());
    }

    private String line(int[] ln, String ind, String sig, String comment) {
        String span = ln == null ? "?" : (ln[0] == ln[1] ? "" + ln[0] : ln[0] + "-" + ln[1]);
        return String.format("%9s %s%s%s", span, ind, sig, comment.isEmpty() ? "" : "  -- " + comment);
    }

    private static String vis(Element e) {
        Set<Modifier> m = e.getModifiers();
        if (m.contains(Modifier.PUBLIC)) return "+";
        if (m.contains(Modifier.PROTECTED)) return "#";
        if (m.contains(Modifier.PRIVATE)) return "-";
        return "~";
    }

    private static String mods(Element e) {
        StringBuilder b = new StringBuilder();
        Set<Modifier> m = e.getModifiers();
        if (m.contains(Modifier.STATIC) && !(e instanceof TypeElement t && t.getKind() != ElementKind.CLASS)) b.append("static ");
        if (m.contains(Modifier.ABSTRACT) && !(e.getEnclosingElement() != null && e.getEnclosingElement().getKind().isInterface()) && e.getKind() != ElementKind.INTERFACE) b.append("abstract ");
        if (m.contains(Modifier.SYNCHRONIZED)) b.append("synchronized ");
        if (m.contains(Modifier.SEALED)) b.append("sealed ");
        if (m.contains(Modifier.DEFAULT)) b.append("default ");
        return b.toString();
    }

    private static String kind(TypeElement t) {
        return switch (t.getKind()) {
            case INTERFACE -> "interface"; case ENUM -> "enum"; case RECORD -> "record";
            case ANNOTATION_TYPE -> "@interface"; default -> "class";
        };
    }

    private static final Pattern QUAL = Pattern.compile("\\b(?:[a-z_][\\w]*\\.)+(?=[A-Z])");
    private static final Pattern ANNO = Pattern.compile("@[\\w.]+(\\([^)]*\\))?\\s*");
    private static String currentTop;
    private static String simple(TypeMirror m) {
        String s = ANNO.matcher(m.toString()).replaceAll("");
        s = QUAL.matcher(s).replaceAll("");
        if (currentTop != null) s = s.replaceAll("\\b(?:" + currentTop + ")\\.(?=[A-Z])", "");
        // nested types of the own package: keep Outer.Inner as written
        return s;
    }

    /** Javadoc first sentence, else the // comment block directly above, else a flag. */
    private String comment(Element e) {
        DocCommentTree dc = trees.getDocCommentTree(e);
        if (dc != null && !dc.getFirstSentence().isEmpty()) {
            StringBuilder b = new StringBuilder();
            dc.getFirstSentence().forEach(b::append);
            String first = clean(b.toString());
            if (first.length() < 40) {
                StringBuilder f = new StringBuilder();
                dc.getFullBody().forEach(f::append);
                String full = clean(f.toString());
                if (full.length() > first.length()) first = full;
            }
            return clip(first);
        }
        TreePath p = trees.getPath(e);
        int[] ln = lines(e);
        if (p != null && ln != null) {
            String[] src = src(p.getCompilationUnit());
            int i = ln[0] - 2; // 0-based index of the line above
            // skip annotation lines that ctags/trees may count separately
            while (i >= 0 && src[i].trim().startsWith("@")) i--;
            List<String> parts = new ArrayList<>();
            while (i >= 0 && src[i].trim().startsWith("//") && !BANNER.matcher(src[i]).matches()) {
                parts.add(0, src[i].trim().replaceFirst("^//+\\s?", ""));
                i--;
            }
            if (!parts.isEmpty() && !parts.get(0).startsWith("@")) return "// " + clip(String.join(" ", parts));
            // trailing // comment on the declaration line
            String decl = src[ln[0] - 1];
            int c = decl.indexOf("// ");
            if (c > 0) return "// " + clip(decl.substring(c + 3).trim());
        }
        return "[no comment]";
    }

    private static String clean(String s) {
        s = s.replaceAll("\\{@(?:link|linkplain)\\s+#?([^}\\s]+)(?:\\s+[^}]*)?}", "$1");
        Matcher m = Pattern.compile("\\{@(?:code|literal|value)\\s*#?([^}]*)}").matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(m.group(1).replace('<', '\u2039').replace('>', '\u203a')));
        m.appendTail(out);
        s = out.toString().replaceAll("<[^>]+>", "").replace('\u2039', '<').replace('\u203a', '>');
        return s.replaceAll("\\s+", " ").trim();
    }

    private String clip(String s) {
        return s.length() <= maxComment ? s : s.substring(0, maxComment - 3) + "...";
    }
}
