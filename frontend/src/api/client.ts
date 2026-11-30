import {emitUnauthorized} from './auth-events';

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/$/, '');

// 使用内存存储而非 localStorage
let authToken: string | null = null;

export interface HttpError extends Error {
    status: number;
    payload?: unknown;
}

export type QueryParams = Record<string, string | number | boolean | undefined | null>;

export const setAuthToken = (token: string | null) => {
    authToken = token;
};

const buildUrl = (path: string, query?: QueryParams) => {
    const normalizedPath = path.startsWith('http') ? path : `${API_BASE_URL}${path}`;
    if (!query) {
        return normalizedPath;
    }

    const searchParams = new URLSearchParams();
    Object.entries(query).forEach(([key, value]) => {
        if (value === undefined || value === null) {
            return;
        }
        searchParams.append(key, String(value));
    });

    const queryString = searchParams.toString();
    return queryString ? `${normalizedPath}?${queryString}` : normalizedPath;
};

export interface RequestOptions extends RequestInit {
    query?: QueryParams;
    skipAuth?: boolean;
    json?: unknown;
    // signal 已经包含在 RequestInit 中,这里只是为了类型提示更明确
    signal?: AbortSignal;
}

export async function request<T = unknown>(path: string, options: RequestOptions = {}): Promise<T> {
    const {query, skipAuth, json, headers, body, signal, ...rest} = options;
    const url = buildUrl(path, query);

    const finalHeaders = new Headers(headers ?? {});

    const isJsonPayload = json !== undefined;
    const payload = isJsonPayload ? json : body;

    const requestToken = skipAuth ? null : authToken;
    if (requestToken) {
        finalHeaders.set('Authorization', `Bearer ${requestToken}`);
    }

    if (isJsonPayload && !finalHeaders.has('Content-Type')) {
        finalHeaders.set('Content-Type', 'application/json');
    }

    // ✅ 将 signal 传递给 fetch
    const response = await fetch(url, {
        ...rest,
        body: isJsonPayload ? JSON.stringify(json) : (payload as BodyInit | null | undefined),
        headers: finalHeaders,
        signal // 传递 AbortSignal
    });

    const contentType = response.headers.get('content-type') ?? '';
    const isJsonResponse = contentType.includes('application/json');
    const data = isJsonResponse ? await response.json().catch(() => null) : await response.text();

    if (!response.ok) {
        const errorMessage =
            (isJsonResponse && data && typeof data === 'object' && 'message' in data)
                ? String(data.message)
                : `HTTP Error ${response.status}`;
        if (response.status === 401 && !skipAuth && requestToken === authToken) {
            emitUnauthorized(requestToken);
        }
        const error = new Error(errorMessage) as HttpError;
        error.status = response.status;
        error.payload = data;
        throw error;
    }

    return (data as T) ?? (undefined as T);
}

// ✅ 便捷方法都支持 signal
export const get = <T = unknown>(path: string, options: RequestOptions = {}) =>
    request<T>(path, {...options, method: options.method ?? 'GET'});

export const post = <T = unknown>(path: string, json?: unknown, options: RequestOptions = {}) =>
    request<T>(path, {...options, method: 'POST', json});

export const put = <T = unknown>(path: string, json?: unknown, options: RequestOptions = {}) =>
    request<T>(path, {...options, method: 'PUT', json});

export const del = <T = unknown>(path: string, options: RequestOptions = {}) =>
    request<T>(path, {...options, method: 'DELETE'});
