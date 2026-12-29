package com.tomer.scoundrel.runs;

import com.tomer.scoundrel.model.Status;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The run log file: appending, reading back tolerantly, and clearing to a backup. */
class RunLogTest {

    /** A fresh directory for each test, deleted afterwards. */
    @TempDir
    Path dir;

    private static RunRecord run(int score, String endedAt) {
        return new RunRecord(42L, "standard", score >= 0 ? Status.WON : Status.LOST,
                score, Instant.parse(endedAt), 60, 1, 2, 3, 4, 5, 6, 7);
    }

    /** Appending to a log in a missing directory creates the directories and the file. */
    @Test
    void appendCreatesMissingDirectoriesAndFile() {
        Path file = dir.resolve("nested").resolve("deeper").resolve("runs.log");
        RunLog log = new RunLog(file);
        RunRecord record = run(20, "2026-07-06T10:00:00Z");
        log.append(record);
        assertTrue(Files.exists(file));
        assertEquals(List.of(record), log.readAll());
    }

    /** Appended records read back in the order they were written. */
    @Test
    void appendsAccumulateInOrder() {
        RunLog log = new RunLog(dir.resolve("runs.log"));
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        RunRecord second = run(-12, "2026-07-06T11:00:00Z");
        RunRecord third = run(23, "2026-07-06T12:00:00Z");
        log.append(first);
        log.append(second);
        log.append(third);
        assertEquals(List.of(first, second, third), log.readAll());
    }

    /** A log that was never written reads as empty. */
    @Test
    void readingWithoutAFileIsEmpty() {
        assertEquals(List.of(), new RunLog(dir.resolve("never-written.log")).readAll());
    }

