// @file_purpose MCP round trip for the report tools (report_add, report_list, report_run, report_delete) including a rejected malicious report (ticket 2820)
// @keywords ReportMcpTest mcp tools call report_add report_run report_list report_delete rejected sqlite_master agent adds report
import com.fasterxml.jackson.databind.JsonNode;
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class ReportMcpTest extends McpServerTestBase {

    @Test
    void agentAddsListsRunsAndDeletesAReport() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x')");
            st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path, size_bytes) VALUES (10, 1, 1, 2, 'src/a.c', 42)");
        }
        String added = toolCallText("report_add", "{\"name\":\"by_source\",\"description\":\"Files of a source\","
            + "\"sql\":\"SELECT path, size_bytes FROM v_files WHERE source = :source\",\"params\":\"source\"}");
        assertTrue(added.contains("stored"), added);
        assertTrue(toolCallText("report_list", "{}").contains("by_source"));
        String ran = toolCallText("report_run", "{\"report\":\"by_source\",\"params\":\"{\\\"source\\\":\\\"src\\\"}\"}");
        assertTrue(ran.contains("src/a.c") && ran.contains("42"), ran);

        JsonNode bad = toolCallResult("report_add", "{\"name\":\"evil\",\"description\":\"d\","
            + "\"sql\":\"SELECT sql FROM sqlite_master\"}");
        String text = bad.path("content").get(0).path("text").asText();
        assertTrue(text.contains("Rejected"), text);
        assertFalse(toolCallText("report_list", "{}").contains("evil"));

        assertTrue(toolCallText("report_delete", "{\"report\":\"1\"}").contains("deleted"));
        assertTrue(toolCallText("report_list", "{}").contains("no reports"));
    }
}
