// @file_purpose Handwritten fixed helpers for the generated McpToolRegistrar: JSON schema builders and MCP argument extraction.
// @keywords McpToolSupport pSource oneOf addOptStr addOptStrOrArray addOptInt reqInt reqStr isInt inputSchema schema builders
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Fixed (command independent) helpers used by the generated {@link McpToolRegistrar}
 * (commands/mcp_tools.jtl): JSON schema builders and MCP argument extraction.
 * Imported statically by the generated file. Error text for missing parameters comes from
 * {@link McpToolRegistrar#needs(String)}, which stays generated because it depends on the defs.
 */
final class McpToolSupport {
    private McpToolSupport() {}

    // =========================================================================
    // JSON schema helpers
    // =========================================================================

    static ObjectNode tool(ObjectMapper m, String name, String description, ObjectNode inputSchema) {
        ObjectNode t = m.createObjectNode();
        t.put("name", name);
        t.put("description", description);
        t.set("inputSchema", inputSchema);
        return t;
    }

    static ObjectNode schema(ObjectMapper m, ArrayNode required, ObjectNode props) {
        ObjectNode s = m.createObjectNode();
        s.put("type", "object");
        s.set("properties", props);
        if (required != null && required.size() > 0) s.set("required", required);
        return s;
    }

    static ObjectNode p(ObjectMapper m, String name, String type, String description) {
        ObjectNode def = m.createObjectNode();
        def.put("type", type);
        def.put("description", description);
        ObjectNode wrapper = m.createObjectNode();
        wrapper.set(name, def);
        return wrapper;
    }

    static ObjectNode pSource(ObjectMapper m, String name, String description) {
        ObjectNode def = m.createObjectNode();
        ArrayNode oneOf = m.createArrayNode();
        ObjectNode strType = m.createObjectNode();
        strType.put("type", "string");
        ObjectNode arrType = m.createObjectNode();
        arrType.put("type", "array");
        ObjectNode items = m.createObjectNode();
        items.put("type", "string");
        arrType.set("items", items);
        oneOf.add(strType);
        oneOf.add(arrType);
        def.set("oneOf", oneOf);
        def.put("description", description);
        ObjectNode wrapper = m.createObjectNode();
        wrapper.set(name, def);
        return wrapper;
    }

    // =========================================================================
    // Extraction helpers
    // =========================================================================

    static void addOptStr(Map<String, String> flags, JsonNode params, String name) {
        JsonNode node = params.path(name);
        if (!node.isMissingNode() && !node.isNull()) {
            String val = node.asText();
            if (!val.isBlank()) flags.put(name, val);
        }
    }

    static void addOptStrOrArray(Map<String, String> flags, JsonNode params, String name) {
        JsonNode node = params.path(name);
        if (node.isMissingNode() || node.isNull()) return;
        if (node.isArray()) {
            List<String> values = new ArrayList<>();
            for (JsonNode elem : node) {
                String s = elem.asText().trim();
                if (!s.isEmpty()) values.add(s);
            }
            if (!values.isEmpty()) flags.put(name, String.join(",", values));
        } else {
            String val = node.asText();
            if (!val.isBlank()) flags.put(name, val);
        }
    }

    static void addOptInt(Map<String, String> flags, JsonNode params, String name) {
        JsonNode node = params.path(name);
        if (!node.isMissingNode() && !node.isNull())
            flags.put(name, String.valueOf(node.asInt()));
    }

    static void reqInt(Map<String, String> flags, JsonNode params, String name, String tool) {
        JsonNode node = params.path(name);
        if (node.isMissingNode() || node.isNull() || !isInt(node))
            throw new IllegalArgumentException(McpToolRegistrar.needs(tool));
        flags.put(name, String.valueOf(node.asInt()));
    }

    static void reqStr(Map<String, String> flags, JsonNode params, String name, String tool) {
        JsonNode node = params.path(name);
        if (node.isMissingNode() || node.isNull() || node.asText().isBlank())
            throw new IllegalArgumentException(McpToolRegistrar.needs(tool));
        flags.put(name, node.asText());
    }

    static boolean isInt(JsonNode node) {
        if (node.isIntegralNumber()) return true;
        if (!node.isTextual()) return false;
        try { Integer.parseInt(node.asText().trim()); return true; } catch (NumberFormatException e) { return false; }
    }
}
