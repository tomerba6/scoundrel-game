package com.tomer.scoundrel.runs;

import com.tomer.scoundrel.model.Status;
import com.tomer.scoundrel.rules.GameEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static com.tomer.scoundrel.runs.RunsTestData.monster;
import static com.tomer.scoundrel.runs.RunsTestData.potion;
import static com.tomer.scoundrel.runs.RunsTestData.result;
import static com.tomer.scoundrel.runs.RunsTestData.weapon;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Building a run's record from the events the engine reports. */
class RunRecorderTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-07-06T10:00:00Z"), ZoneOffset.UTC);

    // The counter's starting value means nothing, and the real one can be negative.
    private static final long COUNTER_START = -5_000_000_000L;

    private static long counterAfter(long seconds) {
        return COUNTER_START + TimeUnit.SECONDS.toNanos(seconds);
    }

    /** Every counter is tallied from the events observed, and the final outcome and score are kept. */
    @Test
    void talliesCountersFromEvents() {
        RunRecorder recorder = new RunRecorder(42L, "standard", FIXED, () -> 0L);
        recorder.observe(result(
                new GameEvent.MonsterDefeated(monster("JC", 11), true, 6),
                new GameEvent.WeaponDegraded(weapon(5), 11),
                new GameEvent.RoomDealt(List.of())));
        recorder.observe(result(
                new GameEvent.MonsterDefeated(monster("2S", 2), false, 2),
                new GameEvent.PotionUsed(potion(7), 5),
                new GameEvent.PotionUsed(potion(3), 0),
                new GameEvent.PotionWasted(potion(2)),
                new GameEvent.WeaponEquipped(weapon(5)),
                new GameEvent.RoomAvoided(List.of())));
        recorder.observe(result(new GameEvent.GameLost(-24)));

        RunRecord record = recorder.toRecord();
        assertEquals(2, record.monstersDefeated());
        assertEquals(8, record.damageTaken());
        assertEquals(2, record.potionsDrunk());
        assertEquals(5, record.healthHealed());
        assertEquals(1, record.potionsWasted());
        assertEquals(1, record.weaponsEquipped());
        assertEquals(1, record.roomsAvoided());
        assertEquals(Status.LOST, record.outcome());
        assertEquals(-24, record.score());
    }

    /** A win finishes the run and is recorded with its score. */
    @Test
    void winIsCapturedWithItsScore() {
        RunRecorder recorder = new RunRecorder(7L, "standard", FIXED, () -> 0L);
        recorder.observe(result(new GameEvent.GameWon(23)));
        assertTrue(recorder.isFinished());
        RunRecord record = recorder.toRecord();
        assertEquals(Status.WON, record.outcome());
        assertEquals(23, record.score());
    }

    /** Asking for the record before the run has ended throws IllegalStateException. */
    @Test
    void toRecordBeforeTheGameEndsThrows() {
        RunRecorder recorder = new RunRecorder(7L, "standard", FIXED, () -> 0L);
        recorder.observe(result(new GameEvent.PotionUsed(potion(5), 5)));
        assertFalse(recorder.isFinished());
        assertThrows(IllegalStateException.class, recorder::toRecord);
    }

    /** The record's end time comes from the clock, and its length from the elapsed-time counter. */
    @Test
    void theClockGivesTheEndTimeAndTheCounterTheLength() {
        Instant end = Instant.parse("2026-07-06T10:05:10Z");
        AtomicLong nanos = new AtomicLong(COUNTER_START);
        RunRecorder recorder = new RunRecorder(1L, "standard", Clock.fixed(end, ZoneOffset.UTC), nanos::get);
        nanos.set(counterAfter(310));
        recorder.observe(result(new GameEvent.GameWon(20)));
        RunRecord record = recorder.toRecord();
        assertEquals(end, record.endedAt());
        assertEquals(310, record.seconds());
    }

    /** Setting the clock back or forward during a run changes neither the live timer nor the recorded length. */
    @ParameterizedTest(name = "clock moved by {0} s")
    @ValueSource(longs = {-3600, 3600})
    void changingTheClockDuringARunDoesNotChangeItsLength(long shift) {
        Instant start = Instant.parse("2026-07-06T10:00:00Z");
        AtomicReference<Instant> now = new AtomicReference<>(start);
        InstantSource clock = now::get;
        AtomicLong nanos = new AtomicLong(COUNTER_START);
        RunRecorder recorder = new RunRecorder(1L, "standard", clock.withZone(ZoneOffset.UTC), nanos::get);

        // 75 seconds of play, with the clock moved along the way.
        Instant end = start.plusSeconds(75 + shift);
        now.set(end);
        nanos.set(counterAfter(75));

        assertEquals(75, recorder.elapsedSeconds());
        recorder.observe(result(new GameEvent.GameWon(20)));
        RunRecord record = recorder.toRecord();
        assertEquals(75, record.seconds());
        assertEquals(end, record.endedAt());
    }

    /** Elapsed time reads zero before the counter moves. */
    @Test
    void elapsedSecondsIsZeroAtTheStart() {
        RunRecorder recorder = new RunRecorder(1L, "standard", FIXED, () -> 0L);
        assertEquals(0, recorder.elapsedSeconds());
    }

    /** Elapsed time counts whole seconds from the start, rounded down, at each reading of the counter. */
    @Test
    void elapsedSecondsTracksTheCounterFromTheStart() {
        AtomicLong nanos = new AtomicLong(COUNTER_START);
        RunRecorder recorder = new RunRecorder(1L, "standard", FIXED, nanos::get);
        nanos.set(counterAfter(43) - 1);
        assertEquals(42, recorder.elapsedSeconds());
        nanos.set(counterAfter(187));
        assertEquals(187, recorder.elapsedSeconds());
    }

    /** The seed and mode id reach the record unchanged, a missing seed included. */
    @Test
    void seedAndRulesetIdPassThrough() {
        RunRecorder withSeed = new RunRecorder(42L, "standard", FIXED, () -> 0L);
        withSeed.observe(result(new GameEvent.GameWon(20)));
        assertEquals(42L, withSeed.toRecord().seed());
        assertEquals("standard", withSeed.toRecord().rulesetId());

        RunRecorder seedless = new RunRecorder(null, "standard", FIXED, () -> 0L);
        seedless.observe(result(new GameEvent.GameLost(-5)));
        assertNull(seedless.toRecord().seed());
    }
}
