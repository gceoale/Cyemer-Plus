package com.slither.cyemer.util;

import com.slither.cyemer.mixin.KeyBindingAccessor;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_304;
import net.minecraft.class_310;
import net.minecraft.class_3675;
import org.lwjgl.glfw.GLFW;

/**
 * What the player's own hands are doing, as opposed to the pressed state a
 * module left on a key binding. A module that pressed a key must let go of
 * it with {@link #release}, which leaves the key down if the player is
 * holding it themselves: setting it to false outright drops a raised shield
 * or a bite of food the player is in the middle of.
 */
@Environment(EnvType.CLIENT)
public final class PhysicalKeys {
    private PhysicalKeys() {
    }

    /** Whether the key or mouse button this binding is bound to is held down right now. */
    public static boolean isHeld(class_304 binding) {
        class_310 mc = class_310.method_1551();
        if (binding == null || mc.method_22683() == null) {
            return false;
        }
        class_3675.class_306 key = ((KeyBindingAccessor) binding).getBoundKey();
        long window = mc.method_22683().method_4490();
        if (key.method_1442() == class_3675.class_307.field_1672) {
            return GLFW.glfwGetMouseButton(window, key.method_1444()) == GLFW.GLFW_PRESS;
        }
        if (key.method_1442() == class_3675.class_307.field_1668 && key.method_1444() >= 0) {
            return GLFW.glfwGetKey(window, key.method_1444()) == GLFW.GLFW_PRESS;
        }
        return false;
    }

    /** Lets go of a key a module pressed, keeping it down if the player is holding it. */
    public static void release(class_304 binding) {
        if (binding != null) {
            binding.method_23481(isHeld(binding));
        }
    }
}
