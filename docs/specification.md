# ZRKC — spécification technique

App Android autonome qui relie les manettes du Zwift Ride au KICKR CORE : 32 vitesses
virtuelles, pente libre, parcours GPX ou ERG, musique et volume depuis les manettes,
historique des activités. Ce document décrit le code tel qu'il est ; l'usage est dans le
[README](../README.md), le protocole des manettes dans [ride.md](ride.md).

## Périmètre

| Appareil | Version de référence | Rôle |
|---|---|---|
| Zwift Ride | firmware 1.2.0 | Deux manettes, chacune un périphérique BLE |
| KICKR CORE « 85FF », Zwift Cog | firmware 1.5.36 | Home trainer piloté en protocole Zwift (repli FTMS) |
| Capteur cardiaque (COROS HRM) | profil standard 0x180D | Fréquence cardiaque, facultatif ; non essayé sur le matériel |
| Téléphone Android | Android 12 (API 31) minimum | Hôte de l'app ; testé sur Pixel 10 Pro, Android 17 (API 37) |

Hors périmètre : iOS, Play Store, apps tierces, tout accès réseau autre que l'envoi d'une
activité à COROS à la demande, mise à jour des firmwares.

## Architecture

Trois modules Gradle. La logique est en Kotlin pur et se teste sans téléphone ; le Bluetooth
et Android sont isolés à côté.

| Module | Contenu | Dépend de |
|---|---|---|
| `:protocol` (JVM pur) | Lecteur et écrivain protobuf minimaux ; décodeurs du Ride, du KICKR, FTMS et de la fréquence cardiaque ; gestes, correspondance boutons → actions, moteur de vitesses, profil de pente ; `RideSession` (logique de la sortie) ; réglages et leurs codecs ; encodeur FIT | kotlinx-coroutines |
| `:ble` (Android) | Scan ; liaisons (`DeviceLink`, `LinkSupervisor`, `ReconnectPolicy`) ; managers Nordic du Ride, du KICKR, FTMS et du capteur cardiaque ; `TrainerWriter` | `:protocol`, Nordic BLE |
| `:app` (Android) | `RideService` (service de premier plan) ; `AppContainer` (injection manuelle) ; `SessionController` ; actions téléphone ; stockage ; GPX ; journaux ; écrans Compose | `:protocol`, `:ble` |

Flux de données :

1. Le pod gauche du Ride publie ses 8 commandes et relaie les 8 de la droite : une liaison
   suffit, le pod droit n'est qu'un relais de secours. Les trames deviennent des gestes
   (appui, appui long, double appui).
2. `SessionController` applique la correspondance boutons → actions : vitesses et pente vers
   la session, musique, volume et ouverture de Spotify vers `PhoneActions`. Au départ de la
   sortie, la lecture de Spotify reprend en arrière-plan (session Spotify, sinon touche
   « lecture » adressée à Spotify seul).
3. `TrainerWriter` est le seul à écrire sur le KICKR : il n'envoie que la dernière consigne,
   au plus une fois par intervalle, puis relit le rapport (requête 520).
4. La télémétrie du KICKR (puissance, cadence, vitesse, volant) alimente la session et
   l'interface, avec la fréquence du capteur cardiaque (sinon celle que relaie le KICKR).
   Pendant la sortie, le journal en garde une ligne par seconde, avec la consigne écrite et
   deux vitesses : celle du KICKR et celle affichée (le vélo virtuel des vitesses par la puissance).

Fils : rappels BLE sur un `HandlerThread` dédié, jamais sur le fil principal ; logique de la
sortie sur un fil unique (`Dispatchers.Default.limitedParallelism(1)`) où commandes, gestes
et mesures ne se croisent jamais ; l'interface ne fait que collecter des `StateFlow`.

Choix techniques : Kotlin 2.4, Compose et Material 3, Navigation Compose ; Gradle 9.8
(wrapper), JDK 17 ; Nordic ble-ktx et Scanner Compat ; aucune bibliothèque protobuf, réseau
ni de chiffrement ; pas de framework d'injection. Versions figées dans
`gradle/libs.versions.toml`, vérifiées par empreinte (`gradle/verification-metadata.xml`).

## Protocoles

### Zwift Ride

