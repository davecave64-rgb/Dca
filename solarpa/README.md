# SolarPa

Version simplifiée d'EcoSolar : Ecojoko, Tempo et les lampes / prises de la maison.

**Premier écran**
- En haut : couleur Tempo du jour et du lendemain (connue vers 11 h).
- Consommation de la maison en direct (Ecojoko), icône de l'appli Ecojoko cliquable,
  total du jour (kWh et €) et surplus solaire renvoyé au réseau aujourd'hui.
- Meross (prises, lampes, porte de garage avec confirmation), Smart Life et WiZ :
  un bouton par appareil pour allumer / éteindre.

**Deuxième écran** (glisser vers la gauche)
- Courbe de consommation de la journée (heures creuses et pleines).
- Consommation des 10 derniers jours (kWh).
- Coût de l'électricité des 12 derniers mois (€).

**Réglages** (⚙ en bas à droite)
- Ecojoko : e-mail et mot de passe (obligatoire).
- Meross : compte Meross, puis « Rechercher » depuis le Wi-Fi de la maison.
- Smart Life : clés du projet cloud platform.tuya.com, puis « Rechercher ».
- WiZ : aucun compte, recherche directe sur le Wi-Fi de la maison
  (activer « Autoriser la communication locale » dans l'appli WiZ) ; noms à saisir dans l'ordre.

L'APK est compilé par GitHub (workflow *Build SolarPa*, artefact `SolarPa-apk`).
Il s'installe à côté d'EcoSolar, sans le remplacer.
