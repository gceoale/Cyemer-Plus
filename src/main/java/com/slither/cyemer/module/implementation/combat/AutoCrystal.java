package com.slither.cyemer.module.implementation.combat;

import com.slither.cyemer.mixin.KeyBindingAccessor;
import com.slither.cyemer.module.BooleanSetting;
import com.slither.cyemer.module.Category;
import com.slither.cyemer.module.Module;
import com.slither.cyemer.module.SliderSetting;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_1268;
import net.minecraft.class_1511;
import net.minecraft.class_1799;
import net.minecraft.class_1802;
import net.minecraft.class_2246;
import net.minecraft.class_2248;
import net.minecraft.class_239;
import net.minecraft.class_3965;
import net.minecraft.class_3966;

@Environment(EnvType.CLIENT)
public class AutoCrystal extends Module {
    private final SliderSetting delay = new SliderSetting("Delay (ms)", 100.0, 0.0, 500.0, 0);
    private final BooleanSetting onlyOnRightClick = new BooleanSetting("Only On Right Click", true);
    private final BooleanSetting simClick = new BooleanSetting("SimClick", true);
    private final BooleanSetting swapToCrystal = new BooleanSetting("Swap to crystal on Right Click", true);
    private final BooleanSetting blockOnShield = new BooleanSetting("Block On Shield", true);
    private final BooleanSetting swapBackToSword = new BooleanSetting("Swap Back to Sword", true);
    private final BooleanSetting swapBackToTotem = new BooleanSetting("Swap Back to Totem", true);
    private long lastActionTime = 0L;
    private int lastRestoreSlot = -1;
    /** When the sword or totem in lastRestoreSlot was last seen in hand. */
    private long lastRestoreSeenAt = 0L;
    /** Slot to go back to after the next placement, or -1 to stay on the crystal. */
    private int restoreTo = -1;
    /** A sword or totem held this long ago or less still counts as what to go back to. */
    private static final long RESTORE_MEMORY_MS = 2000L;
    private boolean restoreSlotNextTick = false;
    private static final double REACH_DISTANCE_SQUARED = 20.25;
    private static final double ATTACK_REACH = 4.5;

    public AutoCrystal() {
        super("AutoCrystal", "Places and breaks crystals legit", Category.COMBAT);
        this.addSetting(this.delay);
        this.addSetting(this.onlyOnRightClick);
        this.addSetting(this.simClick);
        this.addSetting(this.swapToCrystal);
        this.addSetting(this.blockOnShield);
        this.addSetting(this.swapBackToSword);
        this.addSetting(this.swapBackToTotem);
    }

    @Override
    public void onDisable() {
        this.restoreSlotNextTick = false;
        this.restoreTo = -1;
    }

    @Override
    public void onTick() {
        if (this.mc.field_1724 != null && this.mc.field_1687 != null && this.mc.field_1761 != null) {
            // Remember the sword or totem in hand, so placing a crystal can put
            // it back. Only a recent one counts: going back to a sword held
            // several seconds ago, or to a slot that holds something else now,
            // would hand the player the wrong item mid-fight.
            // No SwordItem class in 1.21.11, match on the item's registry name.
            class_1799 heldStack = this.mc.field_1724.method_6047();
            if (this.isRestorable(heldStack)) {
                this.lastRestoreSlot = this.mc.field_1724.method_31548().method_67532();
                this.lastRestoreSeenAt = System.currentTimeMillis();
            }

            // Deferred restore fires the tick after a crystal placement, once
            // MC's use-key handler has actually consumed the placement.
            if (this.restoreSlotNextTick) {
                this.restoreSlotNextTick = false;
                int slot = this.restoreTo;
                this.restoreTo = -1;
                if (slot != -1 && this.isRestorable(this.mc.field_1724.method_31548().method_5438(slot))) {
                    this.mc.field_1724.method_31548().method_61496(slot);
                }
            }

            if ((!this.onlyOnRightClick.isEnabled() || this.mc.field_1690.field_1904.method_1434())
                && System.currentTimeMillis() - this.lastActionTime >= this.delay.getValue()) {
                class_1511 crystalToBreak = this.findCrystalToBreak();
                if (crystalToBreak != null) {
                    this.performBreakAction(crystalToBreak);
                } else {
                    class_239 target = this.mc.field_1765;
                    int swappedFrom = -1;
                    if (this.swapToCrystal.isEnabled()
                        && !(this.blockOnShield.isEnabled() && this.holdingShield())
                        && this.mc.field_1690.field_1904.method_1434()
                        && target instanceof class_3965 hit
                        && this.isValidCrystalBase(this.mc.field_1687.method_8320(hit.method_17777()).method_26204())
                        && !isCrystal(this.mc.field_1724.method_6047())) {
                        int crystalSlot = this.findCrystalInHotbar();
                        if (crystalSlot != -1) {
                            swappedFrom = this.mc.field_1724.method_31548().method_67532();
                            this.mc.field_1724.method_31548().method_61496(crystalSlot);
                        }
                    }

                    if (isCrystal(this.mc.field_1724.method_6047())
                        && target instanceof class_3965 hitx
                        && this.mc.field_1724.method_5707(hitx.method_17777().method_46558()) <= 20.25
                        && this.isValidCrystalBase(this.mc.field_1687.method_8320(hitx.method_17777()).method_26204())
                        && this.mc.field_1687.method_8320(hitx.method_17777().method_10084()).method_26215()) {
                        this.restoreTo = this.restoreSlotAfterPlacing(swappedFrom);
                        this.performPlaceAction(hitx);
                    }
                }
            }
        }
    }

