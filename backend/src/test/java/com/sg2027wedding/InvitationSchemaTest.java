package com.sg2027wedding;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class InvitationSchemaTest {
    @Container
    static final PostgreSQLContainer database = new PostgreSQLContainer("postgres:16.15-bookworm")
            .withDatabaseName("sg_wedding")
            .withUsername("postgres")
            .withPassword("test-admin-only")
            .withInitScript("database-test-init.sql");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", database::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "sg_wedding");
        properties.add("spring.datasource.password", () -> "local-wedding-only");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;
    @TempDir Path importDirectory;

    private void transaction(Runnable work) {
        new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()))
                .executeWithoutResult(status -> work.run());
    }

    private UUID group(String label, int capacity) {
        return jdbc.queryForObject("INSERT INTO wedding.invitee_groups (label, invited_guest_count) VALUES (?, ?) RETURNING id",
                UUID.class, label, capacity);
    }

    private UUID invitee(UUID groupId, String name) {
        return jdbc.queryForObject("INSERT INTO wedding.invitees (invitee_group_id, full_name) VALUES (?, ?) RETURNING id",
                UUID.class, groupId, name);
    }

    private void saveRsvp(UUID groupId, String notes, String songs, Map<UUID, Boolean> responses) {
        transaction(() -> {
            jdbc.update("""
                INSERT INTO wedding.rsvps (invitee_group_id, allergy_dietary_notes, song_requests)
                VALUES (?, ?, ?)
                ON CONFLICT (invitee_group_id) DO UPDATE SET
                    allergy_dietary_notes = EXCLUDED.allergy_dietary_notes,
                    song_requests = EXCLUDED.song_requests,
                    submitted_at = EXCLUDED.submitted_at
                """, groupId, notes, songs);
            responses.forEach((id, attending) -> jdbc.update("""
                INSERT INTO wedding.rsvp_responses (invitee_id, invitee_group_id, welcome_party_attending, ceremony_reception_attending) VALUES (?, ?, false, ?)
                ON CONFLICT (invitee_id) DO UPDATE SET
                    invitee_group_id = EXCLUDED.invitee_group_id, ceremony_reception_attending = EXCLUDED.ceremony_reception_attending
                """, id, groupId, attending));
        });
    }

    private int count(String table, UUID groupId) {
        // Table names are fixed test constants, never guest input.
        return jdbc.queryForObject("SELECT count(*) FROM wedding." + table + " WHERE invitee_group_id = ?", Integer.class, groupId);
    }

    private void assertSqlState(String expected, Executable work) {
        Exception error = assertThrows(Exception.class, work);
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                assertEquals(expected, sql.getSQLState(), error.toString());
                return;
            }
        }
        fail("Expected PostgreSQL SQLSTATE " + expected + " but got " + error, error);
    }

    private String guestCsv(String label, int capacity, String... names) {
        String[] values = new String[8];
        values[0] = label;
        values[1] = Integer.toString(capacity);
        for (int i = 0; i < 6; i++) values[i + 2] = i < names.length ? names[i] : "";
        return "Group Label,Group Count,Member 1,Member 2,Member 3,Member 4,Member 5,Member 6\n"
                + Arrays.stream(values).map(value -> "\"" + value.replace("\"", "\"\"") + "\"").collect(Collectors.joining(",")) + "\n";
    }

    private void loadGuests(String csv) throws Exception {
        Path directory = Files.createTempDirectory(importDirectory, "batch-");
        Path input = directory.resolve("guests.csv");
        Path output = directory.resolve("load.sql");
        Files.writeString(input, csv);
        Path script = Path.of("..", "scripts", "load-invitees.py").toAbsolutePath().normalize();
        Process process = new ProcessBuilder("python3", script.toString(), input.toString(), "--output-sql", output.toString())
                .redirectErrorStream(true).start();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS), "CSV loader should finish promptly");
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        // Execute the actual generated SQL against PostgreSQL as the restricted
        // app role. No psql installation or Python database package is needed.
        try (Connection connection = jdbc.getDataSource().getConnection(); var statement = connection.createStatement()) {
            try {
                statement.execute(Files.readString(output));
            } catch (SQLException error) {
                statement.execute("ROLLBACK");
                throw error;
            }
        }
    }

    private UUID importedGroup(String label) {
        return jdbc.queryForObject("SELECT id FROM wedding.invitee_groups WHERE label = ?", UUID.class, label);
    }

    @Test
    void loadsTheSheetsActualColumnsAsOneGroupWithIndividualInvitees() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests("Names,Guest Count (increasing),Guest Count,Member 1,Member 2,Member 3,Member 4\n"
                + label + ",999,2,Alex,Sam,,\n");
        UUID group = importedGroup(label);
        assertEquals(2, jdbc.queryForObject("SELECT invited_guest_count FROM wedding.invitee_groups WHERE id = ?", Integer.class, group));
        assertEquals(List.of("Alex", "Sam"), jdbc.queryForList("SELECT full_name FROM wedding.invitees WHERE invitee_group_id = ? ORDER BY full_name", String.class, group));
        assertEquals(0, count("rsvps", group));
        assertEquals(0, count("rsvp_responses", group));
    }

    @Test
    void reimportsKeepIdsStableAndCanAddAnUnansweredGroupsMembers() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests(guestCsv(label, 2, "Alex", "Sam"));
        UUID group = importedGroup(label);
        List<UUID> originalIds = jdbc.queryForList("SELECT id FROM wedding.invitees WHERE invitee_group_id = ? ORDER BY full_name", UUID.class, group);
        loadGuests(guestCsv(label, 2, "Sam", "Alex"));
        assertEquals(group, importedGroup(label));
        assertEquals(originalIds, jdbc.queryForList("SELECT id FROM wedding.invitees WHERE invitee_group_id = ? ORDER BY full_name", UUID.class, group));
        loadGuests(guestCsv(label, 3, "Sam", "Alex", "Taylor"));
        assertEquals(3, count("invitees", group));
        assertEquals(3, jdbc.queryForObject("SELECT invited_guest_count FROM wedding.invitee_groups WHERE id = ?", Integer.class, group));
        assertEquals(originalIds, jdbc.queryForList("SELECT id FROM wedding.invitees WHERE invitee_group_id = ? AND full_name IN ('Alex', 'Sam') ORDER BY full_name", UUID.class, group));
    }

    @Test
    void loadsOptionalFifthAndSixthMembers() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests(guestCsv(label, 6, "One", "Two", "Three", "Four", "Five", "Six"));
        UUID group = importedGroup(label);
        assertEquals(6, count("invitees", group));
        assertTrue(jdbc.queryForList("SELECT full_name FROM wedding.invitees WHERE invitee_group_id = ?", String.class, group).containsAll(List.of("Five", "Six")));
    }

    @Test
    void importedIdenticalNamesRemainDistinctPeople() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests(guestCsv(label, 2, "Alex Smith", "Alex Smith"));
        UUID group = importedGroup(label);
        loadGuests(guestCsv(label, 2, "Alex Smith", "Alex Smith"));
        assertEquals(2, count("invitees", group));
    }

    @Test
    void importedRsvpAnswersSurviveRerunsAndMembershipChangesAreRejectedAtomically() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests(guestCsv(label, 2, "Alex", "Sam"));
        UUID group = importedGroup(label);
        UUID alex = jdbc.queryForObject("SELECT id FROM wedding.invitees WHERE invitee_group_id = ? AND full_name = 'Alex'", UUID.class, group);
        UUID sam = jdbc.queryForObject("SELECT id FROM wedding.invitees WHERE invitee_group_id = ? AND full_name = 'Sam'", UUID.class, group);
        saveRsvp(group, "Keep dietary notes", "Keep song requests", Map.of(alex, true, sam, false));
        loadGuests(guestCsv(label, 2, "Sam", "Alex"));
        assertTrue(jdbc.queryForObject("SELECT ceremony_reception_attending FROM wedding.rsvp_responses WHERE invitee_id = ?", Boolean.class, alex));
        assertFalse(jdbc.queryForObject("SELECT ceremony_reception_attending FROM wedding.rsvp_responses WHERE invitee_id = ?", Boolean.class, sam));
        assertEquals("Keep dietary notes", jdbc.queryForObject("SELECT allergy_dietary_notes FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, group));
        assertEquals("Keep song requests", jdbc.queryForObject("SELECT song_requests FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, group));

        String otherLabel = "CSV-" + UUID.randomUUID();
        String combined = guestCsv(otherLabel, 1, "New Guest")
                + guestCsv(label, 3, "Alex", "Sam", "Additional Guest").lines().skip(1).collect(Collectors.joining("\n")) + "\n";
        assertSqlState("P0001", () -> loadGuests(combined));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM wedding.invitee_groups WHERE label = ?", Integer.class, otherLabel));
        assertEquals(2, count("invitees", group));
        assertEquals(2, jdbc.queryForObject("SELECT invited_guest_count FROM wedding.invitee_groups WHERE id = ?", Integer.class, group));
    }

    @Test
    void importsNeverSilentlyRemoveOrRenameExistingInvitees() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        loadGuests(guestCsv(label, 2, "Alex", "Sam"));
        UUID group = importedGroup(label);
        assertSqlState("P0001", () -> loadGuests(guestCsv(label, 1, "Alex")));
        assertSqlState("P0001", () -> loadGuests(guestCsv(label, 2, "Alex", "Different Person")));
        assertEquals(2, count("invitees", group));
    }

    @Test
    void existingLabelsRequireTheirExplicitGroupIdInsteadOfCreatingDuplicateGroups() throws Exception {
        String label = "CSV-" + UUID.randomUUID();
        UUID existing = group(label, 1);
        assertSqlState("P0001", () -> loadGuests(guestCsv(label, 1, "Guest")));
        loadGuests("Group Label,Group Count,Member 1,Group ID\n" + label + ",1,Guest," + existing + "\n");
        assertEquals(existing, importedGroup(label));
        assertEquals(1, count("invitees", existing));
    }

    @Test
    void importedQuotesAndSqlLikeNamesAreStoredAsData() throws Exception {
        String label = "CSV O’Connor, " + UUID.randomUUID();
        String name = "Taylor'); DROP TABLE wedding.invitees; --\n\\! echo unsafe";
        loadGuests(guestCsv(label, 1, name));
        UUID group = importedGroup(label);
        assertEquals(name, jdbc.queryForObject("SELECT full_name FROM wedding.invitees WHERE invitee_group_id = ?", String.class, group));
        assertEquals("postgres", jdbc.queryForObject("SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'infrastructure_restore_probe'", String.class));
    }

    @Test
    void migratesFeatureTablesAsTheWeddingRoleWithoutChangingTheInfrastructureTable() {
        assertEquals(4, jdbc.queryForObject("""
            SELECT count(*) FROM pg_tables WHERE schemaname = 'wedding' AND tableowner = current_user
            AND tablename IN ('invitee_groups', 'invitees', 'rsvps', 'rsvp_responses')
            """, Integer.class));
        assertEquals("postgres", jdbc.queryForObject("SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'infrastructure_restore_probe'", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM wedding.flyway_schema_history WHERE version = '2' AND success", Integer.class));
        assertEquals(0, flyway.migrate().migrationsExecuted);
    }

    @Test
    void upgradesAnExistingV1DatabaseUsingOnlyTheApplicationRole() throws Exception {
        String upgradeUrl = database.getJdbcUrl().replace("/sg_wedding", "/sg_wedding_upgrade");
        try (var admin = DriverManager.getConnection(database.getJdbcUrl(), "postgres", "test-admin-only");
             var statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE sg_wedding_upgrade OWNER sg_wedding");
        }
        try (var admin = DriverManager.getConnection(upgradeUrl, "postgres", "test-admin-only");
             var statement = admin.createStatement()) {
            statement.execute("CREATE TABLE public.infrastructure_restore_probe (id integer PRIMARY KEY)");
        }
        Flyway oldVersion = Flyway.configure().dataSource(upgradeUrl, "sg_wedding", "local-wedding-only")
                .defaultSchema("wedding").schemas("wedding").target("1").cleanDisabled(true).load();
        assertEquals(1, oldVersion.migrate().migrationsExecuted);
        Flyway upgrade = Flyway.configure().dataSource(upgradeUrl, "sg_wedding", "local-wedding-only")
                .defaultSchema("wedding").schemas("wedding").cleanDisabled(true).load();
        assertEquals(3, upgrade.migrate().migrationsExecuted);
        upgrade.validate();
        assertEquals(0, upgrade.migrate().migrationsExecuted);
        try (var application = DriverManager.getConnection(upgradeUrl, "sg_wedding", "local-wedding-only");
             var statement = application.createStatement();
             var rows = statement.executeQuery("SELECT tableowner FROM pg_tables WHERE schemaname = 'public' AND tablename = 'infrastructure_restore_probe'")) {
            assertTrue(rows.next());
            assertEquals("postgres", rows.getString(1));
        }
    }

    @Test
    void upgradePreservesExistingRsvpsAndSeparatesEventAttendance() throws Exception {
        String url = database.getJdbcUrl().replace("/sg_wedding", "/sg_wedding_v2_upgrade");
        try (var admin = DriverManager.getConnection(database.getJdbcUrl(), "postgres", "test-admin-only"); var statement = admin.createStatement()) {
            statement.execute("CREATE DATABASE sg_wedding_v2_upgrade OWNER sg_wedding");
        }
        Flyway.configure().dataSource(url, "sg_wedding", "local-wedding-only")
                .defaultSchema("wedding").schemas("wedding").target("2").load().migrate();
        UUID group = UUID.randomUUID(), person = UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sg_wedding", "local-wedding-only")) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("INSERT INTO wedding.invitee_groups (id,label,invited_guest_count) VALUES ('" + group + "','Existing family',1)");
                statement.execute("INSERT INTO wedding.invitees (id,invitee_group_id,full_name) VALUES ('" + person + "','" + group + "','Existing guest')");
                statement.execute("INSERT INTO wedding.rsvps (invitee_group_id,allergy_dietary_notes,song_requests) VALUES ('" + group + "','Vegetarian','ABBA')");
                statement.execute("INSERT INTO wedding.rsvp_responses (invitee_id,invitee_group_id,attending) VALUES ('" + person + "','" + group + "',true)");
            }
            connection.commit();
        }
        assertEquals(2, Flyway.configure().dataSource(url, "sg_wedding", "local-wedding-only")
                .defaultSchema("wedding").schemas("wedding").load().migrate().migrationsExecuted);
        try (var connection = DriverManager.getConnection(url, "sg_wedding", "local-wedding-only");
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT welcome_party_attending, ceremony_reception_attending, allergy_dietary_notes, song_requests, revision FROM wedding.rsvp_responses JOIN wedding.rsvps USING(invitee_group_id)")) {
            assertTrue(rows.next()); assertFalse(rows.getBoolean(1)); assertTrue(rows.getBoolean(2));
            assertEquals("Vegetarian", rows.getString(3)); assertEquals("ABBA", rows.getString(4)); assertEquals(1, rows.getLong(5));
        }
    }

    @Test
    void storesOneGroupsSharedNotesAndSongsWithAnIndividualDecisionForEveryMember() {
        UUID group = group("Gasper Family", 3);
        UUID guy = invitee(group, "Guy Gasper");
        UUID sarah = invitee(group, "Sarah Eisenman");
        assertEquals(0, count("rsvps", group));
        saveRsvp(group, "Guy: peanut allergy. Sarah: vegetarian.", "Dancing Queen\nDon't Stop Me Now", Map.of(guy, true, sarah, false));

        assertEquals(1, count("rsvps", group));
        assertEquals(2, count("rsvp_responses", group));
        assertTrue(jdbc.queryForObject("SELECT ceremony_reception_attending FROM wedding.rsvp_responses WHERE invitee_id = ?", Boolean.class, guy));
        assertFalse(jdbc.queryForObject("SELECT ceremony_reception_attending FROM wedding.rsvp_responses WHERE invitee_id = ?", Boolean.class, sarah));
        assertEquals("Guy: peanut allergy. Sarah: vegetarian.", jdbc.queryForObject("SELECT allergy_dietary_notes FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, group));
        assertEquals("Dancing Queen\nDon't Stop Me Now", jdbc.queryForObject("SELECT song_requests FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, group));
        assertNotNull(jdbc.queryForObject("SELECT submitted_at FROM wedding.rsvps WHERE invitee_group_id = ?", java.sql.Timestamp.class, group));
    }

    @Test
    void recordsAWholeGroupDecliningAndAllowsAnAtomicResubmission() {
        UUID group = group("Family", 2);
        UUID first = invitee(group, "First Guest");
        UUID second = invitee(group, "Second Guest");
        saveRsvp(group, "", "", Map.of(first, false, second, false));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM wedding.rsvp_responses WHERE invitee_group_id = ? AND ceremony_reception_attending", Integer.class, group));
        assertEquals(1, count("rsvps", group));

        saveRsvp(group, "Vegetarian", "September", Map.of(first, true, second, true));
        assertEquals(1, count("rsvps", group));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM wedding.rsvp_responses WHERE invitee_group_id = ? AND ceremony_reception_attending", Integer.class, group));
        assertEquals("Vegetarian", jdbc.queryForObject("SELECT allergy_dietary_notes FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, group));
    }

    @Test
    void distinguishesPeopleWithTheSameNameUsingTheirIds() {
        UUID group = group("Two Alexes", 2);
        UUID first = invitee(group, "Alex Smith");
        UUID second = invitee(group, "Alex Smith");
        assertNotEquals(first, second);
        saveRsvp(group, "", "", Map.of(first, true, second, false));
        assertEquals(2, count("rsvp_responses", group));
    }

    @Test
    void rejectsEmptyLabelsNamesAndInvalidCapacity() {
        assertSqlState("23514", () -> group("   ", 1));
        assertSqlState("23514", () -> group("\t\n", 1));
        assertSqlState("23514", () -> group("Family", 0));
        UUID group = group("Family", 1);
        assertSqlState("23514", () -> invitee(group, "   "));
        assertSqlState("23503", () -> invitee(UUID.randomUUID(), "Unknown Group"));
    }

    @Test
    void rejectsMoreNamedInviteesThanTheGroupsCapacity() {
        UUID group = group("One place", 1);
        invitee(group, "First Guest");
        assertSqlState("23514", () -> invitee(group, "Extra Guest"));
        assertEquals(1, count("invitees", group));
    }

    @Test
    void rejectsReducingCapacityBelowExistingInvitees() {
        UUID group = group("Family", 3);
        invitee(group, "First Guest");
        invitee(group, "Second Guest");
        assertSqlState("23514", () -> jdbc.update("UPDATE wedding.invitee_groups SET invited_guest_count = 1 WHERE id = ?", group));
        assertEquals(3, jdbc.queryForObject("SELECT invited_guest_count FROM wedding.invitee_groups WHERE id = ?", Integer.class, group));
    }

    @Test
    void rejectsAPartialGroupSubmissionAndRollsBackAllItsWrites() {
        UUID group = group("Family", 2);
        UUID first = invitee(group, "First Guest");
        invitee(group, "Second Guest");
        assertSqlState("23514", () -> saveRsvp(group, "Should roll back", "Should roll back", Map.of(first, true)));
        assertEquals(0, count("rsvps", group));
        assertEquals(0, count("rsvp_responses", group));
    }

    @Test
    void rejectsASubmittedRsvpWithNoNamedInvitees() {
        UUID group = group("Names not entered yet", 2);
        assertSqlState("23514", () -> saveRsvp(group, "", "", Map.of()));
        assertEquals(0, count("rsvps", group));
    }

    @Test
    void cannotUseAnotherGroupsInviteeInAnRsvp() {
        UUID firstGroup = group("First Family", 1);
        invitee(firstGroup, "First Guest");
        UUID secondGroup = group("Second Family", 1);
        UUID otherGuest = invitee(secondGroup, "Other Guest");
        saveRsvp(secondGroup, "Other family's notes", "Other family's song", Map.of(otherGuest, true));
        assertSqlState("23503", () -> saveRsvp(firstGroup, "", "", Map.of(otherGuest, false)));
        assertEquals(0, count("rsvps", firstGroup));
        assertEquals(0, count("rsvp_responses", firstGroup));
        assertTrue(jdbc.queryForObject("SELECT ceremony_reception_attending FROM wedding.rsvp_responses WHERE invitee_id = ?", Boolean.class, otherGuest));
        assertEquals("Other family's notes", jdbc.queryForObject("SELECT allergy_dietary_notes FROM wedding.rsvps WHERE invitee_group_id = ?", String.class, secondGroup));
    }

    @Test
    void requiresOneExplicitDecisionPerInviteeAndOneRsvpPerGroup() {
        UUID group = group("Family", 1);
        UUID guest = invitee(group, "Guest");
        saveRsvp(group, "", "", Map.of(guest, true));
        assertSqlState("23505", () -> jdbc.update("INSERT INTO wedding.rsvps (invitee_group_id) VALUES (?)", group));
        assertSqlState("23505", () -> jdbc.update("INSERT INTO wedding.rsvp_responses (invitee_id, invitee_group_id, welcome_party_attending, ceremony_reception_attending) VALUES (?, ?, false, false)", guest, group));
        assertSqlState("23502", () -> jdbc.update("UPDATE wedding.rsvp_responses SET ceremony_reception_attending = NULL WHERE invitee_id = ?", guest));
    }

    @Test
    void addingAnInviteeToARespondedGroupRequiresTheirDecisionInTheSameTransaction() {
        UUID group = group("Family", 2);
        UUID first = invitee(group, "First Guest");
        saveRsvp(group, "", "", Map.of(first, true));
        assertSqlState("23514", () -> invitee(group, "Unanswered Guest"));
        assertEquals(1, count("invitees", group));
        transaction(() -> {
            UUID added = invitee(group, "Additional Guest");
            jdbc.update("INSERT INTO wedding.rsvp_responses (invitee_id, invitee_group_id, welcome_party_attending, ceremony_reception_attending) VALUES (?, ?, false, false)", added, group);
        });
        assertEquals(2, count("invitees", group));
        assertEquals(2, count("rsvp_responses", group));
    }

    @Test
    void cannotRemoveOnlyOneDecisionFromASubmittedRsvp() {
        UUID group = group("Family", 1);
        UUID guest = invitee(group, "Guest");
        saveRsvp(group, "", "", Map.of(guest, true));
        assertSqlState("23514", () -> jdbc.update("DELETE FROM wedding.rsvp_responses WHERE invitee_id = ?", guest));
        assertEquals(1, count("rsvp_responses", group));
        jdbc.update("DELETE FROM wedding.rsvps WHERE invitee_group_id = ?", group);
        assertEquals(0, count("rsvps", group));
        assertEquals(0, count("rsvp_responses", group));
        assertEquals(1, count("invitees", group));
    }

    @Test
    void deletingAGroupCleansUpOnlyItsOwnInviteesAndRsvp() {
        UUID group = group("Family to delete", 1);
        UUID guest = invitee(group, "Guest");
        saveRsvp(group, "", "", Map.of(guest, true));
        UUID retained = group("Other Family", 1);
        invitee(retained, "Other Guest");
        jdbc.update("DELETE FROM wedding.invitee_groups WHERE id = ?", group);
        assertEquals(0, count("invitees", group));
        assertEquals(0, count("rsvps", group));
        assertEquals(0, count("rsvp_responses", group));
        assertEquals(1, count("invitees", retained));
    }

    @ParameterizedTest
    @ValueSource(ints = {Connection.TRANSACTION_READ_COMMITTED, Connection.TRANSACTION_REPEATABLE_READ, Connection.TRANSACTION_SERIALIZABLE})
    void concurrentAdditionsCannotOverbookAGroup(int isolation) throws Exception {
        UUID group = group("Last place", 1);
        CountDownLatch bothInserted = new CountDownLatch(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> competingInsert(group, "First Guest", bothInserted, isolation));
            var second = executor.submit(() -> competingInsert(group, "Second Guest", bothInserted, isolation));
            var outcomes = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertEquals(1, outcomes.stream().filter("committed"::equals).count());
            String rejection = isolation == Connection.TRANSACTION_READ_COMMITTED ? "23514" : "40001";
            assertEquals(1, outcomes.stream().filter(rejection::equals).count(), outcomes.toString());
        }
        assertEquals(1, count("invitees", group));
    }

    private String competingInsert(UUID group, String name, CountDownLatch bothInserted, int isolation) throws Exception {
        try (Connection connection = jdbc.getDataSource().getConnection()) {
            connection.setTransactionIsolation(isolation);
            connection.setAutoCommit(false);
            try {
                try (var settings = connection.createStatement()) {
                    settings.execute("SET LOCAL lock_timeout = '8s'");
                }
                try (var insert = connection.prepareStatement("INSERT INTO wedding.invitees (invitee_group_id, full_name) VALUES (?, ?)")) {
                    insert.setObject(1, group);
                    insert.setString(2, name);
                    insert.executeUpdate();
                }
                bothInserted.countDown();
                assertTrue(bothInserted.await(10, TimeUnit.SECONDS));
                connection.commit();
                return "committed";
            } catch (SQLException error) {
                connection.rollback();
                return error.getSQLState();
            }
        }
    }
}
