package xyz.breadloaf.imguimc.imgui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import imgui.ImFontConfig;
import imgui.ImGui;
import org.junit.jupiter.api.Test;
import xyz.breadloaf.imguimc.font.FontExtractor;

class FontMemoryTest {
    @Test
    void theContextClosesWithoutFreeingJavaMemory() {
        ImGui.createContext();
        ImFontConfig config = ImguiLoader.fontConfig();
        assertFalse(config.getFontDataOwnedByAtlas());
        byte[] font = FontExtractor.getResourceBytes("assets/imnotcheatingyouare/font/rajdhani.ttf");
        assertTrue(ImGui.getIO().getFonts().addFontFromMemoryTTF(font, 18.0f, config).isValidPtr());
        config.destroy();
        assertTrue(ImGui.getIO().getFonts().build());
        ImGui.destroyContext();
    }
}
