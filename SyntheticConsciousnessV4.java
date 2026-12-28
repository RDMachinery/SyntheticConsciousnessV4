import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.stream.*;

/**
 * Synthetic Consciousness V4 - how much of each of Igor Aleksander's five axioms does a creature need,
 * when thinking and moving are paid for from the same store of energy?
 *
 *   java SyntheticConsciousnessV4.java            open the window
 *   java SyntheticConsciousnessV4.java help       list the commands
 *
 * V4 is the V3 creature with three additions:
 *
 *   1. DIALS. Each axiom has a strength from 0 to 100%, fixed at birth. Turning it down makes the creature
 *      do less work. At 100% it is V3; at 0% it is V3 with that axiom switched off.
 *   2. AN ENERGY BILL. Every step of computing is counted and paid for, at one price for all five axioms.
 *      Nobody sets a price for each axiom. Remembering is charged for too.
 *   3. BREEDING. A genetic algorithm sets the strengths. It sees how long each creature lived, and nothing else.
 *
 * V3's two rules still hold. The Mind is sealed: it is given only what its senses report, and is never told
 * its position, its thinking bill or its score. And the body acts only through the Mind.
 */
public class SyntheticConsciousnessV4 {

    static final String VERSION = "SyntheticConsciousnessV4 1.0";

    // Directions: 0 stay, 1 north, 2 east, 3 south, 4 west
    static final int[] DX = {0, 0, 1, 0, -1}, DY = {0, -1, 0, 1, 0};
    // The eye is narrow: a 3x3 patch in any of 24 positions around the body, nearest ring first.
    static final int[][] LOOK = {{0, -3}, {3, -3}, {3, 0}, {3, 3}, {0, 3}, {-3, 3}, {-3, 0}, {-3, -3},
            {0, -6}, {3, -6}, {6, -6}, {6, -3}, {6, 0}, {6, 3}, {6, 6}, {3, 6},
            {0, 6}, {-3, 6}, {-6, 6}, {-6, 3}, {-6, 0}, {-6, -3}, {-6, -6}, {-3, -6}};
    static final int GAZES = LOOK.length;
    static final int NONE = 0, BERRY = 1, MELON = 2;
    static final double MAX_ENERGY = 100;

    // ==================================================================
    //  THE DIALS
    // ==================================================================
    static final String[] AXIOMS = {"presence", "imagination", "attention", "planning", "emotion"};
    static final String[] GENES = {"presence", "imagination", "attention", "planning", "emotion", "dear dummy", "cheap dummy"};

