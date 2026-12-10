package com.drivemate.app;

import static org.junit.Assert.*;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.junit.Test;

/**
 * Voice invariants checked on realistic scenarios, with the REAL pure decision classes (DriveAnnouncements, VoiceQueue,
 * NavigationSpeechState, DrivingVoicePolicy, SpeedChangeAwareness, RouteRoadsideAwareness, CrossingType).
 *
 * What is real and what is modelled (read this before trusting a green run):
 *  - Real: every decision about WHAT to say (turn stages, speed check, speed change, roadside, traffic) and every decision
 *    about whether a prompt plays now, waits or is dropped (VoiceQueue).
 *  - Modelled in this file: (1) the text-to-speech engine, in {@link Speaker}, copying NavigationAudioController (PLAY_NOW
 *    flushes the engine, QUEUE appends, the engine reports finished() when its line is empty), with a spoken length equal
 *    to VoiceQueue.estimateMs; (2) the wiring in DetachedNavigation (turn stage to priority, the all_voice_warnings gate, the
 *    "audio busy" gate, mode SILENT blocking say()). That wiring lives in android classes (DetachedNavigation, MainActivity)
 *    and cannot be loaded in a unit test, so {@link Wiring} is a hand copy: if the app changes its wiring this test will
 *    not notice. It checks the decision classes, not the activities.
 * Deterministic: fixed seeds, no clocks, no threads.
 */
public class VoiceScenarioTest {

    // ------------------------------------------------------------------ model of the speech engine

    static final class Utterance {
        final int priority; final String text; final long offeredAt; final boolean queued;
        long startAt, endAt;
        boolean interrupted, flushedUnspoken;
        int interruptedByPriority = -1;
        long interruptedAt = -1;
        Utterance(int priority, String text, long offeredAt, boolean queued) {
            this.priority = priority; this.text = text; this.offeredAt = offeredAt; this.queued = queued;
        }
        long effectiveEnd() { return interrupted ? interruptedAt : endAt; }
        boolean spoken() { return !flushedUnspoken; }
    }

    static final class Speaker {
        final VoiceQueue queue = new VoiceQueue();
        final List<Utterance> accepted = new ArrayList<>();
        final List<String> dropped = new ArrayList<>();
        final List<Utterance> line = new ArrayList<>();
        final double lengthFactor;
        Speaker() { this(1.0); }
        Speaker(double lengthFactor) { this.lengthFactor = lengthFactor; }

        private long length(String text) { return Math.max(1, Math.round(VoiceQueue.estimateMs(text) * lengthFactor)); }

        void advance(long now) {
            boolean had = !line.isEmpty();
            for (int i = line.size() - 1; i >= 0; i--) if (line.get(i).endAt <= now) line.remove(i);
            if (had && line.isEmpty()) queue.finished();
        }

        boolean busy(long now) { advance(now); return !line.isEmpty(); }

        /** Returns the action; mirrors NavigationAudioController.say. */
        VoiceQueue.Action say(int priority, String text, long now) {
            advance(now);
            VoiceQueue.Action action = queue.offer(priority, text, now);
            if (action == VoiceQueue.Action.DROP) { dropped.add(text); return action; }
            String clean = text.trim();
            if (action == VoiceQueue.Action.PLAY_NOW) {
                for (Utterance u : line) {
                    if (u.startAt <= now) { u.interrupted = true; u.interruptedAt = now; u.interruptedByPriority = priority; }
                    else u.flushedUnspoken = true;
                }
                line.clear();
                Utterance u = new Utterance(priority, clean, now, false);
                u.startAt = now; u.endAt = now + length(clean);
                line.add(u); accepted.add(u);
            } else {
                Utterance u = new Utterance(priority, clean, now, true);
                long after = line.isEmpty() ? now : line.get(line.size() - 1).endAt;
                u.startAt = after; u.endAt = after + length(clean);
                line.add(u); accepted.add(u);
            }
            return action;
        }
    }

