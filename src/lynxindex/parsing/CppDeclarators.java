// @file_purpose Declarator and signature reading of the C++ extractor: innermost declared name, function declarator, conversion operator, qualified name split, parameter types without names and defaults, return type text.
// @keywords CppDeclarators nameOf inner functionDeclarator conversionOperator splitName returnType params paramType operator_cast qualified_identifier trailing_return_type
package lynxindex.parsing;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Declarator and signature rules of {@link CppElementExtractor} (see there); a layer of the extraction walk. */
abstract class CppDeclarators extends CppDocComments {
    /** Declarator node types that name a function directly (the declarator child of a {@code function_declarator}). */
    private static final Set<String> NAMES = Set.of("identifier", "field_identifier", "qualified_identifier",
            "operator_name", "destructor_name", "template_function", "template_method");
    private static final Set<String> NOT_RETURN_TYPE = Set.of("storage_class_specifier", "ERROR", "comment",
            "attribute_specifier", "attribute_declaration", "ms_declspec_modifier", "ms_call_modifier",
            "virtual_function_specifier", "explicit_function_specifier", "alignas_qualifier");
    private static final Set<String> NOT_A_TYPE_QUALIFIER = Set.of("constexpr", "consteval", "constinit", "mutable",
            "thread_local");

    CppDeclarators(byte[] src, ParseDeadline deadline) {
        super(src, deadline);
    }


    // ===== declarators =====

    /** Next declarator inside a declarator, or null. */
    TsNode inner(TsNode d) {
        TsNode x = d.childByFieldName("declarator");
        if (x != null) {
            return x;
        }
        switch (d.type()) {
            case "parenthesized_declarator", "attributed_declarator", "reference_declarator",
                    "variadic_declarator", "pointer_declarator", "array_declarator" -> {
                TsNode last = null;
                for (TsNode c : d.namedChildren()) {
                    String t = c.type();
                    if (!t.equals("comment") && !t.equals("attribute_declaration")
                            && !t.equals("attribute_specifier") && !t.equals("type_qualifier")
                            && !t.equals("number_literal")) {
                        last = c;
                        break;
                    }
                }
                return last;
            }
            default -> { }
        }
        return null;
    }

    /** The declared identifier of a declarator (innermost), or null for abstract declarators. */
    TsNode nameOf(TsNode d) {
        TsNode cur = d;
        while (cur != null) {
            String t = cur.type();
            if (t.equals("identifier") || t.equals("field_identifier") || t.equals("type_identifier")) {
                return cur;
            }
            cur = inner(cur);
        }
        return null;
    }

    /** The function_declarator of a declaration whose declarator is a plain function name, or null. */
    TsNode functionDeclarator(TsNode decl) {
        for (TsNode c : decl.namedChildren()) {
            String t = c.type();
            if (t.equals("function_declarator") || t.equals("pointer_declarator") || t.equals("reference_declarator")
                    || t.equals("parenthesized_declarator") || t.equals("attributed_declarator")) {
                TsNode fd = functionDeclaratorIn(c);
                if (fd != null) {
                    return fd;
                }
            }
        }
        return null;
    }

    TsNode functionDeclaratorIn(TsNode d) {
        TsNode cur = d;
        while (cur != null) {
            if (cur.type().equals("function_declarator")) {
                TsNode x = cur.childByFieldName("declarator");
                if (x != null && NAMES.contains(x.type())) {
                    return cur;
                }
            }
            cur = inner(cur);
        }
        return null;
    }

    /** The {@code operator_cast} (conversion operator) of a declaration, possibly under a qualified name. */
    TsNode conversionOperator(TsNode decl) {
        for (TsNode c : decl.namedChildren()) {
            if (c.type().equals("operator_cast")) {
                return c;
            }
            if (c.type().equals("qualified_identifier")) {
                TsNode cur = c;
                while (cur != null && cur.type().equals("qualified_identifier")) {
                    cur = cur.childByFieldName("name");
                }
                if (cur != null && cur.type().equals("operator_cast")) {
                    return cur;
                }
            }
        }
        return null;
    }

