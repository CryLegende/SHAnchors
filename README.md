<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# ShAnchors

*Ancres de téléportation à poser et à lier entre elles : s'accroupir sur une ancre téléporte à l'autre.*

<img src="https://img.shields.io/badge/Paper-26.3-f2a900?style=for-the-badge" alt="Paper 26.3"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale-3aa655?style=for-the-badge" alt="SkyHand Opale">

</div>

---

## Présentation

Ancres de téléportation à poser et à lier entre elles : s'accroupir sur une ancre téléporte à l'autre.

Utilisé sur : **Opale**.

## Dépendances

- Optionnelles : `SuperiorSkyblock2` (ancres réservées aux membres de l'île), `SHSkyBridge` (mode réseau)

## Mode réseau

Avec **SHSkyBridge** installé (plusieurs serveurs se partagent les îles, chacune étant hébergée par un seul) et `reseau.actif: true`
(valeur par défaut) :

- les ancres sont dans le `anchors.yml` de chaque serveur et suivent leur île quand SHSkyBridge la déplace (`/skybridge deplacer`) ;
- l'ancien hôte garde ses copies : une ancre d'une autre île peut leur être liée (liaison d'administrateur) et sa destination doit rester connue ;
- une ancre sur une île hébergée par un autre serveur n'est jamais vérifiée ni retirée ici (ses chunks ne sont pas à jour) ;
- une liaison n'est jamais supprimée parce que sa destination est inconnue ici ou sur une île hébergée ailleurs : s'accroupir sur l'ancre
  téléporte vers la destination, et SHSkyBridge envoie le joueur sur le serveur de l'île.

Sans SHSkyBridge, ou sans la clé `reseau`, le plugin se comporte comme avant.

## Commandes

| Commande | Description | Permission |
|---|---|---|
| `/shanchors give <joueur> [quantité]` | Donne des ancres de téléportation. | `shanchors.admin.give` |
| `/shanchors reload` | Recharge `config.yml` et `messages.yml`. Un fichier illisible ne change rien : le message donne le fichier et l'erreur. La section `reseau` demande un redémarrage, `anchors.yml` n'est jamais touché. | `shanchors.admin.reload` |
| `/shanchors info` | Affiche l'état de l'ancre regardée : position, accès, orientation, liaison. Joueur seulement. | `shanchors.admin.info` |

`/shanchors` n'a pas d'alias. Sans argument, il rappelle les sous-commandes que l'on a le droit d'utiliser. `give` et `reload` marchent depuis la console.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shanchors.admin` | Toute l'administration (parent des trois permissions suivantes). | `op` |
| `shanchors.admin.give` | `/shanchors give`. | `op` |
| `shanchors.admin.reload` | `/shanchors reload`. | `op` |
| `shanchors.admin.info` | `/shanchors info`. | `op` |
| `shanchors.bypass` | Poser et utiliser une ancre hors de son île. | `op` |

## Configuration

Fichiers par défaut repris du serveur (secrets remplacés par `CHANGE_ME`). Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/ShAnchors/
├── <a href="src/main/resources/config.yml">config.yml</a>     item de l'ancre, menu, sons, délai de téléportation, mode réseau
└── <a href="src/main/resources/messages.yml">messages.yml</a>   messages du plugin
</pre>

Au premier démarrage, `messages.yml` est créé à partir de la section `messages` de l'ancien `config.yml` si elle existe, puis complété par les valeurs du jar. Cette section n'est plus lue ensuite.

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le jar est généré dans `target/`.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>
