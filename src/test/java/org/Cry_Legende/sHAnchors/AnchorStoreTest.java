package org.Cry_Legende.sHAnchors;

import org.bukkit.DyeColor;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Une liaison a toujours ses deux côtés, et anchors.yml n'est jamais réécrit sans avoir été relu. */
class AnchorStoreTest {

    private static final Logger MUET = Logger.getAnonymousLogger();

    static {
        MUET.setUseParentHandlers(false);
    }

    private final UUID monde = UUID.randomUUID();
    private final World world = (World) Proxy.newProxyInstance(AnchorStoreTest.class.getClassLoader(), new Class<?>[]{World.class},
        (self, method, args) -> switch (method.getName()) {
            case "getUID" -> monde;
            case "getKey" -> NamespacedKey.minecraft("superiorworld");
            default -> throw new UnsupportedOperationException(method.getName());
        });

    @TempDir
    Path dossier;
    private AnchorStore store;

    @BeforeEach
    void ouvrir() {
        store = nouveau();
    }

    private AnchorStore nouveau() {
        return new AnchorStore(dossier.toFile(), MUET, Runnable::run);
    }

    private Anchor poser(int x, DyeColor couleur) {
        // sans passer par add(), qui lit le bloc du monde
        Anchor anchor = new Anchor(UUID.randomUUID(), world, x, 64, 0, false, Orientation.DEFAULT, 0f, "Ancre " + x, couleur);
        store.addUnchecked(anchor);
        return anchor;
    }

    @Test
    void lierDonneLaMemeCouleurAuxDeux() {
        Anchor a = poser(1, null);
        Anchor b = poser(2, DyeColor.RED);
        assertEquals(AnchorStore.LinkResult.OK, store.link(a.id(), b.id()));
        assertEquals(b.id(), store.partner(a.id()));
        assertEquals(a.id(), store.partner(b.id()));
        assertEquals(DyeColor.RED, a.color());
        assertEquals(DyeColor.RED, b.color());
    }

    @Test
    void uneAncreDejaLieeNeSePrendQueSiLeJoueurAVuLaLiaison() {
        Anchor a = poser(1, null);
        Anchor b = poser(2, null);
        Anchor c = poser(3, null);
        store.link(a.id(), b.id());
        assertEquals(AnchorStore.LinkResult.TAKEN, store.link(c.id(), b.id()));
        assertEquals(AnchorStore.LinkResult.TAKEN, store.relink(c.id(), b.id(), c.id()));
        assertEquals(AnchorStore.LinkResult.OK, store.relink(c.id(), b.id(), a.id()));
        assertNull(store.partner(a.id()));
        assertEquals(c.id(), store.partner(b.id()));
        assertEquals(b.id(), store.partner(c.id()));
    }

    @Test
    void retirerUneAncreDelieLAutre() {
        Anchor a = poser(1, null);
        Anchor b = poser(2, null);
        store.link(a.id(), b.id());
        assertEquals(b.id(), store.remove(a.id()));
        assertNull(store.partner(b.id()));
        assertEquals(AnchorStore.LinkResult.MISSING, store.link(b.id(), a.id()));
        assertEquals(AnchorStore.LinkResult.SAME, store.link(b.id(), b.id()));
    }

    /** Monde pas chargé : l'entrée est gardée telle quelle d'un démarrage à l'autre. */
    @Test
    void uneEntreeSansMondeEstReecriteALIdentique() throws Exception {
        Anchor a = poser(1, DyeColor.BLUE);
        store.save(false);
        AnchorStore relu = nouveau();
        relu.load();
        assertNull(relu.get(a.id()));
        assertTrue(relu.isPending(a.id()));
        String avant = Files.readString(dossier.resolve("anchors.yml"));
        relu.save(true);
        assertEquals(avant, Files.readString(dossier.resolve("anchors.yml")));
    }

    @Test
    void unFichierIllisibleNEstJamaisReecrit() throws Exception {
        String casse = "a: \"guillemet jamais refermé\nb: [";
        Files.writeString(dossier.resolve("anchors.yml"), casse);
        store.load();
        poser(1, null);
        store.save(false);
        assertEquals(casse, Files.readString(dossier.resolve("anchors.yml")));
        assertFalse(Files.exists(dossier.resolve("anchors.yml.tmp")));
    }
}
