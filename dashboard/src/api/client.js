// All calls go through the Vite proxy in dev (see vite.config.js), so they are same-origin.
// Admin calls need the X-Admin-Key header. In a real app this key would come from a login,
// not an env var — here it is a demo convenience.
const ADMIN_KEY = import.meta.env.VITE_ADMIN_KEY || 'change-me';

async function getJson(url) {
    const res = await fetch(url);
    if (!res.ok) {
        const body = await res.text().catch(() => '');
        throw new Error(`${res.status} ${res.statusText}${body ? ` — ${body}` : ''}`);
    }
    return res.json();
}

async function sendJson(method, url, body) {
    const res = await fetch(url, {
        method,
        headers: {
            'Content-Type': 'application/json',
            'X-Admin-Key': ADMIN_KEY,
        },
        body: body === undefined ? undefined : JSON.stringify(body),
    });
    if (res.status === 204) return null;
    const text = await res.text().catch(() => '');
    if (!res.ok) throw new Error(`${res.status} ${res.statusText}${text ? ` — ${text}` : ''}`);
    return text ? JSON.parse(text) : null;
}

// ---- read endpoints (MetricsController) ----
export const getSummary = (minutes = 60) =>
    getJson(`/metrics/summary?minutes=${minutes}`);

export const getClients = (minutes = 15) =>
    getJson(`/metrics/clients?minutes=${minutes}`);

export const getSuggestions = () =>
    getJson('/suggestions');

// ---- control plane (AdminController) ----
export const getRule = (clientId) =>
    getJson(`/admin/rules/${encodeURIComponent(clientId)}`);

export const putRule = (clientId, rule) =>
    sendJson('PUT', `/admin/rules/${encodeURIComponent(clientId)}`, rule);

export const deleteRule = (clientId) =>
    sendJson('DELETE', `/admin/rules/${encodeURIComponent(clientId)}`);

// ---- suggestion actions (to be added on AdminController — see note at the end) ----
export const applySuggestion = (id) =>
    sendJson('POST', `/admin/suggestions/${encodeURIComponent(id)}/apply`);

export const dismissSuggestion = (id) =>
    sendJson('POST', `/admin/suggestions/${encodeURIComponent(id)}/dismiss`);