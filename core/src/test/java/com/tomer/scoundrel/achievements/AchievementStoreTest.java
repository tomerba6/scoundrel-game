package com.tomer.scoundrel.achievements;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The unlocked-achievements file: appending, reading back deduped and
 * tolerant, and clearing to a backup.
 */
class AchievementStoreTest {

    /** A fresh directory for each test, deleted afterwards. */
    @TempDir
    Path dir;

    private static UnlockedAchievement unlock(String id, String earnedAt) {
        return new UnlockedAchievement(id, Instant.parse(earnedAt));
    }

    /** Appending to a store in a missing directory creates the directories and the file. */
    @Test
    void appendCreatesMissingDirectoriesAndFile() {
        Path file = dir.resolve("nested").resolve("achievements.log");
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement earned = unlock("first_blood", "2026-07-10T10:00:00Z");
        store.append(earned);
        assertTrue(Files.exists(file));
        assertEquals(List.of(earned), store.readAll());
    }

    /** Unlocks read back in the order they were written, and their ids make the unlocked set. */
    @Test
    void appendsAccumulateInOrder() {
        AchievementStore store = new AchievementStore(dir.resolve("achievements.log"));
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        UnlockedAchievement second = unlock("giant_slayer", "2026-07-10T10:05:00Z");
        store.append(first);
        store.append(second);
        assertEquals(List.of(first, second), store.readAll());
        assertEquals(Set.of("first_blood", "giant_slayer"), store.unlockedIds());
    }

    /** A store that was never written reads as empty, with nothing unlocked. */
    @Test
    void readingWithoutAFileIsEmpty() {
        AchievementStore store = new AchievementStore(dir.resolve("never-written.log"));
        assertEquals(List.of(), store.readAll());
        assertEquals(Set.of(), store.unlockedIds());
    }

    /** An id written twice reads back once, keeping the first earn written. */
    @Test
    void aRepeatedIdIsDedupedKeepingTheEarliestEarn() {
        AchievementStore store = new AchievementStore(dir.resolve("achievements.log"));
        UnlockedAchievement earliest = unlock("seasoned", "2026-07-10T10:00:00Z");
        store.append(earliest);
        store.append(unlock("seasoned", "2026-07-11T10:00:00Z"));
        assertEquals(List.of(earliest), store.readAll());
        assertEquals(Set.of("seasoned"), store.unlockedIds());
    }

