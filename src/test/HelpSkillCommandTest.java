// @file_purpose Tests for help --skill true: SKILL.md served byte-identical, plain help unchanged
// @keywords help skill SKILL.md lynx-search HelpCommand byte-identical agent-skill
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class HelpSkillCommandTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private byte[] run(String... args) throws Exception {
        if (Database.isInitialized()) Database.close();   // several runs in one test
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        LynxIndexCLI cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos, true), false));
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toByteArray();
    }

    @Test
    void helpSkillTrue_isByteIdenticalToSkillFile() throws Exception {
        byte[] expected = Files.readAllBytes(Path.of("skills/lynx-search/SKILL.md"));
        assertArrayEquals(expected, run("help --skill true"));
    }

    @Test
    void helpReportsTrue_isByteIdenticalToReportsGuide() throws Exception {
        byte[] expected = Files.readAllBytes(Path.of("docs/reports.md"));
        assertArrayEquals(expected, run("help --reports true"));
    }

    @Test
    void helpPlain_stillShowsCommandOverview() throws Exception {
        String out = new String(run("help"), java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(out.contains("name: lynx-search"));
        assertFalse(out.isBlank());
    }

    @Test
    void helpSkillFalse_isQuickReference() throws Exception {
        String out = new String(run("help --skill false"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(out.startsWith("LYNX_INDEX QUICK REFERENCE"));
    }

    // Ticket 3310: the details moved out of the skill are reachable as help topics.
    @Test
    void helpTopic_servesEachSectionOfTheTopicsFile() throws Exception {
        String file = Files.readString(Path.of("docs/help_topics.md"));
        for (String topic : java.util.List.of("problems", "limits", "exact-text", "structure", "results", "uids", "migration")) {
            assertTrue(file.contains("\n## " + topic + "\n"), topic);
            String out = new String(run("help --topic " + topic), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(out.startsWith("## " + topic + "\n"), topic + ": " + out);
            assertFalse(out.substring(3).contains("\n## "), topic + " must stop at the next section");
        }
    }

    @Test
    void helpTopic_unknownNameListsTopics() throws Exception {
        String out = new String(run("help --topic nope"), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(out.contains("Unknown help topic") && out.contains("problems") && out.contains("migration"), out);
    }

    @Test
    void skillPointsToEveryTopic_andStaysUnder12KB() throws Exception {
        String skill = Files.readString(Path.of("skills/lynx-search/SKILL.md"));
        assertTrue(skill.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 12 * 1000, "skill must stay under 12 KB");
        for (String topic : java.util.List.of("problems", "limits", "exact-text", "structure", "results", "uids", "migration")) {
            assertTrue(skill.contains("topic=\"" + topic + "\""), "skill must point to topic " + topic);
        }
    }
}
