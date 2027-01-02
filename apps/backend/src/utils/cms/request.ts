import type { AxiosRequestConfig } from 'axios';
import axios from 'axios';

import { cmsOutbound } from './outbound';

const CMS_TIMEOUT_MS = 12_000;
const CMS_MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
const CMS_MAX_CONCURRENT = 32;
const client = axios.create({ timeout: CMS_TIMEOUT_MS, maxContentLength: CMS_MAX_RESPONSE_BYTES });
let activeRequests = 0;

export interface CMSResponse {
    code: number;
    msg: string;
    page: number;
    pagecount: number;
    limit: string;
    total: string;
}

type CMSRequestOptions = Pick<AxiosRequestConfig, 'headers' | 'params'> & { signal?: AbortSignal };

const request = {
    async get<T>(url: string, config?: CMSRequestOptions): Promise<CMSResponse & T> {
        const outbound = cmsOutbound(url);
        if (activeRequests >= CMS_MAX_CONCURRENT) throw new Error('CMS request capacity exceeded');
        const deadline = AbortSignal.timeout(CMS_TIMEOUT_MS);
        const signal = config?.signal ? AbortSignal.any([config.signal, deadline]) : deadline;
        activeRequests++;
        try {
            return (await client.get<CMSResponse & T>(url, { ...config, ...outbound, signal })).data;
        } finally {
            activeRequests--;
        }
    }
};

export default request;
