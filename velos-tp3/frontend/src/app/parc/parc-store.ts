import { HttpErrorResponse } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { Span, SpanStatusCode, trace } from '@opentelemetry/api';
import { firstValueFrom, Observable } from 'rxjs';

import { Echec, echecDepuis } from './parc-errors';
import { ParcApi } from './parc-api';
import { Location, Rapport, Station } from './parc-models';

export type Resultat =
  | { readonly etat: 'vide' }
  | { readonly etat: 'succes'; readonly message: string }
  | { readonly etat: 'echec'; readonly echec: Echec };

const tracer = trace.getTracer('velos-frontend');
const TRACE_ID_INVALIDE = '00000000000000000000000000000000';

@Injectable({ providedIn: 'root' })
export class ParcStore {
  private readonly api = inject(ParcApi);

  private readonly _stations = signal<readonly Station[]>([]);
  private readonly _locations = signal<readonly Location[]>([]);
  private readonly _rapport = signal<Rapport | null>(null);
  private readonly _resultat = signal<Resultat>({ etat: 'vide' });
  private readonly _enCours = signal(false);

  readonly stations = this._stations.asReadonly();
  readonly locations = this._locations.asReadonly();
  readonly rapport = this._rapport.asReadonly();
  readonly resultat = this._resultat.asReadonly();
  readonly enCours = this._enCours.asReadonly();

  readonly locationsEnCours = computed(() =>
    this._locations().filter((l) => l.etat === 'EN_COURS'),
  );

  // Les quatre gestes

  /** Charge les stations, puis les locations (l'état initial de la page). */
  rafraichir(): Promise<void> {
    return this.geste('ui.stations.rafraichir', async () => {
      const stations = await this.appeler(this.api.stations());
      const locations = await this.appeler(this.api.locations());
      this._stations.set(stations);
      this._locations.set(locations);
      const louables = stations.filter((s) => s.louable).length;
      return `${stations.length} stations, dont ${louables} louables`;
    });
  }

  louer(codeStation: string): Promise<void> {
    return this.geste('ui.location.ouvrir', async (span) => {
      const location = await this.appeler(this.api.ouvrir(codeStation));
      await this.recharger();
      console.info('ui.location.ouverte', {
        ...this.champsTrace(span),
        'location.reference': location.reference,
        'location.station_depart': codeStation,
        'location.velo': location.identifiantVelo,
      });
      return `location ${location.reference} ouverte : vélo ${location.identifiantVelo}`;
    });
  }

  rendre(reference: string, codeStation: string): Promise<void> {
    return this.geste('ui.location.restituer', async (span) => {
      const location = await this.appeler(this.api.restituer(reference, codeStation));
      await this.recharger();
      console.info('ui.location.cloturee', {
        ...this.champsTrace(span),
        'location.reference': location.reference,
        'location.station_retour': codeStation,
        'location.duree_min': location.dureeMinutes,
        'location.montant_eur': location.montant,
      });
      return (
        `location ${location.reference} clôturée : ${location.dureeMinutes} min, ` +
        `${location.montant} €`
      );
    });
  }

  /** Le geste long. */
  voirRapport(reference: string): Promise<void> {
    return this.geste('ui.rapport.consulter', async () => {
      const rapport = await this.appeler(this.api.rapport(reference));
      this._rapport.set(rapport);
      return `rapport de ${rapport.reference} établi`;
    });
  }

  // l'enveloppe

  private geste(nomGeste: string, travail: (span: Span) => Promise<string>): Promise<void> {
    return tracer.startActiveSpan(nomGeste, async (span) => {
      this._enCours.set(true);
      this._resultat.set({ etat: 'vide' });
      try {
        this._resultat.set({ etat: 'succes', message: await travail(span) });
      } catch (cause) {
        span.recordException(cause instanceof Error ? cause : String(cause));
        span.setStatus({ code: SpanStatusCode.ERROR });
        this._resultat.set({ etat: 'echec', echec: echecDepuis(cause) });
        const traceCtx = this.champsTrace(span);
        if (cause instanceof HttpErrorResponse && cause.status >= 400 && cause.status < 500) {
          console.warn('ui.geste.refuse', {
            ...traceCtx,
            'http.status': cause.status,
          });
        } else if (cause instanceof HttpErrorResponse) {
          console.error('ui.geste.echec', {
            ...traceCtx,
            'http.status': cause.status,
          });
        } else {
          console.error('ui.geste.echec', {
            ...traceCtx,
            'ui.erreur': cause instanceof Error ? cause.name : 'inconnue',
          });
        }
      } finally {
        this._enCours.set(false);
        span.end();
      }
    });
  }

  private champsTrace(span: Span): Record<string, string> {
    const ctx = span.spanContext();
    if (ctx.traceId === TRACE_ID_INVALIDE) {
      return {};
    }
    return {
      trace_id: ctx.traceId,
      span_id: ctx.spanId,
    };
  }

  /** Recharge stations et locations après un geste qui les modifie. */
  private async recharger(): Promise<void> {
    this._stations.set(await this.appeler(this.api.stations()));
    this._locations.set(await this.appeler(this.api.locations()));
  }

  private appeler<T>(source: Observable<T>): Promise<T> {
    return firstValueFrom(source);
  }
}