/**
 * Trois scénarios supplémentaires d'observabilité pour l'étape C1.
 *
 * <p>Ils complètent les sept scénarios fournis en exerçant des refus
 * et chemins d'erreur absents de la suite initiale, de façon autonome
 * et rejouable :</p>
 *
 *     node scripts/scenarios-supplementaires.mjs
 *
 * <p>Chaque scénario est associé à un but d'observation précis dans les
 * journaux structurés et les traces Jaeger.</p>
 */
import { ABONNE, SECRET, URL_LOCATIONS, appeler, exigerLesServices } from './lib.mjs';

await exigerLesServices();

const abonne = { courriel: ABONNE, motDePasse: SECRET };

/**
 * Référence de la location ouverte en 9a puis clôturée en 9b,
 * afin que le refus de double restitution en 9c soit rejouable à volonté.
 */
let reference = 'L-0001';

const SCENARIOS = [
    {
        nom: '8. station inconnue',
        but: 'refus 404 propagé depuis parc (station_introuvable)',
        joue: () =>
            appeler(`${URL_LOCATIONS}/locations`, {
                methode: 'POST',
                corps: { codeStation: 'ST-AILLEURS', ...abonne },
            }),
    },
    {
        nom: '9a. ouverture (préparation)',
        but: 'ouvre une location sur ST-COMEDIE pour préparer 9c',
        joue: async () => {
            const r = await appeler(`${URL_LOCATIONS}/locations`, {
                methode: 'POST',
                corps: { codeStation: 'ST-COMEDIE', ...abonne },
            });
            if (r.corps?.reference) reference = r.corps.reference;
            return r;
        },
    },
    {
        nom: '9b. restitution nominale',
        but: 'clôture la location (remet le vélo sur ST-COMEDIE)',
        joue: () =>
            appeler(`${URL_LOCATIONS}/locations/${reference}/restitution`, {
                methode: 'POST',
                corps: { codeStation: 'ST-COMEDIE' },
            }),
    },
    {
        nom: '9c. double restitution',
        but: 'refus 409 arrêté dans locations sans appeler parc',
        joue: () =>
            appeler(`${URL_LOCATIONS}/locations/${reference}/restitution`, {
                methode: 'POST',
                corps: { codeStation: 'ST-COMEDIE' },
            }),
    },
    {
        nom: '10. rapport inconnu',
        but: 'refus 404 rapide sans appel à parc (contraste Q1)',
        joue: () => appeler(`${URL_LOCATIONS}/locations/L-INCONNUE/rapport`),
    },
];

console.log("scénario                        statut    durée  but d'observation");
console.log('-'.repeat(96));

for (const scenario of SCENARIOS) {
    const t0 = process.hrtime.bigint();
    let statut = 0;
    try {
        statut = (await scenario.joue()).statut;
    } catch (e) {
        console.error(`  ${scenario.nom} : ${e.message}`);
    }
    const ms = Number(process.hrtime.bigint() - t0) / 1e6;
    console.log(
        `${scenario.nom.padEnd(32)}${String(statut).padEnd(10)}` +
        `${ms.toFixed(0).padStart(5)} ms  ${scenario.but}`,
    );
}