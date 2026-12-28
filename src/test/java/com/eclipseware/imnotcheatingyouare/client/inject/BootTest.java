package com.eclipseware.imnotcheatingyouare.client.inject;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.eclipseware.imnotcheatingyouare.client.module.impl.KeybindList;
import org.junit.jupiter.api.Test;

class BootTest {
    @Test
    void unloadingTurnsTheKeybindListOffWithoutAsking() {
        KeybindList list = new KeybindList();
        assertTrue(list.isToggled());
        Boot.switchOff(list);
        assertFalse(list.isToggled());
    }
}
