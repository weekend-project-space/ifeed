import { translate as tr } from '@/i18n';
import {computed, ref} from 'vue';
import {defineStore} from 'pinia';
import {setAuthToken} from '../api/client';
import {
    getCurrentUser,
    getLinuxDoAuthUrl as fetchLinuxDoAuthUrl,
    login as loginRequest,
    loginWithLinuxDo,
    logout as logoutRequest,
    register as registerRequest,
    type AuthResponse,
    type Credentials,
    type UserProfile,
} from '@/api/auth';
import {queryClient} from '../queryClient';

const TOKEN_STORAGE_KEY = 'ifeed_token';

const extractMessage = (err: unknown, fallback: string) => {
    if (err && typeof err === 'object') {
        const maybeError = err as { status?: number; payload?: unknown; message?: string };
        if (maybeError.payload && typeof maybeError.payload === 'object') {
            const payload = maybeError.payload as Record<string, unknown>;
            const message = payload.message;
            if (typeof message === 'string' && message.trim()) {
                return message;
            }
        }
        if (typeof maybeError.message === 'string' && maybeError.message.trim()) {
            return maybeError.message;
        }
    }
    return fallback;
};

export const useAuthStore = defineStore('auth', () => {
    const token = ref<string | null>(localStorage.getItem(TOKEN_STORAGE_KEY));
    const user = ref<UserProfile | null>(null);
    const loading = ref(false);
    const error = ref<string | null>(null);
    const initialized = ref(false);

    if (token.value) {
        setAuthToken(token.value);
    }

    const isAuthenticated = computed(() => Boolean(token.value));

    const setToken = (newToken: string | null) => {
        if (token.value !== newToken) {
            queryClient.clear();
            user.value = null;
            initialized.value = false;
        }
        token.value = newToken;
        if (newToken) {
            localStorage.setItem(TOKEN_STORAGE_KEY, newToken);
        } else {
            localStorage.removeItem(TOKEN_STORAGE_KEY);
        }
        setAuthToken(newToken);
    };

    const clearSession = (expectedToken: string | null = token.value) => {
        if (token.value !== expectedToken) return false;
        setToken(null);
        queryClient.clear();
        user.value = null;
        initialized.value = true;
        return true;
    };

    const login = async (credentials: Credentials) => {
        loading.value = true;
        error.value = null;
        try {
            const response = await loginRequest(credentials);
            setToken(response.token);
            await fetchUser();
            return response;
        } catch (err) {
            const message = extractMessage(err, tr('common.loginFailed'));
            error.value = message;
            throw err;
        } finally {
            loading.value = false;
        }
    };

    const register = async (credentials: Credentials) => {
        loading.value = true;
        error.value = null;
        try {
            const response = await registerRequest(credentials);
            setToken(response.token);
            await fetchUser();
            return response;
        } catch (err) {
            const message = extractMessage(err, tr('common.registerFailed'));
            error.value = message;
            console.log(err)
            throw err;
        } finally {
            loading.value = false;
        }
    };

    const fetchUser = async () => {
        const requestToken = token.value;
        if (!requestToken) {
            user.value = null;
            initialized.value = true;
            return null;
        }

        try {
            const profile = await getCurrentUser();
            if (token.value !== requestToken) return null;
            if (user.value && user.value.userId !== profile.userId) {
                queryClient.clear();
            }
            user.value = profile;
            initialized.value = true;
            return profile;
        } catch (err) {
            if (token.value === requestToken) {
                if ((err as { status?: number })?.status === 401) {
                    clearSession(requestToken);
                } else {
                    // Keep the session through network/server failures; allow a later retry.
                    initialized.value = false;
                }
            }
            throw err;
        }
    };

    const logout = async () => {
        const requestToken = token.value;
        error.value = null;
        try {
            await logoutRequest();
        } catch {
        } finally {
            clearSession(requestToken);
        }
    };

    const getLinuxDoAuthUrl = async (): Promise<string> => {
        try {
            const authUrl = await fetchLinuxDoAuthUrl();
            return authUrl;
        } catch (err) {
            const message = extractMessage(err, tr('common.authUrlFailed'));
            error.value = message;
            throw err;
        }
    };

    const linuxDoLogin = async (code: string) => {
        loading.value = true;
        error.value = null;
        try {
            const response = await loginWithLinuxDo(code);
            setToken(response.token);
            await fetchUser();
            return response;
        } catch (err) {
            const message = extractMessage(err, tr('common.linuxLoginFailed'));
            error.value = message;
            throw err;
        } finally {
            loading.value = false;
        }
    };

    return {
        token,
        user,
        loading,
        error,
        initialized,
        isAuthenticated,
        login,
        register,
        fetchUser,
        logout,
        setToken,
        clearSession,
        getLinuxDoAuthUrl,
        linuxDoLogin
    };
});