    /** The invariants every run must satisfy, whatever the scenario. Returns normally or throws AssertionError. */
    static void assertVoiceInvariants(Speaker s) {
        List<Utterance> spoken = new ArrayList<>();
        for (Utterance u : s.accepted) if (u.spoken()) spoken.add(u);
        for (int i = 1; i < spoken.size(); i++) {
            Utterance a = spoken.get(i - 1), b = spoken.get(i);
            assertTrue("prompts overlap: '" + a.text + "' until " + a.effectiveEnd() + " vs '" + b.text + "' from " + b.startAt,
                    b.startAt >= a.effectiveEnd());
        }
        for (Utterance u : s.accepted) {
            assertTrue("a prompt started before it was offered: " + u.text, u.startAt >= u.offeredAt);
            assertFalse("empty prompt accepted", u.text.isEmpty());
            if (u.interrupted)
                assertTrue("'" + u.text + "' (p" + u.priority + ") was cut off by a prompt of priority " + u.interruptedByPriority
                        + ": only a strictly higher priority may interrupt", u.interruptedByPriority > u.priority);
        }
        for (int i = 1; i < s.accepted.size(); i++) {
            Utterance a = s.accepted.get(i - 1), b = s.accepted.get(i);
            if (a.text.equals(b.text))
                assertTrue("identical prompt accepted again after " + (b.offeredAt - a.offeredAt) + " ms: " + b.text,
                        b.offeredAt - a.offeredAt >= VoiceQueue.DUPLICATE_WINDOW_MS);
        }
    }

    /** The drive-trace rows the app would write for this run (same format as DriveTrace), for tools/analyse_drive.py. */
    static String traceOf(Speaker s) {
        List<String[]> rows = new ArrayList<>();
        int n = 0;
        for (Utterance u : s.accepted) {
            String id = "dm-auto-" + (++n);
            rows.add(new String[]{secs(u.offeredAt), "VOICE:REQUEST p" + u.priority, u.text});
            rows.add(new String[]{secs(u.offeredAt), u.queued ? "VOICE:QUEUED" : "VOICE:PLAY_NOW", u.text});
            if (!u.spoken()) continue;
            rows.add(new String[]{secs(u.offeredAt), "VOICE:SPEAK " + id, u.text});
            rows.add(new String[]{secs(u.startAt), "VOICE:START", id});
            if (u.interrupted) rows.add(new String[]{secs(u.interruptedAt), "VOICE:STOP", "id=" + id + " interrupted=true"});
            else rows.add(new String[]{secs(u.endAt), "VOICE:DONE", id});
        }
        for (int i = 0; i < rows.size(); i++) rows.get(i)[0] = rows.get(i)[0];
        rows.sort((a, b) -> Double.compare(Double.parseDouble(a[0]), Double.parseDouble(b[0])));
        StringBuilder sb = new StringBuilder("# DriveMate drive trace (VoiceScenarioTest model)\n"
                + "seconds,kind,lat,lon,accuracy_m,speed_mps,bearing,match,confident,along_m,off_route_m,detail\n");
        for (String[] r : rows) sb.append(r[0]).append(',').append(r[1]).append(",,,,,,,,,,\"").append(r[2].replace("\"", "\"\"")).append("\"\n");
        return sb.toString();
    }

    private static String secs(long ms) { return String.format(Locale.US, "%.2f", ms / 1000.0); }

    // ------------------------------------------------------------------ copy of the DetachedNavigation wiring

    /** Hand copy of DetachedNavigation lines 46-47 and 126-146 (see the class comment). */
    static final class Wiring {
        final Speaker speaker; final int mode; boolean allVoiceWarnings;
        final NavigationSpeechState speech = new NavigationSpeechState();
        final SpeedChangeAwareness speedChanges = new SpeedChangeAwareness();
        final RouteRoadsideAwareness roadside = new RouteRoadsideAwareness();
        int requests;
        Wiring(Speaker speaker, int mode, boolean allVoiceWarnings) { this.speaker = speaker; this.mode = mode; this.allVoiceWarnings = allVoiceWarnings; }

        /** say(): nothing at all is requested in SILENT mode. */
        void say(String text, int priority, long now) {
            if (mode == DrivingVoicePolicy.SILENT) return;
            requests++;
            speaker.say(priority, text, now);
        }

