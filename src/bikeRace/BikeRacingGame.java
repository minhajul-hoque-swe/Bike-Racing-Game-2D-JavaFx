package bikerace;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.FloatControl;
import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 2D Bike Racing Game
 *
 * Controls: UP/W accelerate, DOWN/S brake, LEFT/A and RIGHT/D steer,
 *           P pause, M mute, R restart.
 *
 * Race: reach RACE_METERS before the rival bikes. Every MILESTONE_METERS
 * you hit a milestone (banner, jingle, split time and +1 life).
 * Obstacle bikes (tiles 4/5/6) cost a life. Rivals bump but never cost a life.
 *
 * map.txt tiles: 0 roadmain, 1 roadright, 2 roadleft, 3 roadmid,
 *                4/5/6 obstacle bikes (bone, btwo, bthree)
 *
 * All sounds are synthesized in code, so no audio files are needed.
 * If images or map.txt are missing the game falls back to drawn tiles / a generated map.
 */
public class BikeRacingGame extends JFrame {

    // ---------- Tunable settings ----------
    private static final int TILE_SIZE = 40;
    private static final int MAX_VIEW_HEIGHT = 800;
    private static final int PLAYER_W = 20;
    private static final int PLAYER_H = 36;
    private static final int START_LIVES = 3;

    private static final double MAX_SPEED = 12.0;   // pixels per tick
    private static final double ACCEL = 0.15;
    private static final double BRAKE = 0.40;
    private static final double FRICTION = 0.05;
    private static final double STEER = 4.5;
    private static final double OFFROAD_MAX_SPEED = 5.0;

    private static final int RACE_METERS = 3000;      // finish line distance
    private static final int MILESTONE_METERS = 500;  // milestone spacing
    private static final int NUM_RIVALS = 5;
    private static final double RIVAL_MIN_SPEED = 8.0;
    private static final double RIVAL_MAX_SPEED = 11.0;

    /** Tile ids that crash the player. */
    private static final boolean[] BLOCKING = {false, false, false, false, true, true, true};
    /** Tile ids that slow the player (road shoulders). Set all to false to disable. */
    private static final boolean[] OFFROAD = {false, true, true, false, false, false, false};

    private static final int TICK_MS = 16;
    private static final int INVULN_TICKS = 100;
    private static final double FINISH_P = RACE_METERS * 10.0; // world pixels (1 m = 10 px)

    private static final Color[] RIVAL_COLORS = {
        new Color(30, 110, 255), new Color(255, 200, 0), new Color(40, 200, 90),
        new Color(190, 70, 230), new Color(255, 140, 0), new Color(0, 200, 210)
    };

    // ---------- Layout (computed from the screen so the window always fits) ----------
    private final int viewHeight;
    private final int playerScreenY;

    // ---------- Resources ----------
    private final BufferedImage[] mapImages = new BufferedImage[7];
    private int[][] map;
    private final Sound sound;
    private final Random rnd = new Random();

    // ---------- Game state ----------
    private double playerX;       // left edge of the bike in pixels
    private double distance;      // forward distance travelled in pixels (front of the bike)
    private double speed;
    private int lives;
    private int invulnerable;
    private int bestScore = 0;
    private int bestTime = 0;     // ticks, 0 = none yet
    private boolean gameOver;
    private boolean paused;
    private boolean finished;
    private int playerPlace;
    private int finishCounter;

    private int countdown;        // ticks left before the race starts
    private int lastDigit;
    private int goTicks;
    private int raceTicks;
    private int nextMilestone;
    private int bannerTicks;
    private String bannerText = "";
    private int bumpCooldown;

    private final List<Rival> rivals = new ArrayList<>();

    private boolean up, down, left, right;

    private final GamePanel gamePanel;
    private final Timer timer;

    public BikeRacingGame() {
        setTitle("2D Bike Racing Game");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        viewHeight = Math.max(500, Math.min(MAX_VIEW_HEIGHT, screen.height - 90));
        playerScreenY = (int) (viewHeight * 0.72);

        loadMapImages();
        try {
            loadMapFromFile("map.txt");
        } catch (Exception e) {
            System.err.println("Could not load map.txt, using generated map: " + e.getMessage());
            map = generateDefaultMap();
        }

        sound = new Sound();

        int width = map[0].length * TILE_SIZE;
        gamePanel = new GamePanel(width, viewHeight);
        setContentPane(gamePanel);
        setResizable(false);
        pack();
        setLocationRelativeTo(null);

        setupKeyBindings();
        resetGame();

        timer = new Timer(TICK_MS, e -> tick());
        timer.start();

        setVisible(true);
        gamePanel.requestFocusInWindow();
    }

    // ================= Loading =================

