package com.slither.cyemer.manager;

import com.slither.cyemer.config.ConfigManager;
import com.slither.cyemer.module.Module;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.function.Function;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_2561;
import net.minecraft.class_310;
import net.minecraft.class_332;
import net.minecraft.class_4587;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Environment(EnvType.CLIENT)
public class ModuleManager {
    public static final String REGISTRY = "com.slither.cyemer.manager.ModuleRegistry";
    private volatile List<Module> modules;
    private static final Logger LOG = LoggerFactory.getLogger("Cyemer");
    private final class_310 mc = class_310.method_1551();
    private final Map<String, Long> lastFailNotice = new HashMap<>();
    private int ticks = 0;

    public ModuleManager() {
        this.modules = createModules(REGISTRY, ModuleManager.class.getClassLoader(), type -> null);
    }

    /**
     * The module list, built by ModuleRegistry. It is looked up by name on
     * purpose: a direct reference would tie every module to the core and
     * stop HotReload from swapping them in a running game.
     */
    @SuppressWarnings("unchecked")
    public static List<Module> createModules(String registryClass, ClassLoader loader, Function<Class<?>, Module> existing) {
        try {
            Class<?> registry = Class.forName(registryClass, true, loader);
            return new ArrayList<>((List<Module>) registry.getMethod("create", Function.class).invoke(null, existing));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("could not build the module list from " + registryClass, e);
        }
    }

    /** Swaps in a new module list. Readers keep whichever list they already have, so nothing iterating breaks. */
    public void replaceModules(List<Module> fresh) {
        this.modules = new ArrayList<>(fresh);
    }

    public void onTick() {
        try {
            TargetManager.update();
        } catch (Throwable t) {
            LOG.error("Cyemer target tracking failed", t);
        }

        for (Module module : new ArrayList<>(this.modules)) {
            if (module.isEnabled() || module.getName().equals("FullBright") || module.getName().equals("Booster")) {
                try {
                    module.onTick();
                } catch (Throwable t) {
                    this.fail(module, t);
                }
            }
        }

        if (++this.ticks % 200 == 0) {
            ConfigManager config = com.slither.cyemer.Cyemer.getInstance().getConfigManager();
            if (config != null) {
                config.autosave("default");
            }
        }
    }

    public void onTickPost() {
        for (Module module : new ArrayList<>(this.modules)) {
            if (module.isEnabled() || module.getName().equals("FullBright") || module.getName().equals("Booster")) {
                try {
                    module.onTickPost();
                } catch (Throwable t) {
                    this.fail(module, t);
                }
            }
        }
    }

    public void onRender(class_332 context, float tickDelta) {
        for (Module module : this.getModules()) {
            if (module.isEnabled()) {
                try {
                    module.onRender(context, tickDelta);
                } catch (Throwable t) {
                    this.fail(module, t);
                }
            }
        }
    }

    /**
     * A module threw. Before, a tick error crashed the whole game and a render
     * error switched the module off without a word. Now the module is turned
     * off, the error goes to the log with its stack trace, and chat says which
     * module stopped and where, so it can be reported and fixed.
     */
    private void fail(Module module, Throwable t) {
        LOG.error("Cyemer module " + module.getName() + " failed and was turned off", t);
        try {
            module.setEnabled(false);
        } catch (Throwable inner) {
            LOG.error("Cyemer module " + module.getName() + " also failed while turning off", inner);
        }
        long now = System.currentTimeMillis();
        Long last = this.lastFailNotice.get(module.getName());
        if (last != null && now - last < 5000L) {
            return;
        }
        this.lastFailNotice.put(module.getName(), now);
        try {
            if (this.mc.field_1724 != null) {
                String where = "";
                for (StackTraceElement e : t.getStackTrace()) {
                    if (e.getClassName().startsWith("com.slither.cyemer.")) {
                        String cls = e.getClassName().substring(e.getClassName().lastIndexOf('.') + 1);
                        where = " at " + cls + ":" + e.getLineNumber();
                        break;
                    }
                }
                String msg = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
                if (msg.length() > 120) {
                    msg = msg.substring(0, 120) + "...";
                }
                this.mc.field_1724.method_7353(class_2561.method_43470(
                    "\u00a7b[Cyemer]\u00a7r \u00a7c" + module.getName() + " hit an error and was turned off:\u00a7r \u00a77" + msg + where), false);
            }
        } catch (Throwable ignored) {
        }
    }

    public void onMs() {
        for (Module module : this.modules) {
            if (module.isEnabled()) {
                module.onMs();
            }
        }
    }

    public void onWorldRender(class_4587 matrices, float tickDelta) {
        for (Module module : this.getModules()) {
            if (module.isEnabled()) {
                try {
                    class_4587 isolatedMatrices = new class_4587();
                    isolatedMatrices.method_34425(matrices.method_23760().method_23761());
                    module.onWorldRender(isolatedMatrices, tickDelta);
                } catch (Throwable t) {
                    this.fail(module, t);
                }
            }
        }
    }

    public List<Module> getModules() {
        return this.modules;
    }

    @Nullable
    public Module getModule(String name) {
        for (Module module : this.modules) {
            if (module.getName().equalsIgnoreCase(name)) {
                return module;
            }
        }

        return null;
    }
}
