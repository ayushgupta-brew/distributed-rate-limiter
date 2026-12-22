import { useCallback, useEffect, useState } from 'react';
import {
    getSummary, getClients, getSuggestions,
    applySuggestion, dismissSuggestion,
} from './api/client.js';
import MetricsChart from './components/MetricsChart.jsx';
import ClientTable from './components/ClientTable.jsx';
import SuggestionsPanel from './components/SuggestionsPanel.jsx';

const REFRESH_MS = 5000;
const SUMMARY_MINUTES = 60;
const CLIENTS_MINUTES = 15;

export default function App() {
    const [summary, setSummary] = useState(null);
    const [clients, setClients] = useState([]);
    const [suggestions, setSuggestions] = useState([]);
    const [error, setError] = useState(null);
    const [lastUpdated, setLastUpdated] = useState(null);

    const refresh = useCallback(async () => {
        try {
            const [s, c, sug] = await Promise.all([
                getSummary(SUMMARY_MINUTES),
                getClients(CLIENTS_MINUTES),
                getSuggestions().catch(() => []),
            ]);
            setSummary(s);
            setClients(c);
            setSuggestions(sug);
            setError(null);
            setLastUpdated(new Date());
        } catch (e) {
            setError(e.message);
        }
    }, []);

    useEffect(() => {
        // setState is only reached from these callbacks (setTimeout / setInterval),
        // never synchronously from the effect body — satisfies react-hooks/set-state-in-effect.
        const first = setTimeout(refresh, 0);
        const timer = setInterval(refresh, REFRESH_MS);
        return () => {
            clearTimeout(first);
            clearInterval(timer);
        };
    }, [refresh]);

    async function onApply(id) {
        try {
            await applySuggestion(id);
        } catch (e) {
            setError(`Apply failed: ${e.message}`);
        }
        refresh();
    }

    async function onDismiss(id) {
        try {
            await dismissSuggestion(id);
        } catch (e) {
            setError(`Dismiss failed: ${e.message}`);
        }
        refresh();
    }

    return (
        <div style={{ fontFamily: 'system-ui, sans-serif', maxWidth: 1100, margin: '0 auto', padding: 24 }}>
            <h1 style={{ marginBottom: 4 }}>Rate Limiter Dashboard</h1>
            <p style={{ color: '#666', marginTop: 0 }}>
                {lastUpdated ? `Updated ${lastUpdated.toLocaleTimeString()} · refreshes every ${REFRESH_MS / 1000}s` : 'Loading…'}
                {error && <span style={{ color: '#c00' }}> · {error}</span>}
            </p>
            <MetricsChart summary={summary} />
            <ClientTable clients={clients} />
            <SuggestionsPanel suggestions={suggestions} onApply={onApply} onDismiss={onDismiss} />
        </div>
    );
}