    private BufferedImage loadImage(String name) {
        try {
            URL url = getClass().getResource(name);
            if (url == null) {
                System.err.println("Missing image: " + name);
                return null;
            }
            return ImageIO.read(url);
        } catch (IOException e) {
            System.err.println("Failed to read image " + name + ": " + e.getMessage());
            return null;
        }
    }

    private void loadMapImages() {
        String[] names = {"roadmain.png", "roadright.png", "roadleft.png", "roadmid.png",
                          "bone.png", "btwo.png", "bthree.png"};
        for (int i = 0; i < names.length; i++) mapImages[i] = loadImage(names[i]);
    }

    private void loadMapFromFile(String fileName) throws IOException {
        InputStream in = getClass().getResourceAsStream(fileName);
        if (in == null) throw new IOException("Resource not found: " + fileName);

        List<int[]> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                String[] parts = line.split("\\s+");
                int[] row = new int[parts.length];
                for (int i = 0; i < parts.length; i++) {
                    int v = Integer.parseInt(parts[i]);
                    row[i] = (v < 0 || v >= mapImages.length) ? 0 : v;
                }
                lines.add(row);
            }
        }
        if (lines.isEmpty()) throw new IOException("Map file is empty");

        int cols = 0;
        for (int[] r : lines) cols = Math.max(cols, r.length);
        map = new int[lines.size()][cols];
        for (int i = 0; i < lines.size(); i++) {
            int[] r = lines.get(i);
            for (int x = 0; x < cols; x++) map[i][x] = x < r.length ? r[x] : 0;
        }
    }

    private int[][] generateDefaultMap() {
        int rows = 60, cols = 20;
        int[][] m = new int[rows][cols];
        Random r = new Random(42);
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (x == 0) m[y][x] = 2;
                else if (x == cols - 1) m[y][x] = 1;
                else if (x == cols / 2 && y % 2 == 0) m[y][x] = 3;
                else m[y][x] = 0;
            }
            if (y < rows - 10 && y % 3 == 0) {
                int x = 2 + r.nextInt(cols - 4);
                m[y][x] = 4 + r.nextInt(3);
            }
        }
        return m;
    }

    // ================= World helpers =================

    /** Tile at a world position: p = forward distance in pixels, x = pixels from left. */
    private int tileAt(double p, double x) {
        int rows = map.length;
        int cols = map[0].length;
        int k = (int) Math.floor(p / TILE_SIZE);
        int row = rows - 1 - Math.floorMod(k, rows);
        int col = (int) Math.floor(x / TILE_SIZE);
        col = Math.max(0, Math.min(cols - 1, col));
        return map[row][col];
    }

    /** True if a lane (column) is free of obstacles and shoulders from just behind p up to p+look. */
    private boolean laneFree(int col, double p, double look) {
        double cx = col * TILE_SIZE + TILE_SIZE / 2.0;
        for (double y = -PLAYER_H; y <= look; y += TILE_SIZE / 2.0) {
            int t = tileAt(p + y, cx);
            if (BLOCKING[t] || OFFROAD[t]) return false;
        }
        return true;
    }

    /** Nearest free lane to the preferred column (searching outward). */
    private int pickLaneNear(int preferred, double p) {
        int cols = map[0].length;
        for (int d = 0; d < cols; d++) {
            for (int sign = -1; sign <= 1; sign += 2) {
                int c = preferred + sign * d;
                if (c >= 0 && c < cols && laneFree(c, p, 5 * TILE_SIZE)) return c;
            }
        }
        return Math.max(0, Math.min(cols - 1, preferred));
    }

    private double laneX(int col) {
        return col * TILE_SIZE + (TILE_SIZE - PLAYER_W) / 2.0;
    }

    private int screenY(double p) {
        return (int) Math.round(playerScreenY - (p - distance));
    }

    // ================= Rivals =================

    private static class Rival {
        double x, p, speed, base, targetX;
        Color color;
        boolean finished;
        int place;
        int thinkTimer;

        Rival(double x, double p, double base, Color color) {
            this.x = x;
            this.targetX = x;
            this.p = p;
            this.base = base;
            this.color = color;
        }
    }

    private void spawnRivals() {
        rivals.clear();
        int cols = map[0].length;
        for (int i = 0; i < NUM_RIVALS; i++) {
            double p = 90 + i * 75;
            int col = pickLaneNear(rnd.nextInt(cols), p);
            double base = RIVAL_MIN_SPEED + rnd.nextDouble() * (RIVAL_MAX_SPEED - RIVAL_MIN_SPEED);
            rivals.add(new Rival(laneX(col), p, base, RIVAL_COLORS[i % RIVAL_COLORS.length]));
        }
    }

    /** Speed of the nearest vehicle ahead in the same lane within 100px, or -1 if none. */
    private double speedAhead(Rival r) {
        double bestGap = 100;
        double result = -1;
        for (Rival o : rivals) {
            if (o == r) continue;
            double gap = o.p - r.p;
            if (gap > 0 && gap < bestGap && Math.abs(o.x - r.x) < PLAYER_W + 4) {
                bestGap = gap;
                result = o.speed;
            }
        }
        double gap = distance - r.p;
        if (!finished && gap > 0 && gap < bestGap && Math.abs(playerX - r.x) < PLAYER_W + 4) {
            result = speed;
        }
        return result;
    }

    private void updateRival(Rival r) {
        if (r.finished) {
            r.speed = Math.max(0, r.speed - 0.1);
            r.p += r.speed;
            return;
        }

        int cols = map[0].length;
        double ahead = speedAhead(r);

        // Lane decisions every few ticks
        if (--r.thinkTimer <= 0) {
            r.thinkTimer = 6;
            int tCol = (int) ((r.targetX + PLAYER_W / 2.0) / TILE_SIZE);
            int chosen = tCol;
            if (!laneFree(tCol, r.p, 5 * TILE_SIZE)) {
                chosen = pickLaneNear(tCol, r.p);
            } else if (ahead >= 0 || rnd.nextInt(300) == 0) {
                // try to overtake / change lane
                int n = tCol + (rnd.nextBoolean() ? 1 : -1);
                if (n >= 0 && n < cols && laneFree(n, r.p, 5 * TILE_SIZE)) chosen = n;
            }
            r.targetX = laneX(chosen);
        }

        // Steer toward target lane
        double dx = r.targetX - r.x;
        r.x += Math.max(-2.5, Math.min(2.5, dx));
        r.x = Math.max(0, Math.min(cols * TILE_SIZE - PLAYER_W, r.x));

        // Speed with a little rubber-banding so the race stays close
        double target = r.base;
        double gap = r.p - distance;
        if (gap > 700) target *= 0.80;
        else if (gap < -250) target = Math.min(MAX_SPEED * 0.98, target * 1.15);
        if (ahead >= 0) target = Math.min(target, ahead);
        double dv = target - r.speed;
        r.speed += Math.max(-0.3, Math.min(0.1, dv));
        r.p += r.speed;

        if (r.p >= FINISH_P) {
            r.finished = true;
            r.place = ++finishCounter;
        }
    }

    // ================= Game logic =================

    private void resetGame() {
        playerX = (map[0].length * TILE_SIZE - PLAYER_W) / 2.0;
        distance = 0;
        speed = 0;
        lives = START_LIVES;
        invulnerable = 0;
        gameOver = false;
        paused = false;
        finished = false;
        playerPlace = 0;
        finishCounter = 0;
        raceTicks = 0;
        nextMilestone = 1;
        bannerTicks = 0;
        bumpCooldown = 0;
        goTicks = 0;
        lastDigit = -1;
        countdown = 3000 / TICK_MS;
        up = down = left = right = false;
        spawnRivals();
        sound.engineStart();
        sound.engineUpdate(0.1);
    }

    private void tick() {
        if (paused) {
            gamePanel.repaint();
            return;
        }
        if (bannerTicks > 0) bannerTicks--;
        if (bumpCooldown > 0) bumpCooldown--;

        if (gameOver) {
            sound.engineStop();
            gamePanel.repaint();
            return;
        }

        // ----- Countdown -----
        if (countdown > 0) {
            countdown--;
            int digit = (int) Math.ceil(countdown * TICK_MS / 1000.0);
            if (digit != lastDigit) {
                lastDigit = digit;
                if (digit > 0) sound.beepLow();
                else { sound.beepHigh(); goTicks = 70; }
            }
            sound.engineUpdate(0.15);
            gamePanel.repaint();
            return;
        }
        if (goTicks > 0) goTicks--;

        if (!finished) raceTicks++;

        updatePlayer();
        for (Rival r : rivals) updateRival(r);
        handleRivalContact();
        checkMilestones();
        checkFinish();

        sound.engineUpdate(speed / MAX_SPEED);
        gamePanel.repaint();
    }

    private void updatePlayer() {
        int width = map[0].length * TILE_SIZE;

        if (finished) {
            // Coast to a stop after crossing the line
            speed = Math.max(0, speed - 0.25);
            distance += speed;
            return;
        }

        double centerX = playerX + PLAYER_W / 2.0;
        int under = tileAt(distance - PLAYER_H / 2.0, centerX);
        double maxSpeed = OFFROAD[under] ? OFFROAD_MAX_SPEED : MAX_SPEED;

        if (up) speed += ACCEL;
        if (down) speed -= BRAKE;
        if (!up && !down) speed -= FRICTION;
        if (speed > maxSpeed) speed -= 0.4;
        speed = Math.max(0, speed);

        double steerFactor = Math.min(1.0, speed / 3.0);
        if (left) playerX -= STEER * steerFactor;
        if (right) playerX += STEER * steerFactor;
        playerX = Math.max(0, Math.min(width - PLAYER_W, playerX));

        distance += speed;

        if (invulnerable > 0) {
            invulnerable--;
        } else if (hitsObstacle()) {
            lives--;
            speed = 0;
            distance -= TILE_SIZE / 2.0;
            invulnerable = INVULN_TICKS;
            sound.crash();
            if (lives <= 0) {
                gameOver = true;
                bestScore = Math.max(bestScore, score());
                sound.engineStop();
                sound.gameOverTune();
            }
        }
    }

    private boolean hitsObstacle() {
        double inset = 3;
        double l = playerX + inset;
        double r = playerX + PLAYER_W - inset;
        double front = distance - inset;
        double back = distance - PLAYER_H + inset;
        double[] xs = {l, r};
        double[] ps = {front, (front + back) / 2.0, back};
        for (double px : xs) {
            for (double pp : ps) {
                if (BLOCKING[tileAt(pp, px)]) return true;
            }
        }
        return false;
    }

    /** Bumping into rivals: whoever is behind gets held back. No life lost. */
    private void handleRivalContact() {
        if (finished) return;
        for (Rival r : rivals) {
            if (Math.abs(playerX - r.x) >= PLAYER_W - 2) continue;
            double gap = distance - r.p; // positive = player ahead
            if (gap <= -PLAYER_H || gap >= PLAYER_H) continue;

            if (gap <= 0) { // player is behind
                distance = r.p - PLAYER_H;
                speed = Math.min(speed, r.speed * 0.8);
            } else {        // rival is behind
                r.p = distance - PLAYER_H;
                r.speed = Math.min(r.speed, speed * 0.8);
            }
            double push = (playerX >= r.x ? 1 : -1) * 2.5;
            playerX += push;
            r.x -= push;
            playerX = Math.max(0, Math.min(map[0].length * TILE_SIZE - PLAYER_W, playerX));
            r.x = Math.max(0, Math.min(map[0].length * TILE_SIZE - PLAYER_W, r.x));
            if (bumpCooldown == 0) {
                sound.bump();
                bumpCooldown = 30;
            }
        }
    }

    private void checkMilestones() {
        int meters = nextMilestone * MILESTONE_METERS;
        if (finished || meters >= RACE_METERS) return;
        if (distance >= meters * 10.0) {
            String text = meters + " m  |  " + fmtTime(raceTicks) + "  |  Position " + rank() + "/" + (NUM_RIVALS + 1);
            if (lives < START_LIVES) {
                lives++;
                text += "  |  +1 life";
            }
            bannerText = text;
            bannerTicks = 160;
            sound.milestone();
            nextMilestone++;
        }
    }

    private void checkFinish() {
        if (finished || distance < FINISH_P) return;
        finished = true;
        playerPlace = ++finishCounter;
        bestScore = Math.max(bestScore, score());
        if (bestTime == 0 || raceTicks < bestTime) bestTime = raceTicks;
        sound.finish();
    }

    private int rank() {
        if (finished) return playerPlace;
        int r = 1;
        for (Rival rv : rivals) if (rv.p > distance) r++;
        return r;
    }

    private int score() {
        return (int) (distance / 10.0);
    }

    private static String fmtTime(int ticks) {
        double s = ticks * TICK_MS / 1000.0;
        int m = (int) (s / 60);
        return String.format("%d:%04.1f", m, s - m * 60);
    }

    private static String ordinal(int n) {
        if (n % 100 >= 11 && n % 100 <= 13) return n + "th";
        switch (n % 10) {
            case 1: return n + "st";
            case 2: return n + "nd";
            case 3: return n + "rd";
            default: return n + "th";
        }
    }

    // ================= Input =================

    private void bindKey(int keyCode, String name, Runnable onPress, Runnable onRelease) {
        InputMap im = gamePanel.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = gamePanel.getActionMap();
        im.put(KeyStroke.getKeyStroke(keyCode, 0, false), name + "Pressed");
        am.put(name + "Pressed", new AbstractAction() {
            public void actionPerformed(ActionEvent e) { onPress.run(); }
        });
        if (onRelease != null) {
            im.put(KeyStroke.getKeyStroke(keyCode, 0, true), name + "Released");
            am.put(name + "Released", new AbstractAction() {
                public void actionPerformed(ActionEvent e) { onRelease.run(); }
            });
        }
    }

    private void setupKeyBindings() {
        bindKey(KeyEvent.VK_UP, "up", () -> up = true, () -> up = false);
        bindKey(KeyEvent.VK_W, "w", () -> up = true, () -> up = false);
        bindKey(KeyEvent.VK_DOWN, "down", () -> down = true, () -> down = false);
        bindKey(KeyEvent.VK_S, "s", () -> down = true, () -> down = false);
        bindKey(KeyEvent.VK_LEFT, "left", () -> left = true, () -> left = false);
        bindKey(KeyEvent.VK_A, "a", () -> left = true, () -> left = false);
        bindKey(KeyEvent.VK_RIGHT, "right", () -> right = true, () -> right = false);
        bindKey(KeyEvent.VK_D, "d", () -> right = true, () -> right = false);
        bindKey(KeyEvent.VK_P, "pause", () -> {
            if (gameOver) return;
            paused = !paused;
            if (paused) sound.engineStop(); else sound.engineStart();
        }, null);
        bindKey(KeyEvent.VK_M, "mute", () -> {
            sound.toggleMute();
            if (!sound.isMuted() && !paused && !gameOver) sound.engineStart();
        }, null);
        bindKey(KeyEvent.VK_R, "restart", this::resetGame, null);
    }

    // ================= Rendering =================

    private class GamePanel extends JPanel {
        GamePanel(int w, int h) {
            setPreferredSize(new Dimension(w, h));
            setBackground(Color.DARK_GRAY);
            setFocusable(true);
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            drawMap(g2);
            drawMarkers(g2);
            for (Rival r : rivals) drawRival(g2, r);
            drawPlayer(g2);
            drawHud(g2);
            drawProgressBar(g2);
            drawBanner(g2);

            if (countdown > 0) {
                int digit = (int) Math.ceil(countdown * TICK_MS / 1000.0);
                drawBig(g2, String.valueOf(digit), getHeight() / 3);
                drawSmallCentered(g2, "Arrows / WASD drive   P pause   M mute   R restart", getHeight() - 50);
            } else if (goTicks > 0) {
                drawBig(g2, "GO!", getHeight() / 3);
            }

            if (paused) drawCenteredMessage(g2, "PAUSED", "Press P to resume");
            if (gameOver) {
                drawCenteredMessage(g2, "GAME OVER",
                        "Score: " + score() + " m   Best: " + bestScore + "   -   Press R to restart");
            } else if (finished && speed < 0.5) {
                String best = bestTime > 0 ? "   Best: " + fmtTime(bestTime) : "";
                drawCenteredMessage(g2, "FINISHED - " + ordinal(playerPlace) + " place!",
                        "Time: " + fmtTime(raceTicks) + best + "   -   Press R to race again");
            }
        }

        private void drawMap(Graphics2D g2) {
            int cols = map[0].length;
            int rows = map.length;
            int viewH = getHeight();

            int kMin = (int) Math.floor(distance / TILE_SIZE) - (viewH - playerScreenY) / TILE_SIZE - 2;
            int kMax = (int) Math.floor(distance / TILE_SIZE) + playerScreenY / TILE_SIZE + 2;

            for (int k = kMin; k <= kMax; k++) {
                int row = rows - 1 - Math.floorMod(k, rows);
                int sy = screenY((k + 1) * (double) TILE_SIZE);
                if (sy > viewH || sy + TILE_SIZE < 0) continue;

                for (int x = 0; x < cols; x++) {
                    int tile = map[row][x];
                    int sx = x * TILE_SIZE;
                    if (tile >= 4) drawTile(g2, 0, sx, sy);
                    drawTile(g2, tile, sx, sy);
                }
            }
        }

        private void drawTile(Graphics2D g2, int tile, int sx, int sy) {
            BufferedImage img = mapImages[tile];
            if (img != null) {
                g2.drawImage(img, sx, sy, TILE_SIZE, TILE_SIZE, null);
                return;
            }
            switch (tile) {
                case 0: g2.setColor(new Color(70, 70, 70)); g2.fillRect(sx, sy, TILE_SIZE, TILE_SIZE); break;
                case 1: g2.setColor(new Color(70, 70, 70)); g2.fillRect(sx, sy, TILE_SIZE, TILE_SIZE);
                        g2.setColor(Color.WHITE); g2.fillRect(sx + TILE_SIZE - 4, sy, 4, TILE_SIZE); break;
                case 2: g2.setColor(new Color(70, 70, 70)); g2.fillRect(sx, sy, TILE_SIZE, TILE_SIZE);
                        g2.setColor(Color.WHITE); g2.fillRect(sx, sy, 4, TILE_SIZE); break;
                case 3: g2.setColor(new Color(70, 70, 70)); g2.fillRect(sx, sy, TILE_SIZE, TILE_SIZE);
                        g2.setColor(Color.YELLOW); g2.fillRect(sx + TILE_SIZE / 2 - 2, sy + 6, 4, TILE_SIZE - 12); break;
                default:
                    Color[] colors = {Color.BLUE, Color.MAGENTA, Color.ORANGE};
                    g2.setColor(colors[(tile - 4) % colors.length]);
                    g2.fillRoundRect(sx + 10, sy + 2, TILE_SIZE - 20, TILE_SIZE - 4, 8, 8);
            }
        }

        /** Milestone lines and the checkered finish line painted across the road. */
        private void drawMarkers(Graphics2D g2) {
            int w = getWidth();
            g2.setFont(new Font("SansSerif", Font.BOLD, 14));
            for (int m = 1; m * MILESTONE_METERS < RACE_METERS; m++) {
                int sy = screenY(m * MILESTONE_METERS * 10.0);
                if (sy < -20 || sy > getHeight() + 20) continue;
                g2.setColor(new Color(255, 255, 255, 170));
                g2.fillRect(0, sy - 3, w, 6);
                g2.setColor(new Color(0, 0, 0, 160));
                g2.fillRoundRect(w / 2 - 34, sy - 24, 68, 20, 8, 8);
                g2.setColor(Color.WHITE);
                String t = (m * MILESTONE_METERS) + " m";
                int tw = g2.getFontMetrics().stringWidth(t);
                g2.drawString(t, (w - tw) / 2, sy - 9);
            }

            int fy = screenY(FINISH_P);
            if (fy > -30 && fy < getHeight() + 30) {
                int sq = 10;
                for (int row = 0; row < 3; row++) {
                    for (int x = 0; x * sq < w; x++) {
                        g2.setColor(((x + row) % 2 == 0) ? Color.WHITE : Color.BLACK);
                        g2.fillRect(x * sq, fy - 15 + row * sq, sq, sq);
                    }
                }
                g2.setColor(Color.WHITE);
                g2.setFont(new Font("SansSerif", Font.BOLD, 18));
                String t = "FINISH";
                int tw = g2.getFontMetrics().stringWidth(t);
                g2.setColor(new Color(0, 0, 0, 170));
                g2.fillRoundRect((w - tw) / 2 - 8, fy - 44, tw + 16, 24, 8, 8);
                g2.setColor(Color.WHITE);
                g2.drawString(t, (w - tw) / 2, fy - 26);
            }
        }

        private void drawBike(Graphics2D g2, int px, int py, Color body) {
            g2.setColor(body);
            g2.fillRoundRect(px, py, PLAYER_W, PLAYER_H, 8, 8);
            g2.setColor(Color.BLACK);
            g2.fillOval(px + 4, py - 4, PLAYER_W - 8, 10);
            g2.fillRect(px + PLAYER_W / 2 - 2, py + PLAYER_H - 6, 4, 8);
            g2.setColor(Color.WHITE);
            g2.fillOval(px + 6, py + 10, PLAYER_W - 12, 12);
        }

        private void drawRival(Graphics2D g2, Rival r) {
            int sy = screenY(r.p);
            if (sy < -PLAYER_H - 10 || sy > getHeight() + 10) return;
            drawBike(g2, (int) Math.round(r.x), sy, r.color);
        }

        private void drawPlayer(Graphics2D g2) {
            if (invulnerable > 0 && (invulnerable / 5) % 2 == 0) return;
            drawBike(g2, (int) Math.round(playerX), playerScreenY, Color.RED);
        }

        private void drawHud(Graphics2D g2) {
            g2.setColor(new Color(0, 0, 0, 150));
            g2.fillRoundRect(8, 8, 200, 140, 12, 12);
            g2.setColor(Color.WHITE);
            g2.setFont(new Font("SansSerif", Font.BOLD, 14));
            g2.drawString("Distance: " + Math.min(score(), RACE_METERS) + " / " + RACE_METERS + " m", 18, 30);
            g2.drawString("Speed: " + (int) (speed * 10) + " km/h", 18, 50);
            g2.drawString("Time: " + fmtTime(raceTicks), 18, 70);
            g2.drawString("Position: " + rank() + " / " + (NUM_RIVALS + 1), 18, 90);
            g2.drawString("Best: " + (bestTime > 0 ? fmtTime(bestTime) : "--"), 18, 110);
            StringBuilder hearts = new StringBuilder("Lives: ");
            for (int i = 0; i < lives; i++) hearts.append("\u2665 ");
            g2.drawString(hearts.toString(), 18, 130);
            if (sound.isMuted()) {
                g2.setColor(new Color(255, 120, 120));
                g2.drawString("MUTED", getWidth() - 70, 24);
            }
        }

        /** Race progress bar with a dot for every racer. */
        private void drawProgressBar(Graphics2D g2) {
            int x0 = 14, x1 = getWidth() - 14, y = getHeight() - 18;
            g2.setColor(new Color(0, 0, 0, 150));
            g2.fillRoundRect(x0 - 6, y - 10, x1 - x0 + 12, 22, 12, 12);
            g2.setColor(new Color(255, 255, 255, 120));
            g2.fillRect(x0, y - 1, x1 - x0, 3);
            for (int m = 1; m * MILESTONE_METERS < RACE_METERS; m++) {
                int mx = x0 + (int) ((x1 - x0) * (m * MILESTONE_METERS / (double) RACE_METERS));
                g2.fillRect(mx - 1, y - 5, 2, 10);
            }
            for (Rival r : rivals) {
                int rx = x0 + (int) ((x1 - x0) * Math.max(0, Math.min(1, r.p / FINISH_P)));
                g2.setColor(r.color);
                g2.fillOval(rx - 4, y - 4, 8, 8);
            }
            int px = x0 + (int) ((x1 - x0) * Math.max(0, Math.min(1, distance / FINISH_P)));
            g2.setColor(Color.RED);
            g2.fillOval(px - 6, y - 6, 12, 12);
            g2.setColor(Color.WHITE);
            g2.drawOval(px - 6, y - 6, 12, 12);
        }

        private void drawBanner(Graphics2D g2) {
            if (bannerTicks <= 0) return;
            int alpha = Math.min(255, bannerTicks * 255 / 30);
            g2.setFont(new Font("SansSerif", Font.BOLD, 16));
            FontMetrics fm = g2.getFontMetrics();
            int tw = fm.stringWidth(bannerText);
            int w = Math.min(getWidth() - 10, tw + 30);
            int x = (getWidth() - w) / 2;
            g2.setColor(new Color(20, 20, 20, Math.min(200, alpha)));
            g2.fillRoundRect(x, 160, w, 40, 14, 14);
            g2.setColor(new Color(255, 215, 0, alpha));
            g2.drawString(bannerText, (getWidth() - tw) / 2, 186);
        }

        private void drawBig(Graphics2D g2, String text, int y) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 96));
            FontMetrics fm = g2.getFontMetrics();
            int x = (getWidth() - fm.stringWidth(text)) / 2;
            g2.setColor(new Color(0, 0, 0, 160));
            g2.drawString(text, x + 4, y + 4);
            g2.setColor(Color.WHITE);
            g2.drawString(text, x, y);
        }

        private void drawSmallCentered(Graphics2D g2, String text, int y) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 14));
            FontMetrics fm = g2.getFontMetrics();
            int tw = fm.stringWidth(text);
            g2.setColor(new Color(0, 0, 0, 150));
            g2.fillRoundRect((getWidth() - tw) / 2 - 10, y - 18, tw + 20, 26, 10, 10);
            g2.setColor(Color.WHITE);
            g2.drawString(text, (getWidth() - tw) / 2, y);
        }

        private void drawCenteredMessage(Graphics2D g2, String title, String subtitle) {
            g2.setColor(new Color(0, 0, 0, 175));
            g2.fillRect(0, getHeight() / 2 - 70, getWidth(), 140);
            g2.setColor(Color.WHITE);
            g2.setFont(new Font("SansSerif", Font.BOLD, 36));
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(title, (getWidth() - fm.stringWidth(title)) / 2, getHeight() / 2 - 5);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 15));
            fm = g2.getFontMetrics();
            g2.drawString(subtitle, (getWidth() - fm.stringWidth(subtitle)) / 2, getHeight() / 2 + 30);
        }
    }

    // ================= Sound (synthesized, no files needed) =================

    private static class Sound {
        private static final float RATE = 22050f;
        private final AudioFormat fmt = new AudioFormat(RATE, 16, 1, true, false);
        private final Random noiseRnd = new Random();

        private Clip engine, crash, bump, milestone, beepLow, beepHigh, finish, gameOver;
        private FloatControl engineGain, engineRate;
        private boolean muted;
        private boolean engineOn;
        private boolean reportedError;

        Sound() {
            beepLow = clip(toBytes(tone(440, 150, 0.45)));
            beepHigh = clip(toBytes(tone(880, 450, 0.45)));
            milestone = clip(toBytes(concat(tone(660, 90, 0.45), tone(880, 90, 0.45), tone(1320, 220, 0.45))));
            crash = clip(toBytes(thud(450, 80, 0.12, 0.9)));
            bump = clip(toBytes(thud(130, 150, 0.04, 0.6)));
            finish = clip(toBytes(concat(tone(523, 160, 0.45), tone(659, 160, 0.45),
                    tone(784, 160, 0.45), tone(1047, 500, 0.45))));
            gameOver = clip(toBytes(concat(tone(392, 220, 0.45), tone(330, 220, 0.45),
                    tone(262, 220, 0.45), tone(196, 600, 0.45))));

            engine = clip(toBytes(engineWave()));
            if (engine != null) {
                if (engine.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                    engineGain = (FloatControl) engine.getControl(FloatControl.Type.MASTER_GAIN);
                }
                if (engine.isControlSupported(FloatControl.Type.SAMPLE_RATE)) {
                    engineRate = (FloatControl) engine.getControl(FloatControl.Type.SAMPLE_RATE);
                }
            }
        }

        // ----- clip helpers -----
        private Clip clip(byte[] data) {
            try {
                Clip c = AudioSystem.getClip();
                c.open(fmt, data, 0, data.length);
                return c;
            } catch (Exception e) {
                if (!reportedError) {
                    System.err.println("Sound unavailable: " + e);
                    reportedError = true;
                }
                return null;
            }
        }

        private void play(Clip c) {
            if (c == null || muted) return;
            try {
                if (c.isRunning()) c.stop();
                c.setFramePosition(0);
                c.start();
            } catch (Exception ignored) { }
        }

        void beepLow() { play(beepLow); }
        void beepHigh() { play(beepHigh); }
        void milestone() { play(milestone); }
        void crash() { play(crash); }
        void bump() { play(bump); }
        void finish() { play(finish); }
        void gameOverTune() { play(gameOver); }

        boolean isMuted() { return muted; }

        void toggleMute() {
            muted = !muted;
            if (muted) engineStop();
        }

        // ----- engine loop -----
        void engineStart() {
            if (engine == null || engineOn || muted) return;
            try {
                engine.setFramePosition(0);
                engine.loop(Clip.LOOP_CONTINUOUSLY);
                engineOn = true;
            } catch (Exception ignored) { }
        }

        void engineStop() {
            if (engine == null || !engineOn) return;
            try { engine.stop(); } catch (Exception ignored) { }
            engineOn = false;
        }

        /** frac = 0..1 of top speed: louder and higher pitched as you go faster. */
        void engineUpdate(double frac) {
            if (!engineOn) return;
            frac = Math.max(0, Math.min(1, frac));
            try {
                if (engineGain != null) {
                    float db = (float) (-26 + frac * 20);
                    db = Math.max(engineGain.getMinimum(), Math.min(engineGain.getMaximum(), db));
                    engineGain.setValue(db);
                }
                if (engineRate != null) {
                    float r = (float) (RATE * (0.75 + frac * 1.6));
                    r = Math.max(engineRate.getMinimum(), Math.min(engineRate.getMaximum(), r));
                    engineRate.setValue(r);
                }
            } catch (Exception ignored) { }
        }

        // ----- waveform synthesis -----
        private byte[] toBytes(double[] s) {
            byte[] b = new byte[s.length * 2];
            for (int i = 0; i < s.length; i++) {
                short v = (short) (Math.max(-1, Math.min(1, s[i])) * 32767);
                b[2 * i] = (byte) (v & 0xff);
                b[2 * i + 1] = (byte) ((v >> 8) & 0xff);
            }
            return b;
        }

        private double[] tone(double freq, int ms, double vol) {
            int n = (int) (RATE * ms / 1000.0);
            double[] s = new double[n];
            double fade = RATE * 0.01;
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, Math.min(i, n - i) / fade);
                s[i] = Math.sin(2 * Math.PI * freq * i / RATE) * vol * env;
            }
            return s;
        }

        /** Noise + low sine with exponential decay: crashes and bumps. */
        private double[] thud(int ms, double lowFreq, double decaySec, double vol) {
            int n = (int) (RATE * ms / 1000.0);
            double[] s = new double[n];
            for (int i = 0; i < n; i++) {
                double env = Math.exp(-i / (RATE * decaySec));
                double noise = noiseRnd.nextDouble() * 2 - 1;
                s[i] = (noise * 0.7 + Math.sin(2 * Math.PI * lowFreq * i / RATE) * 0.5) * env * vol;
            }
            return s;
        }

        private double[] concat(double[]... parts) {
            int total = 0;
            for (double[] p : parts) total += p.length;
            double[] out = new double[total];
            int pos = 0;
            for (double[] p : parts) {
                System.arraycopy(p, 0, out, pos, p.length);
                pos += p.length;
            }
            return out;
        }

        /** Seamless looping engine hum (whole number of periods, harmonics for a buzzy tone). */
        private double[] engineWave() {
            int period = 350;     // ~63 Hz fundamental
            int periods = 20;
            double[] s = new double[period * periods];
            for (int i = 0; i < s.length; i++) {
                double v = 0;
                for (int k = 1; k <= 6; k++) {
                    v += Math.sin(2 * Math.PI * k * i / period) / k;
                }
                s[i] = v * 0.3;
            }
            return s;
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(BikeRacingGame::new);
    }
}