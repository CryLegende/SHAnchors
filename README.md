<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHAnchors

*Ancres de téléportation à poser sur son île et à lier entre elles : s'accroupir sur une ancre téléporte à l'autre.*

<img src="https://img.shields.io/badge/Paper-26.3-f2a900?style=for-the-badge" alt="Paper 26.3"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale-3aa655?style=for-the-badge" alt="SkyHand Opale">

</div>

---

## Présentation

Les joueurs posent des ancres de téléportation sur leur île et les lient deux par deux. S'accroupir sur une ancre liée
téléporte sur l'autre, tourné dans la direction choisie pour l'arrivée.

Utilisé sur : **Opale**.

## Le menu d'une ancre

Un clic droit sur une ancre ouvre son menu (membres de l'île seulement). Les boutons se reconnaissent à leur case, un
réglage changé met le menu à jour sans le fermer :

- **Liaison** : ouvre la liste des autres ancres de l'île (libres d'abord, de la plus proche à la plus lointaine), un clic
  lie les deux ancres. Une ancre déjà liée montre son ancre d'arrivée et un bouton **Délier**. Dans la liste, une ancre liée
  ailleurs se relie ici en deux clics sur la même case : au premier, son icône dit quelle ancre perdra sa liaison (des clics à
  la suite ne suffisent pas, `list.confirm-delay-ms`).
- **Couleur de la paire** : une des 16 couleurs de teinture, pour les particules des deux ancres et leurs icônes dans la
  liste. Sans choix, la particule garde les couleurs `particles.color-public` et `particles.color-island`.
- **Accès aux visiteurs** : interrupteur vert (les visiteurs de l'île peuvent l'utiliser) ou rouge (membres seulement).
- **Orientation à l'arrivée** : direction du joueur, nord, est, sud, ouest au clic gauche ; clic droit pour garder
  exactement la direction dans laquelle on regarde.
- **Nom** : saisi dans une fenêtre native (clients 1.21.6 et plus, le joueur est aveuglé pendant la saisie) ou dans le
  chat pour les clients plus anciens. Il s'affiche à l'arrivée, dans le menu et dans la liste.

## Téléportation

- Le chunk d'arrivée est chargé sans bloquer le serveur, puis l'arrivée est vérifiée : une ancre d'arrivée disparue
  supprime la liaison, une sortie bouchée (bloc plein ou lave au-dessus) refuse la téléportation. Un tapis ou une dalle
  posés sur l'ancre sont acceptés, le joueur arrive dessus.
- Les bêtes que le joueur tient en laisse traversent avec lui (`teleport.leashed-animals`) et gardent leur laisse, si le joueur
  a le droit de laisse de l'île (`LEASH` de SuperiorSkyblock2) ; d'une île à une autre, il doit être membre des deux. Une bête
  empilée passe avec toute sa pile. Une bête qui n'a pas la place autour de l'ancre, ou que quelqu'un monte, reste sur place :
  le joueur le lit et sa laisse lui est rendue.
- L'arrivée s'affiche au-dessus de la barre d'objets (« → nom »), sans message dans le chat. Un joueur qui monte sur une
  ancre liée voit pendant quelques secondes « Accroupissez-vous pour aller à … ».
- La particule colorée des ancres liées n'est envoyée qu'aux joueurs proches : le travail suit le nombre de joueurs en
  ligne, pas le nombre d'ancres posées.

## Données

Les ancres sont dans `anchors.yml`, réécrit hors du fil du serveur quelques secondes après chaque changement. Une entrée
dont le monde n'est pas chargé (ou illisible) est gardée telle quelle. Une ancre dont le bloc a disparu (chunk chargé) est
retirée régulièrement, sans charger de chunk. L'objet ancre porte une marque du plugin. Une ancre d'un format plus ancien
(Solidité et description, sans la marque) est remplacée par l'objet actuel, même quantité, même case : à la connexion
(inventaire et coffre de l'End), à l'ouverture d'un conteneur, au ramassage et lors d'un tour régulier des joueurs en
ligne. Les deux formats ne restent donc pas côte à côte sans s'empiler.

## Dépendances

- Optionnelles : `SuperiorSkyblock2` (ancres limitées aux îles, accès des visiteurs), `SHSkyBridge` (mode réseau),
  `ViaVersion` (version du client pour la fenêtre du nom)

## Mode réseau

Avec **SHSkyBridge** installé (plusieurs serveurs se partagent les îles, chacune étant hébergée par un seul) et `reseau.actif: true`
(valeur par défaut) :

- les ancres sont dans le `anchors.yml` de chaque serveur et suivent leur île quand SHSkyBridge la déplace (`/skybridge deplacer`) ;
- l'ancien hôte garde ses copies : une ancre d'une autre île peut leur être liée (liaison d'administrateur) et sa destination doit rester connue ;
- une ancre sur une île hébergée par un autre serveur n'est jamais vérifiée ni retirée ici (ses chunks ne sont pas à jour) ;
- une liaison n'est jamais supprimée parce que sa destination est inconnue ici ou sur une île hébergée ailleurs : s'accroupir sur l'ancre
  téléporte vers la destination, et SHSkyBridge envoie le joueur sur le serveur de l'île.

Sans SHSkyBridge, ou sans la clé `reseau`, le plugin se comporte comme sur un serveur seul.

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/shanchors give <joueur> [quantité]` | — | Donne des ancres de téléportation (dans l'inventaire, le reste posé sur le joueur comme `/give`). | `shanchors.admin.give` |
| `/shanchors reload` | — | Recharge `config.yml` et `messages.yml`. Un fichier illisible ne change rien : le message donne le fichier et l'erreur. La section `reseau` demande un redémarrage, `anchors.yml` n'est jamais touché. | `shanchors.admin.reload` |
| `/shanchors info` | — | Affiche l'état de l'ancre regardée : nom, position, accès, orientation, liaison. Joueur seulement. | `shanchors.admin.info` |

Sans argument, `/shanchors` rappelle les sous-commandes que l'on a le droit d'utiliser. `give` et `reload` marchent depuis la console.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shanchors.admin` | Toute l'administration (parent des trois permissions suivantes). | `op` |
| `shanchors.admin.give` | `/shanchors give`. | `op` |
| `shanchors.admin.reload` | `/shanchors reload`. | `op` |
| `shanchors.admin.info` | `/shanchors info`. | `op` |
| `shanchors.bypass` | Poser, régler et utiliser une ancre hors de son île. | `op` |

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/SHAnchors/
├── <a href="src/main/resources/config.yml">config.yml</a>     objet ancre, noms, fenêtre de saisie, menu, liste, couleurs, téléportation, particules, sons, mode réseau
└── <a href="src/main/resources/messages.yml">messages.yml</a>   messages du plugin et textes de la fenêtre du nom
</pre>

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