    /** Garbage and unknown-version lines are skipped, and the good records around them still read. */
    @Test
    void corruptLinesAreSkippedNotFatal() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord good = run(20, "2026-07-06T10:00:00Z");
        RunRecord alsoGood = run(7, "2026-07-06T11:00:00Z");
        Files.writeString(file, good.toLine() + "\n### corrupted ###\nv=9\tfuture=stuff\n"
                + alsoGood.toLine() + "\n");
        assertEquals(List.of(good, alsoGood), new RunLog(file).readAll());
    }

    /**
     * A byte that is not valid text loses only the run on its own line, whether it
     * lands in a number, in a mode name or in a key.
     */
    @ParameterizedTest(name = "after {0}")
    @ValueSource(strings = {"score=", "ruleset=stan", "monst"})
    void aDamagedByteLosesOnlyItsOwnLine(String before) throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        RunRecord last = run(9, "2026-07-06T12:00:00Z");
        writeWithADamagedMiddle(file, first, run(7, "2026-07-06T11:00:00Z"), last, before);
        assertEquals(List.of(first, last), new RunLog(file).readAll());
    }

    /** A run finished after the file was damaged is saved and reads back with the intact ones. */
    @Test
    void aRunAppendedToADamagedLogReadsBack() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        RunRecord last = run(9, "2026-07-06T12:00:00Z");
        writeWithADamagedMiddle(file, first, run(7, "2026-07-06T11:00:00Z"), last, "score=");
        RunLog log = new RunLog(file);
        RunRecord added = run(20, "2026-07-06T13:00:00Z");
        log.append(added);
        assertEquals(List.of(first, last, added), log.readAll());
    }

    /** A run finished after the log's last byte was damaged is saved on a line of its own. */
    @Test
    void aRunAppendedAfterADamagedLastByteIsNotLost() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        byte[] bytes = (first.toLine() + "\n" + run(7, "2026-07-06T11:00:00Z").toLine() + "\n")
                .getBytes(StandardCharsets.UTF_8);
        bytes[bytes.length - 1] = (byte) 0xFF;
        Files.write(file, bytes);
        RunLog log = new RunLog(file);
        RunRecord added = run(20, "2026-07-06T13:00:00Z");
        log.append(added);
        assertEquals(List.of(first, added), log.readAll());
    }

    /** A run finished after a crash left only the start of a line behind is saved on a line of its own. */
    @Test
    void aRunAppendedAfterABarelyStartedLineIsNotLost() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        // Cut inside the version: a longer leftover can still parse once the new run is joined to it.
        Files.writeString(file, first.toLine() + "\nv=1");
        RunLog log = new RunLog(file);
        RunRecord added = run(20, "2026-07-06T13:00:00Z");
        log.append(added);
        assertEquals(List.of(first, added), log.readAll());
    }

    /** When only the final line break is missing, the last run and the new one both read back. */
    @Test
    void aRunAppendedAfterAMissingLineBreakKeepsBoth() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord last = run(5, "2026-07-06T10:00:00Z");
        Files.writeString(file, last.toLine());
        RunLog log = new RunLog(file);
        RunRecord added = run(20, "2026-07-06T13:00:00Z");
        log.append(added);
        assertEquals(List.of(last, added), log.readAll());
    }

    /** Appending to an intact log writes only the new line, with no blank line before it. */
    @Test
    void appendingToAnIntactLogAddsNoBlankLine() throws Exception {
        Path file = dir.resolve("runs.log");
        RunLog log = new RunLog(file);
        RunRecord first = run(5, "2026-07-06T10:00:00Z");
        RunRecord second = run(9, "2026-07-06T11:00:00Z");
        log.append(first);
        log.append(second);
        assertEquals(first.toLine() + System.lineSeparator() + second.toLine() + System.lineSeparator(),
                Files.readString(file));
    }

    // Three runs, one per line; in the middle one, the byte after `before` is not valid UTF-8.
    private static void writeWithADamagedMiddle(Path file, RunRecord first, RunRecord middle,
                                                RunRecord last, String before) throws Exception {
        String head = first.toLine() + "\n";
        String line = middle.toLine();
        byte[] bytes = (head + line + "\n" + last.toLine() + "\n").getBytes(StandardCharsets.UTF_8);
        bytes[head.length() + line.indexOf(before) + before.length()] = (byte) 0xFF;
        Files.write(file, bytes);
    }

    /** Appending where the directory cannot be created throws UncheckedIOException. */
    @Test
    void unwritableLocationThrowsUncheckedIOExceptionForTheCallerToHandle() throws Exception {
        // The log's parent "directory" is actually a file, so createDirectories fails.
        Path blocker = dir.resolve("blocker");
        Files.createFile(blocker);
        RunLog log = new RunLog(blocker.resolve("runs.log"));
        assertThrows(UncheckedIOException.class, () -> log.append(run(20, "2026-07-06T10:00:00Z")));
    }

    /** Blank and whitespace-only lines are skipped. */
    @Test
    void blankAndWhitespaceOnlyLinesAreSkipped() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord a = run(5, "2026-07-06T10:00:00Z");
        RunRecord b = run(9, "2026-07-06T11:00:00Z");
        Files.writeString(file, a.toLine() + "\n\n   \n\t\n" + b.toLine() + "\n");
        assertEquals(List.of(a, b), new RunLog(file).readAll());
    }

    /** Reading a path that cannot be read, here a directory, throws UncheckedIOException. */
    @Test
    void readingAnUnreadablePathThrowsUncheckedIOException() throws Exception {
        // The "log" path is actually a directory, so it cannot be read as a file.
        Path asDir = dir.resolve("runs.log");
        Files.createDirectory(asDir);
        assertThrows(UncheckedIOException.class, () -> new RunLog(asDir).readAll());
    }

    /** A log with both Unix and Windows line endings reads every record. */
    @Test
    void mixedLineEndingsFromAnotherOsReadFine() throws Exception {
        Path file = dir.resolve("runs.log");
        RunRecord unixWritten = run(5, "2026-07-06T10:00:00Z");
        RunRecord windowsWritten = run(9, "2026-07-06T11:00:00Z");
        Files.writeString(file, unixWritten.toLine() + "\n" + windowsWritten.toLine() + "\r\n");
        assertEquals(List.of(unixWritten, windowsWritten), new RunLog(file).readAll());
    }

    /** Clearing empties the log and keeps its records in {@code runs.log.bak}. */
    @Test
    void clearMovesTheLogAsideToARecoverableBackupAndEmptiesIt() {
        Path file = dir.resolve("runs.log");
        RunLog log = new RunLog(file);
        RunRecord record = run(20, "2026-07-06T10:00:00Z");
        log.append(record);
        log.clear();
        assertEquals(List.of(), log.readAll());
        Path backup = dir.resolve("runs.log.bak");
        assertTrue(Files.exists(backup), "a backup must be kept");
        assertEquals(List.of(record), new RunLog(backup).readAll());
    }

    /** Clearing a log that does not exist does nothing. */
    @Test
    void clearWithoutAFileIsANoOp() {
        RunLog log = new RunLog(dir.resolve("runs.log"));
        log.clear();
        assertEquals(List.of(), log.readAll());
    }

    /** A second clear replaces the previous backup. */
    @Test
    void clearOverwritesAnyPriorBackup() {
        RunLog log = new RunLog(dir.resolve("runs.log"));
        log.append(run(5, "2026-07-06T10:00:00Z"));
        log.clear();
        RunRecord later = run(9, "2026-07-07T10:00:00Z");
        log.append(later);
        log.clear();
        assertEquals(List.of(later), new RunLog(dir.resolve("runs.log.bak")).readAll());
    }
}
