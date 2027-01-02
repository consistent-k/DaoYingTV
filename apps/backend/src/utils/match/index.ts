import { createHash } from 'node:crypto';

import type { MatchRequest, SourceMatchResult, MatchSummary } from '@daoyingtv/shared';

import { matchSource } from './matcher';
import { searchSource } from './searcher';

import cache from '@/utils/cache';
import logger from '@/utils/logger';

const CACHE_TTL = 24 * 60 * 60 * 1000;
const PARTIAL_CACHE_TTL = 30_000;

const getCacheKey = (req: MatchRequest): string => `daoyingtv:match:v3:${createHash('sha256').update(JSON.stringify(req)).digest('hex')}`;

async function checkCache(req: MatchRequest): Promise<SourceMatchResult[] | null> {
    try {
        const raw = await cache.get(getCacheKey(req));
        if (raw) {
            return JSON.parse(raw as string) as SourceMatchResult[];
        }
    } catch {
        // cache miss or parse error, continue
    }
    return null;
}

async function setCache(req: MatchRequest, results: SourceMatchResult[], hasFailure: boolean): Promise<void> {
    if (!results.some((source) => source.results.length > 0)) return;
    try {
        await cache.set(getCacheKey(req), JSON.stringify(results), hasFailure ? PARTIAL_CACHE_TTL : CACHE_TTL);
    } catch (error) {
        logger.error(`Match cache set error: ${error}`);
    }
}

function computeSummary(results: SourceMatchResult[]): MatchSummary {
    let totalResults = 0;
    let matchedSources = 0;
    for (const r of results) {
        if (r.results.length > 0) {
            matchedSources++;
            totalResults += r.results.length;
        }
    }
    return {
        totalSources: results.length,
        matchedSources,
        totalResults
    };
}

export interface MatchAllResult {
    results: SourceMatchResult[];
    summary: MatchSummary;
}

const MATCH_CONCURRENCY = 8;
const MAX_ACTIVE_MATCHES = 3;
let activeMatches = 0;

export type MatchStreamCallback = (result: SourceMatchResult) => void | Promise<void>;

/** Bound fan-out, preserve source order for the batch response, and stop queued work on cancellation. */
async function runMatches(req: MatchRequest, signal?: AbortSignal, onSourceResult?: MatchStreamCallback): Promise<MatchAllResult> {
    signal?.throwIfAborted();
    const cached = await checkCache(req);
    if (cached) {
        for (const result of cached) {
            signal?.throwIfAborted();
            await onSourceResult?.(result);
        }
        return { results: cached, summary: computeSummary(cached) };
    }

    if (activeMatches >= MAX_ACTIVE_MATCHES) throw new Error('Match request capacity exceeded');
    activeMatches++;
    try {
        const results: SourceMatchResult[] = new Array(req.sources.length);
        let index = 0;
        let hasFailure = false;
        const worker = async () => {
            while (index < req.sources.length && !signal?.aborted) {
                const position = index++;
                const source = req.sources[position];
                let result: SourceMatchResult;
                try {
                    const sourceResult = await searchSource(source.id, source.name, source.url, req.title, signal);
                    result = matchSource({
                        title: req.title,
                        originalTitle: req.originalTitle,
                        year: req.year,
                        seasonNumber: req.seasonNumber,
                        sourceId: source.id,
                        sourceName: source.name,
                        sourceResult
                    });
                } catch {
                    hasFailure = true;
                    result = { sourceId: source.id, sourceName: source.name, results: [] };
                }
                if (signal?.aborted) return;
                results[position] = result;
                await onSourceResult?.(result);
            }
        };
        const settled = await Promise.allSettled(Array.from({ length: Math.min(MATCH_CONCURRENCY, req.sources.length) }, worker));
        const failure = settled.find((result) => result.status === 'rejected');
        if (failure) throw failure.reason;
        signal?.throwIfAborted();
        await setCache(req, results, hasFailure);
        return { results, summary: computeSummary(results) };
    } finally {
        activeMatches--;
    }
}

/** Batch match: wait for all sources, return everything at once. */
export const matchAll = (req: MatchRequest, signal?: AbortSignal): Promise<MatchAllResult> => runMatches(req, signal);

/** Streaming match: invoke callback for each source as it completes. */
export const matchStream = (req: MatchRequest, onSourceResult: MatchStreamCallback, signal?: AbortSignal): Promise<MatchAllResult> => runMatches(req, signal, onSourceResult);