        void turnStage(int next, double until, float speed, String lane, long now) {
            switch (speech.turn(next, until, speed, mode, lane)) {
                case NOW: say("Turn " + (next + 1) + " now.", VoiceQueue.URGENT, now); break;
                case APPROACH: say("In " + NavigationUnits.spokenDistance(until, false) + ", turn " + (next + 1) + ".", VoiceQueue.TURN, now); break;
                case EARLY: say("Later, in " + NavigationUnits.spokenDistance(until, false) + ", turn " + (next + 1) + ".", VoiceQueue.TURN, now); break;
                case LANE: say("Lane advice for turn " + (next + 1) + ".", VoiceQueue.TURN, now); break;
                case REASSURE: say("Continue along the highlighted route for " + NavigationUnits.spokenDistance(until, false), VoiceQueue.INFO, now); break;
                default: break;
            }
        }

        /** The road warnings: only when nothing is being said and the master switch is on. */
        void roadWarnings(RoadGuidanceSnapshot roads, double along, double until, float speed, boolean over, long now) {
            if (speaker.busy(now) || !allVoiceWarnings) return;
            String say;
            if ((say = DriveAnnouncements.speedCheck(over, until, now, speech)) != null) say(say, VoiceQueue.INFO, now);
            if ((say = DriveAnnouncements.speedChange(roads, along, until, false, speedChanges)) != null) say(say, VoiceQueue.INFO, now);
            if ((say = DriveAnnouncements.roadside(roads, along, until, speed, false, roadside)) != null) say(say, VoiceQueue.INFO, now);
            if ((say = DriveAnnouncements.traffic(roads, along, until, now, speech)) != null) say(say, VoiceQueue.INFO, now);
        }
    }

    // ------------------------------------------------------------------ a realistic drive

    static final float SPEED = 13.4f;                         // 30 mph
    static final double[] TURNS = {700, 1500, 2500};
    static final List<RouteIntelligence.SpeedSection> LIMITS = Arrays.asList(
            new RouteIntelligence.SpeedSection(0, 1700, 48), new RouteIntelligence.SpeedSection(1700, 3000, 64));
    static final List<RouteRoadsideAwareness.Event> ROADSIDE = Arrays.asList(
            new RouteRoadsideAwareness.Event(1, 1000, "Mapped speed camera"),
            new RouteRoadsideAwareness.Event(5, 1100, RouteRoadsideAwareness.TRAFFIC_LIGHTS),
            new RouteRoadsideAwareness.Event(2, 1800, "Mapped puffin crossing"),
            new RouteRoadsideAwareness.Event(3, 2000, "Mapped toucan crossing"),
            new RouteRoadsideAwareness.Event(4, 2100, "Mapped zebra crossing"),
            new RouteRoadsideAwareness.Event(6, 2300, "Mapped traffic calming"));
    static final RouteIntelligence.TrafficSection TRAFFIC = new RouteIntelligence.TrafficSection(2800, 3000, 120, "ROAD_WORK");

