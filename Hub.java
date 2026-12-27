package svxzz;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.Screen;

public class Hub implements ClientModInitializer {
    static final Giveaway giveaway = new Giveaway();
    static final Race race = new Race();
    static boolean raceTab;

    static Screen open() {
        return raceTab ? race.menu() : giveaway.menu();
    }

    @Override
    public void onInitializeClient() {
        giveaway.init(); // also registers /gw connect
        race.init();
        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
            "Open games menu", InputConstants.Type.KEYSYM, 92 /* backslash */, KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (key.consumeClick())
                if (mc.screen == null) mc.setScreen(open());
        });
    }
}
