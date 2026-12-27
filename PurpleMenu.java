package svxzz;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** The shared look of both menus: fade, pop, purple panel, glowing buttons and the game tabs. */
abstract class PurpleMenu extends Screen {
    private final long opened = System.currentTimeMillis();

    PurpleMenu() {
        super(Component.literal("Svxzz Games"));
    }

    private float progress() {
        return Math.min(1f, (System.currentTimeMillis() - opened) / 250f);
    }

    int fade(int color) {
        int alpha = Math.max(4, (int) ((color >>> 24) * progress()));
        return (alpha << 24) | (color & 0xFFFFFF);
    }

    void pop(GuiGraphics g) {
        float t = progress() - 1;
        float scale = 0.7f + 0.3f * (1 + 2.7f * t * t * t + 1.7f * t * t);
        g.pose().pushMatrix();
        g.pose().translate(width / 2f, height / 2f);
        g.pose().scale(scale, scale);
        g.pose().translate(-width / 2f, -height / 2f);
    }

    /** Dims the game and draws the panel. The caller ends with popMatrix. */
    void panel(GuiGraphics g, int x, int y) {
        g.fillGradient(0, 0, width, height, fade(0xB0100420), fade(0xD02E0B52));
        pop(g);
        box(g, x - 3, y - 3, 246, 226, fade(0x559333EA), fade(0x559333EA));
        box(g, x, y, 240, 220, fade(0xFFA855F7), fade(0xF4180B2B));
        g.fillGradient(x + 1, y + 1, x + 239, y + 34, fade(0xFF7E22CE), fade(0xFF4C1D95));
    }

    boolean over(double mx, double my, int bx, int by, int w, int h) {
        return mx >= bx && mx < bx + w && my >= by && my < by + h;
    }

    void box(GuiGraphics g, int bx, int by, int w, int h, int border, int inside) {
        g.fill(bx + 1, by, bx + w - 1, by + h, border);
        g.fill(bx, by + 1, bx + w, by + h - 1, border);
        g.fill(bx + 1, by + 1, bx + w - 1, by + h - 1, inside);
    }

    void button(GuiGraphics g, String text, int bx, int by, int w, int h, int color, int mx, int my) {
        boolean hover = over(mx, my, bx, by, w, h);
        if (hover) g.fill(bx - 2, by - 2, bx + w + 2, by + h + 2, fade(0x55C084FC));
        box(g, bx, by, w, h, fade(hover ? 0xFFE9D5FF : 0xFF9333EA), fade(hover ? 0xFF9333EA : color));
        g.drawCenteredString(font, text, bx + w / 2, by + (h - 8) / 2, fade(0xFFFFFFFF));
    }

    void tabs(GuiGraphics g, int x, int y, boolean race, int mx, int my) {
        button(g, "Police Escape", x, y - 21, 118, 16, race ? 0xFF2E1452 : 0xFF7E22CE, mx, my);
        button(g, "F1 Race", x + 122, y - 21, 118, 16, race ? 0xFF7E22CE : 0xFF2E1452, mx, my);
    }

    boolean tabClicked(double mx, double my, int x, int y, boolean race) {
        if (!over(mx, my, race ? x : x + 122, y - 21, 118, 16)) return false;
        Hub.raceTab = !race;
        minecraft.setScreen(Hub.open());
        return true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