    /** Drives the whole route at 1 Hz and returns the wiring (and through it the speaker). */
    static Wiring drive(int mode, boolean allVoiceWarnings, double lengthFactor) {
        Wiring w = new Wiring(new Speaker(lengthFactor), mode, allVoiceWarnings);
        for (int k = 0; ; k++) {
            double along = SPEED * k;
            if (along > 3000) break;
            long now = 1000L + 1000L * k;
            int next = -1;
            for (int i = 0; i < TURNS.length; i++) if (TURNS[i] > along) { next = i; break; }
            double until = next < 0 ? Double.POSITIVE_INFINITY : TURNS[next] - along;
            RouteIntelligence.SpeedSection current = along < 1700 ? LIMITS.get(0) : LIMITS.get(1);
            SpeedChangeAwareness.Change change = SpeedChangeAwareness.next(LIMITS, current, along, SPEED);
            RouteRoadsideAwareness.Event event = RouteRoadsideAwareness.next(ROADSIDE, along, SPEED);
            RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, current, change, event, null, TRAFFIC);
            if (next >= 0) w.turnStage(next, until, SPEED, "", now);
            boolean speeding = along >= 300 && along <= 650;      // a stretch over the limit before the first turn
            w.roadWarnings(roads, along, until, SPEED, speeding, now);
        }
        return w;
    }

    static List<String> spokenTexts(Speaker s) {
        List<String> out = new ArrayList<>();
        for (Utterance u : s.accepted) if (u.spoken()) out.add(u.text);
        return out;
    }

    @Test public void aFullDriveHasNoOverlapNoUnexplainedInterruptAndNoSpokenCrossing() {
        Wiring w = drive(DrivingVoicePolicy.FULL, true, 1.0);
        assertVoiceInvariants(w.speaker);
        for (String text : spokenTexts(w.speaker))
            assertFalse("a crossing was spoken: " + text, text.toLowerCase(Locale.ROOT).contains("crossing"));
        // The crossings were really on the route and really offered to DriveAnnouncements (banner would show them).
        assertTrue(RouteRoadsideAwareness.warns("Mapped puffin crossing"));
        // Frozen transcript of the real classes (measured; see REPORT): priority and wording of every prompt, in order.
        assertEquals(Arrays.asList(
                "p2 Later, in 590 yards, turn 1.",
                "p1 Check your speed. You may be above the mapped speed limit.",
                "p2 In 220 yards, turn 1.",
                "p3 Turn 1 now.",
                "p1 Mapped speed camera ahead in 170 yards. Check road conditions.",
                "p2 Later, in 590 yards, turn 2.",
                "p1 Speed limit increases to 40 in 500 yards.",
                "p2 In 230 yards, turn 2.",
                "p3 Turn 2 now.",
                "p2 Later, in 580 yards, turn 3.",
                "p1 Mapped traffic calming ahead in 170 yards. Check road conditions.",
                "p2 In 230 yards, turn 3.",
                "p3 Turn 3 now.",
                "p1 Roadworks reported ahead. Check road conditions."), transcript(w.speaker));
        // The one prompt that does not finish: the speed-limit heads-up is cut off by the next turn approach (INFO < TURN).
        int cut = 0;
        for (Utterance u : w.speaker.accepted) if (u.interrupted) { cut++; assertEquals("Speed limit increases to 40 in 500 yards.", u.text); assertEquals(VoiceQueue.TURN, u.interruptedByPriority); }
        assertEquals(1, cut);
    }

    static List<String> transcript(Speaker s) {
        List<String> out = new ArrayList<>();
        for (Utterance u : s.accepted) if (u.spoken()) out.add("p" + u.priority + " " + u.text);
        return out;
    }

    @Test public void normalModeSkipsTheEarlyHeadsUpAndAlertsOnlyOrSilentSpeakNoTurns() {
        Wiring normal = drive(DrivingVoicePolicy.NORMAL, true, 1.0);
        assertVoiceInvariants(normal.speaker);
        for (String text : spokenTexts(normal.speaker)) assertFalse(text, text.startsWith("Later, in"));
        assertTrue(spokenTexts(normal.speaker).contains("Turn 1 now."));
        assertEquals(11, normal.speaker.accepted.size());
        assertEquals(14, drive(DrivingVoicePolicy.FULL, true, 1.0).speaker.accepted.size());

        for (int mode : new int[]{DrivingVoicePolicy.ALERTS_ONLY, DrivingVoicePolicy.SILENT}) {
            Wiring quiet = drive(mode, true, 1.0);
            for (String text : spokenTexts(quiet.speaker))
                assertFalse("mode " + mode + " spoke a turn: " + text, text.contains("turn ") || text.contains("now."));
        }
        Wiring silent = drive(DrivingVoicePolicy.SILENT, true, 1.0);
        assertEquals(0, silent.requests);
        assertEquals(0, silent.speaker.accepted.size());
    }

    @Test public void theMasterSwitchSilencesEveryRoadWarningButNotTurnInstructions() {
        Wiring off = drive(DrivingVoicePolicy.FULL, false, 1.0);
        assertVoiceInvariants(off.speaker);
        for (String text : spokenTexts(off.speaker)) {
            assertFalse(text, text.startsWith("Speed limit"));
            assertFalse(text, text.contains("Check road conditions"));
            assertFalse(text, text.startsWith("Check your speed"));
        }
        assertTrue("turn instructions still spoken", spokenTexts(off.speaker).contains("Turn 1 now."));
        Wiring on = drive(DrivingVoicePolicy.FULL, true, 1.0);
        boolean warning = false;
        for (String text : spokenTexts(on.speaker)) warning |= text.contains("Check road conditions") || text.startsWith("Speed limit");
        assertTrue("with the switch on the same drive does give road warnings", warning);
    }

    @Test public void turnsAreStillSpokenWhenSpeechRunsAFifthFasterThanEstimated() {
        // The engine finishing early must never cause an interruption or an overlap.
        for (double factor : new double[]{0.6, 0.8, 1.0}) {
            assertVoiceInvariants(drive(DrivingVoicePolicy.FULL, true, factor).speaker);
        }
    }

    @Test public void theDriveIsTheSameEveryTime() {
        assertEquals(spokenTexts(drive(DrivingVoicePolicy.FULL, true, 1.0).speaker), spokenTexts(drive(DrivingVoicePolicy.FULL, true, 1.0).speaker));
    }

    @Test public void writesATraceTheAnalyserCanReadWhenAskedTo() throws IOException {
        String out = System.getProperty("drivemate.voiceTraceOut");
        if (out == null) return;
        try (PrintWriter pw = new PrintWriter(new File(out), "UTF-8")) { pw.print(traceOf(drive(DrivingVoicePolicy.FULL, true, 1.0).speaker)); }
    }

    // ------------------------------------------------------------------ turn stages

    private static String stages(int mode, float speed) {
        NavigationSpeechState state = new NavigationSpeechState();
        StringBuilder out = new StringBuilder();
        NavigationSpeechState.Turn last = NavigationSpeechState.Turn.NONE;
        for (double d = 3000; d > 0; d -= speed) {
            NavigationSpeechState.Turn t = state.turn(0, d, speed, mode, "");
            if (t != NavigationSpeechState.Turn.NONE) out.append(t).append('@').append((int) d).append(' ');
        }
        return out.toString().trim();
    }

    @Test public void eachTurnStageIsAnnouncedOnceAndInOrder() {
        assertEquals("REASSURE@3000 EARLY@534 APPROACH@212 NOW@52", stages(DrivingVoicePolicy.FULL, SPEED));
        assertEquals("APPROACH@212 NOW@52", stages(DrivingVoicePolicy.NORMAL, SPEED));
        assertEquals("", stages(DrivingVoicePolicy.ALERTS_ONLY, SPEED));
        assertEquals("", stages(DrivingVoicePolicy.SILENT, SPEED));
    }

    @Test public void aLanePromptIsSpokenOnceAndAgainOnlyWhenItChanges() {
        NavigationSpeechState state = new NavigationSpeechState();
        assertEquals(NavigationSpeechState.Turn.APPROACH, state.turn(0, 200, SPEED, DrivingVoicePolicy.NORMAL, "Stay in the left lane"));
        assertEquals(NavigationSpeechState.Turn.NONE, state.turn(0, 190, SPEED, DrivingVoicePolicy.NORMAL, "Stay in the left lane"));
        assertEquals(NavigationSpeechState.Turn.LANE, state.turn(0, 180, SPEED, DrivingVoicePolicy.NORMAL, "Use the right lane"));
        assertEquals(NavigationSpeechState.Turn.NONE, state.turn(0, 170, SPEED, DrivingVoicePolicy.NORMAL, "Use the right lane"));
    }

    // ------------------------------------------------------------------ crossings

    @Test public void noCrossingLabelThatCanBeBuiltIsEverSpoken() {
        String[] refs = {null, "", "zebra", "pelican", "puffin", "toucan", "parallel", "pegasus", "bogus"};
        String[] legacies = {null, "", "zebra", "pelican", "puffin", "toucan", "parallel", "pegasus", "traffic_signals", "unmarked", "uncontrolled", "bogus"};
        String[] signals = {null, "", "yes", "no"};
        int labels = 0;
        for (String ref : refs) for (String legacy : legacies) for (String sig : signals) {
            String label = RouteRoadsideAwareness.label("crossing", "", "", false, ref, legacy, sig);
            labels++;
            assertTrue(label, label.toLowerCase(Locale.ROOT).contains("crossing"));
            assertFalse("spoken: " + label, RouteRoadsideAwareness.speaks(label));
            assertTrue("still in the banner: " + label, RouteRoadsideAwareness.warns(label));
            RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, null, null, new RouteRoadsideAwareness.Event(1, 300, label), null, null);
            assertNull(label, DriveAnnouncements.roadside(roads, 100, 1000, 10f, false, new RouteRoadsideAwareness()));
        }
        assertEquals(refs.length * legacies.length * signals.length, labels);
        for (int kind = 0; kind < CrossingType.ICONS.length + 2; kind++) {
            String label = CrossingType.label(kind);
            assertFalse(label, RouteRoadsideAwareness.speaks(label));
        }
    }

    @Test public void cameraAndCalmingAreSpokenOnceButLightsAndCrossingsNeverAndNeverConsumeTheirSlot() {
        RouteRoadsideAwareness state = new RouteRoadsideAwareness();
        String[] spoken = {"Mapped speed camera", "Mapped traffic calming"};
        String[] silent = {RouteRoadsideAwareness.TRAFFIC_LIGHTS, "Mapped zebra crossing", "Mapped pelican crossing", "Mapped puffin crossing",
                "Mapped toucan crossing", "Mapped parallel crossing", "Mapped pegasus crossing", "Mapped signal-controlled crossing", "Mapped crossing"};
        long id = 10;
        for (String label : spoken) {
            RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, null, null, new RouteRoadsideAwareness.Event(id++, 300, label), null, null);
            assertEquals(label + " ahead in 220 yards. Check road conditions.", DriveAnnouncements.roadside(roads, 100, 1000, 10f, false, state));
            assertNull(DriveAnnouncements.roadside(roads, 101, 1000, 10f, false, state));
        }
        for (String label : silent) {
            RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, null, null, new RouteRoadsideAwareness.Event(id++, 300, label), null, null);
            assertNull(label, DriveAnnouncements.roadside(roads, 100, 1000, 10f, false, state));
        }
    }

    @Test public void roadsideWarningsWaitWhenStoppedOrTooCloseToATurn() {
        RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, null, null, new RouteRoadsideAwareness.Event(1, 300, "Mapped speed camera"), null, null);
        RouteRoadsideAwareness state = new RouteRoadsideAwareness();
        assertNull(DriveAnnouncements.roadside(roads, 100, 1000, 0f, false, state));     // stopped
        assertNull(DriveAnnouncements.roadside(roads, 100, 90, 10f, false, state));      // turn within 100 m comes first
        assertNotNull(DriveAnnouncements.roadside(roads, 100, 1000, 10f, false, state)); // neither blocked the slot
    }

    // ------------------------------------------------------------------ master switch and voice mode (pure parts)

    @Test public void voiceModeMatrix() {
        assertTrue(DrivingVoicePolicy.systemWarning(DrivingVoicePolicy.FULL));
        assertTrue(DrivingVoicePolicy.systemWarning(DrivingVoicePolicy.NORMAL));
        assertTrue(DrivingVoicePolicy.systemWarning(DrivingVoicePolicy.ALERTS_ONLY));
        assertFalse(DrivingVoicePolicy.systemWarning(DrivingVoicePolicy.SILENT));
        assertFalse(DrivingVoicePolicy.verifiedAlert(DrivingVoicePolicy.SILENT, true));
        assertFalse(DrivingVoicePolicy.verifiedAlert(DrivingVoicePolicy.NORMAL, false));
        assertTrue(DrivingVoicePolicy.verifiedAlert(DrivingVoicePolicy.ALERTS_ONLY, true));
        for (int tier = 0; tier <= 2; tier++) {
            assertFalse(DrivingVoicePolicy.turn(DrivingVoicePolicy.ALERTS_ONLY, tier));
            assertFalse(DrivingVoicePolicy.turn(DrivingVoicePolicy.SILENT, tier));
            assertTrue(DrivingVoicePolicy.turn(DrivingVoicePolicy.FULL, tier));
        }
        assertFalse(DrivingVoicePolicy.turn(DrivingVoicePolicy.NORMAL, 0));
        assertTrue(DrivingVoicePolicy.turn(DrivingVoicePolicy.NORMAL, 1));
        assertEquals(DrivingVoicePolicy.SILENT, DrivingVoicePolicy.fromLegacy(0, false));
        assertEquals(DrivingVoicePolicy.FULL, DrivingVoicePolicy.fromLegacy(0, true));
        assertEquals(DrivingVoicePolicy.NORMAL, DrivingVoicePolicy.fromLegacy(1, true));
    }

    @Test public void aBlockedWarningIsNotConsumedSoItIsStillSaidWhenTheSwitchComesBackOn() {
        // While the switch is off (or audio is busy) DriveAnnouncements is not called at all, so nothing is marked as said.
        RoadGuidanceSnapshot roads = new RoadGuidanceSnapshot(true, null, null, null, new RouteRoadsideAwareness.Event(1, 300, "Mapped speed camera"), null, null);
        Speaker speaker = new Speaker();
        Wiring w = new Wiring(speaker, DrivingVoicePolicy.NORMAL, false);
        w.roadWarnings(roads, 100, 1000, 10f, false, 1000);
        w.roadWarnings(roads, 110, 1000, 10f, false, 2000);
        assertEquals(0, w.requests);
        w.allVoiceWarnings = true;
        w.roadWarnings(roads, 120, 1000, 10f, false, 3000);
        assertEquals(1, w.requests);
        assertEquals("Mapped speed camera ahead in 200 yards. Check road conditions.", speaker.accepted.get(0).text);
        w.roadWarnings(roads, 130, 1000, 10f, false, 20_000);   // said once only
        assertEquals(1, w.requests);
    }

    // ------------------------------------------------------------------ rate limits

    @Test public void speedCheckAndTrafficRepeatOnlyAfterTheirRateLimit() {
        NavigationSpeechState state = new NavigationSpeechState();
        List<Long> speed = new ArrayList<>(), traffic = new ArrayList<>();
        RoadGuidanceSnapshot jam = new RoadGuidanceSnapshot(true, null, null, null, null, null, new RouteIntelligence.TrafficSection(400, 900, 120, "ROAD_WORK"));
        for (long t = 1000; t <= 400_000; t += 1000) {
            if (DriveAnnouncements.speedCheck(true, 1000, t, state) != null) speed.add(t);
            if (DriveAnnouncements.traffic(jam, 0, 2000, t, state) != null) traffic.add(t);
        }
        assertEquals(Arrays.asList(1000L, 122000L, 243000L, 364000L), speed);
        assertEquals(Arrays.asList(1000L), traffic);   // same section within 50 m: never again
        NavigationSpeechState other = new NavigationSpeechState();
        RoadGuidanceSnapshot second = new RoadGuidanceSnapshot(true, null, null, null, null, null, new RouteIntelligence.TrafficSection(1400, 1900, 60, "JAM"));
        assertNotNull(DriveAnnouncements.traffic(jam, 0, 2000, 1000, other));
        assertNull(DriveAnnouncements.traffic(second, 1000, 2000, 60_000, other));      // a different jam, but inside 90 s
        assertNotNull(DriveAnnouncements.traffic(second, 1000, 2000, 92_000, other));   // after 90 s
    }

    // ------------------------------------------------------------------ the queue

    @Test public void repeatsInsideTheDuplicateWindowAreDroppedAtTheWindowEdgeTheyPlay() {
        Speaker s = new Speaker();
        assertEquals(VoiceQueue.Action.PLAY_NOW, s.say(VoiceQueue.INFO, "Faster route available", 1000));
        for (long t = 1500; t < 6000; t += 500) assertEquals("at " + t, VoiceQueue.Action.DROP, s.say(VoiceQueue.INFO, "Faster route available", t));
        assertEquals(VoiceQueue.Action.PLAY_NOW, s.say(VoiceQueue.INFO, "Faster route available", 6000));   // exactly 5 s later
        assertEquals(2, s.accepted.size());
        assertVoiceInvariants(s);
    }

    @Test public void priorityOrderingAndDropBehaviour() {
        // lower while higher is speaking: dropped, never queued; only TURN and above can wait, one at a time
        Speaker s = new Speaker();
        assertEquals(VoiceQueue.Action.PLAY_NOW, s.say(VoiceQueue.TURN, "In 200 yards, turn left", 1000));
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.STATUS, "GPS signal lost", 1100));
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.INFO, "Roadworks reported ahead", 1200));
        assertEquals(VoiceQueue.Action.QUEUE, s.say(VoiceQueue.TURN, "Then take the second exit", 1300));
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.TURN, "A third turn prompt", 1400));
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.URGENT, "", 1450));
        // an urgent turn interrupts the speaking turn, and the waiting one is flushed unspoken
        assertEquals(VoiceQueue.Action.PLAY_NOW, s.say(VoiceQueue.URGENT, "Turn left now", 1500));
        assertTrue(s.accepted.get(0).interrupted);
        assertEquals(VoiceQueue.URGENT, s.accepted.get(0).interruptedByPriority);
        assertTrue(s.accepted.get(1).flushedUnspoken);
        // equal priority never interrupts
        assertEquals(VoiceQueue.Action.QUEUE, s.say(VoiceQueue.URGENT, "Then turn right", 1600));
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.INFO, "Faster route", 1700));
        assertEquals(Arrays.asList("GPS signal lost", "Roadworks reported ahead", "A third turn prompt", "", "Faster route"), s.dropped);
        assertVoiceInvariants(s);
    }

    @Test public void aHigherPriorityInfoCanCutOffAStatusLineButNeverTheReverse() {
        Speaker s = new Speaker();
        s.say(VoiceQueue.STATUS, "Recalculating route.", 1000);
        assertEquals(VoiceQueue.Action.PLAY_NOW, s.say(VoiceQueue.INFO, "Faster route available", 1100));
        assertTrue(s.accepted.get(0).interrupted);
        assertEquals(VoiceQueue.Action.DROP, s.say(VoiceQueue.STATUS, "GPS signal restored.", 1200));
        assertVoiceInvariants(s);
    }

    @Test public void randomisedPromptStormsKeepEveryInvariant() {
        String[] texts = {"Turn left now.", "In 200 yards, turn right.", "Continue along the highlighted route for 1 mile", "GPS signal lost. Waiting for location.",
                "Roadworks reported ahead. Check road conditions.", "Check your speed. You may be above the mapped speed limit.", "Recalculating route.", "x"};
        int accepted = 0, dropped = 0, interrupted = 0, flushed = 0;
        for (long seed : new long[]{1, 2, 3, 20261210}) {
            Random random = new Random(seed);
            Speaker s = new Speaker(new double[]{0.6, 0.8, 1.0}[(int) (seed % 3)]);
            long now = 1000;
            for (int i = 0; i < 3000; i++) {
                now += random.nextInt(2500);
                s.say(random.nextInt(4), texts[random.nextInt(texts.length)], now);
                assertTrue("never more than one waiting behind the speaking prompt", s.line.size() <= 2);
            }
            assertVoiceInvariants(s);
            accepted += s.accepted.size(); dropped += s.dropped.size();
            for (Utterance u : s.accepted) { if (u.interrupted) interrupted++; if (u.flushedUnspoken) flushed++; }
        }
        assertTrue("the storm exercised accepts, drops, interrupts and flushes: " + accepted + "/" + dropped + "/" + interrupted + "/" + flushed,
                accepted > 500 && dropped > 500 && interrupted > 50 && flushed > 5);
    }

    @Test public void theTraceOfADriveHasTheRowsTheAnalyserReads() {
        String trace = traceOf(drive(DrivingVoicePolicy.FULL, true, 1.0).speaker);
        assertTrue(trace.contains("VOICE:REQUEST p3"));
        assertTrue(trace.contains("VOICE:SPEAK dm-auto-1"));
        assertTrue(trace.contains("Mapped speed camera ahead in 170 yards. Check road conditions."));
        assertFalse(trace.toLowerCase(Locale.ROOT).contains("crossing"));
    }
}
