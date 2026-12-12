package gavel.server.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit test (no database needed) for the small SQL script splitter in {@link Database}. The MySQL
 * driver runs one statement per call, so schema.sql must be cut correctly at each ";".
 */
@DisplayName("Database script splitting")
class DatabaseScriptTest {

	@Test
	@DisplayName("comment lines are dropped, even when they contain a semicolon")
	void commentsRemoved() {
		List<String> parts = Database.statements("-- intro; with a semicolon\nCREATE TABLE a (x INT);\n\n-- more\nDROP TABLE b;\n");
		assertEquals(List.of("CREATE TABLE a (x INT)", "DROP TABLE b"), parts);
	}

	@Test
	@DisplayName("the real schema.sql splits into the four CREATE TABLE statements")
	void realSchema() throws Exception {
		String schema = new String(Database.class.getResourceAsStream("/schema.sql").readAllBytes());
		List<String> parts = Database.statements(schema);
		assertEquals(4, parts.size());
		assertTrue(parts.stream().allMatch(p -> p.startsWith("CREATE TABLE IF NOT EXISTS")));
	}
}
