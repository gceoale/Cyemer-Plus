package com.slither.cyemer.mixin;

import com.slither.cyemer.Cyemer;
import com.slither.cyemer.friend.FriendHelper;
import com.slither.cyemer.friend.FriendKeybindManager;
import com.slither.cyemer.module.Module;
import com.slither.cyemer.util.HotReload;
import com.slither.cyemer.util.ModuleAccess;
import com.slither.cyemer.util.Renderer;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_1041;
import net.minecraft.class_310;
import net.minecraft.class_437;
import net.minecraft.class_746;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Environment(EnvType.CLIENT)
@Mixin({class_310.class})
public abstract class MinecraftClientMixin {
    private Map<Integer, Boolean> wasPressedMap;
    @Shadow
    @Nullable
    public class_746 field_1724;
    @Shadow
    public class_437 field_1755;

    @Shadow
    public abstract class_1041 method_22683();

    @Inject(
        method = {"method_1574()V"},
        at = {@At("HEAD")}
    )
    private void onTick(CallbackInfo ci) {
        if (!Cyemer.selfDestructed) {
            HotReload.tick(); // a requested reload runs here, before any module code
            class_310 client = (class_310)(Object)this;
            if (client.field_1724 != null) {
                if (this.wasPressedMap == null) {
                    this.wasPressedMap = new HashMap<>();
                }

                Cyemer.getInstance().getModuleManager().onTick();
                this.handleKeybinds(client);
            }
        }
    }

    /**
     * Module and friend keybinds. They toggle only with no screen open, so
     * typing in chat, on a sign, in an anvil or in a Cyemer search box never
     * flips a module. Inside a Cyemer GUI the ClickGUI key closes it again.
     * Every bound key is read once per tick and every module bound to a key
     * that just went down toggles, so two modules can share a key. Key states
     * are tracked even while a screen is open, so a key still held as the
     * screen closes does not count as a fresh press.
     */
    @Unique
    private void handleKeybinds(class_310 client) {
        long window = client.method_22683().method_4490();
        Map<Integer, Boolean> now = new HashMap<>();
        Module clickGui = null;
        int clickGuiKey = -1;
        for (Module module : Cyemer.getInstance().getModuleManager().getModules()) {
            int key = module.getKeyCode();
            // An unbound ClickGUI still opens on Right Shift, so it can never be
            // locked out. 0 is not a real GLFW key: it is what a config entry with
            // no saved key loads as, and counts as unbound too.
            if ((key == -1 || key == 0) && "ClickGUI".equalsIgnoreCase(module.getName())) {
                key = 344;
            }
            if ("ClickGUI".equalsIgnoreCase(module.getName())) {
                clickGui = module;
                clickGuiKey = key;
            }
            if (key != -1 && key != 0 && !now.containsKey(key)) {
                now.put(key, isDown(window, key));
            }
        }
        int friendKey = FriendKeybindManager.getInstance().getKeyCode();
        if (friendKey != -1 && friendKey != 0 && !now.containsKey(friendKey)) {
            now.put(friendKey, isDown(window, friendKey));
        }

        Map<Integer, Boolean> before = this.wasPressedMap;
        this.wasPressedMap = now;
        java.util.Set<Integer> pressed = new java.util.HashSet<>();
        for (Map.Entry<Integer, Boolean> e : now.entrySet()) {
            if (e.getValue() && !before.getOrDefault(e.getKey(), false)) {
                pressed.add(e.getKey());
            }
        }
        if (pressed.isEmpty()) {
            return;
        }

        class_437 screen = client.field_1755;
        if (screen == null) {
            for (Module module : Cyemer.getInstance().getModuleManager().getModules()) {
                int key = module == clickGui ? clickGuiKey : module.getKeyCode();
                if (pressed.contains(key)) {
                    module.toggle();
                }
            }
            if (pressed.contains(friendKey)) {
                FriendHelper.toggleTargetedPlayer();
            }
        } else if (clickGui != null && pressed.contains(clickGuiKey) && this.isIdleCyemerGui(screen)) {
            screen.method_25419();
        }
    }