Voir [ride.md](ride.md) : service 0xFC82, poignée de main « RideOn » sans chiffrement ni
keepalive, message 0x23 (bitmap inversé et axes des palettes), table des 16 commandes.
À partir du firmware 1.3, Zwift verrouille le Ride : l'app lit la version et alerte.

### KICKR CORE en protocole Zwift

- Service `00000001-19ca-4651-86e5-fa29dcdd09d1` : `…0002` notify, `…0003` écriture sans
  réponse, `…0004` indicate. Poignée de main « RideOn », réponse « RideOn » `02 02`, sans
  chiffrement.
- **0x03**, données de pédalage (environ 1 par seconde) : 1 puissance, 2 cadence, 3 vitesse
  virtuelle, 4 fréquence cardiaque relayée, 5 vitesse du volant.
- **0x04**, consigne : `SimulationParam` (Wind 0, InclineX100, CWa 5100, Crr 400) et
  `PhysicalParam` (GearRatioX10000, BikeWeightx100, RiderWeightx100). Un rapport s'applique
  aussitôt, une pente progressivement.
- **Requête 520** (`00 08 88 04`) : réponse 0x3c sur `…0004`, qui porte le GearRatioX10000
  en vigueur ; sert à vérifier chaque écriture.
- **ERG** : champ PowerTarget (3) du 0x04, d'après virtual-cog, non vérifié sur le KICKR.

```
GearRatioX10000 = round(rapport × 10000)   // rapport 2,40 → 24000
InclineX100     = round(pente en % × 100)  // +2,5 % → 250
BikeWeightx100  = round(masse en kg × 100) // 9,5 kg → 950
```

### Vitesses par la puissance (par défaut)

Le KICKR relevé applique fidèlement l'ERG et la pente, pas le rapport du protocole Zwift (Gear
test du 18 oct. : 50 à 56 W quel que soit le rapport). Réglage « Gears by » : Power (app), par
défaut, ou KICKR. En Power, chaque seconde (`PowerGears`, `FlywheelCadence`) :

```
cadence   = médiane des 3 dernières (volant / k)   // k ≈ 305 par rpm, calé en continu sur la cadence publiée ;
                                               // la médiane coupe l'oscillation de la consigne ERG
                                               // calage : mesure à plus de 25 % de k ignorée (cadence publiée
                                               // qui double, volant inchangé), sauf après 20 rejets de suite
v_pédales = cadence / 60 × rapport × 2,105 m
F(v)      = CWa/2 × v² + Crr × m × g + m × g × pente              // CWa 0,51, Crr 0,004
v_libre   = v − F(v) / m × dt                                     // vélo virtuel (VirtualBike)
chaîne    = v_pédales > v_libre, ou pédales qui tournent hors descente (pente ≥ 0)
v         = chaîne ? v + (v_pédales − v) × dt / 4 s (au moins v_libre si v_pédales > v_libre) : v_libre
consigne  = roue libre ? 0 W : F(v) × v_pédales                    // résistance à la vitesse du vélo
```

