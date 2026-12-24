package org.Cry_Legende.sHAnchors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Ce qu'un joueur tape comme nom d'ancre reste du texte : ni couleur, ni variable. */
class TextesTest {

    @Test
    void lesCodesDeCouleurSontRetiresMemeImbriques() {
        assertEquals("Ferme", SHAnchors.cleanName("&aFerme", 24));
        assertEquals("Ferme", SHAnchors.cleanName("&&aa§lFerme", 24));
        assertEquals("Ferme", SHAnchors.cleanName("&#FF0000Ferme", 24));
        assertEquals("Sel & poivre", SHAnchors.cleanName("  Sel  &  poivre ", 24));
        assertEquals("", SHAnchors.cleanName(null, 24));
        assertEquals("Une très", SHAnchors.cleanName("Une très longue ferme", 9));
    }

    @Test
    void unNomQuiContientUneVariableResteTelQuel() {
        assertEquals("%x% en 12", SHAnchors.fill("%nom% en %x%", "%nom%", "%x%", "%x%", "12"));
        assertEquals("100 % de %inconnu%", SHAnchors.fill("100 % de %inconnu%", "%nom%", "a"));
    }
}
