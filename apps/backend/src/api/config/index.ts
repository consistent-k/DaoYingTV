import type { PublicAppConfig } from '@daoyingtv/shared';
import { Hono } from 'hono';

import { config } from '@/config';

const app = new Hono();

app.get('/', (ctx) =>
    ctx.json({
        tmdb: {
            enabled: config.tmdb.enabled,
            hasToken: !!config.tmdb.apiToken
        },
        ai: { enabled: !!(config.ai.apiKey && config.ai.model) }
    } satisfies PublicAppConfig)
);

export default app;
