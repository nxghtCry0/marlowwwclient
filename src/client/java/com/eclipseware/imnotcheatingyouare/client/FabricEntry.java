package com.eclipseware.imnotcheatingyouare.client;

import com.eclipseware.imnotcheatingyouare.client.inject.Boot;
import net.fabricmc.api.ClientModInitializer;

public final class FabricEntry implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        Boot.active = true;
        ImnotcheatingyouareClient client = new ImnotcheatingyouareClient();
        client.onInitializeClient();
    }
}
