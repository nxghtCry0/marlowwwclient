package com.eclipseware.imnotcheatingyouare.mixin.client;

import com.eclipseware.imnotcheatingyouare.client.inject.SynchronizedOn;
import com.mojang.blaze3d.font.TrueTypeGlyphProvider;
import net.minecraft.client.gui.font.providers.FreeTypeUtil;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(TrueTypeGlyphProvider.class)
public class TrueTypeGlyphProviderMixin {

    @SynchronizedOn(method = "loadGlyph")
    private static Object freeTypeLock() {
        return FreeTypeUtil.LIBRARY_LOCK;
    }
}
