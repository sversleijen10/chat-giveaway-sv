package svxzz;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Twitch chat giveaway. Draws on your screen only; never sends anything to the server. */
class Giveaway {
    private static final Pattern JOIN = Pattern.compile(
        "^:(\\w+)!\\S+ PRIVMSG #\\w+ :!join (\\.?\\w{3,16})(?:\\s.*)?$", Pattern.CASE_INSENSITIVE);

    private enum State { IDLE, ENTRY, GAME, DONE }
    private State state = State.IDLE;
    private final Map<String, String> entries = new LinkedHashMap<>(); // twitch user -> MC name
    private final List<String> alive = new ArrayList<>();
    private final Random random = new Random();
    private String prize = "", lastCaught = "";
    private long gameStart;
    private int total;
    private final List<Long> joinTimes = new ArrayList<>(); // same order as entries
    private long doneAt;
    private volatile Socket socket;

    void init() {
        ClientCommandRegistrationCallback.EVENT.register((d, ctx) -> d.register(ClientCommandManager.literal("gw")
            .then(ClientCommandManager.literal("connect")
                .then(ClientCommandManager.argument("channel", StringArgumentType.word()).executes(c -> {
                    connect(StringArgumentType.getString(c, "channel").toLowerCase(Locale.ROOT));
                    return say(c.getSource(), "Connecting to Twitch...");
                })))
            .then(ClientCommandManager.literal("start")
                .then(ClientCommandManager.argument("prize", StringArgumentType.greedyString()).executes(c -> {
                    start(StringArgumentType.getString(c, "prize"));
                    return say(c.getSource(), "Giveaway open: viewers type !join <username>. Use /gw play to begin.");
                })))
            .then(ClientCommandManager.literal("play").executes(c ->
                say(c.getSource(), play() ? "Police escape started!" : "Nobody has joined yet.")))
            .then(ClientCommandManager.literal("stop").executes(c -> {
                state = State.IDLE;
                return say(c.getSource(), "Giveaway closed.");
            }))));

        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("chatgiveaway", "panel"),
            (g, delta) -> draw(g));
    }

    private boolean play() {
        if (state != State.ENTRY || entries.isEmpty()) return false;
        alive.clear();
        alive.addAll(entries.values());
        total = alive.size();
        gameStart = System.currentTimeMillis();
        lastCaught = "";
        setupChase(gameStart);
        lastTick = -1;
        lastHit = 0;
        state = State.GAME;
        return true;
    }

    private void start(String item) {
        Hub.race.stop();
        entries.clear();
        joinTimes.clear();
        alive.clear();
        prize = item;
        state = State.ENTRY;
    }

    private String lastItem = "";

    private class Menu extends PurpleMenu {
        private EditBox item;
        private String error = "";
        private int x, y;
        @Override
        protected void init() {
            x = width / 2 - 120;
            y = height / 2 - 102;
            item = field(y + 58, lastItem, 60);
        }

        private EditBox field(int fy, String value, int max) {
            EditBox box = addRenderableWidget(new EditBox(font, x + 24, fy + 7, 192, 12, Component.literal("")));
            box.setBordered(false);
            box.setMaxLength(max);
            box.setTextColor(0xFFF3E8FF);
            box.setValue(value);
            return box;
        }

        @Override
        public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
            g.fillGradient(0, 0, width, height, fade(0xB0100420), fade(0xD02E0B52));
            pop(g);
            box(g, x - 3, y - 3, 246, 226, fade(0x559333EA), fade(0x559333EA));
            box(g, x, y, 240, 220, fade(0xFFA855F7), fade(0xF4180B2B));
            g.fillGradient(x + 1, y + 1, x + 239, y + 34, fade(0xFF7E22CE), fade(0xFF4C1D95));
            box(g, x + 16, y + 58, 208, 24, fade(0xFF6B21A8), fade(0xFF0F0620));
            g.pose().popMatrix();
        }

        @Override
        public void render(GuiGraphics g, int mx, int my, float delta) {
            pop(g);
            item.setTextColor(fade(0xFFF3E8FF));
            super.render(g, mx, my, delta);
            tabs(g, x, y, false, mx, my);
            g.drawCenteredString(font, "* CHAT GIVEAWAY *", width / 2, y + 13, fade(0xFFFFFFFF));
            g.drawString(font, "ITEM", x + 16, y + 46, fade(0xFFC084FC));
            boolean open = state == State.ENTRY;
            g.drawCenteredString(font, open ? entries.size() + " joined - type !join <username>" : "Open it so people can join",
                width / 2, y + 96, fade(0xFFE9D5FF));
            button(g, open ? "PLAY" : "OPEN GIVEAWAY", x + 16, y + 162, 208, 24, 0xFF7E22CE, mx, my);
            button(g, "Stop giveaway", x + 16, y + 192, 208, 18, fade(0xFF2E1452), mx, my);
            g.drawCenteredString(font, error, width / 2, y + 152, fade(0xFFFF7A9A));
            g.pose().popMatrix();
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
            double mx = event.x(), my = event.y();
            if (tabClicked(mx, my, x, y, false)) return true;
            if (over(mx, my, x + 16, y + 162, 208, 24)) {
                if (state == State.ENTRY) {
                    if (play()) onClose();
                    else error = "Nobody has joined yet";
                } else if (Hub.race.busy()) {
                    error = "Stop the F1 race first";
                } else if (item.getValue().isBlank()) {
                    error = "Type an item first";
                } else {
                    lastItem = item.getValue().trim();
                    start(lastItem);
                    error = "";
                }
                return true;
            }
            if (over(mx, my, x + 16, y + 192, 208, 18)) {
                state = State.IDLE;
                onClose();
                return true;
            }
            return super.mouseClicked(event, doubleClick);
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }

    private static int say(FabricClientCommandSource source, String text) {
        source.sendFeedback(Component.literal("[Giveaway] " + text));
        return 1;
    }

    private static void notice(String text) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) mc.player.displayClientMessage(Component.literal("[Giveaway] " + text), false);
        });
    }

    private void connect(String channel) {
        try { if (socket != null) socket.close(); } catch (IOException ignored) {}
        Thread t = new Thread(() -> {
            try (Socket s = SSLSocketFactory.getDefault().createSocket("irc.chat.twitch.tv", 6697)) {
                socket = s;
                var in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                var out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                out.print("NICK justinfan" + (10000 + new Random().nextInt(80000)) + "\r\n");
                out.print("JOIN #" + channel + "\r\n");
                out.flush();
                notice("Listening to " + channel);
                String line;
                while ((line = in.readLine()) != null) {
                    if (line.startsWith("PING")) {
                        out.print("PONG :tmi.twitch.tv\r\n");
                        out.flush();
                        continue;
                    }
                    Matcher m = JOIN.matcher(line);
                    if (m.matches()) {
                        String user = m.group(1), name = m.group(2);
                        Minecraft.getInstance().execute(() -> {
                            join(user, name);
                            Hub.race.join(user, name);
                        });
                    }
                }
                if (socket == s) notice("Twitch disconnected. Use /gw connect again.");
            } catch (IOException e) {
                if (socket == null || !socket.isClosed()) notice("Twitch error: " + e.getMessage());
            }
        }, "giveaway-twitch");
        t.setDaemon(true);
        t.start();
    }

    // Animation: positions are 0..1 inside the arena; values are x, y, vx, vy
    private final Map<String, float[]> pos = new LinkedHashMap<>();
    private final Map<String, Long> caughtAt = new LinkedHashMap<>();
    private final List<float[]> cars = new ArrayList<>();
    private long lastFrame;

    private void setupChase(long now) {
        pos.clear();
        caughtAt.clear();
        cars.clear();
        for (String n : alive)
            pos.put(n, new float[]{0.2f + random.nextFloat() * 0.6f, 0.2f + random.nextFloat() * 0.6f, 0, 0});
        int count = Math.min(10, 4 + total / 15);
        for (int i = 0; i < count; i++) { // cars start at the left and right edges
            float side = i % 2;
            cars.add(new float[]{side, random.nextFloat(), side == 0 ? 0.25f : -0.25f, random.nextFloat() - 0.5f});
        }
        lastFrame = now;
    }

    private void bounce(float[] p, float dt) {
        p[0] += p[2] * dt;
        p[1] += p[3] * dt;
        if (p[0] < 0 || p[0] > 1) { p[2] = -p[2]; p[0] = Math.max(0, Math.min(1, p[0])); }
        if (p[1] < 0 || p[1] > 1) { p[3] = -p[3]; p[1] = Math.max(0, Math.min(1, p[1])); }
    }

    private void step(long now, float dt, int w, int h) {
        float elapsed = (now - gameStart) / 1000f;
        for (String n : alive) {
            float[] p = pos.get(n);
            p[2] = Math.max(-0.12f, Math.min(0.12f, p[2] + (random.nextFloat() - 0.5f) * dt));
            p[3] = Math.max(-0.12f, Math.min(0.12f, p[3] + (random.nextFloat() - 0.5f) * dt));
            bounce(p, dt);
        }
        float speed = 0.22f + elapsed * 0.006f; // cars get faster so every round ends
        for (float[] c : cars) {
            if (random.nextFloat() < dt * 0.8f) { // pick a new random direction
                double angle = random.nextDouble() * Math.PI * 2;
                c[2] = (float) Math.cos(angle) * speed;
                c[3] = (float) Math.sin(angle) * speed;
            }
            if (elapsed > 20 && !alive.isEmpty()) { // long rounds: slowly steer towards players
                float[] t = pos.get(alive.get(cars.indexOf(c) % alive.size()));
                float pull = Math.min(1f, dt * (elapsed - 20) / 10);
                c[2] += (Math.signum(t[0] - c[0]) * speed - c[2]) * pull;
                c[3] += (Math.signum(t[1] - c[1]) * speed - c[3]) * pull;
            }
            if (elapsed >= 3) bounce(c, dt);
            if (elapsed < 3) continue; // head start
            for (int i = alive.size() - 1; i >= 0 && alive.size() > 1; i--) {
                float[] p = pos.get(alive.get(i));
                if (Math.abs(p[0] - c[0]) * w < 15 && Math.abs(p[1] - c[1]) * h < 11) {
                    lastCaught = alive.remove(i);
                    caughtAt.put(lastCaught, now);
                    lastHit = now;
                    sound(SoundEvents.NOTE_BLOCK_BASS.value(), 0.6f);
                }
            }
        }
        if (alive.size() <= 1) {
            state = State.DONE;
            doneAt = now;
            sound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1f);
        }
    }

    /** A join list card: colored letter icon plus name, faded by alpha (0..1). */
    static void card(GuiGraphics g, String name, int x, int y, int w, float alpha) {
        if (alpha < 0.04f) return;
        var font = Minecraft.getInstance().font;
        int a = (int) (255 * alpha) << 24;
        int color = (name.hashCode() & 0x7F7F7F) + 0x606060;
        g.fillGradient(x, y, x + w, y + 14, a | 0x4C1D95, a | 0x2E1065);
        g.fill(x, y, x + 2, y + 14, a | 0xE879F9);
        g.fill(x + 5, y + 2, x + 15, y + 12, a | color);
        g.drawCenteredString(font, name.substring(name.startsWith(".") ? 1 : 0).substring(0, 1).toUpperCase(Locale.ROOT),
            x + 10, y + 3, a | 0xFFFFFF);
        g.drawString(font, name, x + 20, y + 3, a | 0xFFFFFF);
    }

    /** A small name tag above a runner. */
    static void tag(GuiGraphics g, String name, int cx, int y) {
        var font = Minecraft.getInstance().font;
        int half = font.width(name) / 2 + 3;
        g.fill(cx - half, y - 2, cx + half, y + 9, 0xD02E1065);
        g.fill(cx - half, y + 9, cx + half, y + 10, 0xFFE879F9);
        g.drawCenteredString(font, name, cx, y, 0xFFFFFFFF);
    }

    private long lastHit;
    private int lastTick;

    private void sound(SoundEvent event, float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(event, pitch));
    }

    private void drawChase(GuiGraphics g) {
        var font = Minecraft.getInstance().font;
        long now = System.currentTimeMillis();
        float dt = Math.min(0.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        int left = g.guiWidth() / 10, top = g.guiHeight() / 10;
        int w = g.guiWidth() - 2 * left, h = g.guiHeight() - 2 * top;
        if (state == State.GAME) step(now, dt, w - 30, h - 30);

        g.pose().pushMatrix();
        if (now - lastHit < 250) // screen shake after a catch
            g.pose().translate(random.nextInt(5) - 2, random.nextInt(5) - 2);
        g.fill(left - 6, top - 22, left + w + 6, top + h + 6, 0xF0181820);
        boolean siren = now / 250 % 2 == 0;
        int glow = siren ? 0xFFFF2040 : 0xFF2060FF;
        g.fill(left - 6, top - 22, left + w + 6, top - 20, glow);
        g.fill(left - 6, top + h + 4, left + w + 6, top + h + 6, glow);
        g.fill(left - 6, top - 22, left - 4, top + h + 6, glow);
        g.fill(left + w + 4, top - 22, left + w + 6, top + h + 6, glow);
        for (int lane = 1; lane < 4; lane++) // moving lane markings
            for (int i = (int) (now / 40 % 24) - 24; i < w; i += 24)
                g.fill(left + Math.max(0, i), top + h * lane / 4, left + Math.max(0, Math.min(w, i + 12)), top + h * lane / 4 + 2, 0xFF5A5030);
        g.drawString(font, "POLICE ESCAPE!  -  " + alive.size() + " left  -  " + prize, left, top - 15, 0xFFC084FC);

        for (var e : pos.entrySet()) {
            float[] p = e.getValue();
            int x = left + 15 + (int) (p[0] * (w - 30)), y = top + 15 + (int) (p[1] * (h - 30));
            int color = (e.getKey().hashCode() & 0x7F7F7F) + 0x606060;
            Long hit = caughtAt.get(e.getKey());
            if (hit == null) {
                g.fill(x - 3, y - 8, x + 3, y - 3, 0xFFE0B090);
                g.fill(x - 4, y - 3, x + 4, y + 5, 0xFF000000 | color);
                g.fill(x - 3, y + 5, x - 1, y + 9, 0xFF303040);
                g.fill(x + 1, y + 5, x + 3, y + 9, 0xFF303040);
                tag(g, e.getKey(), x, y - 20);
                continue;
            }
            // knocked down: lying flat and fading out in 1.5 seconds
            int alpha = (int) (255 * (1 - (now - hit) / 1500f));
            if (alpha < 8) continue;
            int a = alpha << 24;
            long age = now - hit;
            if (age < 400) { // sparks fly out from the hit
                for (int k = 0; k < 8; k++) {
                    int sx = x + (int) (Math.cos(k * Math.PI / 4) * age / 14);
                    int sy = y + (int) (Math.sin(k * Math.PI / 4) * age / 14);
                    g.fill(sx - 1, sy - 1, sx + 2, sy + 2, k % 2 == 0 ? 0xFFFFD040 : 0xFFFF6030);
                }
            }
            g.fill(x - 9, y + 3, x - 4, y + 9, a | 0xE0B090);
            g.fill(x - 4, y + 2, x + 5, y + 9, a | color);
            g.fill(x + 5, y + 3, x + 10, y + 8, a | 0x303040);
            g.drawCenteredString(font, e.getKey(), x, y - 8, a | 0xFF5555);
        }

        for (float[] c : cars) {
            int x = left + 15 + (int) (c[0] * (w - 30)), y = top + 15 + (int) (c[1] * (h - 30));
            boolean right = c[2] >= 0;
            boolean flash = now / 200 % 2 == 0;
            int dir = right ? 1 : -1;
            for (int k = 1; k <= 4; k++) {
                int tx = x - (int) (c[2] * k * 24), ty = y - (int) (c[3] * k * 24);
                g.fill(tx - 4, ty + 5, tx + 4, ty + 8, (0x70 - k * 0x18) << 24 | 0xC0C0D0);
            }
            for (int k = 0; k < 3; k++) {
                int near = x + dir * (13 + k * 9), far = x + dir * (22 + k * 9);
                g.fill(Math.min(near, far), y - 1 - k * 2, Math.max(near, far), y + 5 + k * 2, (0x40 - k * 0x12) << 24 | 0xFFF080);
            }
            g.fill(x - 14, y - 13, x + 14, y + 11, flash ? 0x28FF2020 : 0x283080FF); // siren glow
            g.fill(x - 7, y - 7, x + 7, y - 1, 0xFFE8E8F0);                  // roof
            g.fill(x - 5, y - 5, x + 5, y - 1, 0xFF60B0E0);                  // windows
            g.fill(x - 13, y - 1, x + 13, y + 6, 0xFF202028);                // body
            g.fill(x - 5, y - 1, x + 5, y + 6, 0xFFE8E8F0);                  // white doors
            g.fill(x - 10, y + 4, x - 5, y + 9, 0xFF000000);                 // wheels
            g.fill(x + 5, y + 4, x + 10, y + 9, 0xFF000000);
            g.fill(right ? x + 11 : x - 13, y + 1, right ? x + 13 : x - 11, y + 3, 0xFFFFF080); // headlight
            g.fill(x - 4, y - 10, x, y - 7, flash ? 0xFFFF2020 : 0xFF501010);
            g.fill(x, y - 10, x + 4, y - 7, flash ? 0xFF102050 : 0xFF3080FF);
        }

        float elapsed = (now - gameStart) / 1000f;
        if (state == State.GAME && elapsed < 3.7f) {
            String text = elapsed < 3 ? "" + (3 - (int) elapsed) : "RUN!";
            if ((int) elapsed != lastTick) {
                lastTick = (int) elapsed;
                sound(SoundEvents.NOTE_BLOCK_PLING.value(), elapsed < 3 ? 1f : 2f);
            }
            g.pose().pushMatrix();
            g.pose().translate(g.guiWidth() / 2f, g.guiHeight() / 2f);
            g.pose().scale(6, 6);
            g.drawCenteredString(font, text, 0, -4, elapsed < 3 ? 0xFFFFFFFF : 0xFFFF4060);
            g.pose().popMatrix();
        }
        if (state == State.DONE && !alive.isEmpty()) {
            int[] colors = {0xFFC084FC, 0xFFFFD040, 0xFF55FF88, 0xFF40C0FF, 0xFFFF6090};
            for (int i = 0; i < 90; i++) { // falling confetti
                int fx = left + (i * 97) % w;
                int fy = top + (int) (((now - doneAt) / (8 + i % 7) + i * 53) % h);
                g.fill(fx, fy, fx + 3, fy + 5, colors[i % colors.length]);
            }
            int cx = g.guiWidth() / 2, cy = g.guiHeight() / 2;
            g.fill(cx - 100, cy - 24, cx + 100, cy + 24, 0xF0000000);
            g.drawCenteredString(font, "WINNER!", cx, cy - 14, 0xFFC084FC);
            g.pose().pushMatrix();
            g.pose().translate(cx, cy + 9);
            float pulse = 1.8f + 0.15f * (float) Math.sin(now / 150.0); // glowing, pulsing name
            g.pose().scale(pulse, pulse);
            g.drawCenteredString(font, alive.get(0), 0, -4, 0xFFFFD040);
            g.pose().popMatrix();
        }
        int row = 0; // live feed of who got caught
        for (var hit : caughtAt.entrySet()) {
            if (now - hit.getValue() < 3000 && row < 5)
                g.drawString(font, "CAUGHT  " + hit.getKey(), left + 2, top + 4 + row++ * 11, 0xFFFF6070);
        }
        g.pose().popMatrix();
    }

    private void join(String user, String name) {
        if (state == State.ENTRY && entries.values().stream().noneMatch(name::equalsIgnoreCase)
                && entries.putIfAbsent(user, name) == null) {
            joinTimes.add(System.currentTimeMillis());
            sound(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.2f);
        }
    }

    boolean busy() { return state != State.IDLE; }

    void stop() { state = State.IDLE; }

    Screen menu() { return new Menu(); }

    private void update() {
        long now = System.currentTimeMillis();
        if (state == State.DONE && now - doneAt >= 5_000) state = State.IDLE;
    }

    private void draw(GuiGraphics g) {
        update();
        if (state == State.IDLE) return;
        if (state == State.GAME || state == State.DONE) {
            drawChase(g);
            return;
        }
        var font = Minecraft.getInstance().font;
        List<String> names = state == State.ENTRY ? new ArrayList<>(entries.values()) : alive;
        int width = 170, x = g.guiWidth() - width - 6, y = 6;
        int rows = Math.min(4, names.size());
        g.fill(x, y, x + width, y + 48 + rows * 16, 0xD0101020);
        g.fill(x, y, x + width, y + 2, 0xFFC084FC);
        String title = switch (state) {
            case ENTRY -> "GIVEAWAY OPEN";
            case GAME -> "COPS ARE COMING  " + alive.size() + " left";
            default -> "WINNER!";
        };
        g.drawString(font, title, x + 6, y + 7, 0xFFC084FC);
        g.drawString(font, font.plainSubstrByWidth(prize, width - 12), x + 6, y + 19, 0xFFFFFFFF);
        String hint = switch (state) {
            case ENTRY -> "!join <username>  (" + entries.size() + ")";
            case GAME -> lastCaught.isEmpty() ? "Run!" : "Caught: " + lastCaught;
            default -> "/gw stop to close";
        };
        g.drawString(font, hint, x + 6, y + 31, 0xFFA0A0B0);
        // newest 3 names; the one that gets pushed out slides and fades away in 1 second
        int n = names.size(), first = Math.max(0, n - 3);
        float leaving = 0;
        if (n > 3 && n <= joinTimes.size())
            leaving = Math.max(0, 1 - (System.currentTimeMillis() - joinTimes.get(n - 1)) / 1000f);
        int alpha = (int) (255 * leaving);
        if (alpha >= 8) card(g, names.get(first - 1), x + 6, y + 44, width - 12, leaving);
        for (int i = first; i < n; i++) {
            int slide = 0; // a new name slides in from the right
            if (i == n - 1 && i < joinTimes.size())
                slide = (int) (40 * Math.max(0, 1 - (System.currentTimeMillis() - joinTimes.get(i)) / 300f));
            card(g, names.get(i), x + 6 + slide, y + 44 + (int) ((i - first + leaving) * 16), width - 12 - slide, 1);
        }
    }
}
