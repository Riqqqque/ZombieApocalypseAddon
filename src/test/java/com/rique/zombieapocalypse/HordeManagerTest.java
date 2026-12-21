package com.rique.zombieapocalypse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HordeManagerTest {

    @Test
    void scheduledHordesRespectNightOnlyModeAndGracePeriod() {
        assertTrue(HordeManager.isScheduledHordeBlocked(false, 10, 0, false));
        assertTrue(HordeManager.isScheduledHordeBlocked(true, 0, 10, false));
        assertTrue(HordeManager.isScheduledHordeBlocked(true, 9, 10, false));
        assertFalse(HordeManager.isScheduledHordeBlocked(true, 10, 10, false));
        assertFalse(HordeManager.isScheduledHordeBlocked(true, 0, 0, false));
    }

    @Test
    void abilitiesCanUnlockDuringEventsBeforeTheirStartDay() {
        // Off unless the main switch is on.
        assertFalse(HordeManager.isAbilityActive(false, 60, 50, true, true));
        // Before the start day: only during an event, and only with the option on.
        assertFalse(HordeManager.isAbilityActive(true, 10, 50, false, true));
        assertFalse(HordeManager.isAbilityActive(true, 10, 50, true, false));
        assertTrue(HordeManager.isAbilityActive(true, 10, 50, true, true));
        // From the start day on: always.
        assertTrue(HordeManager.isAbilityActive(true, 50, 50, false, false));
        assertTrue(HordeManager.isAbilityActive(true, 51, 50, true, false));
    }

    @Test
    void randomBloodMoonsWaitForTheirStartDay() {
        assertTrue(HordeManager.isBloodMoonDay(0, 0));
        assertFalse(HordeManager.isBloodMoonDay(9, 10));
        assertTrue(HordeManager.isBloodMoonDay(10, 10));
        assertTrue(HordeManager.isBloodMoonDay(11, 10));
    }

    @Test
    void duskHordesIgnoreNightOnlyModeButKeepGracePeriod() {
        assertFalse(HordeManager.isScheduledHordeBlocked(false, 10, 0, true));
        assertFalse(HordeManager.isScheduledHordeBlocked(false, 10, 10, true));
        assertTrue(HordeManager.isScheduledHordeBlocked(false, 9, 10, true));
        assertTrue(HordeManager.isScheduledHordeBlocked(true, 5, 10, true));
    }

    @Test
    void manualHordesAreOnlyBlockedByNightOnlyModeDuringRealDaytime() {
        assertTrue(HordeManager.isManualHordeBlockedByDaytime(true, true, false));
        assertFalse(HordeManager.isManualHordeBlockedByDaytime(true, false, false));
        assertFalse(HordeManager.isManualHordeBlockedByDaytime(true, true, true));
        assertFalse(HordeManager.isManualHordeBlockedByDaytime(false, true, false));
    }

    @Test
    void dayAnnouncementsOnlyFireOnceDuringMorningWindow() {
        assertTrue(HordeManager.shouldAnnounceDay(10, 0, -1, true));
        assertTrue(HordeManager.shouldAnnounceDay(10, 99, 9, true));
        assertFalse(HordeManager.shouldAnnounceDay(10, 100, -1, true));
        assertFalse(HordeManager.shouldAnnounceDay(10, 50, 10, true));
        assertFalse(HordeManager.shouldAnnounceDay(10, 50, -1, false));
    }

    @Test
    void hordeIncomingSubtitleOnlyIncludesDayWhenItConsumesMorningAnnouncement() {
        assertEquals(
                "Day 10 | Zombie waves for 5 minutes.",
                HordeManager.buildHordeIncomingSubtitle(5, 10, true));
        assertEquals(
                "Zombie waves for 5 minutes.",
                HordeManager.buildHordeIncomingSubtitle(5, 10, false));
    }

    @Test
    void hordeEndingAtDawnConsumesThatDaysScheduledRoll() {
        assertTrue(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(0L, false));
        assertTrue(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(99L, false));
        assertFalse(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(100L, false));
    }

    @Test
    void hordeEndingAtDuskConsumesThatDaysScheduledRollInDuskMode() {
        assertFalse(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(50L, true));
        assertFalse(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(11999L, true));
        assertTrue(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(12000L, true));
        assertTrue(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(12499L, true));
        assertFalse(HordeManager.shouldConsumeScheduledHordeRollAfterEnd(12500L, true));
    }

    @Test
    void simultaneousDawnEventsUseOneCombinedSubtitle() {
        assertEquals(
                "Day 10 | The blood moon fades and the zombie horde has dispersed.",
                HordeManager.buildEndedEventsSubtitle(true, true, true, 10L));
        assertEquals(
                "The zombie horde has dispersed.",
                HordeManager.buildEndedEventsSubtitle(true, false, false, 10L));
    }

    @Test
    void activeHordeTimeRoundsUpUntilTheFinalTick() {
        assertEquals(5L, HordeManager.remainingSeconds(200L, 100L));
        assertEquals(1L, HordeManager.remainingSeconds(200L, 199L));
        assertEquals(0L, HordeManager.remainingSeconds(200L, 200L));
    }

    @Test
    void simultaneousEventsUseTheLargerConfiguredEventWave() {
        assertEquals(2, HordeManager.selectEventWaveSize(false, false, 2, 5, 4));
        assertEquals(3, HordeManager.selectEventWaveSize(true, false, 8, 3, 20));
        assertEquals(4, HordeManager.selectEventWaveSize(false, true, 8, 20, 4));
        assertEquals(20, HordeManager.selectEventWaveSize(true, true, 8, 3, 20));
    }

    @Test
    void repeatedNightOnlyProcessesAnExplicitRequest() {
        assertTrue(HordeManager.shouldEvaluateBloodMoon(0, 0, true));
        assertFalse(HordeManager.shouldEvaluateBloodMoon(0, 0, false));
        assertTrue(HordeManager.shouldEvaluateBloodMoon(1, 0, false));
    }

    @Test
    void stoppingAnActiveHordeConsumesOnlyTheCurrentWindowAndPreservesBloodMoon() {
        for (boolean dusk : new boolean[] {false, true}) {
            long start = dusk ? 12000L : 0L;
            long end = dusk ? 12500L : 100L;
            for (long tick : new long[] {start, end - 1, end}) {
                ApocalypseWorldData state = new ApocalypseWorldData();
                state.setBloodMoonActive(true);
                state.setLastHordeRollDay(4L);
                HordeManager.endHordeState(state, 5L, tick, dusk);
                assertEquals(4L, state.getLastHordeRollDay());
                state.setHordeActive(true);
                state.setHordeEndGameTime(1000L);
                HordeManager.endHordeState(state, 5L, tick, dusk);
                assertEquals(tick < end ? 5L : 4L, state.getLastHordeRollDay());
                assertFalse(state.isHordeActive());
                assertEquals(0L, state.getHordeEndGameTime());
                assertTrue(state.isBloodMoonActive());
            }
        }
    }

    @Test
    void disablingCustomWavesClearsActiveAndQueuedSpawnEvents() {
        ApocalypseWorldData state = new ApocalypseWorldData();
        state.setHordeActive(true);
        state.setHordeEndGameTime(1200L);
        state.setBloodMoonActive(true);
        state.setForcedBloodMoonPending(true);

        HordeManager.stopSpawnEvents(state, 10L, 50L, false);

        assertFalse(state.isHordeActive());
        assertEquals(0L, state.getHordeEndGameTime());
        assertEquals(10L, state.getLastHordeRollDay());
        assertFalse(state.isBloodMoonActive());
        assertFalse(state.isForcedBloodMoonPending());
    }
}
