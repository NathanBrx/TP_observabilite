# Parc de vélos en libre-service — Observabilité (TP 3 HAI913I)

Guide complet de construction, de démarrage, d'exploitation de la télémétrie et de validation des trois composants du projet (`parc`, `locations`, `frontend`).

---

## 1. Projet

### Composants et architecture

L'application gère la consultation de stations, la location et la restitution de vélos, ainsi que l'édition d'un rapport d'exploitation. Elle s'appuie sur trois processus indépendants :

| Processus | Technologie | Port | Rôle |
| :--- | :--- | :---: | :--- |
| `frontend` | Angular 21 | `4200` | Interface web ; communique uniquement avec `locations` |
| `locations` | Spring Boot 4.1.1 | `8080` | Gestion des abonnés, locations, tarification, rapports ; base H2 en mémoire |
| `parc` | Spring Boot 4.1.1 | `8081` | Gestion physique des stations et vélos ; appelé uniquement par `locations` ; base H2 en mémoire |

### Modifications apportées pour l'observabilité

Sans modifier le comportement fonctionnel de l'application, l'instrumentation suivante a été ajoutée :

* **Infrastructure (`observabilite/`) :**
  * `observabilite/docker-compose.yml` et `observabilite/otel-collector-config.yaml` : déploiement de l'OpenTelemetry Collector et de Jaeger en versions épinglées (le Collector reçoit les traces OTLP en gRPC/HTTP avec support CORS pour le navigateur et les exporte vers Jaeger).
* **Service `parc` (`parc/`) :**
  * `pom.xml` : ajout de la dépendance d'annotations OpenTelemetry (`opentelemetry-instrumentation-annotations`).
  * `src/main/resources/application.properties` : activation du journal structuré JSON (`logging.structured.format.file=logstash`) vers `journaux/parc.log`.
  * `ServiceParc` : ajout du span manuel `@WithSpan("rapport.consolidation")` sur le calcul de l'indice de rotation, et journalisation métier structurée (ex. `parc.refus_mouvement`, `parc.station_introuvable`) sans données sensibles.
* **Service `locations` (`locations/`) :**
  * `pom.xml` : ajout de l'API OpenTelemetry (`opentelemetry-api`).
  * `src/main/resources/application.properties` : activation du journal structuré JSON (`logging.structured.format.file=logstash`) vers `journaux/locations.log`.
  * `ConfigurationCors.java` : autorisation explicite des en-têtes W3C `traceparent` et `tracestate` en plus de `Content-Type` pour permettre la propagation de bout en bout depuis le navigateur.
  * `ServiceLocations` : ajout des spans manuels explicites `location.ouverture` et `location.cloture` (avec attributs métier à faible cardinalité et passage en `ERROR` sur échec) et de journaux structurés (`location.ouverte`, `location.cloturee`, `location.refusee`, `location.echec_parc`).
* **Interface web (`frontend/`) :**
  * `package.json` : ajout des paquets `@opentelemetry/api` et du SDK Web OpenTelemetry (`@opentelemetry/sdk-trace-web`, instrumentation `fetch`/`XMLHttpRequest`, exportateur OTLP/HTTP, propagateur W3C).
  * `src/app/observabilite.ts` (et appel au démarrage dans `src/main.ts`) : configuration isolée de l'export des traces du navigateur vers le Collector (`http://localhost:4318/v1/traces`) sous le nom de service distinct `velos-frontend`.
  * `src/app/parc/parc-store.ts` : création d'un span manuel par geste utilisateur (`ui.stations.rafraichir`, `ui.location.ouvrir`, `ui.location.restituer`, `ui.rapport.consulter`) et injection de `trace_id` / `span_id` dans les journaux console (`ui.location.ouverte`, `ui.location.cloturee`, `ui.geste.refuse`, `ui.geste.echec`).
* **Scénarios supplémentaires (`scripts/`) :**
  * `scripts/scenarios-supplementaires.mjs` : ajout des scénarios rejouables `8`, `9a-9c` et `10`.

### Limites connues

* **Bases H2 en mémoire :** les données de `parc` et `locations` sont réinitialisées à chaque redémarrage des processus Java. Le script `verifier-fonctionnel.mjs` exige des services fraîchement redémarrés (voir § 7 et § 8).
* **Journaux navigateur non centralisés :** les journaux `ui.*` avec `trace_id` sont visibles dans la console DevTools du navigateur, mais ne sont pas expédiés dans un fichier serveur.
* **Absence de métriques agrégées et de persistance Jaeger :** aucun backend de métriques (Prometheus) n'est déployé dans le périmètre obligatoire, et les traces Jaeger sont conservées en mémoire pour la session.

---

## 2. Environnement

Relevé exact de l'environnement d'exécution et de développement :