La consigne ERG est bornée à [0, plafond ERG]. La vitesse affichée et la distance sont celles du
vélo virtuel, y compris dans le FIT : roue libre pédales arrêtées, ou plus lentes que la roue en descente (la vitesse
décroît à plat, croît en descente jusqu'à sa vitesse limite, environ 44 km/h à −5 %) ; pédales
qui tournent hors descente, la chaîne reste tenue et la vitesse rejoint celle des pédales en
quelques secondes ; pédales arrêtées
hors descente, elle ralentit aussi vite que le volant du KICKR (arrêté en 25 s environ), en
proportion de sa vitesse à l'arrêt des pédales. La consigne est la résistance de la route à la
vitesse du vélo, multipliée par la vitesse des pédales : un changement de vitesse la change
aussitôt dans le rapport des braquets (+8 % de 13 à 14, −31 % de 17 à 12), puis la vitesse du
vélo la mène au plat du nouveau rapport, sans dépassement. L'ancien terme d'accélération
(m × (v_pédales − v) / 4 s) doublait la consigne après chaque montée de vitesse et quadruplait
sa sensibilité au bruit de la cadence : la boucle consigne ↔ volant oscillait (sortie du 22 oct. :
93, 225, 152, 98, 203, 117 W après 13 → 14). Revers : un départ arrêté est plus léger que sur
la route. Le vélo repart arrêté au départ et à chaque reprise ; en
pause et à la fin, consigne de 0 W. Le mode ERG des sorties n'est pas concerné.

Sans les vitesses par la puissance (ERG, ou « Gears by » : KICKR), la vitesse affichée, la
distance et le FIT sont ceux de la roue : `volant / 100 × 2,105 m × 60 / 1000` km/h, le volant
brut étant lu comme des centièmes de tr/min (hypothèse, à confirmer avec un capteur de vitesse).
La vitesse virtuelle du 0x03 n'est gardée que dans le journal : à volant égal, elle change avec
les consignes écrites. En repli FTMS, sans volant, la vitesse publiée reste utilisée.

### FTMS, repli

Service 0x1826, Indoor Bike Data 0x2AD2, point de contrôle 0x2AD9 (0x00 prise de contrôle,
0x07 départ, 0x11 simulation, 0x05 puissance cible). Les vitesses sont simulées par un
décalage de pente de (rapport / 2,40 − 1) × 5 %. Pas de relecture du rapport.

### Rapports

Table par défaut, modifiable dans les réglages : 0,99 · 1,38 · 1,68 · 1,86 · 2,04 · 2,10 · 2,16 ·
2,23 · 2,30 · 2,37 · 2,44 · **2,51** (vitesse 12, celle du départ) · 2,59 · 2,66 · 2,74 · 2,83 ·
2,91 · 3,00 · 3,09 · 3,18 · 3,28 · 3,38 · 3,48 · 3,58 · 3,69 · 3,80 · 3,91 · 4,03 · 4,15 · 4,28 ·
4,41 · 4,54. Quatre rapports pour les pentes, puis vingt-huit à pas constant, environ 8 % de
puissance par vitesse à plat : à 73 rpm, 23 vitesses entre 50 et 300 W.

Préréglage Zwift, à un bouton des réglages : 0,75 · 0,87 · 0,99 · 1,11 · 1,23 · 1,38 · 1,53 · 1,68 ·
1,86 · 2,04 · 2,22 · 2,40 · 2,61 · 2,82 · 3,03 · 3,24 · 3,49 · 3,74 · 3,99 · 4,24 · 4,54 · 4,84 ·
5,14 · 5,49. À plat et 73 rpm, ses vitesses 1 à 9 restent sous 50 W, en dessous de ce que donne le
KICKR : 46 W mesurés pour une consigne de 20 à 29 W, sorties d'octobre 2026.

## Machines à états

Sortie (`RidePhase`) :

| État | Ce qui se passe | Transitions |
|---|---|---|
| IDLE | Aucune sortie | → PREPARING sur « Préparer la sortie » ou « Démarrer une activité » |
| PREPARING | Choix du mode | → RIDING sur « Démarrer » ; → IDLE sur Retour |
| RIDING | Consigne envoyée au trainer, chrono lancé | → PAUSED sur Pause, KICKR perdu plus de 30 s ou fin du parcours ; → FINISHED sur Terminer |
| PAUSED | Trainer à plat, chrono figé | → RIDING sur Reprendre ; → FINISHED sur Terminer |
| FINISHED | Trainer à plat, bilan figé, activité enregistrée | → IDLE à la fermeture du bilan |

Liaison de chaque appareil (`LinkState`, tenue par `DeviceLink`) : CONNECTING → HANDSHAKE →
READY ; NOT_FOUND tant qu'il n'a jamais été joint, RECONNECTING après une perte, LOST quand
les reprises sont épuisées (jamais pendant une sortie). Chaque tentative ouvre une connexion
GATT neuve et la ferme quoi qu'il arrive : parade à l'erreur 133, et garantie qu'une manette
ne reste pas persuadée d'être connectée.

## Comportements temps réel

Valeurs par défaut, réglables pour la plupart.

| Paramètre | Valeur | Règle |
|---|---|---|
| Anti-rebond | 30 ms | Bascule plus courte ignorée |
| Appui long | 600 ms | Émis à l'échéance |
| Double appui | 300 ms | Si configuré, l'appui simple attend la fin de la fenêtre |
| Seuil des palettes | appui à \|v\| ≥ 50, relâché sous 20 | Hystérésis |
| Silence d'une manette | 3 s sans battement 0x15 | Manette perdue |
| Écriture au trainer | 1 / 150 ms | Seule la dernière consigne part |
| Relecture du rapport | requête 520, au plus 1 / s | Un écart : une réécriture, puis journal |
| Reconnexion | 1, 2, 4, 8, 16 puis 30 s | Sans limite pendant une sortie |
| KICKR perdu | 30 s | La sortie passe en pause |
| Pente | −10 % à +16 %, pas de 0,5 % | Toute consigne est bornée |
| ERG | pas de 10 W, plafond 600 W par défaut, de 100 à 1 800 W dans Advanced (toute consigne, vitesses par la puissance comprises) | Vitesses désactivées |
| Vitesses | 10 changements / s au plus | — |
| Interface | 4 Hz | Puissance affichée = moyenne sur 3 s |

Mode GPX : distance cumulée par haversine à l'import ; distance parcourue intégrée depuis la
vitesse du 0x03 ; pente envoyée = pente moyenne des 50 m devant, recalculée chaque seconde.
Une pause l'emporte sur un changement de vitesse reçu dans la même fenêtre d'écriture.

## Interface

Une activité, Navigation Compose, un ViewModel par écran exposant un `StateFlow` immuable.
Aucun écran ne parle au Bluetooth : tout passe par le service, qui garde la sortie active
écran éteint. La phase de la sortie impose l'écran (Sortie pendant la sortie, Bilan à la fin).

| Écran | Contenu |
|---|---|
| Connexions (onglet) | Encart « My devices », une ligne par appareil : état, batterie, firmware, fréquence cardiaque, alerte verrou ; recherche, mémorisation, oubli ; « Préparer la sortie » |
| Activités (onglet) | « Démarrer une activité » ; distance et temps du mois et de l'année en cours ; historique par mois, le plus récent en tête, avec la distance cumulée du mois : le mois en cours ouvert, les autres refermés ; dans un mois, la sortie la plus récente en tête (liseré à la couleur du mois, date et mode, temps, distance, puissance moyenne, commentaire) |
| Activité | Bilan enregistré ; courbe de la sortie sur une carte (puissance en ligne à la couleur du mois, fréquence cardiaque en ligne neutre, une seule échelle serrée sur les valeurs, sans partir de zéro, moyennes sur 30 s) ; commentaire modifiable ; suppression confirmée, qui emporte le FIT du téléphone (retrouvé par sa première mesure), pas les journaux ni une copie déjà envoyée à COROS |
| Choix du mode | Pente libre, parcours GPX (import, aperçu, cinq derniers), ERG |
| Sortie | Notifications des autres apps en haut, poussant l'écran vers le bas (8 s, trois au plus) ; capteurs prêts sur une ligne, sans leurs noms (« Sensors 4/4 ») ; vitesse engagée et nombre de vitesses sur une ligne (« 13 of 32 »), barre des rapports, puissance, cadence, vitesse, pente ou cible, temps (h:mm:ss), distance, fréquence cardiaque, vitesse brute du volant, profil GPX ; lecteur, Spotify d'abord (« artiste - titre » sur une ligne, qui défile si elle déborde : 2 s d'arrêt au bout, retour au début, 2 s d'arrêt ; lecture ou pause sur l'icône du bouton ; avancement du morceau relu toutes les 500 ms, barre touchée ou glissée pour avancer ou reculer ; boutons précédent, lecture/pause, suivant, volume − et +) ; boutons ± de la cible en ERG seulement, la pente libre se règle aux manettes ; Pause, Terminer (appui de 2 s, décompte 2, 1 sur le bouton) |
| Bilan | Durée, distance, puissances, cadence, dénivelé, changements ; commentaire ; « Export for COROS », une fois par activité (bouton grisé ensuite, « Activity already sent to COROS ») ; partage du FIT, toujours écrit (complété à 21 000 octets au moins par des messages 0xFF00 que les lecteurs ignorent : COROS Training Hub refuserait les fichiers de moins de 20 Ko) |
| Réglages (onglet) | Correspondance boutons → actions avec « Tester », vitesses par la puissance ou par le KICKR (« Gears by »), rapports (60 au plus), masses, affichage, options avancées (repli FTMS, plafond de puissance, journaux, essai du renvoi « Resend test » : Debug start, Debug stop) ; compte COROS (région, e-mail, mot de passe ; vérifier, oublier) |

Règles : écran allumé pendant la sortie, pause comprise, même avec une autre app au premier
plan (verrou d'écran du service) ; portrait ou paysage ; thème sombre par défaut ;
cibles de 48 dp, Pause et Terminer compris ; état des appareils signalé par la forme et le
texte en plus de la couleur ; vibration au changement de vitesse, désactivable ; notification
permanente avec Pause et Arrêter. Interface en anglais seulement. Thème sombre : boutons et
accents en rouge (esprit COROS), fonds noirs et gris neutres ; thème clair : boutons et accents
en bleu électrique, un seul bleu clair pour tous les aplats (cartes, tuiles, encart des totaux,
notifications, barre de navigation) sur fond blanc, ce qui est posé dessus en blanc ; logo,
boutons principaux grisés et interrupteurs coupés dans ces mêmes bleus ;
pastille « prêt » en vert. Logo discret en haut à gauche des onglets, qui ouvre les réglages : il
entre en fondu en finissant un quart de tour à l'ouverture de l'app et avance d'une dent à chaque
toucher. Menu des réglages dépouillé : une ligne de texte par page (nom, résumé), séparées par un
filet, sans fond ni chevron. Durées en heures, minutes et secondes.

## Persistance

| Donnée | Stockage |
|---|---|
| Réglages, correspondance, table des rapports | DataStore typé `settings.pb` (codec de `:protocol`) |
| Appareils de confiance | DataStore typé `known_devices.pb` |
| Dernière vitesse, cinq derniers GPX | DataStore typé `ride_state.pb` |
| Activités (date, mode, durée, distance, puissances, cadence, dénivelé, changements, commentaire, courbe : 3 octets par tranche de 30 s, puissance et fréquence cardiaque moyennes) | SQLite `activities.db` ; version 2 du schéma : colonne `curve`, reprise au lancement des FIT encore dans le cache, vide si le FIT a disparu |
| Fichiers GPX importés | Copie dans le stockage interne |
| Journaux | 5 fichiers de 1 Mo, partagés depuis les réglages |
| Compte COROS (région, e-mail, MD5 du mot de passe) | `coros_account.bin`, AES-GCM, clé du Keystore Android |

Un fichier DataStore illisible repart des valeurs par défaut. Aucune donnée n'est sauvegardée
dans le cloud (`allowBackup=false`, règles d'extraction vides) ; seul « Export for COROS »
transfère quelque chose, à la demande : le FIT de la sortie, puis son commentaire.

## Sécurité

Le réseau ne sert qu'à « Export for COROS » et au commentaire de l'activité envoyée : surface d'attaque limitée au
Bluetooth, aux GPX importés et aux réponses de COROS, toutes vérifiées.

- **Envoi à COROS** (`CorosClient`, protocole dans `CorosUpload`, d'après Pinta365/coros, MIT) :
  connexion à Training Hub (e-mail, MD5 du mot de passe), identifiants S3 temporaires du STS de
  COROS (`/api/proxy/oss/sts` du site de la région, `trainingeu.coros.com` ou
  `training.coros.com`, jeton en cookie ; l'ancien `faq.coros.com` répond 404 et le relais de
  `t.coros.com` refuse un jeton européen, 401, depuis octobre 2026), dépôt du FIT zippé sur le seau S3 de la région (SigV4), déclaration de l'import, puis suivi
  de la tâche d'import (`activity/fit/getImportSportList`, par MD5 du fichier : statut 2 sans
  erreur = importé, statut négatif = refusé ; 30 s au plus, au-delà « envoyé » sans
  confirmation). COROS ne dédoublonne pas : un fichier déjà importé n'est pas renvoyé. HTTP 429
  signalé à part (COROS limite les requêtes). HTTPS
  seulement (`usesCleartextTraffic=false`) ; hôtes : API et site de Training Hub de la région, seau S3
  désigné par COROS. API privée, non documentée : elle peut cesser sans prévenir. Mot de passe
  jamais gardé en clair ni journalisé ; connexion neuve à chaque envoi.
- **Commentaire sur COROS** (relevé dans Training Hub le 22 oct. 2026) : l'activité est retrouvée
  dans `activity/query` (jours voisins du départ) par son heure de départ `startTime`, à une
  minute près et seule dans cet intervalle, sinon rien n'est publié ; 5 essais à 3 s, l'import
  pouvant tarder à paraître. Puis `leavingmessage/add` :
  `{"dataId": labelId, "type": 1, "content": texte, "messageType": 1}`, commentaire visible sous
  l'activité. Publié à la fermeture du bilan si l'activité a été envoyée (après la fin de
  l'import), et à chaque commentaire enregistré dans Activités si un compte COROS existe. Pas de
  modification connue : un commentaire changé s'ajoute au précédent. Échecs au journal seulement.

- **Permissions** : `BLUETOOTH_SCAN` (neverForLocation), `BLUETOOTH_CONNECT`,
  `FOREGROUND_SERVICE` et `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`,
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `VIBRATE`, `WAKE_LOCK` (écran allumé pendant la
  sortie), `ACCESS_NOTIFICATION_POLICY`, `INTERNET` (envoi à COROS). Absentes volontairement :
  localisation, stockage, accessibilité.
- **Accès aux notifications** (facultatif, accordé dans les réglages d'Android) : ouvre la
  liste des lecteurs actifs pour le titre, l'état et l'avancement du lecteur ; sans accès, le
  lecteur montre seulement « de la musique joue ». Hors sortie, les notifications reçues sont ignorées ;
  pendant la sortie, celles qui auraient surgi en bandeau (importance haute, hors appels) sont
  recopiées dans l'écran Sortie, en mémoire seulement, jamais journalisées.
- **Mode « ZRKC ride »** (`ACCESS_NOTIFICATION_POLICY`, accordé avec l'accès aux notifications) :
  actif de RIDING à la fin de la sortie, il supprime les bandeaux flottants ; les notifications
  restent dans le volet mais sans son ni vibration ; appels, alarmes et musique passent. Désactivé
  au lancement de l'app s'il était resté actif.
- **Visibilité des paquets** : `<queries>` limité à `com.spotify.music`.
- **Appareils de confiance** : seules les adresses mémorisées au premier appairage sont
  jointes, directement et sans scan.
- **Trames et fichiers hostiles** : tout est vérifié et rejeté sans faire tomber la liaison ;
  les décodeurs sont fuzzés.
- **Trainer** : pente bornée, ERG plafonné ; à l'arrêt ou sur plantage, il reçoit une
  consigne à plat.
- **Journaux** : adresses Bluetooth tronquées.
- **Composants** : deux exportés, l'activité de lancement et `MediaAccessService`, auquel
  seul le système peut se lier (`BIND_NOTIFICATION_LISTENER_SERVICE`).
- **Build** : R8, clé de signature hors du dépôt, dépendances vérifiées par empreinte,
  actions GitHub épinglées par empreinte de commit.

## Tests et CI

- **Vecteurs de référence** : trames réelles du Ride et du KICKR, captées sur le matériel par
  le prototype Python (hors dépôt), rejouées par les tests JVM.
- **Tests JVM** : 291 (244 dans `:protocol`, 26 dans `:ble`, 21 dans `:app`) ; couverture
  de `:protocol` ≥ 90 % des lignes, bloquante (JaCoCo). Faux appareils derrière `Controller`
  et `Trainer` pour les liaisons, `TrainerWriter` et `SessionController`.
- **Qualité** : Android Lint (avertissements bloquants), ktlint, detekt.
- **CI** (`.github/workflows/ci.yml`, à chaque push et pull request) : `./gradlew build`,
  puis contrôle de l'APK release : pas de localisation, pas de trafic en clair, deux composants
  exportés dont `MediaAccessService` protégé par sa permission.
- **Fuzzing nocturne** (`fuzz.yml`) : Jazzer, 4 cibles, 150 s chacune.

## État et points ouverts

Tout le code est écrit, la CI et le fuzzing sont verts ; l'app est installée sur le
téléphone. Restent les essais sur le matériel, dans l'ordre :

1. Liaisons : 1 h écran éteint sans perte ; reconnexion seule après coupure de chaque appareil.
2. Manettes : chaque commande en mode « Tester » ; 30 min Ride et KICKR connectés ensemble.
3. Trainer : rafale de 10 changements, rapport final relu par la requête 520 ; « Arrêter »
   remet le trainer à plat ; repli FTMS.
4. Musique et volume depuis les manettes, écran éteint.
5. Sorties : vitesse lisible à 1,5 m ; 30 min en pente libre ; 1 h sur un GPX ; ERG à ±10 W ;
   activité enregistrée, commentée puis supprimée.
6. Endurance : 2 h écran éteint avec l'APK release signé.

Questions ouvertes :

- **Vitesses peu ressenties** (sortie du 18 oct., 15:49) : le KICKR relit bien chaque rapport,
  mais la vitesse simulée suit la puissance et non le rapport ; un changement ne donne qu'un
  pic de quelques secondes (vitesse 24 à 67 rpm : 44 W, au lieu d'environ 400 W pour un vrai
  vélo). L'essai des vitesses (version 1.0 de l'app, retiré depuis ; même séquence dans
  `prototype/kickr_sequence.py vitesses`) a comparé quatre façons d'envoyer le rapport : seul,
  seul après une pente, avec les masses, pente, rapport et masses en une trame. Aucune ne tient
  (50 à 56 W partout), KICKR redémarré ou non ; seul le premier rapport après un redémarrage
  donne un pic. D'où les vitesses par la puissance, par défaut ; ressenti à confirmer sur le vélo.
  Piste à essayer : Zwift renvoie la pente environ une fois par seconde, open-cog toutes les
  2 s, l'app jamais une consigne identique (`TrainerWriter`). Réglages › Advanced › Resend
  test (`ResendTestPlan`, même séquence que `prototype/kickr_sequence.py renvoi`) compare sans
  renvoi, pente renvoyée chaque seconde, pente et rapport renvoyés ; résultats à l'écran et
  dans le journal (lignes « essai du renvoi »).
- Unité de la vitesse virtuelle du 0x03 (centième de km/h ou de m/s) : à reporter dans
  `TrainerCodec.SPEED_RAW_TO_KMH` ; sens du champ 6.
- Mode ERG du KICKR (champ PowerTarget) et bornes de pente réelles du CORE.
- Le CORE cale-t-il le rapport physique en début de sortie, comme le Zwift Hub ?
- Nombre de liaisons BLE simultanées tenues par le téléphone.
- Seuil des palettes en roulage ; origine des bits 11 et 15 du Ride.
- Décalage de pente du repli FTMS, à régler au pédalage.
- Doze écran éteint : si les reprises s'étirent, verrou de réveil partiel (`WAKE_LOCK`).
- Android 12 ne reçoit pas le type d'adresse : après redémarrage, une adresse aléatoire peut
  demander un scan avant de se joindre.
- Tests UI Compose : non écrits.
- Licence de RideToWoosh, si du code devait en être repris.

## Risques

| Risque | Parade |
|---|---|
| Ride mis à jour en firmware 1.3 ou plus : verrou Zwift | Ne pas ouvrir l'app Zwift avec le Ride allumé ; alerte à l'écran |
| Firmware du CORE mis à jour : protocole changé | Mise à jour seulement après validation par la communauté ; repli FTMS |
| Code GPL recopié (QZ, Berg0162) | S'inspirer de la documentation, ne pas copier |
| Android coupe l'app en arrière-plan | Service de premier plan, exclusion de l'optimisation de batterie |

Rétro-ingénierie à des fins d'interopérabilité : en principe autorisée en droit européen
(directive 2009/24/CE, art. 6) ; l'app ne touche ni aux serveurs ni au logiciel de Zwift.

Références : [Makinolo, Zwift trainer protocol](https://www.makinolo.com/blog/2024/10/20/zwift-trainer-protocol/) ·
[pymmog/virtual-cog](https://github.com/pymmog/virtual-cog) ·
[dadepro/zwift-virtual-shifting](https://github.com/dadepro/zwift-virtual-shifting) ·
[TheInGoF/RideToWoosh](https://github.com/TheInGoF/RideToWoosh) ·
[nordicsemi/Android-BLE-Library](https://github.com/nordicsemi/Android-BLE-Library) ·
[Zwift Insider, Virtual Shifting](https://zwiftinsider.com/virtual-shifting/) (table des rapports) ·
[Wahoo, notes de version du KICKR CORE](https://support.wahoofitness.com/hc/en-us/articles/360000217839).