    /**
     * Where to go back to once the crystal is down: the slot we just swapped
     * away from if it holds a sword or totem, otherwise a sword or totem held
     * in the last couple of seconds (the player scrolled to the crystal
     * themselves), otherwise nowhere.
     */
    private int restoreSlotAfterPlacing(int swappedFrom) {
        if (swappedFrom != -1) {
            return this.isRestorable(this.mc.field_1724.method_31548().method_5438(swappedFrom)) ? swappedFrom : -1;
        }
        if (this.lastRestoreSlot != -1 && System.currentTimeMillis() - this.lastRestoreSeenAt <= RESTORE_MEMORY_MS) {
            return this.lastRestoreSlot;
        }
        return -1;
    }

    private boolean isRestorable(class_1799 stack) {
        return (this.swapBackToSword.isEnabled() && isSword(stack)) || (this.swapBackToTotem.isEnabled() && isTotem(stack));
    }

    private boolean holdingShield() {
        return this.mc.field_1724.method_6047().method_7909() == class_1802.field_8255
                || this.mc.field_1724.method_6079().method_7909() == class_1802.field_8255;
    }

    /**
     * Compare the item itself rather than its class. class_1774 is no longer
     * what backs an end crystal in 1.21.11 - it is referenced nowhere in Items,
     * which builds the item through a lambda instead - so instanceof against it
     * silently matched nothing and the hotbar scan never found a crystal.
     */
    private static boolean isCrystal(class_1799 stack) {
        return stack != null && stack.method_31574(class_1802.field_8301);
    }

    private static boolean isTotem(class_1799 stack) {
        return stack != null && stack.method_31574(class_1802.field_8288);
    }

    private static boolean isSword(class_1799 stack) {
        if (stack == null || stack.method_7960()) return false;
        return stack.method_7909().toString().toLowerCase().contains("sword");
    }

    /**
     * SimClick presses attack, so the hit goes through Minecraft's own input
     * handling. Off, it attacks the crystal directly. Either way only the
     * crystal under the crosshair: hitting one the player is not looking at
     * is what a hitbox check flags.
     */
    private void performBreakAction(class_1511 crystal) {
        if (this.simClick.isEnabled()) {
            KeyBindingAccessor attackKey = (KeyBindingAccessor)this.mc.field_1690.field_1886;
            attackKey.setTimesPressed(attackKey.getTimesPressed() + 1);
        } else {
            this.mc.field_1761.method_2918(this.mc.field_1724, crystal);
            this.mc.field_1724.method_6104(class_1268.field_5808);
        }

        this.lastActionTime = System.currentTimeMillis();
    }

    private void performPlaceAction(class_3965 hitResult) {
        if (this.simClick.isEnabled()) {
            KeyBindingAccessor useKey = (KeyBindingAccessor)this.mc.field_1690.field_1904;
            useKey.setTimesPressed(useKey.getTimesPressed() + 1);
        } else if (this.mc.field_1761.method_2896(this.mc.field_1724, class_1268.field_5808, hitResult).method_23665()) {
            this.mc.field_1724.method_6104(class_1268.field_5808);
        }

        this.lastActionTime = System.currentTimeMillis();
        this.restoreSlotNextTick = true;
    }

    private class_1511 findCrystalToBreak() {
        return this.mc.field_1765 instanceof class_3966 ehr
                && ehr.method_17782() instanceof class_1511 crystal
                && crystal.method_5805()
                && this.mc.field_1724.method_5739(crystal) <= ATTACK_REACH
            ? crystal
            : null;
    }

    private int findCrystalInHotbar() {
        for (int i = 0; i < 9; i++) {
            class_1799 stack = this.mc.field_1724.method_31548().method_5438(i);
            if (isCrystal(stack)) {
                return i;
            }
        }

        return -1;
    }

    private boolean isValidCrystalBase(class_2248 block) {
        return block == class_2246.field_10540 || block == class_2246.field_9987;
    }
}