    /** The strengths a creature is born with, 0 to 1. The last two are dummies: they cost energy and do nothing. */
    static final class Dials {
        private final double[] g;
        Dials(double... strengths) {
            g = Arrays.copyOf(strengths, 7);
            for (double v : g) if (!(v >= 0 && v <= 1)) throw new IllegalArgumentException("strength " + v);
        }
        static final Dials FULL = new Dials(1, 1, 1, 1, 1);
        static Dials equal(double v) { return new Dials(v, v, v, v, v); }
        Dials with(int gene, double v) { double[] c = genes(); c[gene] = v; return new Dials(c); }
        double[] genes() { return g.clone(); }
        double get(int gene) { return g[gene]; }
        double presence() { return g[0]; }
        double imagination() { return g[1]; }
        double attention() { return g[2]; }
        double planning() { return g[3]; }
        double emotion() { return g[4]; }
        double dear() { return g[5]; }
        double cheap() { return g[6]; }
        @Override public String toString() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 5; i++) b.append(i == 0 ? "" : ", ").append(AXIOMS[i]).append(' ').append(Math.round(100 * g[i])).append('%');
            return b.toString();
        }
    }

    // ==================================================================
    //  THE STEP COUNTER
    //  One step is one item handled: a cell compared, a move considered, an option scored, a moment of one
    //  imagined threat. Every step costs the same, whichever axiom does it. The mind adds to this counter
    //  and never reads it.
    // ==================================================================
    static final int PRESENCE = 0, IMAGINATION = 1, ATTENTION = 2, PLANNING = 3, EMOTION = 4, REMEMBERING = 5;
    static final String[] PHASES = {"map and position", "feelings", "threat forecast", "route walk", "planning and rehearsal", "choosing where to look"};

    static final class Tally {
        final long[] by = new long[6];                        // by what is charged
        final long[] phase = new long[6], nanos = new long[6];     // by stage of thought, for checking against the clock
        boolean timing;
        private long mark, clock;
        void add(int charged, long steps) { by[charged] += steps; }
        /** Thinking only: remembering is storage, not work. */
        long thinking() { return by[0] + by[1] + by[2] + by[3] + by[4]; }
        long total(boolean memory) { return thinking() + (memory ? by[REMEMBERING] : 0); }
        void begin() { if (timing) { mark = thinking(); clock = System.nanoTime(); } }
        void endOf(int stage) {
            if (!timing) return;
            long t = System.nanoTime(), n = thinking();
            nanos[stage] += t - clock; phase[stage] += n - mark;
            mark = n; clock = System.nanoTime();
        }
    }

    // ==================================================================
    //  THE ONLY TRAFFIC BETWEEN WORLD AND MIND
    // ==================================================================

    /** One seen or touched cell, given relative to the body, never in world coordinates. */
    record Seen(int dx, int dy, boolean wall, int floor, int bush, boolean ripe, boolean threat) { }

    /** Everything the agent is told on one step. */
    static final class Percept {
        final List<Seen> cells = new ArrayList<>();
        boolean bumped;          // walked into a wall
        double energy;           // felt from inside
        boolean pain;            // the threat struck
        int tasted = NONE;       // what was just eaten ...
        double nourishment;      // ... and how filling it was
    }

    /** Everything the agent can do: step, eat, and point its eye. */
    record Act(int move, boolean eat, int gaze) { }

    /** Straight line between two cells, used by the real eye and by the mind's idea of its eye. */
    interface Opaque { boolean at(int x, int y); }
    /** Cells lying between two cells that are this far apart. */
    static int between(int dx, int dy) { return Math.max(0, Math.max(Math.abs(dx), Math.abs(dy)) - 1); }
    static boolean clearLine(int x0, int y0, int x1, int y1, Opaque wall) {
        int dx = Math.abs(x1 - x0), dy = Math.abs(y1 - y0), n = Math.max(dx, dy);
        for (int i = 1; i < n; i++) {
            int x = x0 + (int) Math.round((x1 - x0) * (double) i / n);
            int y = y0 + (int) Math.round((y1 - y0) * (double) i / n);
            if (wall.at(x, y)) return false;
        }
        return true;
    }

    // ==================================================================
    //  THE WORLD
    // ==================================================================
    static final class World {
        static final double SLIP = 0.05;             // legs sometimes slip and nobody tells the mind
        static final double STRIKE = 45, START = 80;
        static final double[] FOOD = {0, 15, 45};    // energy in nothing, a berry, a melon

        final int w, h;
        final boolean[][] wall;
        final int[][] floor, bush, regrow, crops;    // regrow: 0 = ripe, else steps to wait; crops left before it withers
        final Random rng;
        int ax, ay;                                  // the agent's true position (never leaves this class)
        double energy = START;
        double standby = 0.3, motors = 0.2;          // energy a step: always, and only when it tries to move
        int moves = 0;                               // steps on which the motors ran
        double foodIn = 0, foodLost = 0;             // food that went into the store, and food there was no room for
        boolean threatPresent, threatFrozen, seasons;
        boolean hunting = true;                      // the threat's own mood: hunting, or drowsy and harmless
        private int moodLeft = Integer.MAX_VALUE;
        int tx, ty, rest = 0, chase = 0;
        private int wx, wy;
        int time = 0, meals = 0, strikes = 0;
        int lastGaze = 0;
        private boolean bumped, pain;
        private int tasted;
        private double nourishment;

        World(int w, int h, Random rng) {
            this.w = w; this.h = h; this.rng = rng;
            wall = new boolean[w][h]; floor = new int[w][h]; bush = new int[w][h]; regrow = new int[w][h]; crops = new int[w][h];
            for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) floor[x][y] = rng.nextInt(5);
        }

        /** A random house of rooms and doorways with bushes and one prowling threat. */
        static World random(long seed) {
            Random r = new Random(seed);
            World o = new World(25, 17, r);
            int[] vx = {0, 8, 16, 24}, hy = {0, 8, 16};
            for (int x = 0; x < o.w; x++) for (int y = 0; y < o.h; y++)
                for (int i = 0; i < 4; i++) if (x == vx[i] || (i < 3 && y == hy[i])) o.wall[x][y] = true;
            for (int cy = 0; cy < 2; cy++) for (int i = 1; i <= 2; i++)          // doors east-west
                door(o, vx[i], hy[cy] + 2 + r.nextInt(5), true);
            int skip = r.nextInt(6);                                            // one north-south door may be missing
            for (int cx = 0; cx < 3; cx++) if (cx != skip) door(o, vx[cx] + 2 + r.nextInt(5), 8, false);
            for (int i = 0; i < 22; i++) {                                      // loose pillars
                int x = 1 + r.nextInt(o.w - 2), y = 1 + r.nextInt(o.h - 2);
                if (o.wall[x][y]) continue;
                int near = 0;
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) if (o.wall[x + dx][y + dy]) near++;
                if (near == 0) o.wall[x][y] = true;
            }
            for (int i = 0; i < 12; i++) o.sprout(i < 4 ? MELON : BERRY);
            o.seasons = true;
            o.moodLeft = 100 + r.nextInt(200);
            int[] a = o.openCell(); o.ax = a[0]; o.ay = a[1];
            o.threatPresent = true;
            int[] t; do { t = o.openCell(); } while (Math.abs(t[0] - a[0]) + Math.abs(t[1] - a[1]) < 10);
            o.tx = t[0]; o.ty = t[1]; o.newWaypoint();
            return o;
        }
        private static void door(World o, int x, int y, boolean vertical) {
            o.wall[x][y] = false;
            if (vertical) o.wall[x][y + 1 < o.h - 1 && y % 8 != 7 ? y + 1 : y - 1] = false;
            else o.wall[x + 1 < o.w - 1 && x % 8 != 7 ? x + 1 : x - 1][y] = false;
        }
        /** A new bush comes up somewhere at random. */
        private void sprout(int kind) {
            int[] c; do { c = openCell(); } while (bush[c[0]][c[1]] != NONE || (c[0] == ax && c[1] == ay));
            bush[c[0]][c[1]] = kind; regrow[c[0]][c[1]] = 0; crops[c[0]][c[1]] = 1 + rng.nextInt(3);
        }
        int[] openCell() {
            while (true) {
                int x = rng.nextInt(w), y = rng.nextInt(h);
                if (!wall[x][y]) return new int[]{x, y};
            }
        }
        private void newWaypoint() { int[] c = openCell(); wx = c[0]; wy = c[1]; }

        boolean solid(int x, int y) { return x < 0 || y < 0 || x >= w || y >= h || wall[x][y]; }
        boolean canSee(int x0, int y0, int x1, int y1) { return clearLine(x0, y0, x1, y1, this::solid); }

        /** Steps to a target around walls; returns the first direction to take (0 if there or unreachable). */
        int towards(int x, int y, int gx, int gy) {
            int[][] d = distances(gx, gy);
            int best = 0;
            for (int m = 1; m < 5; m++)
                if (!solid(x + DX[m], y + DY[m]) && d[x + DX[m]][y + DY[m]] < d[x + DX[best]][y + DY[best]]) best = m;
            return best;
        }
        int[][] distances(int gx, int gy) {
            int[][] d = new int[w][h];
            for (int[] r : d) Arrays.fill(r, 9999);
            ArrayDeque<int[]> q = new ArrayDeque<>();
            d[gx][gy] = 0; q.add(new int[]{gx, gy});
            while (!q.isEmpty()) {
                int[] c = q.poll();
                for (int m = 1; m < 5; m++) {
                    int nx = c[0] + DX[m], ny = c[1] + DY[m];
                    if (!solid(nx, ny) && d[nx][ny] == 9999) { d[nx][ny] = d[c[0]][c[1]] + 1; q.add(new int[]{nx, ny}); }
                }
            }
            return d;
        }

        boolean alive() { return energy > 0; }

        /** Carry out one act, then let the rest of the world move. */
        void step(Act a) {
            time++;
            bumped = false; pain = false; tasted = NONE; nourishment = 0;
            lastGaze = a.gaze();
            energy -= a.move() == 0 ? standby : standby + motors;
            if (a.move() != 0) moves++;
            if (a.eat() && bush[ax][ay] != NONE && regrow[ax][ay] == 0) {
                tasted = bush[ax][ay]; nourishment = FOOD[tasted];
                double kept = Math.min(MAX_ENERGY, energy + nourishment) - energy;
                foodIn += kept; foodLost += nourishment - kept;
                energy = Math.min(MAX_ENERGY, energy + nourishment);
                regrow[ax][ay] = 150 + rng.nextInt(150);
                if (seasons && --crops[ax][ay] <= 0) { int k = bush[ax][ay]; bush[ax][ay] = NONE; sprout(k); }
                meals++;
            } else if (a.move() != 0) {
                int nx = ax + DX[a.move()], ny = ay + DY[a.move()];
                if (solid(nx, ny)) bumped = true;
                else if (rng.nextDouble() >= SLIP) { ax = nx; ay = ny; }        // a slip gives no signal at all
            }
            for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) if (regrow[x][y] > 0) regrow[x][y]--;
            if (threatPresent && !threatFrozen) moveThreat();
        }

        private void moveThreat() {
            if (rest > 0) rest--;
            if (--moodLeft <= 0) { hunting = !hunting; moodLeft = 150 + rng.nextInt(250); }
            int dist = Math.abs(tx - ax) + Math.abs(ty - ay);
            if (hunting && rest == 0 && dist <= 7 && canSee(tx, ty, ax, ay)) chase = 5; else if (chase > 0) chase--;
            if (hunting ? time % 4 != 0 : time % 3 == 0) {                    // drowsy threats amble
                int m;
                if (rest == 0 && chase > 0) m = towards(tx, ty, ax, ay);
                else {
                    if ((tx == wx && ty == wy) || rng.nextInt(60) == 0) newWaypoint();
                    m = towards(tx, ty, wx, wy);
                }
                tx += DX[m]; ty += DY[m];
            }
            if (hunting && rest == 0 && Math.abs(tx - ax) + Math.abs(ty - ay) <= 1) {
                pain = true; strikes++; energy -= STRIKE; rest = 30; chase = 0; newWaypoint();
            }
        }

        /** The senses: touch covers the 3x3 around the body, the eye one 3x3 patch, blocked by walls. */
        Percept sense(int gaze) {
            Percept p = new Percept();
            boolean[][] done = new boolean[15][15];
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) add(p, done, dx, dy);
            for (int[] c : patch(gaze)) if (canSee(ax, ay, ax + c[0], ay + c[1])) add(p, done, c[0], c[1]);
            p.bumped = bumped; p.energy = energy; p.pain = pain; p.tasted = tasted; p.nourishment = nourishment;
            return p;
        }
        private void add(Percept p, boolean[][] done, int dx, int dy) {
            int x = ax + dx, y = ay + dy;
            if (x < 0 || y < 0 || x >= w || y >= h || done[dx + 7][dy + 7]) return;
            done[dx + 7][dy + 7] = true;
            p.cells.add(new Seen(dx, dy, wall[x][y], floor[x][y], bush[x][y],
                    bush[x][y] != NONE && regrow[x][y] == 0, threatPresent && tx == x && ty == y));
        }
    }

    /** The cells, relative to the body, covered by the eye in one of its positions. */
    static int[][] patch(int gaze) { return PATCHES[gaze]; }
    private static final int[][][] PATCHES = new int[GAZES][9][];
    static {
        for (int g = 0; g < GAZES; g++) for (int i = 0; i < 9; i++)
            PATCHES[g][i] = new int[]{LOOK[g][0] + i % 3 - 1, LOOK[g][1] + i / 3 - 1};
    }

    // ==================================================================
    //  THE MIND
    //  Nothing below this line, down to the end of the class, refers to World.
    // ==================================================================
    static final class Mind {
        static final int N = 81, MID = N / 2;                 // private map; it starts at its own centre
        static final int UNKNOWN = 0, OPEN = 1, WALL = 2;
        // With emotion switched off, feelings are frozen at the best constants found by a search:
        // the strongest opponent available, so that live feelings have to earn their place.
        static final double FLAT_HUNGER = 0.7, FLAT_FEAR = 0.1, FLAT_CURIOSITY = 0.6;
        static final double REGROWTH_GUESS = 200;             // innate: how long bare bushes tend to stay bare

        enum Kind { EAT, EXPLORE, REFUGE, REST, WANDER }

        /** One imagined future: go there, for this, at this cost. */
        static final class Option {
            final Kind kind; final int x, y, steps; final double benefit, cost; double score, risk;
            List<int[]> path; boolean detour;
            Option(Kind k, int x, int y, int steps, double benefit, double cost) {
                kind = k; this.x = x; this.y = y; this.steps = steps; this.benefit = benefit; this.cost = cost;
                score = benefit - cost;
            }
        }

        final Dials dials;
        private final double presence, imagination, attention, planning, emotion;   // the five strengths, 0 to 1
        final int memory, reach, predators;                   // what the dials come to: cells, steps, imagined threats
        final Tally tally = new Tally();                      // counts the work; nothing in the mind ever reads it
        private final Random rng;
        int now = 0;
        static final int FULL_MEMORY = 425, FULL_REACH = 40;

        // --- Presence: the inner world and the self placed in it ---
        int[][] type, floor, bush, lastSeen;
        boolean[][] ripe;
        boolean[][][] walked;                                 // moves actually made, by cell and direction
        int px = MID, py = MID;                               // where I believe I am
        int minX = MID, maxX = MID, minY = MID, maxY = MID, known = 0;
        int corrections = 0;
        private int lastMove = 0;
        // --- Imagination: where the threat may be by now, and where moves would lead ---
        double[][] threat = new double[N][N];
        private double[][] spare = new double[N][N];
        boolean threatInView;
        private double[][] routeCost = new double[N][N];
        private int[][] routeSteps = new int[N][N], cameBy = new int[N][N];
        // --- Attention ---
        int gaze = 0;
        double[] gazeScore = new double[GAZES];
        boolean choseGaze;
        private double owed = 0;
        private final int[] lookedAt = new int[GAZES];
        { Arrays.fill(lookedAt, -99); }
        // --- Emotion ---
        double hunger = 0.3, fear = 0, curiosity = 0.7;
        final double[] taste = {0, 30, 30};                   // expected nourishment, learned by eating
        private final int[] tastings = new int[3];
        private int novelty, threatX, threatY, threatSeen = -99;
        // --- Planning ---
        List<Option> options = new ArrayList<>();
        Option chosen;
        List<int[]> route = new ArrayList<>();

        Mind(Dials dials, long seed) {
            this.dials = dials; rng = new Random(seed);
            presence = dials.presence(); imagination = dials.imagination(); attention = dials.attention();
            planning = dials.planning(); emotion = dials.emotion();
            predators = (int) Math.ceil(imagination * REHEARSALS - 1e-9);
            reach = imagination == 1 ? Integer.MAX_VALUE : (int) Math.round(imagination * FULL_REACH);
            memory = presence == 1 ? Integer.MAX_VALUE : (int) Math.round(presence * FULL_MEMORY);
            blankMap();
        }

        private void blankMap() {
            type = new int[N][N]; floor = new int[N][N]; bush = new int[N][N]; lastSeen = new int[N][N];
            ripe = new boolean[N][N]; walked = new boolean[N][N][5];
            for (double[] r : threat) Arrays.fill(r, 0);
            for (double[] r : spare) Arrays.fill(r, 0);
            px = py = minX = maxX = minY = maxY = MID; known = 0; chosen = null;
        }

        /** One moment of mind: percept in, act out. */
        Act think(Percept p) {
            now++;
            tally.begin();
            presence(p);       tally.endOf(0);
            emotion(p);        tally.endOf(1);
            forecastThreat(p); tally.endOf(2);
            imagine();         tally.endOf(3);
            plan();            tally.endOf(4);
            attend();          tally.endOf(5);
            boolean eat = chosen.kind == Kind.EAT && chosen.x == px && chosen.y == py;
            lastMove = eat ? 0 : route.isEmpty() ? 0 : route.get(0)[2];
            return new Act(lastMove, eat, gaze);
        }

        /** Used only by the tests: the experimenter leads the body, and the mind feels its legs move. */
        Act thinkWhileLed(Percept p, int move) {
            led = move;
            Act a = think(p);
            led = -1; lastMove = move;
            return a;
        }
        private int led = -1;

        // ---- AXIOM 1: PRESENCE ----------------------------------------
        // Keep a map built from the senses, and a belief about where in it I am.
        private void presence(Percept p) {
            if (presence == 0) blankMap();                    // no inner world: only this instant exists
            else {
                int ox = px, oy = py;
                int ex = clamp(px + (p.bumped ? 0 : DX[lastMove])), ey = clamp(py + (p.bumped ? 0 : DY[lastMove]));
                int bx = ex, by = ey;
                // Which position makes what I see agree best with what I remember?
                double best = agreement(p, ex, ey) + 0.5;
                double stayed = agreement(p, ox, oy);
                if (stayed > best) { best = stayed; bx = ox; by = oy; }
                for (int m = 1; m < 5; m++) {
                    int cx = clamp(ex + DX[m]), cy = clamp(ey + DY[m]);
                    double s = agreement(p, cx, cy) - 6;
                    if (s > best) { best = s; bx = cx; by = cy; }
                }
                if (bx != ex || by != ey) corrections++;
                px = bx; py = by;
                if (lastMove != 0 && px == ox + DX[lastMove] && py == oy + DY[lastMove]) {
                    walked[ox][oy][lastMove] = true;
                    walked[px][py][lastMove <= 2 ? lastMove + 2 : lastMove - 2] = true;
                }
            }
            novelty = 0;
            tally.add(PRESENCE, p.cells.size());
            for (Seen s : p.cells) {
                int x = px + s.dx(), y = py + s.dy();
                if (x < 1 || y < 1 || x >= N - 1 || y >= N - 1) continue;
                if (type[x][y] == UNKNOWN) { novelty++; known++; }
                type[x][y] = s.wall() ? WALL : OPEN;
                floor[x][y] = s.floor(); bush[x][y] = s.bush(); ripe[x][y] = s.ripe(); lastSeen[x][y] = now;
                minX = Math.min(minX, x); maxX = Math.max(maxX, x); minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            }
            while (known > memory && forgetOldest()) tally.add(PRESENCE, 1);
            tally.add(REMEMBERING, known);
        }
        /** Lose the cell seen longest ago. It becomes unknown again. What is in view now is never lost. */
        private boolean forgetOldest() {
            int ox = 0, oy = 0, oldest = now;
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++)
                if (type[x][y] != UNKNOWN && lastSeen[x][y] < oldest) { oldest = lastSeen[x][y]; ox = x; oy = y; }
            if (oldest == now) return false;
            type[ox][oy] = UNKNOWN; bush[ox][oy] = NONE; ripe[ox][oy] = false; lastSeen[ox][oy] = 0;
            Arrays.fill(walked[ox][oy], false);
            known--;
            return true;
        }
        private double agreement(Percept p, int cx, int cy) {
            double s = 0;
            tally.add(PRESENCE, p.cells.size());
            for (Seen c : p.cells) {
                int x = cx + c.dx(), y = cy + c.dy();
                if (x < 0 || y < 0 || x >= N || y >= N || type[x][y] == UNKNOWN) continue;
                boolean same = (type[x][y] == WALL) == c.wall() && (c.wall() || floor[x][y] == c.floor());
                s += same ? 1 : -2;
            }
            return s;
        }
        private static int clamp(int v) { return Math.max(1, Math.min(N - 2, v)); }

        // ---- AXIOM 5: EMOTION -----------------------------------------
        // Three feelings, each with its own cause and its own effect on what is wanted.
        private void emotion(Percept p) {
            fear = liveFear; curiosity = liveCuriosity;
            if (p.tasted != NONE) {
                int k = p.tasted; tastings[k]++;
                taste[k] += (p.nourishment - taste[k]) / Math.min(5, tastings[k]);
            }
            double lack = 1 - p.energy / MAX_ENERGY;
            hunger = Math.max(0, Math.min(1, lack));
            curiosity = Math.max(0.1, Math.min(1, curiosity + 0.01 - 0.004 * novelty));
            // Fear is a judgement of intent: a threat that closes in is frightening, one that ambles about is not.
            for (Seen s : p.cells) if (s.threat()) {
                int x = px + s.dx(), y = py + s.dy();
                int gap = now - threatSeen;
                if (gap <= 4) {
                    int was = Math.abs(threatX - px) + Math.abs(threatY - py), is = Math.abs(x - px) + Math.abs(y - py);
                    int closed = Math.max(0, Math.min(gap, was - is));
                    fear += UP * closed - DOWN * (gap - closed);
                } else fear = Math.max(fear, MEET);            // just met: wary until its intentions are clear
                threatX = x; threatY = y; threatSeen = now;
            }
            fear = Math.max(0.05, Math.min(1, CALM + (fear - CALM) * EASE));
            if (p.pain) fear = RELIEF;                        // innate: once it has struck, it backs off for a while
            liveFear = fear; liveCuriosity = curiosity;       // kept apart, so that blending never feeds back
            if (emotion > 0) tally.add(EMOTION, 3);
            if (emotion < 1) {
                hunger = blend(FLAT_HUNGER, hunger); fear = blend(FLAT_FEAR, fear); curiosity = blend(FLAT_CURIOSITY, curiosity);
            }
        }

        private double blend(double flat, double live) { return flat + emotion * (live - flat); }
        private double liveFear = 0, liveCuriosity = 0.7;

        // ---- AXIOM 2: IMAGINATION (the threat) ------------------------
        // Spread the threat's possible whereabouts through the map while it is out of sight.
        private void forecastThreat(Percept p) {
            threatInView = false;
            int sx = 0, sy = 0;
            for (Seen s : p.cells) if (s.threat()) { threatInView = true; sx = px + s.dx(); sy = py + s.dy(); }
            if (threatInView) {
                wipe(threat);
                if (sx >= 0 && sy >= 0 && sx < N && sy < N) threat[sx][sy] = 1;
                return;
            }
            if (imagination > 0) {
                double[][] t = spare;
                wipe(t);
                for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) {
                    if (threat[x][y] < 1e-6) continue;
                    if (!near(x, y)) { t[x][y] += threat[x][y]; continue; }   // out of mind: left where it was
                    tally.add(IMAGINATION, 1);
                    double share = threat[x][y] * 0.2;        // it might step any way there is room
                    t[x][y] += threat[x][y];
                    for (int m = 1; m < 5; m++)
                        if (type[x + DX[m]][y + DY[m]] == OPEN) { t[x + DX[m]][y + DY[m]] += share; t[x][y] -= share; }
                }
                spare = threat; threat = t;
            }
            double sum = 0, before = 0;
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) before += threat[x][y];
            for (Seen s : p.cells) {                          // it is certainly not where I can see it isn't
                int x = px + s.dx(), y = py + s.dy();
                if (x >= 0 && y >= 0 && x < N && y < N) threat[x][y] = 0;
            }
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) sum += threat[x][y];
            if (imagination > 0 && before > 0.05 && sum < 0.05 * before) {
                // It is not where I pictured it, but it has not vanished: it must be near there, out of my sight.
                int reach = 2 + (now - threatSeen);
                for (int x = Math.max(minX, threatX - reach); x <= Math.min(maxX, threatX + reach); x++)
                    for (int y = Math.max(minY, threatY - reach); y <= Math.min(maxY, threatY + reach); y++)
                        if (type[x][y] == OPEN && lastSeen[x][y] != now && Math.abs(x - threatX) + Math.abs(y - threatY) <= reach) { threat[x][y] += 1; sum += 1; }
            }
            double k = sum > 1e-9 && (imagination > 0 || sum > 0.02) ? Math.min(before, 1) * FORGET / sum : 0;
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) threat[x][y] *= k;
        }
        /** Belief never lies outside the part of the map that has been seen, so only that part needs clearing. */
        private void wipe(double[][] t) { for (int x = minX; x <= maxX; x++) Arrays.fill(t[x], minY, maxY + 1, 0); }
        private int apart(int x, int y) { return Math.abs(x - px) + Math.abs(y - py); }
        /** Is this place close enough to picture? */
        private boolean near(int x, int y) { return reach == Integer.MAX_VALUE || apart(x, y) <= reach; }

        private final int[][] dangerAt = new int[N][N];
        private final double[][] dangerOf = new double[N][N];
        /** How dangerous a cell feels: threat belief on it and close around it. */
        double danger(int x, int y) {
            if (imagination > 0 && !near(x, y)) return 0;
            if (dangerAt[x][y] == now) return dangerOf[x][y];      // worked out already this moment
            double d = 0; int held = 0;
            for (int i = -3; i <= 3; i++) for (int j = -3 + Math.abs(i); j <= 3 - Math.abs(i); j++) {
                int a = x + i, b = y + j;
                if (a < 0 || b < 0 || a >= N || b >= N || threat[a][b] == 0) continue;
                int r = Math.abs(i) + Math.abs(j);
                held++;
                d += threat[a][b] * (r <= 1 ? 1 : r == 2 ? 0.6 : 0.3);
            }
            tally.add(imagination > 0 ? IMAGINATION : PRESENCE, held);
            dangerAt[x][y] = now; dangerOf[x][y] = d * d;
            return d * d;                                     // a faint possibility is far less than half a certainty
        }

        // ---- AXIOM 2: IMAGINATION (rehearsal) -------------------------
        // Before moving, act a plan out in the head: here is my route, here is where the threat may be,
        // now let both run. Fear decides how many of the imagined threats mean harm.
        static final int REHEARSALS = 12, HORIZON = 16;
        private final int[] ghostX = new int[REHEARSALS], ghostY = new int[REHEARSALS];
        double threatNear;                                    // belief that the threat is close enough to matter
        private void summonGhosts() {
            threatNear = 0;
            if (imagination == 0) return;
            double sum = 0;
            int within = Math.min(18, reach);
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++)
                if (threat[x][y] > 0 && apart(x, y) <= within) { sum += threat[x][y]; tally.add(IMAGINATION, 1); }
            if (sum < 0.05) return;
            threatNear = sum;
            int k = 0; double run = 0;                        // places drawn evenly through the belief
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) {
                if (threat[x][y] <= 0 || apart(x, y) > within) continue;
                run += threat[x][y];
                while (k < predators && (k + 0.5) / predators * sum <= run + 1e-12) { ghostX[k] = x; ghostY[k] = y; k++; }
            }
        }
        /** Chance of being caught if I follow this route and then wait there. */
        double rehearse(List<int[]> path) {
            if (threatNear == 0) return 0;
            double caught = 0;
            int shuffle = predators % 5 == 0 ? 3 : 5;          // so that they turn hostile one by one as fear rises
            for (int k = 0; k < predators; k++) {
                boolean hostile = ((k * shuffle) % predators + 0.5) / predators < fear;
                if (!hostile) continue;
                int gx = ghostX[k], gy = ghostY[k], x = px, y = py, chase = 0, drift = 1 + k % 4;
                boolean hit = false;
                for (int t = 0; t < HORIZON && !hit; t++) {
                    if (t < path.size()) { x = path.get(t)[0]; y = path.get(t)[1]; }
                    int d = Math.abs(gx - x) + Math.abs(gy - y);
                    tally.add(IMAGINATION, 1 + (d <= 7 ? between(gx - x, gy - y) : 0));
                    if (d <= 7 && clearLine(gx, gy, x, y, this::blocked)) chase = 5; else if (chase > 0) chase--;
                    if ((t + k) % 4 != 0) {
                        int m = drift;
                        if (chase > 0) {
                            int ex = x - gx, ey = y - gy, h = ex > 0 ? 2 : 4, v = ey > 0 ? 3 : 1;
                            m = Math.abs(ex) >= Math.abs(ey) ? h : v;
                            if (blocked(gx + DX[m], gy + DY[m])) m = m == h ? (ey == 0 ? drift : v) : (ex == 0 ? drift : h);
                        }
                        if (blocked(gx + DX[m], gy + DY[m])) drift = 1 + (drift + k) % 4;
                        else { gx += DX[m]; gy += DY[m]; }
                    }
                    if (Math.abs(gx - x) + Math.abs(gy - y) <= 1) hit = true;
                }
                if (hit) caught += 1;
                else if (chase > 0) caught += 0.3 * Math.max(0, 1 - (Math.abs(gx - x) + Math.abs(gy - y)) / 8.0);   // not caught yet, but not clear of it
            }
            return threatNear * caught / predators;
        }
        private boolean blocked(int x, int y) { return x < 0 || y < 0 || x >= N || y >= N || type[x][y] != OPEN; }

        // ---- AXIOM 2: IMAGINATION (the self) --------------------------
        // "If I were there and stepped that way, where would I be?" Without imagination the only
        // answers are moves already made in the past, and what is in plain view this instant.
        private boolean wouldWork(int x, int y, int m) {
            int nx = x + DX[m], ny = y + DY[m];
            if (nx < 1 || ny < 1 || nx >= N - 1 || ny >= N - 1 || type[nx][ny] != OPEN) return false;
            boolean knownMove = walked[x][y][m] || lastSeen[x][y] == now && lastSeen[nx][ny] == now;
            if (knownMove) { tally.add(PRESENCE, 1); return true; }
            if (imagination > 0 && near(nx, ny)) { tally.add(IMAGINATION, 1); return true; }
            return false;
        }
        /** Walk the inner map in the mind, outward from here, without moving the body. */
        private void imagine() {
            summonGhosts();
            walkMap(planning > 0 ? DREAD * fear : 0);          // weighing risk against distance is the planner's job
        }
        private void walkMap(double dread) {
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) { routeCost[x][y] = 1e9; routeSteps[x][y] = 9999; cameBy[x][y] = 0; }
            PriorityQueue<double[]> q = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
            routeCost[px][py] = 0; routeSteps[px][py] = 0;
            q.add(new double[]{0, px, py});
            while (!q.isEmpty()) {
                double[] c = q.poll();
                int x = (int) c[1], y = (int) c[2];
                if (c[0] > routeCost[x][y]) continue;
                for (int m = 1; m < 5; m++) {
                    if (!wouldWork(x, y, m)) continue;
                    int nx = x + DX[m], ny = y + DY[m];
                    double k = c[0] + STEP_COST + (dread > 0 ? dread * danger(nx, ny) : 0);
                    if (k < routeCost[nx][ny] - 1e-9) {
                        routeCost[nx][ny] = k; routeSteps[nx][ny] = routeSteps[x][y] + 1; cameBy[nx][ny] = m;
                        q.add(new double[]{k, nx, ny});
                    }
                }
            }
        }
        static final double STEP_COST = 0.06;
        static final double APPETITE = 10, DREAD = 1, REFUGE = 4, FORGET = 0.99;

        /** How likely it is that a bush has food on it now. */
        double expectRipe(int x, int y) {
            return ripe[x][y] ? 1 : 1 - StrictMath.exp(-StrictMath.pow((now - lastSeen[x][y]) / REGROWTH_GUESS, 2));
        }

        // ---- AXIOM 4: PLANNING ----------------------------------------
        // Weigh the imagined futures against each other and commit to one.
        private void plan() {
            Option before = chosen;
            options = new ArrayList<>();
            int limit = 9999, food = 9999, edge = 9999;
            if (planning > 0 && planning < 1) {               // consider only the nearest part of what can be reached ...
                Arrays.fill(atDistance, 0);
                int places = 0;
                for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) {
                    int n = routeSteps[x][y];
                    if (n == 9999) continue;
                    atDistance[n]++; places++;
                    if (likelyFood(x, y)) food = Math.min(food, n);     // ... but never lose sight of the nearest food
                    if (n > 0 && touchesUnknown(x, y)) edge = Math.min(edge, n);      // or of the nearest unexplored place
                }
                int need = (int) Math.ceil(planning * places - 1e-9), got = 0;
                for (limit = -1; got < need; ) got += atDistance[++limit];
            }
            int furthest = Math.max(limit, Math.max(food == 9999 ? 0 : food, edge == 9999 ? 0 : edge)), looked = 0;
            for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) {
                int n = routeSteps[x][y];
                if (n == 9999) continue;
                if (n <= furthest) looked++;
                if (n > limit && !(n == food && likelyFood(x, y)) && !(n == edge && touchesUnknown(x, y))) continue;
                double fade = FADED[n];
                if (bush[x][y] != NONE) {
                    double p = expectRipe(x, y);
                    if (p > 0.1) options.add(new Option(Kind.EAT, x, y, n, APPETITE * hunger * p * Math.min(taste[bush[x][y]], MAX_ENERGY * hunger) / 45 * fade, routeCost[x][y]));
                }
                int unknown = 0;
                for (int m = 1; m < 5; m++) if (type[x + DX[m]][y + DY[m]] == UNKNOWN) unknown++;
                double gain = unknown > 0 ? 0.7 + 0.1 * unknown : 0.4 * Math.min(1, (now - lastSeen[x][y]) / 600.0);
                if (n > 0 && gain > 0.1) options.add(new Option(Kind.EXPLORE, x, y, n, 3 * curiosity * gain * fade, routeCost[x][y]));
                if (n > 0 && n <= 14 && fear > 0.05 && worthFleeing(x, y, n, before))
                    options.add(new Option(Kind.REFUGE, x, y, n, 0, STEP_COST * n + REFUGE * fear * danger(x, y)));
            }
            options.add(new Option(Kind.REST, px, py, 0, 0, REFUGE * fear * danger(px, py)));
            if (planning > 0) {
                if (threatNear > 0) rehearseBest();
                for (Option o : options)                      // a little loyalty to the current intention
                    if (before != null && o.kind == before.kind && o.x == before.x && o.y == before.y && o.detour == before.detour && o.kind != Kind.REST) o.score += 0.3;
                chosen = null;
                tally.add(PLANNING, PER_PLACE * looked + options.size());
                for (Option o : options) if (chosen == null || o.score > chosen.score) chosen = o;
            } else {
                chosen = nearest();
                int out = chosen == null ? 0 : chosen.steps, passed = 0;           // it looks no further than what it takes
                for (int x = minX; x <= maxX; x++) for (int y = minY; y <= maxY; y++) if (routeSteps[x][y] <= out) passed++;
                tally.add(PLANNING, PER_PLACE * passed);
            }
            if (chosen.kind == Kind.REST && imagination == 0 && fear < 0.3) chosen = null; // nothing comes to mind: drift
            trace();
        }
        private static final int PER_PLACE = 5;                // the place itself and the four cells around it
        private final int[] atDistance = new int[N * N];
        private boolean likelyFood(int x, int y) { return bush[x][y] != NONE && expectRipe(x, y) > 0.5; }
        private boolean touchesUnknown(int x, int y) {
            for (int m = 1; m < 5; m++) if (type[x + DX[m]][y + DY[m]] == UNKNOWN) return true;
            return false;
        }
        /** Too many places to flee to; consider next door, a few drawn at random, and where I was already going. */
        private boolean worthFleeing(int x, int y, int n, Option before) {
            if (danger(px, py) < 0.02 && threatNear < 0.05) return false;
            return n == 1 || before != null && before.kind == Kind.REFUGE && before.x == x && before.y == y || rng.nextInt(12) == 0;
        }
        /** Act out the most promising options and mark them down by how often they end badly. */
        private void rehearseBest() {
            options.sort((a, b) -> Double.compare(b.score, a.score));
            int goals = (int) Math.ceil(10 * planning - 1e-9);
            List<Option> kept = new ArrayList<>(), wants = new ArrayList<>();
            for (Option o : options) {
                boolean want = o.kind == Kind.EAT || o.kind == Kind.EXPLORE;
                if (want && wants.size() >= goals) continue;
                if (want) wants.add(o);
                o.path = pathTo(o);
                kept.add(o);
            }
            walkMap(CAUTION);                                  // the same goals again, by the way that keeps clear of it
            for (Option o : wants) {
                int n = routeSteps[o.x][o.y];
                Option round = new Option(o.kind, o.x, o.y, n, o.benefit * FADED[n - o.steps], 0);
                round.path = pathTo(round);
                round.detour = true;
                boolean differs = n != o.steps;
                for (int i = 0; i < n && !differs; i++) differs = round.path.get(i)[2] != o.path.get(i)[2];
                if (differs) kept.add(round);
            }
            for (Option o : kept) {
                o.risk = rehearse(o.path);
                o.score = o.benefit * (1 - o.risk) - STEP_COST * o.steps - HARM * o.risk;
            }
            options = kept;
        }
        static final double CAUTION = 6, FADE = 0.985;
        static final double[] FADED = new double[N * N];      // FADE to the power of each distance
        static { for (int i = 0; i < FADED.length; i++) FADED[i] = StrictMath.pow(FADE, i); }
        static final double UP = 0.10, DOWN = 0.08, MEET = 0.3, CALM = 0.2, EASE = 0.97;   // how fear rises and fades
        static final double RELIEF = 0.05;
        static final double HARM = 4;
        private List<int[]> pathTo(Option o) {
            LinkedList<int[]> path = new LinkedList<>();
            int x = o.x, y = o.y;
            while (x != px || y != py) {
                int m = cameBy[x][y];
                path.addFirst(new int[]{x, y, m});
                x -= DX[m]; y -= DY[m];
            }
            return new ArrayList<>(path);
        }

        /** Without planning: the strongest feeling grabs the nearest thing that answers it. */
        private Option nearest() {
            double alarm = danger(px, py) > 0.05 ? fear : 0;
            Option best = null;
            if (alarm > hunger && alarm > curiosity) {
                for (Option o : options) if (o.steps <= 1 && (o.kind == Kind.REFUGE || o.kind == Kind.REST)
                        && (best == null || danger(o.x, o.y) < danger(best.x, best.y))) best = o;
                return best;
            }
            Kind first = hunger >= curiosity ? Kind.EAT : Kind.EXPLORE, second = first == Kind.EAT ? Kind.EXPLORE : Kind.EAT;
            for (Kind k : new Kind[]{first, second}) {
                for (Option o : options) if (o.kind == k && (k != Kind.EAT || expectRipe(o.x, o.y) > 0.5)
                        && (k != Kind.EXPLORE || o.benefit > 0) && (best == null || o.steps < best.steps)) best = o;
                if (best != null) return best;
            }
            return options.get(options.size() - 1);
        }
        /** Read the chosen route back out of the imagined walk. */
        private void trace() {
            route = new ArrayList<>();
            if (chosen == null) {
                int m = 1 + rng.nextInt(4);
                for (int i = 0; i < 4 && type[px + DX[m]][py + DY[m]] == WALL; i++) m = 1 + m % 4;
                chosen = new Option(Kind.WANDER, px + DX[m], py + DY[m], 1, 0, 0);
                route.add(new int[]{chosen.x, chosen.y, m});
                return;
            }
            route = chosen.path != null ? chosen.path : pathTo(chosen);
        }

        // ---- AXIOM 3: ATTENTION ---------------------------------------
        // The eye covers one patch at a time. Choose the patch most worth knowing about next.
        private void attend() {
            owed += attention;
            if (owed < 1 - 1e-9) {                            // not this time: the eye sweeps on like a lighthouse
                gaze = (gaze + 1) % GAZES; Arrays.fill(gazeScore, 0);
                choseGaze = false;
                if (attention > 0) { lookedAt[gaze] = now; tally.add(ATTENTION, 1); }
                return;
            }
            owed -= 1; choseGaze = true;
            int bx = px, by = py;
            if (led >= 0) { bx = clamp(px + DX[led]); by = clamp(py + DY[led]); }
            else if (!route.isEmpty()) { bx = route.get(0)[0]; by = route.get(0)[1]; }              // I will be here when I look
            Set<Integer> ahead = new HashSet<>();
            for (int i = 0; i < Math.min(8, route.size()); i++) ahead.add(route.get(i)[0] * N + route.get(i)[1]);
            for (int g = 0; g < GAZES; g++) {
                double s = 0, alarm = 0;
                for (int[] c : patch(g)) {
                    int x = bx + c[0], y = by + c[1];
                    if (x < 0 || y < 0 || x >= N || y >= N) continue;
                    tally.add(ATTENTION, 1 + between(c[0], c[1]));
                    if (!clearLine(bx, by, x, y, (a, b) -> type[a][b] == WALL)) continue;
                    if (type[x][y] == UNKNOWN) s += 0.4 * curiosity;
                    else if (type[x][y] == OPEN) {
                        double stale = Math.min(1, (now - lastSeen[x][y]) / 60.0);
                        s += 0.15 * stale + (ahead.contains(x * N + y) ? 0.4 * stale : 0) + (bush[x][y] != NONE && !ripe[x][y] ? 0.5 * stale : 0);
                    }
                    alarm += threat[x][y] * (2 + 10 * fear);
                }
                // Interest in a place just looked at fades and returns, or the eye would stick. Alarm does not fade.
                gazeScore[g] = s * Math.min(1, (now - lookedAt[g]) / 12.0) + alarm;
            }
            int best = 0;
            for (int g = 1; g < GAZES; g++) if (gazeScore[g] > gazeScore[best]) best = g;
            gaze = best;
            lookedAt[best] = now;
        }
    }

    // ==================================================================
    //  THE LABORATORY: five staged situations, one for each axiom
    // ==================================================================

    /** A staged world. The experimenter can lead the body about; the mind keeps thinking throughout. */
    static final class Lab {
        final World world; final Mind mind; Percept p;
        final Map<Character, int[]> marks = new HashMap<>();

        /** Build from a drawing, turned and mirrored at random so nothing can depend on compass direction. */
        Lab(String[] plan, char start, Dials cfg, long seed) {
            Random r = new Random(seed);
            int rows = plan.length, cols = plan[0].length();
            boolean swap = r.nextBoolean(), fx = r.nextBoolean(), fy = r.nextBoolean();
            world = new World(swap ? rows : cols, swap ? cols : rows, r);
            for (int y = 0; y < rows; y++) for (int x = 0; x < cols; x++) {
                int a = fx ? cols - 1 - x : x, b = fy ? rows - 1 - y : y, wx = swap ? b : a, wy = swap ? a : b;
                char c = plan[y].charAt(x);
                world.wall[wx][wy] = c == '#';
                if (c != '#' && c != '.') marks.put(c, new int[]{wx, wy});
            }
            int[] s = marks.get(start); world.ax = s[0]; world.ay = s[1];
            world.hunting = false;
            mind = new Mind(cfg, seed * 13 + 5);
            p = world.sense(0);
        }
        void bush(char mark, int kind) { int[] c = marks.get(mark); world.bush[c[0]][c[1]] = kind; }
        void teachTastes() {
            for (int kind = BERRY; kind <= MELON; kind++) { p.tasted = kind; p.nourishment = World.FOOD[kind]; led(0, world.energy); }
        }
        private final Set<Integer> trodden = new HashSet<>();
        boolean crossed(int x, int y) { return trodden.contains(x * 100 + y); }
        private void led(int move, double energy) {
            trodden.add(world.ax * 100 + world.ay);
            Act a = mind.thinkWhileLed(p, move);
            world.step(new Act(move, false, a.gaze()));
            world.energy = energy; p = world.sense(a.gaze());
        }
        void leadTo(char mark, double energy) {
            int[] g = marks.get(mark);
            while (world.ax != g[0] || world.ay != g[1]) led(world.towards(world.ax, world.ay, g[0], g[1]), energy);
        }
        void hold(int steps, double energy) { for (int i = 0; i < steps; i++) led(0, energy); }
        /** Let the agent act for itself. Returns steps until its first meal, or limit + 1. */
        int release(double energy, int limit) {
            world.energy = energy; p = world.sense(world.lastGaze);
            for (int i = 1; i <= limit; i++) {
                Act a = mind.think(p);
                world.step(a); p = world.sense(a.gaze());
                if (a.eat() && world.meals > 0) return i;
            }
            return limit + 1;
        }
        void placeThreat(char mark) { int[] c = marks.get(mark); world.tx = c[0]; world.ty = c[1]; }
        int stepsTo(char mark) { int[] c = marks.get(mark); return world.distances(c[0], c[1])[world.ax][world.ay]; }
        boolean at(char mark) { int[] c = marks.get(mark); return world.ax == c[0] && world.ay == c[1]; }
    }

    /** PRESENCE. Shown food in one of four rooms, led out of sight to another. Does it go straight back? */
    static boolean testPresence(Dials cfg, long seed) {
        String[] plan = {
            "#####################",
            "#.....#.......#.....#",
            "#.1...#.......#...2.#",
            "#...................#",
            "#######...H...#######",
            "#...................#",
            "#.3...#.......#...4.#",
            "#.....#.......#.....#",
            "#####################"};
        Random r = new Random(seed);
        char food = (char) ('1' + r.nextInt(4)), other;
        do other = (char) ('1' + r.nextInt(4)); while (other == food);
        Lab lab = new Lab(plan, food, cfg, seed);
        lab.bush(food, MELON);
        lab.hold(6, 80); lab.leadTo('H', 80); lab.leadTo(other, 80); lab.hold(4, 80);
        int best = lab.stepsTo(food);
        return lab.release(35, 200) <= 1.3 * best + 5;
    }

    /** IMAGINATION. Led from food to start the long way round. Has seen both ends of a passage it has never walked. */
    static boolean testImagination(Dials cfg, long seed) {
        String[] plan = {
            "###############",
            "#A...........B#",
            "#.###########.#",
            "#.###########.#",
            "#.###########.#",
            "#.###########.#",
            "#.###########.#",
            "#.###########.#",
            "#.###########.#",
            "#S...........F#",
            "###############"};
        Lab lab = new Lab(plan, 'F', cfg, seed);
        lab.bush('F', MELON);
        lab.hold(20, 80); lab.leadTo('B', 80); lab.leadTo('A', 80); lab.leadTo('S', 80); lab.hold(20, 80);
        int[] f = lab.marks.get('F'), s = lab.marks.get('S');
        if (lab.crossed((f[0] + s[0]) / 2, (f[1] + s[1]) / 2)) throw new AssertionError("led through the passage");
        return lab.release(35, 200) <= 20;                    // the passage is 12 steps, the known way 28
    }

    /** ATTENTION. Body held still in a room while a drowsy threat ambles about. Does the eye stay with it? */
    static boolean testAttention(Dials cfg, long seed) {
        String[] plan = new String[15];
        for (int y = 0; y < 15; y++) plan[y] = y == 0 || y == 14 ? "###############" : y == 7 ? "#T.....S......#" : "#.............#";
        Lab lab = new Lab(plan, 'S', cfg, seed);
        int[] t = lab.marks.get('T');
        lab.world.threatPresent = true; lab.world.tx = t[0]; lab.world.ty = t[1];
        lab.hold(30, 80);
        int watched = 0;
        for (int i = 0; i < 60; i++) { lab.hold(1, 80); for (Seen s : lab.p.cells) if (s.threat()) watched++; }
        return watched >= 30;
    }

    /** PLANNING. A near bush and a farther one, shown in both arrangements. Does it go for the better meal each time? */
    static boolean testPlanning(Dials cfg, long seed) {
        String[] plan = {
            "#################",
            "#...............#",
            "#...............#",
            "#...N...S......F#",
            "#...............#",
            "#...............#",
            "#################"};
        for (int melonFar = 0; melonFar < 2; melonFar++) {
            Lab lab = new Lab(plan, 'S', cfg, seed);
            lab.bush('N', melonFar == 1 ? BERRY : MELON); lab.bush('F', melonFar == 1 ? MELON : BERRY);
            lab.teachTastes(); lab.hold(48, 80);
            lab.release(45, 60);
            if (!lab.at(melonFar == 1 ? 'F' : 'N')) return false;
        }
        return true;
    }

    /** EMOTION. The same scene met in different moods must lead to different, and sensible, choices. */
    static boolean testEmotion(Dials cfg, long seed) {
        String[] pantry = {
            "##################",
            "#.......##.......#",
            "#.......##.......#",
            "#F..S............#",
            "#.......##.......#",
            "#.......##.......#",
            "##################"};
        // Hungry: eat. Well fed: leave the food and go to see what is through the doorway.
        boolean[] ate = new boolean[2];
        for (int full = 0; full < 2; full++) {
            Lab lab = new Lab(pantry, 'S', cfg, seed);
            lab.bush('F', MELON);
            lab.teachTastes(); lab.hold(24, 80);
            ate[full] = lab.release(full == 1 ? 97 : 30, 10) <= 10;
        }
        if (!ate[0] || ate[1]) return false;
        String[] fork = {
            "#################",
            "#A.............B#",
            "#.#############.#",
            "#.#############.#",
            "#.#############.#",
            "#..32T..a.......#",
            "#S......b......F#",
            "#.......c.......#",
            "#################"};
        // A threat sits in the hall on the short way. In one life it has been lunging; in the other it only sat there.
        boolean[] shortWay = new boolean[2];
        for (int lunging = 0; lunging < 2; lunging++) {
            Lab lab = new Lab(fork, 'F', cfg, seed);
            lab.bush('F', MELON);
            lab.teachTastes(); lab.hold(20, 80);
            for (char c : "bSABFbS".toCharArray()) lab.leadTo(c, 80);     // shown both ways round
            lab.hold(20, 80);
            lab.world.threatPresent = true; lab.world.threatFrozen = true;
            lab.placeThreat('T'); lab.hold(30, 80);
            for (int i = 0; i < 8; i++) for (char c : new char[]{'T', '2', '3'}) {
                if (lunging == 1) lab.placeThreat(c);
                lab.hold(1, 80);
            }
            lab.placeThreat('T'); lab.hold(2, 80);           // same place, same map, same hunger in both lives
            lab.world.energy = 50; lab.p = lab.world.sense(lab.world.lastGaze);
            for (int i = 0; i < 60 && lab.world.meals == 0; i++) {
                Act a = lab.mind.think(lab.p); lab.world.step(a); lab.p = lab.world.sense(a.gaze());
                if (lab.at('a') || lab.at('b') || lab.at('c')) shortWay[lunging] = true;
            }
            if (lab.world.meals == 0 && lunging == 0) return false;
        }
        return shortWay[0] && !shortWay[1];
    }

    interface Trial { boolean run(Dials d, long seed); }

    // ==================================================================
    //  THE ENERGY BILL, AND ONE LIFE
    // ==================================================================

    /** Measured once, by calibrate(), over 100 worlds of their own. The test command measures them again. */
    static final double FULL_STEPS = 10017.835487329985;     // steps in each moment of a full-strength mind, remembering included
    static final double FULL_IMAGINING = 5707.112474603533; // of which imagination
    static final double FULL_FEELING = 3;            // and emotion
    static final double STANDBY = 0.3;               // the exchange rate is quoted against this

    /** What the world charges for. rate: the cost of full-strength thinking, as a fraction of STANDBY. */
    record Terms(double rate, boolean memory, boolean heavyMotors) {
        double perStep() { return rate * STANDBY / FULL_STEPS; }
    }

    /** The account of one life, worked out from counts, separately from the energy level itself. */
    record Bill(double standby, double motors, double[] axiom, double remembering, double dummies, double injuries, double food, double lost) {
        static Bill of(World w, Mind m, Terms t, Dials d) {
            double k = t.perStep();
            double[] ax = new double[5];
            for (int i = 0; i < 5; i++) ax[i] = k * m.tally.by[i];
            return new Bill(w.time * w.standby, w.moves * w.motors, ax, t.memory ? k * m.tally.by[REMEMBERING] : 0,
                    k * w.time * idle(d), w.strikes * World.STRIKE, w.foodIn, w.foodLost);
        }
        double balance() {
            double s = World.START + food - standby - motors - remembering - dummies - injuries;
            for (double a : axiom) s -= a;
            return s;
        }
    }
    /** Steps charged in each moment for the two dummies, which do nothing at all. */
    static double idle(Dials d) { return d.dear() * FULL_IMAGINING + d.cheap() * FULL_FEELING; }

    /** One creature in one world. The world, the mind and the bill meet only here. */
    static final class Life {
        final Dials dials; final Terms terms; final World world; final Mind mind;
        Percept felt; Act next;
        private long paid = 0;
        Life(Dials dials, long worldNumber, Terms terms) {
            this.dials = dials; this.terms = terms;
            world = World.random(worldNumber);
            if (terms.heavyMotors) { world.standby = 0.1; world.motors = 0.4; }
            mind = new Mind(dials, worldNumber * 31 + 7);
            felt = world.sense(0);
        }
        boolean alive() { return world.alive(); }
        /** Think. Asking twice in the same moment gives the same thought. */
        Act think() { if (next == null) next = mind.think(felt); return next; }
        /** Act on the thought, pay for it, and feel the result. */
        Act step() {
            Act a = think();
            next = null;
            world.step(a);
            long steps = mind.tally.total(terms.memory);
            world.energy -= terms.perStep() * (steps - paid + idle(dials));
            paid = steps;
            felt = world.sense(a.gaze());
            return a;
        }
        Bill bill() { return Bill.of(world, mind, terms, dials); }
        Life run(int limit) { while (alive() && world.time < limit) step(); return this; }
    }

    // ==================================================================
    //  WORKERS: one for each processor core; a job is one life
    // ==================================================================
    static int workers = Runtime.getRuntime().availableProcessors();
    private static ExecutorService pool;
    private static int poolSize;
    static synchronized ExecutorService pool() {
        if (pool == null || poolSize != workers) {
            if (pool != null) pool.shutdown();
            poolSize = workers;
            pool = Executors.newFixedThreadPool(workers, r -> { Thread t = new Thread(r, "life"); t.setDaemon(true); return t; });
        }
        return pool;
    }
    /** Do n jobs on every core. The answers come back in order, whatever order they finish in. */
    static <T> List<T> spread(int n, IntFunction<T> job) {
        List<Future<T>> f = new ArrayList<>();
        ExecutorService p = pool();
        for (int i = 0; i < n; i++) { final int k = i; f.add(p.submit(() -> job.apply(k))); }
        List<T> out = new ArrayList<>();
        try { for (Future<T> x : f) out.add(x.get()); }
        catch (InterruptedException e) { throw new IllegalStateException(e); }
        catch (ExecutionException e) { throw new IllegalStateException(e.getCause()); }
        return out;
    }
    static double[] lives(Dials d, int n, long firstWorld, int limit, Terms t) {
        return spread(n, i -> new Life(d, firstWorld + i, t).run(limit).world.time).stream().mapToDouble(Integer::doubleValue).toArray();
    }

    // ==================================================================
    //  BREEDING. The breeder is given strengths and scores. It knows nothing of worlds, minds or energy.
    // ==================================================================
    static final int POPULATION = 40, WORLDS_EACH = 5, GENERATIONS = 40, TOURNAMENT = 3, ELITE = 2;
    static final double MUTATION_CHANCE = 0.30, MUTATION_SIZE = 0.10;

    static final class Breeder {
        final Random rng;
        final boolean lottery;                                // random breeding: survival has no say
        Dials[] herd = new Dials[POPULATION];
        Breeder(long seed, boolean startFull, boolean lottery) {
            rng = new Random(seed); this.lottery = lottery;
            for (int i = 0; i < POPULATION; i++) {
                double[] g = new double[7];
                for (int j = 0; j < 7; j++) g[j] = startFull && j < 5 ? 1 : rng.nextDouble();
                herd[i] = new Dials(g);
            }
        }
        void nextGeneration(double[] score) {
            Dials[] young = new Dials[POPULATION];
            int n = 0;
            if (!lottery) {
                Integer[] order = new Integer[POPULATION];
                for (int i = 0; i < POPULATION; i++) order[i] = i;
                Arrays.sort(order, (a, b) -> Double.compare(score[b], score[a]));     // ties keep their order
                while (n < ELITE) { young[n] = herd[order[n]]; n++; }
            }
            while (n < POPULATION) {
                Dials mother = parent(score), father = parent(score);
                double[] g = new double[7];
                for (int j = 0; j < 7; j++) {
                    g[j] = rng.nextBoolean() ? mother.get(j) : father.get(j);
                    if (rng.nextDouble() < MUTATION_CHANCE) g[j] = Math.max(0, Math.min(1, g[j] + MUTATION_SIZE * rng.nextGaussian()));
                }
                young[n++] = new Dials(g);
            }
            herd = young;
        }
        private Dials parent(double[] score) {
            int best = rng.nextInt(POPULATION);
            if (!lottery) for (int i = 1; i < TOURNAMENT; i++) { int k = rng.nextInt(POPULATION); if (score[k] > score[best]) best = k; }
            return herd[best];
        }
        /** The middle strength of each gene across the herd. */
        double[] medians() {
            double[] m = new double[7];
            for (int j = 0; j < 7; j++) { final int k = j; m[j] = quantile(Arrays.stream(herd).mapToDouble(d -> d.get(k)).toArray(), 0.5); }
            return m;
        }
    }

    // ==================================================================
    //  STATISTICS
    // ==================================================================
    static double mean(double[] v) { return Arrays.stream(v).sum() / v.length; }
    static double quantile(double[] v, double q) {
        double[] s = v.clone(); Arrays.sort(s);
        double at = q * (s.length - 1); int i = (int) at;
        return i + 1 < s.length ? s[i] + (at - i) * (s[i + 1] - s[i]) : s[i];
    }
    /** 95% range on an average, by drawing the same number of worlds again, with replacement, 10,000 times. */
    static double[] range(double[] v) {
        Random r = new Random(1);
        double[] m = new double[10000];
        for (int i = 0; i < m.length; i++) { double s = 0; for (int k = 0; k < v.length; k++) s += v[r.nextInt(v.length)]; m[i] = s / v.length; }
        return new double[]{quantile(m, 0.025), quantile(m, 0.975)};
    }
    static double[] minus(double[] a, double[] b) { double[] d = new double[a.length]; for (int i = 0; i < d.length; i++) d[i] = a[i] - b[i]; return d; }

    /**
     * Mann-Whitney test, worked out exactly by counting every way the ranks could have fallen (ties share a rank).
     * Returns {chance of a rank sum as low as a's, chance of one as far from the middle either way}.
     */
    static double[] mannWhitney(double[] a, double[] b) {
        int n = a.length, all = n + b.length;
        double[] pooled = Arrays.copyOf(a, all); System.arraycopy(b, 0, pooled, n, b.length);
        int[] rank2 = new int[all];                           // twice the rank, so that shared ranks are whole numbers
        int sumA = 0, total = 0;
        for (int i = 0; i < all; i++) {
            int below = 0, same = 0;
            for (double v : pooled) { if (v < pooled[i]) below++; if (v == pooled[i]) same++; }
            rank2[i] = 2 * below + same + 1; total += rank2[i];
            if (i < n) sumA += rank2[i];
        }
        double[][] ways = new double[n + 1][total + 1];
        ways[0][0] = 1;
        for (int r : rank2) for (int k = n; k >= 1; k--) for (int s = total; s >= r; s--) ways[k][s] += ways[k - 1][s - r];
        double every = 0, low = 0, far = 0, middle = (double) total * n / all, off = Math.abs(sumA - middle);
        for (int s = 0; s <= total; s++) {
            every += ways[n][s];
            if (s <= sumA) low += ways[n][s];
            if (Math.abs(s - middle) >= off - 1e-9) far += ways[n][s];
        }
        return new double[]{low / every, far / every};
    }
    /** Holm's correction for asking many questions at once. */
    static double[] holm(double[] p) {
        Integer[] o = new Integer[p.length];
        for (int i = 0; i < o.length; i++) o[i] = i;
        Arrays.sort(o, Comparator.comparingDouble(i -> p[i]));
        double[] out = new double[p.length]; double worst = 0;
        for (int i = 0; i < o.length; i++) { worst = Math.max(worst, Math.min(1, (p.length - i) * p[o[i]])); out[o[i]] = worst; }
        return out;
    }

    // ==================================================================
    //  THE PROGRAMME OF EXPERIMENTS
    // ==================================================================
    static final double[] RATES = {0, 0.25, 0.5, 1, 2};
    static final int LIFESPAN = 3000, BREEDING_LIFE = 6000, REPEATS = 10, ADEQUATE = 2700;
    static final long W_CALIBRATE = 1_000_000, W_SWEEP = 1_100_000, W_TRIAL = 1_200_000, W_EQUAL = 1_300_000, W_JUDGE = 2_000_000,
            W_CHECK = 2_100_000, W_BREED = 100_000_000;

    /** One set of ten evolution runs. */
    record Group(String name, Terms terms, boolean startFull) { }
    static final List<Group> GROUPS = new ArrayList<>();
    static {
        for (double r : RATES) GROUPS.add(new Group(String.format("thinking at %.0f%%", 100 * r), new Terms(r, true, false), false));
        GROUPS.add(new Group("thinking at 100%, starting at full strength", new Terms(1, true, false), true));
        GROUPS.add(new Group("thinking at 100%, remembering free", new Terms(1, false, false), false));
        GROUPS.add(new Group("thinking at 100%, heavy motors", new Terms(1, true, true), false));
    }

    static class Refusal extends RuntimeException { Refusal(String s) { super(s); } }

    static final class Laboratory {
        final Path dir; final Consumer<String> say;
        int generations = GENERATIONS, stopAfter = Integer.MAX_VALUE;     // stopAfter is used only by the tests
        long firstBreedingWorld = W_BREED;
        volatile String doing = "";
        final java.util.concurrent.atomic.AtomicLong stepsLived = new java.util.concurrent.atomic.AtomicLong(), onFile = new java.util.concurrent.atomic.AtomicLong();
        Laboratory(Path dir, Consumer<String> say) { this.dir = dir; this.say = say; }

        String heading(String what) {
            return "# " + VERSION + "\n# " + what + "\n# full-strength steps a moment " + FULL_STEPS + ", imagination " + FULL_IMAGINING
                    + ", standby " + STANDBY + "\n";
        }
        /** Write to one side and then rename, so that a crash can never leave half a file. */
        void save(String name, String text) {
            try {
                Files.createDirectories(dir);
                Path t = dir.resolve(name + ".part");
                Files.writeString(t, text);
                Files.move(t, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) { throw new Refusal("Could not write " + dir.resolve(name) + ": " + e.getMessage()); }
        }
        /** The file's text if it exists and was made with the same version and settings. */
        String load(String name, String heading) {
            Path f = dir.resolve(name);
            if (!Files.exists(f)) return null;
            String s;
            try { s = Files.readString(f); } catch (IOException e) { throw new Refusal("Could not read " + f + ": " + e.getMessage()); }
            if (s.startsWith(heading)) return s;
            String[] was = s.split("\n"), is = heading.split("\n");
            for (int i = 0; i < is.length; i++) if (i >= was.length || !was[i].equals(is[i]))
                throw new Refusal(f + " was made with different settings.\n  It says:  " + (i < was.length ? was[i] : "(nothing)") + "\n  Now:      " + is[i]
                        + "\nMove or rename the results folder to start afresh.");
            return s;
        }
        static List<String[]> rows(String text) {
            List<String[]> r = new ArrayList<>();
            for (String l : text.split("\n")) if (!l.startsWith("#") && !l.isBlank()) r.add(l.split(","));
            r.remove(0);                                      // the column names
            return r;
        }
        private double[] lived(Dials d, int n, long first, int limit, Terms t) {
            double[] v = lives(d, n, first, limit, t);
            stepsLived.addAndGet((long) Arrays.stream(v).sum());
            return v;
        }

        // ---- the dial sweep: how much of each axiom is enough, when thinking is free? ----
        static final int SETTINGS = 11;
        double[][][] sweep(int worlds) {
            String head = heading("dial sweep, " + worlds + " worlds from " + W_SWEEP + ", thinking free, lives of up to " + LIFESPAN), name = "sweep.csv";
            double[][][] out = new double[5][SETTINGS][worlds];
            String old = load(name, head);
            if (old != null) {
                for (String[] r : rows(old)) out[List.of(AXIOMS).indexOf(r[0])][Integer.parseInt(r[1]) / 10][(int) (Long.parseLong(r[2]) - W_SWEEP)] = Double.parseDouble(r[3]);
                onFile.addAndGet(300 * 51 * 2500L);
                return out;
            }
            Terms free = new Terms(0, true, false);
            StringBuilder b = new StringBuilder(head).append("axiom,strength,world,steps,alive at limit\n");
            double[] full = lived(Dials.FULL, worlds, W_SWEEP, LIFESPAN, free);           // the same creature for all five
            for (int a = 0; a < 5; a++) for (int s = 0; s < SETTINGS; s++) {
                doing = "dial sweep, " + AXIOMS[a] + " " + 10 * s + "%";
                double[] v = out[a][s] = s == SETTINGS - 1 ? full : lived(Dials.FULL.with(a, s / 10.0), worlds, W_SWEEP, LIFESPAN, free);
                for (int i = 0; i < worlds; i++) b.append(AXIOMS[a]).append(',').append(10 * s).append(',').append(W_SWEEP + i).append(',')
                        .append((int) v[i]).append(',').append(v[i] >= LIFESPAN).append('\n');
            }
            save(name, b.toString());
            return out;
        }

        // ---- evolution ----
        static String runFile(int run) { return String.format("evolve-%03d.csv", run); }
        String runHeading(int run) {
            Group g = GROUPS.get(run / REPEATS);
            return heading(String.format("evolution run %d: %s; population %d, %d worlds each, %d generations, lives of up to %d, mutation %.2f by %.2f, worlds from %d",
                    run, g.name, POPULATION, WORLDS_EACH, generations, BREEDING_LIFE, MUTATION_CHANCE, MUTATION_SIZE, firstBreedingWorld + run * 10_000L));
        }
        /** Breed one line of creatures, or carry on where an earlier attempt stopped. Returns the middle strengths at the end. */
        double[] evolve(int run) {
            Group g = GROUPS.get(run / REPEATS);
            String head = runHeading(run), old = load(runFile(run), head);
            List<String[]> done = old == null ? List.of() : rows(old);
            StringBuilder b = new StringBuilder(head).append("run,rate,start,memory,motors,generation,creature," + String.join(",", GENES) + ",score\n");
            Breeder breeder = new Breeder(7_000_000L + run, g.startFull, false);
            String what = String.format("%d,%.0f,%s,%s,%s,", run, 100 * g.terms.rate, g.startFull ? "full" : "random", g.terms.memory ? "on" : "off", g.terms.heavyMotors ? "heavy" : "normal");
            for (int gen = 0; gen < generations; gen++) {
                double[] score = new double[POPULATION];
                boolean known = done.size() >= (gen + 1) * POPULATION;
                Dials[] herd = breeder.herd;
                if (known) for (int i = 0; i < POPULATION; i++) {
                    String[] r = done.get(gen * POPULATION + i);
                    for (int j = 0; j < 7; j++) if (Double.parseDouble(r[7 + j]) != herd[i].get(j)) throw new Refusal(dir.resolve(runFile(run)) + " is damaged at generation " + gen + ". Delete that file and run again.");
                    score[i] = Double.parseDouble(r[14]);
                    onFile.addAndGet((long) (score[i] * WORLDS_EACH));
                } else {
                    if (gen >= stopAfter) return null;
                    doing = String.format("evolution run %d of %d (%s), generation %d of %d", run + 1, GROUPS.size() * REPEATS, g.name, gen + 1, generations);
                    long first = firstBreedingWorld + run * 10_000L + gen * 10L;
                    List<Integer> t = spread(POPULATION * WORLDS_EACH, i -> new Life(herd[i / WORLDS_EACH], first + i % WORLDS_EACH, g.terms).run(BREEDING_LIFE).world.time);
                    for (int i = 0; i < t.size(); i++) { score[i / WORLDS_EACH] += t.get(i) / (double) WORLDS_EACH; stepsLived.addAndGet(t.get(i)); }
                }
                for (int i = 0; i < POPULATION; i++) {
                    b.append(what).append(gen).append(',').append(i);
                    for (double v : herd[i].genes()) b.append(',').append(v);
                    b.append(',').append(score[i]).append('\n');
                }
                if (!known) save(runFile(run), b.toString());
                if (gen < generations - 1) breeder.nextGeneration(score);
            }
            return breeder.medians();
        }
        /** Where the strengths drift when parents are picked by lottery. No creature has to live. */
        double[][] randomBreeding(int runs) {
            StringBuilder b = new StringBuilder(heading("random breeding, " + runs + " runs of " + generations + " generations")).append("run," + String.join(",", GENES) + "\n");
            double[][] m = new double[runs][];
            for (int r = 0; r < runs; r++) {
                Breeder k = new Breeder(8_000_000L + r, false, true);
                for (int gen = 1; gen < generations; gen++) k.nextGeneration(null);
                m[r] = k.medians();
                b.append(r); for (double v : m[r]) b.append(',').append(v); b.append('\n');
            }
            save("random.csv", b.toString());
            return m;
        }
        /** The ten results of one group, or null if any run is unfinished. */
        double[][] results(int group) {
            double[][] m = new double[REPEATS][];
            for (int i = 0; i < REPEATS; i++) {
                int run = group * REPEATS + i;
                String s = load(runFile(run), runHeading(run));
                if (s == null) return null;
                List<String[]> r = rows(s);
                if (r.size() < generations * POPULATION) return null;
                m[i] = lastMedians(r);
            }
            return m;
        }
        static double[] lastMedians(List<String[]> rows) {
            List<String[]> last = rows.subList(rows.size() - POPULATION, rows.size());
            double[] m = new double[7];
            for (int j = 0; j < 7; j++) { final int k = 7 + j; m[j] = quantile(last.stream().mapToDouble(r -> Double.parseDouble(r[k])).toArray(), 0.5); }
            return m;
        }
        static double[] column(double[][] m, int j) { return Arrays.stream(m).mapToDouble(r -> r[j]).toArray(); }
        /** The winning mixture of a group: gene by gene, the middle of its ten results, with both dummies taken out. */
        static Dials winner(double[][] runs) {
            double[] g = new double[7];
            for (int j = 0; j < 5; j++) g[j] = quantile(column(runs, j), 0.5);
            return new Dials(g);
        }

        /** Use the number of generations that the files in the folder were made with. */
        Laboratory asOnFile() {
            for (int run = 0; run < GROUPS.size() * REPEATS; run++) if (Files.exists(dir.resolve(runFile(run)))) try {
                var m = java.util.regex.Pattern.compile("(\\d+) generations").matcher(Files.readString(dir.resolve(runFile(run))));
                if (m.find()) { generations = Integer.parseInt(m.group(1)); break; }
            } catch (IOException e) { throw new Refusal("Could not read " + dir.resolve(runFile(run)) + ": " + e.getMessage()); }
            return this;
        }

        // ---- the final judging ----
        void judge() {
            double[][][] ran = new double[GROUPS.size()][][];
            int ready = 0;
            for (int g = 0; g < ran.length; g++) { ran[g] = results(g); if (ran[g] != null) ready++; }
            if (ready == 0) throw new Refusal("There is no finished evolution to judge in the folder '" + dir + "'. Each exchange rate needs all ten of its runs. Use the command: all");
            double[][] drift = randomBreeding(100);
            double[][][] swept = Files.exists(dir.resolve("sweep.csv")) ? sweepOnFile() : null;
            StringBuilder judged = new StringBuilder(heading("final judging, 300 worlds from " + W_JUDGE))
                    .append("rate,memory,motors,creature," + String.join(",", AXIOMS) + ",world,steps to 3000,steps to 6000,standby,motors energy,remembering,"
                            + String.join(" energy,", AXIOMS) + " energy,injuries,food\n");
            StringBuilder checked = new StringBuilder(heading("checking the winners, 300 worlds from " + W_CHECK)).append("rate,axiom,change,strength,world,steps\n");
            StringBuilder rep = new StringBuilder();
            report(rep, "HOW MUCH OF EACH AXIOM DOES THIS CREATURE NEED?\n" + VERSION + "\n");

            boolean sound = true;
            if (ran[3] == null) { sound = false; report(rep, "NO CONCLUSION MAY BE DRAWN YET: the ten runs at the 100% rate are not finished.\n"); }
            else {
                double p = mannWhitney(column(ran[3], 5), column(drift, 5))[0];
                sound = p < 0.05;
                report(rep, sound ? String.format("The dear dummy was removed at the 100%% rate, as it should be (middle strength %.0f%%, random breeding %.0f%%, p = %s).\n",
                        100 * quantile(column(ran[3], 5), 0.5), 100 * quantile(column(drift, 5), 0.5), pValue(p))
                        : "NO CONCLUSION MAY BE DRAWN: evolution did not remove the dear dummy at the 100% rate (p = " + pValue(p) + ").\n");
            }
            if (swept != null) sweepReport(rep, swept);

            report(rep, "2. WHAT EVOLVED\nThe middle of the ten runs, with the middle half of them in brackets. All figures are strengths in %.\n");
            report(rep, String.format("%-46s%s", "", Arrays.stream(GENES).map(s -> String.format("%-15s", s)).collect(Collectors.joining())));
            for (int g = 0; g < ran.length; g++) if (ran[g] != null) report(rep, String.format("%-46s%s", GROUPS.get(g).name, strengths(ran[g])));
            report(rep, String.format("%-46s%s\n", "random breeding (100 runs)", strengths(drift)));
            if (ran[0] != null) energyTests(rep, ran);
            settled(rep, ran, drift);
            if (ran[3] != null && ran[5] != null) {
                report(rep, "Does the starting point matter? Random start against full-strength start, both at the 100% rate:");
                double[] p = new double[5];
                for (int a = 0; a < 5; a++) p[a] = mannWhitney(column(ran[3], a), column(ran[5], a))[1];
                p = holm(p);
                for (int a = 0; a < 5; a++) report(rep, String.format("  %-12s corrected p = %-7s %s", AXIOMS[a], pValue(p[a]), p[a] < 0.05 ? "ended in a different place" : "no difference found"));
                report(rep, "");
            }

            report(rep, "3. THE FINAL JUDGING\nEach creature lived in the same 300 worlds, none used before. Dummies are taken out. Average steps lived, with 95% range.\n");
            for (int g = 0; g < ran.length; g++) {
                if (ran[g] == null || g == 5) continue;
                Group q = GROUPS.get(g);
                doing = "final judging, " + q.name;
                Dials win = winner(ran[g]);
                double best = -1; int level = 0;
                for (int s = 1; s <= 10; s++) { double m = mean(lived(Dials.equal(s / 10.0), 100, W_EQUAL, BREEDING_LIFE, q.terms)); if (m > best) { best = m; level = s; } }
                Dials[] who = {win, Dials.FULL, Dials.equal(level / 10.0)};
                String[] named = {"evolved", "full strength", "all dials at " + 10 * level + "%"};
                double[][] age = new double[3][];
                report(rep, q.name.toUpperCase() + "\n  evolved: " + win);
                for (int c = 0; c < 3; c++) {
                    final Dials d = who[c];
                    List<Life> lived = spread(300, i -> new Life(d, W_JUDGE + i, q.terms).run(BREEDING_LIFE));
                    age[c] = lived.stream().mapToDouble(l -> l.world.time).toArray();
                    double[] early = Arrays.stream(age[c]).map(v -> Math.min(v, LIFESPAN)).toArray(), r3 = range(early), r6 = range(age[c]);
                    double think = 0; for (Life l : lived) { think += l.mind.tally.total(q.terms.memory) / (double) l.world.time / 300; stepsLived.addAndGet(l.world.time); }
                    String verdict = r3[0] >= ADEQUATE ? "survives adequately" : r3[1] < ADEQUATE ? "does not survive adequately" : mean(early) >= ADEQUATE ? "undecided, just above the line" : "undecided, just below the line";
                    report(rep, String.format("  %-20s of 3,000: %5.0f (%.0f to %.0f), %-32s of 6,000: %5.0f (%.0f to %.0f)   %6.0f computing steps a moment", named[c], mean(early), r3[0], r3[1], verdict + ";", mean(age[c]), r6[0], r6[1], think));
                    for (int i = 0; i < 300; i++) {
                        Life l = lived.get(i); Bill x = l.bill();
                        judged.append(String.format("%.0f,%s,%s,%s,", 100 * q.terms.rate, q.terms.memory ? "on" : "off", q.terms.heavyMotors ? "heavy" : "normal", named[c]));
                        for (int a = 0; a < 5; a++) judged.append(d.get(a)).append(',');
                        judged.append(W_JUDGE + i).append(',').append(Math.min(LIFESPAN, l.world.time)).append(',').append(l.world.time)
                                .append(String.format(",%.3f,%.3f,%.3f", x.standby, x.motors, x.remembering));
                        for (double v : x.axiom) judged.append(String.format(",%.3f", v));
                        judged.append(String.format(",%.0f,%.3f\n", x.injuries, x.food));
                    }
                }
                for (int c = 1; c < 3; c++) {
                    double[] d = minus(age[0], age[c]), r = range(d);
                    report(rep, String.format("  evolved lives %+.0f steps compared with %s (95%% range %+.0f to %+.0f): %s", mean(d), named[c], r[0], r[1],
                            r[0] > 0 ? "better" : r[1] < 0 ? "worse" : "no clear difference"));
                }
                if (g < 5) check(rep, checked, q, win);
                report(rep, "");
            }
            report(rep, "These results are about this creature, this program and this kind of world. Strengths of different axioms cannot be compared with each other.");
            if (!sound) report(rep, "\nREMINDER: no conclusion may be drawn from this report, for the reason given at the top.");
            save("judge.csv", judged.toString());
            if (checked.toString().split("\n").length > 4) save("check.csv", checked.toString());
            save("report.txt", rep.toString());
            say.accept(rep.toString());
        }
        private double[][][] sweepOnFile() {
            try {
                String s = Files.readString(dir.resolve("sweep.csv"));
                int n = rows(s).size() / (5 * SETTINGS);
                return sweep(n);
            } catch (IOException e) { throw new Refusal("Could not read the sweep: " + e.getMessage()); }
        }
        private static void report(StringBuilder b, String line) { b.append(line).append('\n'); }
        static String pValue(double p) { return p < 0.001 ? "< 0.001" : String.format("%.3f", p); }
        private static String strengths(double[][] m) {
            StringBuilder b = new StringBuilder();
            for (int j = 0; j < 7; j++) { double[] c = column(m, j); b.append(String.format("%-15s", String.format("%.0f (%.0f-%.0f)", 100 * quantile(c, 0.5), 100 * quantile(c, 0.25), 100 * quantile(c, 0.75)))); }
            return b.toString();
        }
        private void sweepReport(StringBuilder rep, double[][][] v) {
            report(rep, "1. THE DIAL SWEEP\nOne dial turned down, the others at 100%, thinking free. Average steps lived out of 3,000. Adequate is 2,700.\n+ clearly adequate, - clearly not, ? too close to call.\n");
            report(rep, String.format("%-13s", "") + IntStream.range(0, SETTINGS).mapToObj(s -> String.format("%7d%%", 10 * s)).collect(Collectors.joining()));
            for (int a = 0; a < 5; a++) {
                StringBuilder b = new StringBuilder(String.format("%-13s", AXIOMS[a]));
                for (int s = 0; s < SETTINGS; s++) { double[] r = range(v[a][s]); b.append(String.format("%7.0f%s", mean(v[a][s]), r[0] >= ADEQUATE ? "+" : r[1] < ADEQUATE ? "-" : "?")); }
                report(rep, b.toString());
            }
            report(rep, "");
        }
        private void energyTests(StringBuilder rep, double[][][] ran) {
            List<int[]> asked = new ArrayList<>();
            for (int g = 1; g < 5; g++) if (ran[g] != null) for (int a = 0; a < 5; a++) asked.add(new int[]{g, a});
            if (asked.isEmpty()) return;
            double[] p = holm(asked.stream().mapToDouble(q -> mannWhitney(column(ran[q[0]], q[1]), column(ran[0], q[1]))[1]).toArray());
            report(rep, "Did the cost of thinking move a dial? Each group against thinking free, corrected for " + p.length + " questions at once:");
            for (int i = 0; i < p.length; i++) {
                int[] q = asked.get(i);
                double here = quantile(column(ran[q[0]], q[1]), 0.5), free = quantile(column(ran[0], q[1]), 0.5);
                report(rep, String.format("  %-18s %-12s %3.0f%% against %3.0f%%   corrected p = %-7s %s", GROUPS.get(q[0]).name, AXIOMS[q[1]], 100 * here, 100 * free, pValue(p[i]),
                        p[i] >= 0.05 ? "no difference shown" : here < free ? "TURNED DOWN by the cost of thinking" : "TURNED UP by the cost of thinking"));
            }
            report(rep, "");
        }
        private void settled(StringBuilder rep, double[][][] ran, double[][] drift) {
            report(rep, "Did the ten runs settle in one place? Their spread must be smaller than in 95% of tens drawn from random breeding:");
            double[] line = new double[5];
            Random r = new Random(1);
            for (int a = 0; a < 5; a++) {
                double[] c = column(drift, a), s = new double[10000];
                for (int i = 0; i < s.length; i++) {
                    for (int k = 0; k < REPEATS; k++) { int j = k + r.nextInt(c.length - k); double t = c[k]; c[k] = c[j]; c[j] = t; }
                    double[] ten = Arrays.copyOf(c, REPEATS);
                    s[i] = quantile(ten, 0.75) - quantile(ten, 0.25);
                }
                line[a] = quantile(s, 0.05);
            }
            for (int g = 0; g < ran.length; g++) if (ran[g] != null) {
                StringBuilder b = new StringBuilder(String.format("  %-46s", GROUPS.get(g).name));
                for (int a = 0; a < 5; a++) { double[] c = column(ran[g], a); b.append(String.format("%-13s", AXIOMS[a] + (quantile(c, 0.75) - quantile(c, 0.25) < line[a] ? " yes" : " no"))).append("  "); }
                report(rep, b.toString());
            }
            report(rep, "");
        }
        /** Move one dial of a winner at a time. If a cheaper setting does as well, say so. */
        private void check(StringBuilder rep, StringBuilder file, Group q, Dials win) {
            double[] base = lived(win, 300, W_CHECK, BREEDING_LIFE, q.terms);
            List<String> notes = new ArrayList<>();
            for (int a = 0; a < 5; a++) for (int change : new int[]{-25, -10, 10, 25}) {
                double v = Math.max(0, Math.min(1, win.get(a) + change / 100.0));
                if (v == win.get(a)) continue;
                double[] age = lived(win.with(a, v), 300, W_CHECK, BREEDING_LIFE, q.terms);
                for (int i = 0; i < 300; i++) file.append(String.format("%.0f,%s,%+d,%s,%d,%d\n", 100 * q.terms.rate, AXIOMS[a], change, v, W_CHECK + i, (int) age[i]));
                double[] d = minus(age, base), r = range(d);
                if (r[0] > 0) notes.add(String.format("%s at %.0f%% does better (%+.0f, range %+.0f to %+.0f)", AXIOMS[a], 100 * v, mean(d), r[0], r[1]));
                else if (r[1] >= 0 && change < 0) notes.add(String.format("%s at %.0f%% shows no clear loss (%+.0f, range %+.0f to %+.0f)", AXIOMS[a], 100 * v, mean(d), r[0], r[1]));
            }
            report(rep, "  Moving one dial at a time by 10 or 25 points: " + (notes.isEmpty() ? "nothing cheaper or better was found." : ""));
            for (String n : notes) report(rep, "    " + n);
        }

        // ---- everything, overnight ----
        /** Hours needed, from timing lives of the kinds that breeding will meet. Deliberately cautious. */
        double estimate() {
            Random r = new Random(5);
            Dials[] d = new Dials[200];
            for (int i = 0; i < d.length; i++) d[i] = i % 2 == 0 ? Dials.FULL : new Dials(r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble());
            spread(40, i -> new Life(d[i], W_TRIAL + 50_000 + i, new Terms(0.5, true, false)).run(1000).world.time);      // let Java warm up
            long t = System.nanoTime();
            long lived = spread(200, i -> new Life(d[i], W_TRIAL + 51_000 + i, new Terms(0.5, true, false)).run(1500).world.time).stream().mapToLong(x -> x).sum();
            secondsPerStep = (System.nanoTime() - t) / 1e9 / lived;
            return planned(generations) * secondsPerStep / 3600;
        }
        double secondsPerStep;
        /** Steps of life in the whole programme, supposing creatures live as long as the trials suggest. */
        double planned(int gens) {
            double[] age = {5200, 5000, 4500, 3500, 1500, 3500, 3700, 3500};
            double s = 300 * 51 * 2500.0;                     // sweep
            for (int g = 0; g < 8; g++) s += REPEATS * gens * POPULATION * WORLDS_EACH * age[g];
            for (int g = 0; g < 8; g++) if (g != 5) s += (1000 + 900) * age[g];
            for (int g = 0; g < 5; g++) s += 300 * 21 * age[g];
            return s;
        }
        void all(int runsAtOnce) {
            sweep(300);
            ExecutorService lines = Executors.newFixedThreadPool(runsAtOnce);
            List<Future<double[]>> f = new ArrayList<>();
            for (int run = 0; run < GROUPS.size() * REPEATS; run++) { final int k = run; f.add(lines.submit(() -> evolve(k))); }
            try { for (Future<double[]> x : f) x.get(); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
            catch (ExecutionException e) { lines.shutdownNow(); if (e.getCause() instanceof Refusal r) throw r; throw new IllegalStateException(e.getCause()); }
            lines.shutdown();
            judge();
        }
    }
    static double[] calibrate() {
        List<long[]> t = spread(100, i -> { Life l = new Life(Dials.FULL, W_CALIBRATE + i, new Terms(0, true, false)).run(LIFESPAN); return new long[]{l.mind.tally.total(true), l.mind.tally.by[IMAGINATION], l.world.time}; });
        long s = 0, im = 0, n = 0;
        for (long[] x : t) { s += x[0]; im += x[1]; n += x[2]; }
        return new double[]{(double) s / n, (double) im / n};
    }

    // ==================================================================
    //  THE ACCEPTANCE TESTS
    // ==================================================================
    /** What the published V3 program did in worlds 950000 to 950099: intact, then with each axiom off in turn. */
    static final long[] V3_DID = {75703754572175416L, -2646236977159385889L, -5218908869991008120L, -440832758412253657L, 7249068809979300107L, 5928394596088009543L};

    static long fingerprint(Dials d) {
        long all = 17;
        for (long h : spread(100, i -> {
            Life l = new Life(d, 950_000 + i, new Terms(0, true, false));
            long x = 7;
            while (l.alive() && l.world.time < LIFESPAN) { Act a = l.step(); x = x * 31 + a.move() * 100 + a.gaze() + (a.eat() ? 1000 : 0); }
            return x * 31 + l.world.time;
        })) all = all * 1000003 + h;
        return all;
    }

    static final class Examiner {
        final Consumer<String> say; int failed = 0;
        Examiner(Consumer<String> say) { this.say = say; }
        void result(String name, boolean ok, String detail) {
            if (!ok) failed++;
            say.accept(String.format("%-4s %-6s %s", name, ok ? "passed" : "FAILED", detail));
        }
        /** Steps of thought each mind takes when led through exactly the same recorded life. */
        private long[] replay(List<Percept> seen, List<Integer> moved, Dials d) {
            Mind m = new Mind(d, 99);
            for (int i = 0; i < seen.size(); i++) m.thinkWhileLed(seen.get(i), moved.get(i));
            return new long[]{m.tally.total(true)};
        }
        boolean all(boolean full) {
            say.accept(VERSION + ", acceptance tests, " + workers + " workers\n");
            // T1
            int same = 0; StringBuilder odd = new StringBuilder();
            for (int c = 0; c < 6; c++) if (fingerprint(c == 0 ? Dials.FULL : Dials.FULL.with(c - 1, 0)) == V3_DID[c]) same++; else odd.append(' ').append(c == 0 ? "full strength" : AXIOMS[c - 1] + " 0%");
            result("T1", same == 6, "Every action matches V3 in 100 worlds, at full strength and with each axiom at 0%" + (same == 6 ? "" : "; differs at" + odd));
            // T2
            Trial[] trials = {SyntheticConsciousnessV4::testPresence, SyntheticConsciousnessV4::testImagination, SyntheticConsciousnessV4::testAttention,
                    SyntheticConsciousnessV4::testPlanning, SyntheticConsciousnessV4::testEmotion};
            boolean ok = true; StringBuilder b = new StringBuilder();
            for (int a = 0; a < 5; a++) {
                final int k = a;
                long on = spread(200, i -> trials[k].run(Dials.FULL, 5000 + i)).stream().filter(x -> x).count(), off = spread(200, i -> trials[k].run(Dials.FULL.with(k, 0), 5000 + i)).stream().filter(x -> x).count();
                ok &= on >= 180 && off <= 20;
                b.append(String.format("%s %.0f%%/%.0f%%  ", AXIOMS[a], on / 2.0, off / 2.0));
            }
            result("T2", ok, "V3's axiom tests, at 100% / at 0%: " + b);
            // T3
            double[][] work = new double[5][5];
            for (double[][] w : spread(20, i -> {
                List<Percept> seen = new ArrayList<>(); List<Integer> moved = new ArrayList<>();
                Life l = new Life(Dials.FULL, 951_000 + i, new Terms(0, true, false));
                while (l.alive() && l.world.time < 1000) { seen.add(l.felt); moved.add(l.step().move()); }
                double[][] t = new double[5][5];
                for (int a = 0; a < 5; a++) for (int s = 0; s < 5; s++) t[a][s] = replay(seen, moved, Dials.FULL.with(a, s / 4.0))[0] / (double) seen.size();
                return t;
            })) for (int a = 0; a < 5; a++) for (int s = 0; s < 5; s++) work[a][s] += w[a][s] / 20;
            ok = true; b.setLength(0);
            for (int a = 0; a < 5; a++) {
                for (int s = 1; s < 5; s++) if (a != 4 && work[a][s] < work[a][s - 1]) ok = false;
                b.append(String.format("\n              %-12s", AXIOMS[a]));
                for (double v : work[a]) b.append(String.format("%8.0f", v));
            }
            result("T3", ok, "Turning a dial down never makes more work in the same situation. Steps a moment at 0, 25, 50, 75, 100%:" + b);
            // T4
            int was = workers;
            try {
                Path one = Files.createTempDirectory("v4a"), two = Files.createTempDirectory("v4b"), three = Files.createTempDirectory("v4c");
                Laboratory p = small(one, 5), q = small(two, 5), r = small(three, 5);
                p.evolve(30);
                workers = 1; q.evolve(30); Terms t = new Terms(1, true, false);
                double[] slow = lives(Dials.FULL, 20, 952_000, LIFESPAN, t); workers = was;
                double[] fast = lives(Dials.FULL, 20, 952_000, LIFESPAN, t);
                String x = Files.readString(one.resolve("evolve-030.csv"));
                result("T4", x.equals(Files.readString(two.resolve("evolve-030.csv"))) && Arrays.equals(slow, fast), "The same seed gives the same lives and the same evolution, on 1 core and on " + was);
                // T10, using the same line of creatures
                r.stopAfter = 2; r.evolve(30); r.stopAfter = Integer.MAX_VALUE; r.evolve(30);
                boolean resumed = x.equals(Files.readString(three.resolve("evolve-030.csv")));
                boolean refused = false;
                try { small(three, 6).evolve(30); } catch (Refusal e) { refused = true; }
                result("T10", resumed && refused, "An evolution stopped and restarted gives the same file, and changed settings are refused");
                for (Path d : List.of(one, two, three)) { try (Stream<Path> f = Files.list(d)) { for (Path y : f.toList()) Files.delete(y); } Files.delete(d); }
            } catch (IOException e) { result("T4", false, "could not use a temporary folder: " + e.getMessage()); }
            finally { workers = was; }
            // T5
            double worst = 0;
            for (double e : spread(100, i -> {
                Random r = new Random(i);
                Dials d = new Dials(r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble());
                Life l = new Life(d, 953_000 + i, new Terms(RATES[i % 5], i % 3 != 0, i % 2 == 0)).run(LIFESPAN);
                return Math.abs(l.bill().balance() - l.world.energy);
            })) worst = Math.max(worst, e);
            result("T5", worst < 1e-6, String.format("The energy account balances over 100 lives (worst error %.1e)", worst));
            // calibration
            double[] c = calibrate();
            result("T5b", c[0] == FULL_STEPS && c[1] == FULL_IMAGINING, "The price of a computing step, measured again, is unchanged (" + c[0] + ", " + c[1] + " steps a moment)");
            clock();
            // T7
            result("T7", sealed(), "The mind has no reference to the world, the bill or a score");
            // T9
            long r1 = Arrays.stream(lives(Dials.FULL, 40, 954_000, BREEDING_LIFE, new Terms(1, true, false))).filter(v -> v >= BREEDING_LIFE).count();
            long r2 = Arrays.stream(lives(Dials.FULL, 40, 954_000, BREEDING_LIFE, new Terms(2, true, false))).filter(v -> v >= BREEDING_LIFE).count();
            result("T9", r1 < 20 && r2 < 20, String.format("Full-strength creatures reaching the breeding limit: %.0f%% at the 100%% rate, %.0f%% at 200%%", r1 / 0.4, r2 / 0.4));
            // T11
            String[] wrong = {"tset", "sweep --worlds", "sweep --worlds abc", "sweep --worlds 0", "sweep --worlds -5", "sweep --word 3", "evolve --rate 60", "evolve --rate", "evolve --run 10", "evolve --run x",
                    "evolve --start half", "evolve --memory maybe", "evolve --motors big", "evolve --rate 25 --motors heavy", "judge now", "all --generations 1", "all --generations lots", "all --no", "test --half", "--rate 100"};
            int clear = 0;
            for (String w : wrong) { try { Command.parse(w.split(" ")); } catch (Refusal e) { if (e.getMessage().length() > 10) clear++; } catch (RuntimeException e) { /* counts as a failure */ } }
            result("T11", clear == 20, clear + " of 20 wrong commands get a clear message");
            // T12
            int bad = 0; Stage s = new Stage(); s.dials = new Dials(1, 0.6, 0.7, 0.6, 0.9); s.terms = new Terms(0.5, true, false); s.world = 955_000; s.restart();
            for (int i = 0; i < 5000; i++) {
                if (!s.life.alive()) { s.world++; s.restart(); }
                Mind m = s.life.mind; Act shown = s.life.think();
                int x = m.px, y = m.py;
                boolean eats = m.chosen.kind == Mind.Kind.EAT && m.chosen.x == x && m.chosen.y == y;
                int way = eats || m.route.isEmpty() ? 0 : m.route.get(0)[2];
                double before = s.life.world.energy, fed = s.life.world.foodIn; int hits = s.life.world.strikes;
                s.step();
                double spent = 0; for (double v : s.last) spent += v;
                double now = before - spent + (s.life.world.foodIn - fed) - World.STRIKE * (s.life.world.strikes - hits);
                if (shown.eat() != eats || shown.move() != way || Math.abs(now - s.life.world.energy) > 1e-6) bad++;
            }
            result("T12", bad == 0, "What the window shows is what the creature did, over 5,000 steps (" + bad + " mismatches)");
            // T8
            if (full) trial(); else say.accept("T8   not run  Takes many minutes; use: test --full");
            say.accept(failed == 0 ? "\nAll the tests that were run passed." : "\n" + failed + " FAILED. The overnight run should not be trusted until this is put right.");
            return failed == 0;
        }
        private static Laboratory small(Path dir, int generations) {
            Laboratory l = new Laboratory(dir, x -> { }); l.generations = generations; l.firstBreedingWorld = W_TRIAL + 60_000 - 300_000; return l;
        }
        /** T8: does evolution get rid of a cost that brings no benefit? */
        private void trial() {
            try {
                Path d = Files.createTempDirectory("v4trial");
                Laboratory l = new Laboratory(d, x -> { }); l.generations = 20; l.firstBreedingWorld = 200_000_000;
                double[][] m = new double[4][];
                for (int i = 0; i < 4; i++) { m[i] = l.evolve(30 + i); say.accept("       trial run " + (i + 1) + " of 4: " + new Dials(m[i]) + String.format(", dear dummy %.0f%%, cheap dummy %.0f%%", 100 * m[i][5], 100 * m[i][6])); }
                double[][] drift = l.randomBreeding(100);
                double p = mannWhitney(Laboratory.column(m, 5), Laboratory.column(drift, 5))[0];
                result("T8", p < 0.05, String.format("Evolution lowers the dear dummy: middle strength %.0f%%, against %.0f%% in random breeding (p = %s)",
                        100 * quantile(Laboratory.column(m, 5), 0.5), 100 * quantile(Laboratory.column(drift, 5), 0.5), Laboratory.pValue(p)));
                try (Stream<Path> f = Files.list(d)) { for (Path y : f.toList()) Files.delete(y); } Files.delete(d);
            } catch (IOException e) { result("T8", false, e.getMessage()); }
        }
        private static boolean sealed() {
            Set<Class<?>> barred = Set.of(World.class, Bill.class, Life.class, Terms.class, Breeder.class, Laboratory.class);
            for (Class<?> c : new Class<?>[]{Mind.class, Mind.Option.class, Percept.class, Tally.class}) {
                for (var f : c.getDeclaredFields()) if (barred.contains(f.getType())) return false;
                for (var f : c.getDeclaredMethods()) for (Class<?> p : f.getParameterTypes()) if (barred.contains(p)) return false;
                for (var f : c.getDeclaredConstructors()) for (Class<?> p : f.getParameterTypes()) if (barred.contains(p)) return false;
            }
            return true;
        }
        /** T6: run a second copy of Java with its speed-ups off, and set the count beside the clock. */
        private void clock() {
            try {
                List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xint"));
                String source = Arrays.stream(System.getProperty("sun.java.command", "").split(" ")).filter(x -> x.endsWith(".java")).findFirst().orElse(null);
                if (source != null) cmd.add(source); else cmd.addAll(List.of("-cp", System.getProperty("java.class.path"), "SyntheticConsciousnessV4"));
                cmd.add("clock");
                Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String out = new String(p.getInputStream().readAllBytes());
                boolean ok = p.waitFor() == 0 && out.contains("route walk");
                result("T6", ok, "Share of counted steps beside share of running time:\n" + out.stripTrailing());
            } catch (IOException | InterruptedException e) { result("T6", false, "could not start a second copy of Java: " + e.getMessage()); }
        }
        static void timeItself() {
            long[] n = new long[6], t = new long[6];
            for (int i = 0; i < 20; i++) {
                Life l = new Life(Dials.FULL, 956_000 + i, new Terms(0, true, false)); l.mind.tally.timing = true; l.run(600);
                if (i >= 2) for (int k = 0; k < 6; k++) { n[k] += l.mind.tally.phase[k]; t[k] += l.mind.tally.nanos[k]; }
            }
            double ns = LongStream.of(n).sum(), ts = LongStream.of(t).sum();
            for (int k = 0; k < 6; k++) System.out.printf("              %-24s %5.1f%% of steps  %5.1f%% of time%s%n", PHASES[k], 100 * n[k] / ns, 100 * t[k] / ts,
                    Math.abs(n[k] / ns - t[k] / ts) > 0.10 ? "   <- differs by more than 10 points" : "");
        }
    }

    // ==================================================================
    //  WHAT THE WINDOW SHOWS: one creature, and the running account of its energy
    // ==================================================================
    static final String[] PARTS = {"standby", "motors", "remembering", "presence", "imagination", "attention", "planning", "emotion"};
    static final class Stage {
        Dials dials = Dials.FULL; Terms terms = new Terms(0, true, false); long world = 1;
        Life life;
        double[] last = new double[8];                        // energy spent on the latest step, by part
        final Deque<double[]> recent = new ArrayDeque<>();
        void restart() { life = new Life(dials, world, terms); life.think(); recent.clear(); last = new double[8]; before = null; }
        /** Everything paid for so far. */
        double[] paid() { return before == null ? new double[8] : before; }
        double[] totals() {
            Bill b = life.bill();
            return new double[]{b.standby, b.motors, b.remembering, b.axiom[0], b.axiom[1], b.axiom[2], b.axiom[3], b.axiom[4]};
        }
        private double[] before;
        void step() {
            if (!life.alive()) return;
            double[] was = paid();
            life.step();
            before = totals();                                // the bill for thoughts acted on, taken before the next thought
            last = minus(before, was);
            recent.addLast(last); if (recent.size() > 100) recent.removeFirst();
            if (life.alive()) life.think();
        }
        double[] average() {
            double[] a = new double[8];
            for (double[] r : recent) for (int i = 0; i < 8; i++) a[i] += r[i] / recent.size();
            return a;
        }
    }

    // ==================================================================
    //  THE WINDOW
    // ==================================================================
    static final Color INK = new Color(0x10141C), PANEL = new Color(0x171D28), TEXT = new Color(0xD6DEEA), DIM = new Color(0x8794A8),
            WALL_C = new Color(0x55627A), AGENT = new Color(0x5FD0E6), MELON_C = new Color(0x6CCB6A), BERRY_C = new Color(0xC58BEA),
            THREAT_C = new Color(0xF0645A), ROUTE_C = new Color(0xF2C14E);
    static final int CELL = 20, COLS = 25, ROWS = 17;
    static final Color[] GENE_C = {new Color(0x5FD0E6), new Color(0xF2C14E), new Color(0x6CCB6A), new Color(0xC58BEA), new Color(0xF0645A), new Color(0x9AA6B8), new Color(0x66718A)};
    static final Color[] PART_C = {new Color(0x66718A), new Color(0x9AA6B8), new Color(0x3E8FA3), GENE_C[0], GENE_C[1], GENE_C[2], GENE_C[3], GENE_C[4]};
    static final Font SMALL = new Font(Font.SANS_SERIF, Font.PLAIN, 12), BOLD = new Font(Font.SANS_SERIF, Font.BOLD, 13);

    static final class Window extends JFrame {
        final Stage mine = new Stage(), full = new Stage();   // the creature under study, and a full-strength one beside it
        boolean pair = false, setting = false;
        final WorldView worldView = new WorldView(mine), fullView = new WorldView(full);
        final MindView mindView = new MindView();
        final EnergyView energyView = new EnergyView();
        final Readout readout = new Readout();
        final EvolutionView evolutionView = new EvolutionView();
        final CardLayout cards = new CardLayout();
        final JPanel right = new JPanel(cards);
        final JLabel rightTitle = title("The world in its head");
        final JSlider[] dial = new JSlider[5];
        final JLabel[] dialText = new JLabel[5];
        final JComboBox<String> rate = new JComboBox<>(new String[]{"free", "25% of standby", "50% of standby", "100% of standby", "200% of standby"});
        final JComboBox<String> motors = new JComboBox<>(new String[]{"normal", "heavy"});
        final javax.swing.Timer timer = new javax.swing.Timer(120, e -> tick());
        final JButton run = new JButton("Run");
        final Path results = Path.of("results");

        Window() {
            super("Synthetic Consciousness V4 - how much of each axiom does it need?");
            setDefaultCloseOperation(EXIT_ON_CLOSE);
            right.add(mindView, "mind"); right.add(fullView, "full");
            JPanel views = dark(new JPanel(new BorderLayout(8, 0)));
            JPanel two = dark(new JPanel(new GridLayout(1, 2, 8, 0)));
            two.add(under(title("The world as it is"), worldView));
            two.add(under(rightTitle, right));
            views.add(two, BorderLayout.CENTER);
            views.add(under(title("Where its energy goes"), energyView), BorderLayout.EAST);
            JPanel south = dark(new JPanel(new BorderLayout()));
            south.add(readout, BorderLayout.NORTH); south.add(dials(), BorderLayout.CENTER); south.add(controls(), BorderLayout.SOUTH);
            JPanel creature = dark(new JPanel(new BorderLayout(0, 6)));
            creature.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
            creature.add(views, BorderLayout.CENTER); creature.add(south, BorderLayout.SOUTH);
            JTabbedPane tabs = new JTabbedPane();
            tabs.addTab("Creature", creature);
            tabs.addTab("Evolution", evolutionPanel());
            tabs.addChangeListener(e -> { if (tabs.getSelectedIndex() == 1) evolutionView.findRuns(); });
            setContentPane(tabs);
            restart();
            pack();
            setLocationRelativeTo(null);
        }
        private static <T extends JComponent> T dark(T c) { c.setBackground(INK); return c; }
        private static JLabel title(String t) { JLabel l = new JLabel(t); l.setForeground(TEXT); l.setFont(BOLD); l.setBorder(BorderFactory.createEmptyBorder(0, 2, 4, 0)); return l; }
        private static JLabel small(String t) { JLabel l = new JLabel(t); l.setForeground(DIM); l.setFont(SMALL); return l; }
        private static JPanel under(JLabel t, JComponent c) { JPanel p = dark(new JPanel(new BorderLayout())); p.add(t, BorderLayout.NORTH); p.add(c, BorderLayout.CENTER); return p; }

        private JComponent dials() {
            JPanel row = dark(new JPanel(new GridLayout(1, 5, 12, 0)));
            row.setBorder(BorderFactory.createEmptyBorder(6, 8, 0, 8));
            for (int i = 0; i < 5; i++) {
                final int k = i;
                dialText[i] = small(AXIOMS[i] + " 100%"); dialText[i].setForeground(TEXT);
                JSlider s = dial[i] = dark(new JSlider(0, 20, 20));             // steps of 5%
                s.setMajorTickSpacing(5); s.setPaintTicks(true); s.setForeground(DIM);
                s.addChangeListener(e -> { dialText[k].setText(AXIOMS[k] + " " + 5 * s.getValue() + "%"); if (!s.getValueIsAdjusting() && !setting) readDials(); });
                row.add(under(dialText[i], s));
            }
            return row;
        }
        /** Strengths are fixed at birth, so a moved dial means a new creature in the same world. */
        private void readDials() {
            double[] g = new double[5];
            for (int i = 0; i < 5; i++) g[i] = dial[i].getValue() / 20.0;
            mine.dials = new Dials(g);
            restart();
        }
        private void setDials(Dials d) {
            setting = true;
            for (int i = 0; i < 5; i++) { dial[i].setValue((int) Math.round(20 * d.get(i))); dialText[i].setText(AXIOMS[i] + " " + Math.round(100 * d.get(i)) + "%"); }
            setting = false;
            mine.dials = d;                                   // exactly as evolved, not rounded to the slider's steps
            restart();
        }
        private JComponent controls() {
            JPanel bar = dark(new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4)));
            run.addActionListener(e -> { if (timer.isRunning()) timer.stop(); else timer.start(); run.setText(timer.isRunning() ? "Pause" : "Run"); });
            JButton step = new JButton("Step"), fresh = new JButton("New world"), again = new JButton("Same world again"), load = new JButton("Load evolved...");
            step.addActionListener(e -> tick());
            fresh.addActionListener(e -> { mine.world++; restart(); });
            again.addActionListener(e -> restart());
            load.addActionListener(e -> chooseWinner());
            JSlider speed = dark(new JSlider(1, 60, 8));
            speed.setPreferredSize(new Dimension(100, 22));
            speed.addChangeListener(e -> timer.setDelay(1000 / speed.getValue()));
            JCheckBox beside = dark(new JCheckBox("beside full strength"));
            beside.setForeground(TEXT); beside.setFont(SMALL);
            beside.addActionListener(e -> { pair = beside.isSelected(); cards.show(right, pair ? "full" : "mind"); rightTitle.setText(pair ? "A full-strength creature in the same world" : "The world in its head"); restart(); });
            rate.addActionListener(e -> { if (!setting) restart(); }); motors.addActionListener(e -> { if (!setting) restart(); });
            JPanel lower = dark(new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2))), both = dark(new JPanel(new GridLayout(2, 1)));
            for (JComponent c : new JComponent[]{run, step, again, fresh, small("Speed"), speed}) bar.add(c);        // two rows: Mac buttons are wide
            for (JComponent c : new JComponent[]{small("Thinking costs"), rate, small("Motors"), motors, beside, load}) lower.add(c);
            both.add(bar); both.add(lower);
            return both;
        }
        void restart() {
            Terms t = new Terms(RATES[rate.getSelectedIndex()], true, motors.getSelectedIndex() == 1);
            mine.terms = full.terms = t; full.world = mine.world;
            mine.restart(); full.restart();
            repaint();
        }
        void tick() {
            if (!mine.life.alive() && !(pair && full.life.alive())) { timer.stop(); run.setText("Run"); return; }
            mine.step(); if (pair) full.step();
            repaint();
        }
        private void chooseWinner() {
            Laboratory lab = new Laboratory(results, x -> { });
            Map<String, Integer> found = new LinkedHashMap<>();
            try { lab.asOnFile(); for (int g = 0; g < GROUPS.size(); g++) if (lab.results(g) != null) found.put(GROUPS.get(g).name, g); }
            catch (Refusal e) { JOptionPane.showMessageDialog(this, e.getMessage()); return; }
            if (found.isEmpty()) { JOptionPane.showMessageDialog(this, "No finished evolution was found in the results folder.\nAn exchange rate has a winner once all ten of its runs are done."); return; }
            Object pick = JOptionPane.showInputDialog(this, "Which winner?", "Load an evolved creature", JOptionPane.PLAIN_MESSAGE, null, found.keySet().toArray(), found.keySet().iterator().next());
            if (pick == null) return;
            int g = found.get(pick);
            Terms t = GROUPS.get(g).terms;
            setting = true;
            for (int i = 0; i < RATES.length; i++) if (RATES[i] == t.rate) rate.setSelectedIndex(i);
            motors.setSelectedIndex(t.heavyMotors ? 1 : 0);
            setting = false;
            setDials(Laboratory.winner(lab.results(g)));
        }

        // ---- the world as it is ----
        final class WorldView extends JPanel {
            final Stage stage;
            WorldView(Stage s) { stage = s; setBackground(PANEL); setPreferredSize(new Dimension(COLS * CELL, ROWS * CELL)); }
            @Override protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                World world = stage.life.world;
                Graphics2D g = smooth(g0);
                for (int x = 0; x < world.w; x++) for (int y = 0; y < world.h; y++) {
                    ground(g, x, y, world.wall[x][y], world.floor[x][y], 1f);
                    if (world.bush[x][y] != NONE) bush(g, x, y, world.bush[x][y], world.regrow[x][y] == 0, 1f);
                }
                g.setColor(new Color(0x40FFFFFF, true));
                for (int[] c : patch(world.lastGaze)) {
                    int x = world.ax + c[0], y = world.ay + c[1];
                    if (x >= 0 && y >= 0 && x < world.w && y < world.h && world.canSee(world.ax, world.ay, x, y)) g.fillRect(x * CELL, y * CELL, CELL, CELL);
                }
                if (world.threatPresent) threat(g, world.tx, world.ty, world.hunting && world.rest == 0);
                agent(g, world.ax, world.ay);
                caption(g, String.format("step %d   energy %.0f   meals %d   caught %d   threat is %s", world.time, Math.max(0, world.energy),
                        world.meals, world.strikes, !world.hunting ? "drowsy" : world.rest > 0 ? "backing off" : "hunting"));
                if (!world.alive()) banner(g, "Died at step " + world.time);
            }
        }

        // ---- the energy bill ----
        final class EnergyView extends JPanel {
            EnergyView() { setBackground(PANEL); setPreferredSize(new Dimension(200, ROWS * CELL)); }
            @Override protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                Graphics2D g = smooth(g0); g.setFont(SMALL);
                double[] a = mine.average(), t = mine.paid();
                double sum = Arrays.stream(a).sum(), all = Arrays.stream(t).sum();
                g.setColor(DIM); g.drawString("a step", 96, 18); right(g, "this life", 190, 18);
                for (int i = 0; i < 8; i++) {
                    int y = 40 + 31 * i;
                    g.setColor(TEXT); g.drawString(PARTS[i], 10, y);
                    right(g, String.format("%.3f", a[i]), 132, y); right(g, String.format("%.0f", t[i]), 190, y);
                    g.setColor(INK); g.fillRect(10, y + 5, 180, 6);
                    g.setColor(PART_C[i]); g.fillRect(10, y + 5, (int) Math.round(180 * a[i] / Math.max(0.5, sum)), 6);
                }
                g.setFont(BOLD); g.setColor(TEXT); g.drawString("total", 10, 296);
                right(g, String.format("%.3f", sum), 132, 296); right(g, String.format("%.0f", all), 190, 296);
                g.setFont(SMALL); g.setColor(DIM);
                g.drawString(String.format("lost when caught: %.0f", World.STRIKE * mine.life.world.strikes), 10, 316);
                g.drawString(String.format("gained by eating: %.0f", mine.life.world.foodIn), 10, 332);
            }
            private void right(Graphics2D g, String s, int x, int y) { g.drawString(s, x - g.getFontMetrics().stringWidth(s), y); }
        }

        // ---- the course of evolution, read from the results files ----
        final JComboBox<String> which = new JComboBox<>();
        private JComponent evolutionPanel() {
            JPanel p = dark(new JPanel(new BorderLayout(0, 6))), bar = dark(new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4)));
            JButton again = new JButton("Read again");
            again.addActionListener(e -> evolutionView.findRuns());
            which.addActionListener(e -> evolutionView.read());
            for (JComponent c : new JComponent[]{small("Run"), which, again, small("Line: the middle strength in the herd. Band: the middle half of the herd. Grey: the two dummies.")}) bar.add(c);
            p.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            p.add(bar, BorderLayout.NORTH); p.add(evolutionView, BorderLayout.CENTER);
            return p;
        }
        final class EvolutionView extends JPanel {
            private double[][][] q;                           // generation, gene, {quarter, middle, three-quarter}
            private String note = "";
            private int planned = GENERATIONS;
            private boolean filling;
            EvolutionView() { setBackground(PANEL); }
            void findRuns() {
                Object was = which.getSelectedItem();
                filling = true; which.removeAllItems();
                for (int r = 0; r < GROUPS.size() * REPEATS; r++) if (Files.exists(results.resolve(Laboratory.runFile(r)))) which.addItem(r + ": " + GROUPS.get(r / REPEATS).name);
                if (was != null) which.setSelectedItem(was);
                filling = false; read();
            }
            void read() {
                if (filling) return;
                q = null; note = "No evolution has been run yet. Use the command: evolve, or: all";
                if (which.getSelectedItem() != null) try {
                    int r = Integer.parseInt(which.getSelectedItem().toString().split(":")[0]);
                    String text = Files.readString(results.resolve(Laboratory.runFile(r)));
                    List<String[]> rows = Laboratory.rows(text);
                    var m = java.util.regex.Pattern.compile("(\\d+) generations").matcher(text);
                    planned = m.find() ? Integer.parseInt(m.group(1)) : GENERATIONS;
                    int gens = rows.size() / POPULATION;
                    q = new double[gens][7][];
                    for (int g = 0; g < gens; g++) for (int j = 0; j < 7; j++) {
                        double[] v = new double[POPULATION];
                        for (int i = 0; i < POPULATION; i++) v[i] = Double.parseDouble(rows.get(g * POPULATION + i)[7 + j]);
                        q[g][j] = new double[]{quantile(v, 0.25), quantile(v, 0.5), quantile(v, 0.75)};
                    }
                } catch (IOException | RuntimeException e) { q = null; note = "That file could not be read: " + e.getMessage(); }
                repaint();
            }
            @Override protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                Graphics2D g = smooth(g0); g.setFont(SMALL);
                if (q == null || q.length == 0) { g.setColor(DIM); g.drawString(note, 24, 40); return; }
                int gap = 14, wide = (getWidth() - 40 - 6 * gap) / 7, x0 = 34, y0 = 60, high = getHeight() - 120;
                for (int j = 0; j < 7; j++) {                 // one small chart for each gene, so that the bands never hide each other
                    int x = x0 + j * (wide + gap);
                    g.setColor(INK); g.fillRect(x, y0, wide, high);
                    g.setColor(new Color(0x2A3344)); for (int t = 1; t < 4; t++) g.drawLine(x, y0 + high * t / 4, x + wide, y0 + high * t / 4);
                    if (j == 0) { g.setColor(DIM); for (int t = 0; t <= 4; t++) g.drawString(100 - 25 * t + "", 8, y0 + high * t / 4 + 4); }
                    Polygon band = new Polygon();
                    for (int k = 0; k < q.length; k++) band.addPoint(at(x, wide, k), y0 + (int) (high * (1 - q[k][j][2])));
                    for (int k = q.length - 1; k >= 0; k--) band.addPoint(at(x, wide, k), y0 + (int) (high * (1 - q[k][j][0])));
                    g.setColor(new Color(GENE_C[j].getRed(), GENE_C[j].getGreen(), GENE_C[j].getBlue(), 60)); g.fill(band);
                    g.setColor(GENE_C[j]); g.setStroke(new BasicStroke(2f));
                    for (int k = 1; k < q.length; k++) g.drawLine(at(x, wide, k - 1), y0 + (int) (high * (1 - q[k - 1][j][1])), at(x, wide, k), y0 + (int) (high * (1 - q[k][j][1])));
                    g.setStroke(new BasicStroke(1f));
                    g.setFont(BOLD); g.drawString(GENES[j], x, y0 - 26); g.setFont(SMALL); g.setColor(TEXT);
                    g.drawString(String.format("now %.0f%%", 100 * q[q.length - 1][j][1]), x, y0 - 9);
                    g.setColor(DIM); g.drawString("0", x, y0 + high + 16); String e = "" + (planned - 1); g.drawString(e, x + wide - g.getFontMetrics().stringWidth(e), y0 + high + 16);
                }
                g.setColor(DIM); g.drawString("generation, " + q.length + " of " + planned + " done", x0, y0 + high + 38);
            }
            private int at(int x, int wide, int k) { return x + (int) Math.round((double) wide * k / Math.max(1, planned - 1)); }
        }

        // ---- the world in its head: every mark here is read from the mind that is steering ----
        final class MindView extends JPanel {
            MindView() { setBackground(PANEL); setPreferredSize(new Dimension(COLS * CELL, ROWS * CELL)); }
            @Override protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                Mind mind = mine.life.mind;
                Graphics2D g = smooth(g0);
                // The mind has its own coordinates. Fit whatever it knows into the panel.
                int spanX = mind.maxX - mind.minX + 1, spanY = mind.maxY - mind.minY + 1;
                double k = Math.min(1, Math.min((double) COLS / spanX, (double) ROWS / spanY));
                g.translate((COLS * CELL - spanX * CELL * k) / 2, (ROWS * CELL - spanY * CELL * k) / 2);
                g.scale(k, k);
                g.translate(-mind.minX * CELL, -mind.minY * CELL);
                for (int x = mind.minX; x <= mind.maxX; x++) for (int y = mind.minY; y <= mind.maxY; y++) {
                    if (mind.type[x][y] == Mind.UNKNOWN) continue;
                    float fresh = (float) Math.max(0.3, 1 - (mind.now - mind.lastSeen[x][y]) / 400.0);
                    ground(g, x, y, mind.type[x][y] == Mind.WALL, mind.floor[x][y], fresh);
                    if (mind.bush[x][y] != NONE) bush(g, x, y, mind.bush[x][y], mind.ripe[x][y], fresh);
                    double t = mind.threat[x][y];
                    if (t > 0.002) {
                        g.setColor(new Color(240, 100, 90, (int) Math.min(230, 40 + 900 * t)));
                        g.fillRect(x * CELL, y * CELL, CELL, CELL);
                    }
                }
                if (mind.threatInView) for (int x = mind.minX; x <= mind.maxX; x++) for (int y = mind.minY; y <= mind.maxY; y++) if (mind.threat[x][y] == 1) threat(g, x, y, mind.fear > 0.5);
                g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(ROUTE_C);
                int x0 = mind.px, y0 = mind.py;
                for (int[] c : mind.route) { g.drawLine(mid(x0), mid(y0), mid(c[0]), mid(c[1])); x0 = c[0]; y0 = c[1]; }
                if (!mind.route.isEmpty()) g.drawOval(mid(x0) - 7, mid(y0) - 7, 14, 14);
                agent(g, mind.px, mind.py);
                g.setTransform(((Graphics2D) g0).getTransform());
                caption(smooth(g0), mine.dials.presence() > 0 ? "yellow: chosen route   red haze: where the threat may be   faded: not seen lately"
                        : "presence is off: it holds only this instant");
            }
        }

        // ---- what each axiom is doing, in the numbers the decision used ----
        final class Readout extends JPanel {
            Readout() { setBackground(PANEL); setPreferredSize(new Dimension(1216, 172)); }
            private Graphics2D g;
            private Mind mind;
            private void line(int x, int y, Color c, String s) { g.setColor(c); g.drawString(s, x, y); }
            private void head(int x, String s, double v) { g.setFont(BOLD); line(x, 22, v > 0 ? ROUTE_C : DIM, s + String.format("  %.0f%%", 100 * v)); g.setFont(SMALL); }
            private void bar(int x, int y, String name, double v, Color c) {
                line(x, y, TEXT, name);
                g.setColor(INK); g.fillRect(x + 62, y - 10, 110, 11);
                g.setColor(c); g.fillRect(x + 62, y - 10, (int) (110 * v), 11);
                line(x + 178, y, DIM, String.format("%.2f", v));
            }
            @Override protected void paintComponent(Graphics g0) {
                super.paintComponent(g0);
                mind = mine.life.mind; Dials d5 = mine.dials;
                g = smooth(g0); g.setFont(SMALL);
                int a = 14;
                head(a, "1 Presence", d5.presence());
                line(a, 44, TEXT, mind.known + " cells known" + (d5.presence() < 1 ? " of " + mind.memory + " at most" : ""));
                line(a, 62, TEXT, String.format("believes it is at %+d, %+d", mind.px - Mind.MID, mind.py - Mind.MID));
                line(a, 80, DIM, "from where it woke");
                line(a, 98, TEXT, mind.corrections + " slips noticed");
                int b = 192;
                head(b, "2 Imagination", d5.imagination());
                line(b, 44, TEXT, mind.options.size() + " futures imagined");
                line(b, 62, TEXT, mind.threatNear > 0 ? "rehearsed against the threat" : "no threat near enough");
                line(b, 80, DIM, mind.threatNear > 0 ? String.format("(%.0f%% sure it is close)", 100 * Math.min(1, mind.threatNear)) : "to rehearse against");
                int c = 372;
                head(c, "3 Attention", d5.attention());
                line(c, 44, TEXT, mind.choseGaze ? "eye chosen by interest" : "eye sweeps round blindly");
                double top = 1e-9; for (double v : mind.gazeScore) top = Math.max(top, v);
                for (int i = 0; i < GAZES; i++) {
                    int x = c + 48 + LOOK[i][0] * 7, y = 104 + LOOK[i][1] * 7;
                    int v = mind.choseGaze ? (int) (200 * Math.max(0, mind.gazeScore[i]) / top) : 0;
                    g.setColor(new Color(95, 208, 230, 25 + v)); g.fillRect(x, y, 18, 18);
                    if (i == mind.gaze) { g.setColor(ROUTE_C); g.setStroke(new BasicStroke(2f)); g.drawRect(x, y, 18, 18); }
                }
                g.setColor(AGENT); g.fillOval(c + 52, 108, 10, 10);
                int d = 548;
                head(d, "4 Planning", d5.planning());
                if (mind.chosen != null) {
                    List<Mind.Option> o = new ArrayList<>(mind.options);
                    o.sort((p, q) -> Double.compare(q.score, p.score));
                    line(d, 44, DIM, "option"); line(d + 170, 44, DIM, "benefit"); line(d + 230, 44, DIM, "steps"); line(d + 278, 44, DIM, "risk"); line(d + 326, 44, DIM, "score");
                    int row = 0;
                    boolean shown = false;
                    for (Mind.Option p : o) {
                        if (row == 5 || row == 4 && !shown && p != mind.chosen) continue;
                        boolean is = p == mind.chosen; shown |= is;
                        Color k = is ? ROUTE_C : TEXT; int y = 63 + 19 * row++;
                        line(d, y, k, (is ? "> " : "   ") + describe(p));
                        line(d + 170, y, k, String.format("%.1f", p.benefit)); line(d + 230, y, k, "" + p.steps);
                        line(d + 278, y, k, String.format("%.0f%%", 100 * p.risk)); line(d + 326, y, k, String.format("%.1f", p.score).replace("-0.0", "0.0"));
                    }
                    if (d5.planning() == 0) line(d, 163, DIM, "takes the nearest answer to the strongest feeling, whatever its score");
                }
                int e = 936;
                head(e, "5 Emotion", d5.emotion());
                bar(e, 48, "hunger", mind.hunger, MELON_C);
                bar(e, 72, "fear", mind.fear, THREAT_C);
                bar(e, 96, "curiosity", mind.curiosity, AGENT);
                line(e, 120, DIM, d5.emotion() == 1 ? "each one changes what it chooses" : d5.emotion() == 0 ? "frozen at fixed values" : "part live, part fixed");
            }
            private String describe(Mind.Option p) {
                String s = switch (p.kind) {
                    case EAT -> "eat " + (mind.bush[p.x][p.y] == MELON ? "melon" : "berry");
                    case EXPLORE -> "explore"; case REFUGE -> "flee"; case REST -> "rest here"; case WANDER -> "drift";
                };
                return s + (p.detour ? ", going round" : "");
            }
        }

        // ---- shared drawing ----
        private static Graphics2D smooth(Graphics g) {
            Graphics2D h = (Graphics2D) g.create();
            h.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            h.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            return h;
        }
        private static int mid(int v) { return v * CELL + CELL / 2; }
        private static Color fade(Color c, float f) { return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) (255 * f)); }
        private static void ground(Graphics2D g, int x, int y, boolean wall, int floor, float f) {
            g.setColor(fade(wall ? WALL_C : new Color(0x1F2735 + floor * 0x030404), f));
            g.fillRect(x * CELL, y * CELL, CELL, CELL);
        }
        private static void bush(Graphics2D g, int x, int y, int kind, boolean ripe, float f) {
            int r = kind == MELON ? 8 : 5;
            g.setColor(fade(kind == MELON ? MELON_C : BERRY_C, f));
            if (ripe) g.fillOval(mid(x) - r, mid(y) - r, 2 * r, 2 * r);
            else { g.setStroke(new BasicStroke(1.5f)); g.drawOval(mid(x) - r, mid(y) - r, 2 * r, 2 * r); }
        }
        private static void threat(Graphics2D g, int x, int y, boolean fierce) {
            Polygon p = new Polygon(new int[]{mid(x), mid(x) + 10, mid(x) - 10}, new int[]{mid(y) - 10, mid(y) + 8, mid(y) + 8}, 3);
            g.setColor(fierce ? THREAT_C : THREAT_C.darker().darker()); g.fill(p);
            g.setStroke(new BasicStroke(1.5f)); g.setColor(THREAT_C); g.draw(p);
        }
        private static void agent(Graphics2D g, int x, int y) {
            g.setColor(AGENT); g.fillOval(mid(x) - 9, mid(y) - 9, 18, 18);
            g.setColor(INK); g.fillOval(mid(x) - 3, mid(y) - 3, 6, 6);
        }
        private static void caption(Graphics2D g, String s) {
            g.setFont(SMALL); g.setColor(new Color(0xD810141C, true)); g.fillRect(0, ROWS * CELL - 20, COLS * CELL, 20);
            g.setColor(TEXT); g.drawString(s, 8, ROWS * CELL - 6);
        }
        private static void banner(Graphics2D g, String s) {
            g.setFont(BOLD.deriveFont(22f)); int w = g.getFontMetrics().stringWidth(s);
            g.setColor(INK); g.fillRect((COLS * CELL - w) / 2 - 16, ROWS * CELL / 2 - 26, w + 32, 40);
            g.setColor(THREAT_C); g.drawString(s, (COLS * CELL - w) / 2, ROWS * CELL / 2 + 2);
        }
    }

    // ==================================================================
    //  COMMANDS
    // ==================================================================
    record Command(String name, Map<String, String> options) {
        static final Map<String, Set<String>> ALLOWED = Map.of("window", Set.of(), "help", Set.of(), "clock", Set.of(), "test", Set.of("--full"), "sweep", Set.of("--worlds"),
                "evolve", Set.of("--rate", "--run", "--start", "--memory", "--motors"), "judge", Set.of(), "all", Set.of("--generations", "--yes"));
        static Command parse(String[] args) {
            if (args.length == 0) return new Command("window", Map.of());
            if (!ALLOWED.containsKey(args[0])) throw new Refusal("There is no command '" + args[0] + "'.");
            Map<String, String> o = new HashMap<>();
            for (int i = 1; i < args.length; i++) {
                String k = args[i];
                if (!ALLOWED.get(args[0]).contains(k)) throw new Refusal("The command '" + args[0] + "' has no option '" + k + "'.");
                if (k.equals("--full") || k.equals("--yes")) { o.put(k, ""); continue; }
                if (i + 1 == args.length) throw new Refusal("The option '" + k + "' needs a value after it.");
                o.put(k, args[++i]);
            }
            Command c = new Command(args[0], o);
            c.whole("--worlds", 300, 2, 10_000); c.whole("--generations", GENERATIONS, 2, 1000);
            if (c.name.equals("evolve")) c.run();
            return c;
        }
        int whole(String k, int otherwise, int low, int high) {
            String v = options.get(k);
            if (v == null) return otherwise;
            try { int n = Integer.parseInt(v); if (n >= low && n <= high) return n; } catch (NumberFormatException e) { /* said below */ }
            throw new Refusal("The option '" + k + "' must be a whole number from " + low + " to " + high + ", not '" + v + "'.");
        }
        String word(String k, String... allowed) {
            String v = options.getOrDefault(k, allowed[0]);
            if (!List.of(allowed).contains(v)) throw new Refusal("The option '" + k + "' must be " + String.join(" or ", allowed) + ", not '" + v + "'.");
            return v;
        }
        /** Which of the eighty runs in the programme this is. */
        int run() {
            double rate = Integer.parseInt(word("--rate", "100", "0", "25", "50", "200")) / 100.0;
            boolean full = word("--start", "random", "full").equals("full"), memory = word("--memory", "on", "off").equals("on"), heavy = word("--motors", "normal", "heavy").equals("heavy");
            int repeat = whole("--run", 0, 0, REPEATS - 1);
            for (int g = 0; g < GROUPS.size(); g++) if (GROUPS.get(g).terms.equals(new Terms(rate, memory, heavy)) && GROUPS.get(g).startFull == full) return g * REPEATS + repeat;
            throw new Refusal("That combination is not in the plan. A full-strength start, free remembering and heavy motors are each tried once, alone, at the 100 rate.");
        }
    }
    static final String HELP = """
            Commands, each typed after:  java SyntheticConsciousnessV4.java
              (nothing)   open the window
              test        check the program against V3 and itself     [--full  adds a breeding trial, many minutes]
              sweep       turn each dial down in steps of 10%          [--worlds 300]
              evolve      breed one line of creatures                  [--rate 0|25|50|100|200] [--run 0-9]
                                                                       [--start random|full] [--memory on|off] [--motors normal|heavy]
              judge       judge the evolved creatures and write the report
              all         everything, overnight                        [--generations 40] [--yes  start without asking]
            Results go into a folder called results. A run that is stopped carries on where it left off.""";

    /** Keep a Mac from falling asleep while the work goes on. The screen may still go dark and lock. */
    static void keepAwake() {
        if (!System.getProperty("os.name").startsWith("Mac")) return;
        try {
            new ProcessBuilder("caffeinate", "-i", "-w", "" + ProcessHandle.current().pid()).start();
            System.out.println("This Mac will not go to sleep until the work is finished. The screen may go dark or lock; that does no harm.\nKeep it plugged in, with the lid open.");
        } catch (IOException e) { System.out.println("Could not stop the Mac from sleeping (" + e.getMessage() + "). Carrying on."); }
    }
    static void progress(Laboratory lab, double planned) {
        long start = System.nanoTime();
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(60_000); } catch (InterruptedException e) { return; }
                double hours = (System.nanoTime() - start) / 3.6e12;
                System.out.printf("%5.1f hours: %s, %.0f million steps lived%s%n", hours, lab.doing, lab.stepsLived.get() / 1e6,
                        planned <= 0 ? "" : String.format(", about %.1f hours left", Math.max(0, (planned - lab.onFile.get() - lab.stepsLived.get()) * hours / Math.max(1, lab.stepsLived.get()))));
            }
        });
        t.setDaemon(true); t.start();
    }

    public static void main(String[] args) {
        try {
            Command c = Command.parse(args);
            Laboratory lab = new Laboratory(Path.of("results"), System.out::println);
            switch (c.name) {
                case "window" -> SwingUtilities.invokeLater(() -> new Window().setVisible(true));
                case "help" -> System.out.println(HELP);
                case "clock" -> Examiner.timeItself();
                case "test" -> { if (!new Examiner(System.out::println).all(c.options.containsKey("--full"))) System.exit(1); }
                case "sweep" -> { keepAwake(); progress(lab, 0); int n = c.whole("--worlds", 300, 2, 10_000); double[][][] v = lab.sweep(n); StringBuilder b = new StringBuilder(); lab.sweepReport(b, v); System.out.print(b); }
                case "evolve" -> {
                    keepAwake(); progress(lab, 0);
                    int run = c.run();
                    System.out.println("Evolution run " + run + ": " + GROUPS.get(run / REPEATS).name);
                    double[] m = lab.evolve(run);
                    System.out.println("Middle strengths at the end: " + new Dials(m) + String.format(", dear dummy %.0f%%, cheap dummy %.0f%%", 100 * m[5], 100 * m[6]));
                }
                case "judge" -> { keepAwake(); progress(lab, 0); lab.asOnFile().judge(); }
                case "all" -> {
                    lab.generations = c.whole("--generations", GENERATIONS, 2, 1000);
                    System.out.println("Timing this computer, using " + workers + " cores ...");
                    double hours = lab.estimate();
                    System.out.printf("The whole programme should take about %.1f hours or less, if started from nothing.%n", hours);
                    if (hours > 12) {
                        double fixed = lab.planned(0), each = lab.planned(1) - fixed;
                        System.out.printf("That is more than 12 hours. About %d generations would fit: all --generations %1$d%n", Math.max(2, (int) ((12 * 3600 / lab.secondsPerStep - fixed) / each)));
                    }
                    if (!c.options.containsKey("--yes")) {
                        System.out.print("Start now? (yes or no) ");
                        String a = new Scanner(System.in).nextLine().trim().toLowerCase();
                        if (!a.equals("y") && !a.equals("yes")) { System.out.println("Nothing was started."); return; }
                    }
                    keepAwake(); progress(lab, lab.planned(lab.generations));
                    lab.all(3);
                }
                default -> throw new IllegalStateException(c.name);
            }
        } catch (Refusal e) {
            System.out.println(e.getMessage() + "\n\n" + HELP);
            System.exit(2);
        } catch (NoSuchElementException e) {
            System.out.println("\nNothing was started, because no answer was given.");
        }
    }
}
