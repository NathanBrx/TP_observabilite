package hai913i.tp3.locations.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import hai913i.tp3.locations.parc.*;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import hai913i.tp3.locations.depot.LocationDepot;
import hai913i.tp3.locations.domaine.Location;
import hai913i.tp3.locations.domaine.Tarif;

/**
 * Les règles de la location.
 *
 * <p>C'est la couche qui porte les décisions du métier :
 * qui a le droit de louer, quel vélo sort, combien coûte un trajet.
 * Elle s'appuie sur trois collaborateurs :
 * le registre des locations,
 * le parc (derrière un port, {@link ParcDistant})
 * et une horloge.</p>
 *
 * <p>Elle ignore qu'il existe un protocole HTTP.
 * Elle rend des objets du métier ou lève une faute du métier.</p>
 */
@Service
public class ServiceLocations {

    private final LocationDepot depot;
    private final ParcDistant parc;
    private final Abonnes abonnes;
    private final Clock horloge;

    private static final Logger log = LoggerFactory.getLogger(ServiceLocations.class);
    private static final Tracer tracer = GlobalOpenTelemetry.getTracer("hai913i.tp3.locations");

    ServiceLocations(LocationDepot depot, ParcDistant parc, Abonnes abonnes, Clock horloge) {
        this.depot = depot;
        this.parc = parc;
        this.abonnes = abonnes;
        this.horloge = horloge;
    }

    /** Les stations, telles que le parc les décrit. */
    public List<StationDistante> stations() {
        return parc.stations();
    }

    public List<Location> locations() {
        return depot.toutes();
    }

    public Location location(String reference) {
        return depot.parReference(reference).orElseThrow(() -> {
            log.atWarn()
                    .setMessage("location.introuvable")
                    .addKeyValue("location.reference", reference)
                    .log();
            return new LocationIntrouvable(reference);
        });
    }

    /**
     * Ouvre une location.
     * Vérifie l'abonné, fait retirer un vélo par le parc,
     * et enregistre le départ.
     *
     * <p>Le mot de passe sert à {@link Abonnes#verifier} et s'arrête là.
     * De l'adresse, seul le domaine est conservé.</p>
     *
     * @throws AbonneRefuse l'abonné n'a pas été reconnu
     */
    public Location ouvrir(String codeStation, String courriel, String motDePasse) {
        Span span = tracer.spanBuilder("location.ouverture")
                .setAttribute("location.station_depart", codeStation)
                .startSpan();
        try (Scope ignored = span.makeCurrent()) {
            try {
                String domaine;
                try {
                    domaine = abonnes.verifier(courriel, motDePasse);
                } catch (AbonneRefuse e) {
                    log.atWarn()
                            .setMessage("location.refusee")
                            .addKeyValue("location.etape", "verification_abonne")
                            .addKeyValue("location.motif", "abonne_refuse")
                            .addKeyValue("location.courriel", codeStation)
                            .log();
                    throw e;
                }
                span.setAttribute("abonne.domaine", domaine);
                span.addEvent("abonne.verifie");

                MouvementDistant mouvement;
                try {
                    mouvement = parc.retirer(codeStation);
                } catch (MouvementRefuse | StationInconnue e) {
                    log.atWarn()
                            .setMessage("location.refusee")
                            .addKeyValue("location.etape", "retrait_velo")
                            .addKeyValue("location.motif", (e instanceof StationInconnue) ? "station_inconnue" : "mouvement_refuse")
                            .addKeyValue("location.station_depart", codeStation)
                            .log();
                    throw e;
                } catch (ParcIndisponible e) {
                    log.atError()
                            .setMessage("location.echec_parc")
                            .addKeyValue("location.etape", "retrait_velo")
                            .addKeyValue("location.station_depart", codeStation)
                            .setCause(e)
                            .log();
                    throw e;
                }
                span.setAttribute("location.velo", mouvement.identifiantVelo());

                Location location = depot.ouvrir(mouvement.identifiantVelo(), codeStation,
                        horloge.instant(), domaine);
                span.setAttribute("location.reference", location.reference());

                log.atInfo()
                        .setMessage("location.ouverte")
                        .addKeyValue("location.station_depart", codeStation)
                        .addKeyValue("location.velo", mouvement.identifiantVelo())
                        .addKeyValue("abonne.domaine", domaine)
                        .log();

                return location;
            } catch (RuntimeException e) {
                span.recordException(e);
                span.setStatus(StatusCode.ERROR, e.getMessage());
                throw e;
            }
        } finally {
            span.end();
        }
    }