| Élément | Version utilisée |
| :--- | :--- |
| Système d'exploitation | Linux Debian 13 |
| JDK | 21 |
| Maven | 3.9.6 |
| Node.js | fontcionne avec v20.19.2, v22.15.0 recommandée |
| npm | 9.2.0 |
| Docker | 29.10.1 |
| Agent Java OpenTelemetry | `2.32.0` (`resources/opentelemetry-javaagent.jar`, téléchargé — non inclus dans l'archive) |
| OpenTelemetry Collector | `0.162.0` (`otel/opentelemetry-collector-contrib:0.162.0`) |
| Jaeger | `2.22.0` (`jaegertracing/jaeger:2.22.0`) |
| Bibliothèques Java ajoutées | Spring Boot `4.1.1` (fourni), `opentelemetry-api`, `opentelemetry-instrumentation-annotations` `[À COMPLÉTER : versions dans pom.xml]` |
| Bibliothèques JS/TS ajoutées | Angular `21` (fourni), `@opentelemetry/api` `[À COMPLÉTER : versions exactes depuis frontend/package.json]` |

---

## 3. Construction

Sur une copie fraîche, exécutez depuis `velos-tp3/` :

```bash
# 1. Télécharger l'agent Java OpenTelemetry
node resources/telecharger-agent.mjs

# 2. Construire les deux services Java
bash scripts/build.sh

# 3. Installer les dépendances du frontal Angular
cd frontend
npm i
cd ..
```

---

## 4. Démarrage

**Dans trois terminaux différents :**

Respectez strictement l'ordre de lancement : infrastructure d'observabilité $\rightarrow$ `parc` $\rightarrow$ `locations` $\rightarrow$ `frontend`

### 4.1. Démarrer Collector + Jaeger

```bash
docker compose -f observabilite/docker-compose.yml up -d
```

* Collector OTLP : `:4317` (gRPC) et `:4318` (HTTP + CORS)
* Interface Jaeger : [http://localhost:16686](http://localhost:16686)

### 4.2. Démarrer `parc` (Terminal 1 — port `8081`)

```bash
node -javaagent:opentelemetry-javaagent.jar \
     -Dotel.service.name=parc \
     -Dotel.exporter.otlp.endpoint=http://localhost:4318 \
     -Dotel.metrics.exporter=none \
     -Dotel.logs.exporter=none
```

### 4.3. Démarrer `locations` (Terminal 2 — port `8080`)


```bash
node -javaagent:opentelemetry-javaagent.jar \
     -Dotel.service.name=locations \
     -Dotel.exporter.otlp.endpoint=http://localhost:4318 \
     -Dotel.metrics.exporter=none \
     -Dotel.logs.exporter=none
```

### 4.4. Démarrer `frontend` (Terminal 3 — port `4200`)

```bash
cd frontend
npm start
```

Interface web accessible sur [http://localhost:4200](http://localhost:4200).

---

## 5. Validation

> **Important :** les bases H2 étant en mémoire, exécutez `verifier-fonctionnel.mjs` **immédiatement après un démarrage propre** de `parc` et `locations`, **avant** de jouer les scénarios.

```bash
node resources/verifier-fonctionnel.mjs
```

## 6. Scénarios

### 6.1. Exécuter les sept scénarios fournis

```bash
node resources/scenarios.mjs
```

### 6.2. Exécuter les scénarios supplémentaires (`scripts/scenarios-supplementaires.mjs`)

```bash
node scripts/scenarios-supplementaires.mjs
```

| Scénario | Statut attendu | But d'observation |
| :--- | :---: | :--- |
| `8. station inconnue` | `404` | Refus `404` propagé depuis `parc` (`parc.station_introuvable` + `location.refusee`) |
| `9a. ouverture` / `9b. restitution` | `201` / `200` | Ouvre puis clôture une location sur `ST-COMEDIE` pour rendre `9c` rejouable |
| `9c. double restitution` | `409` | Refus `409` arrêté dans `locations` sans appel réseau vers `parc` |
| `10. rapport inconnu` | `404` | Contraste Q1 : refus `404` rapide (~5 ms) après `LocationJpa.findById`, sans appel à `parc` |

---

## 7. Confidentialité

```bash
node resources/verifier-confidentialite.mjs --journaux journaux
```

---

## 8. Observabilité

### 8.1. Emplacement des journaux

* **`locations` :** `journaux/locations.log`
* **`parc` :** `journaux/parc.log`
* **`frontend` :** console navigateur (**F12** $\rightarrow$ **Console**), événements `ui.*` portant `trace_id` et `span_id`.

### 8.2. Retrouver une trace et rejouer la corrélation

```bash
# 1. Afficher l'arbre complet et les durées d'une trace (Jaeger : http://localhost:16686)
node examples/lire-trace.mjs --service locations --trace <TRACE_ID>

# 2. Relier un TraceId aux lignes de journaux correspondantes dans locations.log et parc.log
node examples/relier-journal-trace.mjs --trace <TRACE_ID> --journaux journaux

# 3. Rechercher un trace_id relevé dans la console navigateur (F12) dans les logs serveur
grep "<TRACE_ID>" journaux/locations.log journaux/parc.log
```