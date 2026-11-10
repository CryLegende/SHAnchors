package org.Cry_Legende.sHAnchors.network;

import org.Cry_Legende.sHSkyBridge.api.SkyBridgeAPI;

import java.util.UUID;

/** Pont vers SHSkyBridge. Cette classe n'est chargée que si SHSkyBridge est installé. */
public final class SkyBridgeHosts implements IslandHosts {

    private final SkyBridgeAPI api;

    private SkyBridgeHosts() {
        this.api = SkyBridgeAPI.get();
    }

    /** Point d'entrée : le plugin ne résout cette classe qu'à cet appel, donc jamais sans SHSkyBridge. */
    public static IslandHosts open() {
        return new SkyBridgeHosts();
    }

    @Override
    public boolean isHostedHere(UUID island) {
        return api.isHostedHere(island);
    }
}