    /**
     * Clôture une location.
     * Fait déposer le vélo par le parc,
     * puis calcule la durée et le montant.
     *
     * @throws LocationIntrouvable    la référence est inconnue
     * @throws LocationDejaCloturee   le vélo a déjà été rendu
     */
    public Location restituer(String reference, String codeStation) {
        Span span = tracer.spanBuilder("location.cloture")
                .setAttribute("location.reference", reference)
                .setAttribute("location.station_retour", codeStation)
                .startSpan();
        try (Scope scope = span.makeCurrent()) {
            try {
                Location location = location(reference);
                span.setAttribute("location.station_depart", location.codeDepart());

                if (!location.enCours()) {
                    log.atWarn()
                            .setMessage("location.refusee")
                            .addKeyValue("location.etape", "restitution")
                            .addKeyValue("location.motif", "location_deja_cloturee")
                            .addKeyValue("location.reference", reference)
                            .addKeyValue("location.station_retour", codeStation)
                            .log();
                    throw new LocationDejaCloturee(reference);
                }

                try {
                    parc.deposer(codeStation, location.identifiantVelo());
                } catch (MouvementRefuse | StationInconnue e) {
                    log.atWarn()
                            .setMessage("location.refusee")
                            .addKeyValue("location.etape", "depot_velo")
                            .addKeyValue("location.motif", (e instanceof StationInconnue) ? "station_inconnue" : "mouvement_refuse")
                            .addKeyValue("location.reference", reference)
                            .addKeyValue("location.station_retour", codeStation)
                            .log();
                    throw e;
                } catch (ParcIndisponible e) {
                    log.atError()
                            .setMessage("location.echec_parc")
                            .addKeyValue("location.etape", "depot_velo")
                            .addKeyValue("location.reference", reference)
                            .addKeyValue("location.station_retour", codeStation)
                            .setCause(e)
                            .log();
                    throw e;
                }

                Instant fin = horloge.instant();
                int duree = Tarif.dureeMinutes(location.debut(), fin);
                BigDecimal montant = Tarif.montant(duree);
                Location cloturee = depot.cloturer(reference, codeStation, fin, duree, montant);

                span.setAttribute("location.duree_min", duree);
                span.setAttribute("location.montant_eur", montant.doubleValue());
                span.addEvent("location.facturee", Attributes.of(AttributeKey.doubleKey("location.montant_eur"), montant.doubleValue()));


                log.atInfo()
                        .setMessage("location.cloturee")
                        .addKeyValue("location.reference", reference)
                        .addKeyValue("location.station_depart", location.codeDepart())
                        .addKeyValue("location.station_retour", codeStation)
                        .addKeyValue("location.duree_min", duree)
                        .addKeyValue("location.montant_eur", montant)
                        .log();

                return cloturee;
            } catch (RuntimeException e) {
                span.recordException(e);
                span.setStatus(StatusCode.ERROR, e.getMessage());
                throw e;
            }
        } finally {
            span.end();
        }
    }

    /**
     * Établit le rapport d'exploitation d'une location.
     *
     * <p>Pour cela, il faut une donnée que seul le parc sait calculer,
     * mais la calculer prend du temps.
     * C'est l'opération dont l'exploitation se plaint.</p>
     *
     * @throws LocationIntrouvable la référence est inconnue
     */
    public Rapport rapport(String reference) {
        Location location = location(reference);
        int indice;
        try {
            indice = parc.indiceRotation(location.codeDepart());
        } catch (StationInconnue e) {
            log.atWarn()
                    .setMessage("rapport.refuse")
                    .addKeyValue("location.etape", "calcul_indice")
                    .addKeyValue("location.motif", "station_inconnue")
                    .addKeyValue("location.reference", reference)
                    .addKeyValue("location.station_depart", location.codeDepart())
                    .log();
            throw e;
        } catch (ParcIndisponible e) {
            log.atError()
                    .setMessage("rapport.echec_parc")
                    .addKeyValue("location.etape", "calcul_indice")
                    .addKeyValue("location.reference", reference)
                    .addKeyValue("location.station_depart", location.codeDepart())
                    .setCause(e)
                    .log();
            throw e;
        }
        int locationsDepuis = depot.comptePourDepart(location.codeDepart());
        return new Rapport(reference, location.codeDepart(), indice, locationsDepuis);
    }
}