    /** Garbage and unknown-version lines are skipped, and the good unlocks around them still read. */
    @Test
    void corruptLinesAreSkippedNotFatal() throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement good = unlock("first_blood", "2026-07-10T10:00:00Z");
        UnlockedAchievement alsoGood = unlock("speedrunner", "2026-07-10T10:01:00Z");
        Files.writeString(file, good.toLine() + "\n### corrupted ###\nv=9\tfuture=stuff\n"
                + alsoGood.toLine() + "\n");
        assertEquals(List.of(good, alsoGood), new AchievementStore(file).readAll());
    }

    /**
     * A byte that is not valid text loses only the unlock on its own line, whether
     * it lands in the id, in a key or in the date.
     */
    @ParameterizedTest(name = "after {0}")
    @ValueSource(strings = {"id=giant", "ear", "earned=2026"})
    void aDamagedByteLosesOnlyItsOwnLine(String before) throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        UnlockedAchievement last = unlock("speedrunner", "2026-07-10T10:02:00Z");
        writeWithADamagedMiddle(file, first, unlock("giant_slayer", "2026-07-10T10:01:00Z"), last, before);
        AchievementStore store = new AchievementStore(file);
        assertEquals(List.of(first, last), store.readAll());
        assertEquals(Set.of("first_blood", "speedrunner"), store.unlockedIds());
    }

    /** An unlock whose line was damaged can be earned again, and reads back with the intact ones. */
    @Test
    void anUnlockAppendedToADamagedStoreReadsBack() throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        UnlockedAchievement last = unlock("speedrunner", "2026-07-10T10:02:00Z");
        writeWithADamagedMiddle(file, first, unlock("giant_slayer", "2026-07-10T10:01:00Z"), last, "id=giant");
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement again = unlock("giant_slayer", "2026-07-11T10:00:00Z");
        store.append(again);
        assertEquals(List.of(first, last, again), store.readAll());
    }

    /** An unlock earned after the file's last byte was damaged is saved on a line of its own. */
    @Test
    void anUnlockAppendedAfterADamagedLastByteIsNotLost() throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        byte[] bytes = (first.toLine() + "\n" + unlock("giant_slayer", "2026-07-10T10:01:00Z").toLine() + "\n")
                .getBytes(StandardCharsets.UTF_8);
        bytes[bytes.length - 1] = (byte) 0xFF;
        Files.write(file, bytes);
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement added = unlock("speedrunner", "2026-07-11T10:00:00Z");
        store.append(added);
        assertEquals(List.of(first, added), store.readAll());
    }

    /** An unlock earned after a crash left only the start of a line behind is saved on a line of its own. */
    @Test
    void anUnlockAppendedAfterABarelyStartedLineIsNotLost() throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        // Cut inside the version: a longer leftover can still parse once the new unlock is joined to it.
        Files.writeString(file, first.toLine() + "\nv=1");
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement added = unlock("speedrunner", "2026-07-11T10:00:00Z");
        store.append(added);
        assertEquals(List.of(first, added), store.readAll());
    }

    /** When only the final line break is missing, the last unlock and the new one both read back. */
    @Test
    void anUnlockAppendedAfterAMissingLineBreakKeepsBoth() throws Exception {
        Path file = dir.resolve("achievements.log");
        UnlockedAchievement last = unlock("first_blood", "2026-07-10T10:00:00Z");
        Files.writeString(file, last.toLine());
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement added = unlock("speedrunner", "2026-07-11T10:00:00Z");
        store.append(added);
        assertEquals(List.of(last, added), store.readAll());
    }

    /** Appending to an intact store writes only the new line, with no blank line before it. */
    @Test
    void appendingToAnIntactStoreAddsNoBlankLine() throws Exception {
        Path file = dir.resolve("achievements.log");
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement first = unlock("first_blood", "2026-07-10T10:00:00Z");
        UnlockedAchievement second = unlock("speedrunner", "2026-07-11T10:00:00Z");
        store.append(first);
        store.append(second);
        assertEquals(first.toLine() + System.lineSeparator() + second.toLine() + System.lineSeparator(),
                Files.readString(file));
    }

    // Three unlocks, one per line; in the middle one, the byte after `before` is not valid UTF-8.
    private static void writeWithADamagedMiddle(Path file, UnlockedAchievement first,
                                                UnlockedAchievement middle, UnlockedAchievement last,
                                                String before) throws Exception {
        String head = first.toLine() + "\n";
        String line = middle.toLine();
        byte[] bytes = (head + line + "\n" + last.toLine() + "\n").getBytes(StandardCharsets.UTF_8);
        bytes[head.length() + line.indexOf(before) + before.length()] = (byte) 0xFF;
        Files.write(file, bytes);
    }

    /** Appending where the directory cannot be created throws UncheckedIOException. */
    @Test
    void unwritableLocationThrowsUncheckedIOExceptionForTheCallerToHandle() throws Exception {
        Path blocker = dir.resolve("blocker");
        Files.createFile(blocker);
        AchievementStore store = new AchievementStore(blocker.resolve("achievements.log"));
        assertThrows(UncheckedIOException.class,
                () -> store.append(unlock("first_blood", "2026-07-10T10:00:00Z")));
    }

    /** Reading a path that cannot be read, here a directory, throws UncheckedIOException. */
    @Test
    void readingAnUnreadablePathThrowsUncheckedIOException() throws Exception {
        // The store path is actually a directory, so it cannot be read as a file.
        Path asDir = dir.resolve("achievements.log");
        Files.createDirectory(asDir);
        assertThrows(UncheckedIOException.class, () -> new AchievementStore(asDir).readAll());
    }

    /** Clearing empties the store and keeps its unlocks in {@code achievements.log.bak}. */
    @Test
    void clearMovesTheLogAsideToARecoverableBackupAndEmptiesIt() {
        Path file = dir.resolve("achievements.log");
        AchievementStore store = new AchievementStore(file);
        UnlockedAchievement earned = unlock("first_blood", "2026-07-10T10:00:00Z");
        store.append(earned);
        store.clear();
        assertEquals(List.of(), store.readAll());
        assertEquals(Set.of(), store.unlockedIds());
        Path backup = dir.resolve("achievements.log.bak");
        assertTrue(Files.exists(backup), "a backup must be kept");
        assertEquals(List.of(earned), new AchievementStore(backup).readAll());
    }

    /** Clearing a store that does not exist does nothing. */
    @Test
    void clearWithoutAFileIsANoOp() {
        AchievementStore store = new AchievementStore(dir.resolve("achievements.log"));
        store.clear();
        assertEquals(List.of(), store.readAll());
    }

    /** A second clear replaces the previous backup. */
    @Test
    void clearOverwritesAnyPriorBackup() {
        AchievementStore store = new AchievementStore(dir.resolve("achievements.log"));
        store.append(unlock("first_blood", "2026-07-10T10:00:00Z"));
        store.clear();
        UnlockedAchievement later = unlock("speedrunner", "2026-07-11T10:00:00Z");
        store.append(later);
        store.clear();
        assertEquals(List.of(later),
                new AchievementStore(dir.resolve("achievements.log.bak")).readAll());
    }
}
