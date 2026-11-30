// auth-events.ts
type UnauthorizedHandler = (token: string | null) => void;

const handlers = new Set<UnauthorizedHandler>();

export const onUnauthorized = (handler: UnauthorizedHandler) => {
    handlers.add(handler);
    return () => handlers.delete(handler);
};

export const emitUnauthorized = (token: string | null) => {
    handlers.forEach(h => h(token));
};