    /** Source text of {@code n} with the bytes [cutFrom, cutTo) removed, whitespace collapsed. */
    String withoutRange(TsNode n, int cutFrom, int cutTo) {
        if (cutFrom < n.startByte() || cutTo > n.endByte()) {
            return collapse(text(n));
        }
        return collapse(text(n.startByte(), cutFrom) + text(cutTo, n.endByte()));
    }

    /** A function name split into its qualifier segments and the final name node. */
    record Name(List<String> qualifiers, TsNode last, boolean global) {}

    Name splitName(TsNode nameNode) {
        List<String> quals = new ArrayList<>();
        boolean global = false;
        TsNode cur = nameNode;
        while (cur.type().equals("qualified_identifier")) {
            TsNode scope = cur.childByFieldName("scope");
            if (scope != null) {
                quals.add(collapse(text(scope)));
            } else {
                global = quals.isEmpty(); // "::name": no scope child
            }
            TsNode next = cur.childByFieldName("name");
            if (next == null) {
                break;
            }
            cur = next;
        }
        if (quals.isEmpty() && nameNode.type().equals("qualified_identifier")) {
            global = collapse(text(nameNode)).startsWith("::");
        }
        return new Name(quals, cur, global);
    }

    String returnType(TsNode decl, TsNode fd, TsNode nameNode) {
        TsNode trailing = null;
        for (TsNode c : fd.namedChildren()) {
            if (c.type().equals("trailing_return_type")) {
                trailing = c;
            }
        }
        if (trailing != null) {
            String t = collapse(text(trailing));
            return t.startsWith("->") ? t.substring(2).trim() : t;
        }
        StringBuilder ret = new StringBuilder();
        TsNode firstDecl = null;
        for (TsNode c : decl.namedChildren()) {
            if (c.type().equals("function_declarator") || c.type().endsWith("_declarator")
                    || c.type().equals("operator_cast")) {
                firstDecl = c;
                break;
            }
            String t = c.type();
            if (NOT_RETURN_TYPE.contains(t) || t.equals("field_initializer_list") || t.equals("compound_statement")
                    || t.endsWith("_clause")) {
                continue;
            }
            if (t.equals("type_qualifier") && NOT_A_TYPE_QUALIFIER.contains(collapse(text(c)))) {
                continue;
            }
            ret.append(text(c)).append(' ');
        }
        if (firstDecl != null && nameNode != null && nameNode.startByte() >= firstDecl.startByte()
                && fd.endByte() <= firstDecl.endByte()) {
            ret.append(withoutRange(firstDecl, nameNode.startByte(), fd.endByte()));
        }
        return collapse(ret.toString());
    }

    String params(TsNode list) {
        List<String> ps = new ArrayList<>();
        int lastEnd = list.startByte() + 1;
        for (TsNode p : list.namedChildren()) {
            deadline.check();
            lastEnd = p.endByte();
            switch (p.type()) {
                case "parameter_declaration", "optional_parameter_declaration",
                        "variadic_parameter_declaration" -> ps.add(paramType(p));
                case "variadic_parameter" -> ps.add("...");
                default -> { }
            }
        }
        // a C variadic "..." is an anonymous token in this grammar: look at the text after the last parameter
        if (lastEnd < list.endByte() && text(lastEnd, list.endByte()).contains("...")) {
            ps.add("...");
        }
        return String.join(", ", ps);
    }

    /** Type of one parameter as written: parameter name and default argument removed. */
    String paramType(TsNode p) {
        int end = p.endByte();
        TsNode def = p.childByFieldName("default_value");
        if (def != null) {
            end = def.startByte();
        }
        TsNode d = p.childByFieldName("declarator");
        TsNode name = d == null ? null : nameOf(d);
        String s;
        if (name != null && name.endByte() <= end) {
            s = collapse(text(p.startByte(), name.startByte()) + text(name.endByte(), end));
        } else {
            s = collapse(text(p.startByte(), end));
        }
        if (def != null) {
            s = s.replaceAll("\\s*=\\s*$", "");
        }
        return s;
    }
}
