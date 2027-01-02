import request from '../cms/request';

import type { SearcherResult } from './types';

import { USER_AGENT_CHROME } from '@/constant/userAgent';
import type { CMSDetailData } from '@/types/cms';

export async function searchSource(sourceId: string, sourceName: string, sourceUrl: string, keyword: string, signal?: AbortSignal): Promise<SearcherResult> {
    try {
        const res = await request.get<CMSDetailData>(`${sourceUrl}/api.php/provide/vod`, {
            params: { ac: 'detail', wd: keyword },
            signal,
            headers: {
                'User-Agent': USER_AGENT_CHROME,
                Referer: `${sourceUrl}/`
            }
        });

        const { list, code } = res;

        if (code === 1 && Array.isArray(list)) {
            const rawList = list
                .slice(0, 100)
                .filter(
                    (item) =>
                        item &&
                        typeof item.vod_name === 'string' &&
                        item.vod_name.length <= 500 &&
                        (typeof item.vod_id === 'number' || (typeof item.vod_id === 'string' && String(item.vod_id).length <= 256))
                )
                .map((item) => ({
                    vod_id: item.vod_id,
                    vod_name: item.vod_name,
                    vod_pic: typeof item.vod_pic === 'string' && item.vod_pic.length <= 2048 ? item.vod_pic : '',
                    vod_year: item.vod_year
                }));

            return { sourceId, sourceName, rawList };
        }

        return { sourceId, sourceName, rawList: [] };
    } catch {
        return { sourceId, sourceName, rawList: [] };
    }
}