    @Unique
    private static boolean isDown(long window, int key) {
        if (key < 0) {
            return GLFW.glfwGetMouseButton(window, key + 100) == 1;
        }
        return GLFW.glfwGetKey(window, key) == 1;
    }

    /** A Cyemer GUI that is not waiting on typed text or a key to bind. */
    @Unique
    private boolean isIdleCyemerGui(class_437 screen) {
        if (screen instanceof com.slither.cyemer.gui.new_ui.ClickGUI gui) {
            return !gui.isTyping();
        }
        if (screen instanceof com.slither.cyemer.gui.new_ui.old.LegacyClickGUI) {
            return Cyemer.getInstance().getModuleManager().getModules().stream().noneMatch(Module::isBinding);
        }
        return false;
    }

    @Inject(
        method = {"method_1574()V"},
        at = {@At(
            value = "INVOKE",
            target = "Lnet/minecraft/class_638;method_18116()V",
            shift = Shift.BEFORE
        )}
    )
    private void onTickPost(CallbackInfo ci) {
        if (!Cyemer.selfDestructed) {
            class_310 client = (class_310)(Object)this;
            if (client.field_1724 != null) {
                Cyemer.getInstance().getModuleManager().onTickPost();
            }
        }
    }

    @Inject(
        method = {"method_1536()Z"},
        at = {@At("HEAD")},
        cancellable = true
    )
    private void onDoAttack(CallbackInfoReturnable<Boolean> cir) {
        if (!Cyemer.selfDestructed) {
            Module maceSwapModule = Cyemer.getInstance().getModuleManager().getModule("MaceSwap");
            if (maceSwapModule != null && maceSwapModule.isEnabled()) {
                boolean handled = ModuleAccess.invokeBoolean(maceSwapModule, "handleAttack", false, null);
                if (handled) {
                    cir.setReturnValue(false);
                    return;
                }
            }

            Module totemHitModule = Cyemer.getInstance().getModuleManager().getModule("TotemHit");
            if (totemHitModule != null && totemHitModule.isEnabled()) {
                boolean handled = ModuleAccess.invokeBoolean(totemHitModule, "handleAttack", false, null);
                if (handled) {
                    cir.setReturnValue(false);
                    return;
                }
            }
        }
    }

    @Inject(
        method = {"close()V"},
        at = {@At("HEAD")}
    )
    private void onClose(CallbackInfo ci) {
        Renderer.get().cleanup();
    }

    @Inject(
        method = {"method_20539(Z)V"},
        at = {@At("HEAD")},
        cancellable = true
    )
    private void onOpenGameMenu(boolean pauseOnly, CallbackInfo ci) {
        if (!Cyemer.selfDestructed) {
            if (this.field_1755 == null) {
                Module preventModule = Cyemer.getInstance().getModuleManager().getModule("Prevent");
                boolean preventEscape = ModuleAccess.invokeBoolean(preventModule, "shouldPreventEscape", false, null);
                if (preventModule != null && preventEscape) {
                    ci.cancel();
                }
            }
        }
    }

    @Inject(
        method = {"method_15995(Z)V"},
        at = {@At("HEAD")},
        cancellable = true
    )
    private void onWindowFocusChanged(boolean focused, CallbackInfo ci) {
        if (!Cyemer.selfDestructed) {
            Module preventModule = Cyemer.getInstance().getModuleManager().getModule("Prevent");
            boolean preventTabOut = ModuleAccess.invokeBoolean(preventModule, "shouldPreventTabOut", false, null);
            if (preventModule != null && preventTabOut) {
                if (!focused) {
                    ci.cancel();
                } else {
                    long handle = this.method_22683().method_4490();
                    int width = this.method_22683().method_4480();
                    int height = this.method_22683().method_4507();
                    GLFW.glfwSetCursorPos(handle, width / 2.0, height / 2.0);
                }
            }
        }
    }
}
