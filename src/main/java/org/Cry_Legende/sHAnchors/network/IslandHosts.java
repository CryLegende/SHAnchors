package org.Cry_Legende.sHAnchors.network;

import java.util.UUID;

/**
 * Ce dont le mode réseau a besoin de SHSkyBridge. Cette interface ne mentionne aucune classe de SHSkyBridge :
 * le plugin la manipule sans jamais charger {@link SkyBridgeHosts}, donc sans SHSkyBridge il ne se passe rien.
 */
public interface IslandHosts {

    /** Vrai si l'île est hébergée par ce serveur : seul cas où ses chunks sont à jour ici. */
    boolean isHostedHere(UUID island);
}
