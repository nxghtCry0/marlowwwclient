package com.eclipseware.imnotcheatingyouare.client.module.impl;

import com.eclipseware.imnotcheatingyouare.client.inject.Boot;
import com.eclipseware.imnotcheatingyouare.client.module.Category;
import com.eclipseware.imnotcheatingyouare.client.module.Module;

public class SelfDestruct extends Module {
    public SelfDestruct() {
        super("SelfDestruct", Category.Misc, "Removes the client from the game completely. Inject again to bring it back.");
    }

    @Override
    public void onEnable() {
        setToggled(false);
        Boot.requestUnload();
    }
}
