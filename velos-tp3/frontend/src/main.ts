/** Point d'entrée, et uniquement cela. */
import { bootstrapApplication } from '@angular/platform-browser';
import { initialiserObservabilite } from './app/core/observability';

import { App } from './app/app';
import { appConfig } from './app/app.config';

initialiserObservabilite();

bootstrapApplication(App, appConfig).catch((err) => console.error(err));
