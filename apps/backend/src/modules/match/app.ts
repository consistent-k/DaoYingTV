import { SUCCESS_CODE, ERROR_CODE, SYSTEM_ERROR_CODE } from '@daoyingtv/shared';
import type { MatchRequest } from '@daoyingtv/shared';
import { Hono } from 'hono';
import type { Context } from 'hono';
import { bodyLimit } from 'hono/body-limit';
import { compress } from 'hono/compress';
import { cors } from 'hono/cors';
import { streamSSE } from 'hono/streaming';
import { trimTrailingSlash } from 'hono/trailing-slash';

import { MATCH_MESSAGE } from '@/constant/match';
import logger from '@/utils/logger';
import { matchAll, matchStream } from '@/utils/match';

const MAX_MATCH_SOURCES = 200;
const MAX_MATCH_BODY_BYTES = 512 * 1024;

function validateMatchRequest(body: MatchRequest): string | undefined {
    if (!body || !Array.isArray(body.sources) || !body.sources.length) return 'sources is required';
    if (body.sources.length > MAX_MATCH_SOURCES) return `最多匹配 ${MAX_MATCH_SOURCES} 个视频源，请减少启用的源。`;
    if (body.mediaType !== 'movie' && body.mediaType !== 'tv') return 'mediaType 无效';
    if (!Number.isSafeInteger(body.tmdbId) || body.tmdbId < 1) return 'tmdbId 无效';
    if (body.seasonNumber !== undefined && (body.mediaType !== 'tv' || !Number.isInteger(body.seasonNumber) || body.seasonNumber < 0 || body.seasonNumber > 1000)) {
        return 'seasonNumber 无效';
    }
    if (typeof body.title !== 'string' || !body.title.trim() || body.title.length > 500 || typeof body.originalTitle !== 'string' || body.originalTitle.length > 500) return '片名无效';
    if (
        body.sources.some(
            (source) =>
                !source ||
                typeof source.id !== 'string' ||
                !source.id ||
                source.id.length > 256 ||
                typeof source.name !== 'string' ||
                source.name.length > 256 ||
                typeof source.url !== 'string' ||
                !source.url ||
                source.url.length > 4096
        )
    )
        return '视频源格式无效';
    return undefined;
}

const matchApp = new Hono();

matchApp.use('/*', cors());
matchApp.use(trimTrailingSlash());
matchApp.use(compress());
matchApp.use('*', bodyLimit({ maxSize: MAX_MATCH_BODY_BYTES, onError: (ctx) => ctx.json({ code: ERROR_CODE, message: '匹配请求过大', data: [] }, 413) }));

matchApp.post('/', async (ctx: Context) => {
    try {
        const body = await ctx.req.json<MatchRequest>().catch(() => null);
        if (!body) return ctx.json({ code: ERROR_CODE, message: '请求格式无效', data: [] }, 400);

        const validationMessage = validateMatchRequest(body);
        if (validationMessage) {
            return ctx.json({ code: ERROR_CODE, message: validationMessage, data: [] }, 400);
        }

        logger.info(`${MATCH_MESSAGE.INFO} - tmdbId=${body.tmdbId}, mediaType=${body.mediaType}, sources=${body.sources.length}`);

        const { results } = await matchAll(body, ctx.req.raw.signal);

        return ctx.json({
            code: SUCCESS_CODE,
            message: MATCH_MESSAGE.SUCCESS,
            data: results
        });
    } catch (error) {
        logger.error(`${MATCH_MESSAGE.ERROR} - ${error instanceof Error ? error.message : String(error)}`);
        return ctx.json({
            code: SYSTEM_ERROR_CODE,
            message: MATCH_MESSAGE.ERROR,
            data: []
        });
    }
});

matchApp.post('/stream', async (ctx: Context) => {
    try {
        const body = await ctx.req.json<MatchRequest>().catch(() => null);
        if (!body) return ctx.json({ code: ERROR_CODE, message: '请求格式无效', data: [] }, 400);

        const validationMessage = validateMatchRequest(body);
        if (validationMessage) {
            return ctx.json({ code: ERROR_CODE, message: validationMessage, data: [] }, 400);
        }

        logger.info(`${MATCH_MESSAGE.INFO}(SSE) - tmdbId=${body.tmdbId}, mediaType=${body.mediaType}, sources=${body.sources.length}`);

        ctx.header('Content-Type', 'text/event-stream');
        ctx.header('Cache-Control', 'no-cache');
        ctx.header('Connection', 'keep-alive');
        ctx.header('X-Accel-Buffering', 'no');

        return streamSSE(ctx, async (stream) => {
            const cancelled = new AbortController();
            stream.onAbort(() => cancelled.abort());
            const signal = AbortSignal.any([ctx.req.raw.signal, cancelled.signal]);
            try {
                const { summary } = await matchStream(
                    body,
                    async (sourceResult) => {
                        await stream.writeSSE({
                            event: 'match',
                            data: JSON.stringify(sourceResult)
                        });
                    },
                    signal
                );

                if (signal.aborted) return;
                await stream.writeSSE({
                    event: 'complete',
                    data: JSON.stringify(summary)
                });
            } catch (error) {
                if (signal.aborted) return;
                logger.error(`${MATCH_MESSAGE.ERROR}(SSE) - ${error instanceof Error ? error.message : String(error)}`);
                await stream.writeSSE({
                    event: 'error',
                    data: JSON.stringify({ error: MATCH_MESSAGE.ERROR })
                });
            }
        });
    } catch (error) {
        logger.error(`${MATCH_MESSAGE.ERROR}(SSE) - ${error instanceof Error ? error.message : String(error)}`);
        return ctx.json({
            code: SYSTEM_ERROR_CODE,
            message: MATCH_MESSAGE.ERROR,
            data: []
        });
    }
});

export default matchApp;
