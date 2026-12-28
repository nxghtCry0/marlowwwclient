package xyz.breadloaf.imguimc.imgui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

class GameRenderBackendTest {
    @Test
    void clipAreasUseTheBottomLeftCornerAndStayOnScreen() {
        int[] area = new int[4];
        assertTrue(GameRenderBackend.scissor(20.0f, 110.0f, 120.0f, 160.0f, 800, 450, area));
        assertArrayEquals(new int[] {20, 290, 100, 50}, area);
        assertTrue(GameRenderBackend.scissor(-50.0f, -50.0f, 900.0f, 900.0f, 800, 450, area));
        assertArrayEquals(new int[] {0, 0, 800, 450}, area);
        assertFalse(GameRenderBackend.scissor(900.0f, 10.0f, 950.0f, 20.0f, 800, 450, area));
    }

    @Test
    void verticesKeepPositionTextureAndColor() {
        ByteBuffer from = ByteBuffer.allocateDirect(GameRenderBackend.IMGUI_VERTEX_SIZE).order(ByteOrder.nativeOrder());
        from.putFloat(3.0f).putFloat(4.0f).putFloat(0.25f).putFloat(0.75f).putInt(0x80402010).flip();
        ByteBuffer to = ByteBuffer.allocateDirect(GameRenderBackend.GAME_VERTEX_SIZE).order(ByteOrder.nativeOrder());
        GameRenderBackend.convert(from, 1, to);
        to.flip();
        assertEquals(GameRenderBackend.GAME_VERTEX_SIZE, to.remaining());
        assertEquals(3.0f, to.getFloat());
        assertEquals(4.0f, to.getFloat());
        assertEquals(0.0f, to.getFloat());
        assertEquals(0.25f, to.getFloat());
        assertEquals(0.75f, to.getFloat());
        assertEquals(0x80402010, to.getInt());
    }
}
