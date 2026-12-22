import { useCallback, useEffect, useState } from 'react';
import {
    getSummary, getClients, getSuggestions,
    applySuggestion, dismissSuggestion,
} from './api/client.js';
import MetricsChart from './components/MetricsChart.jsx';
import ClientTable from './components/ClientTable.jsx';
import SuggestionsPanel from './components/SuggestionsPanel.jsx';
import './style.css';

const REFRESH_MS = 5000;
const SUMMARY_MINUTES = 60;
const CLIENTS_MINUTES = 15;

export default function App() {
    const [summary, setSummary] = useState(null);
    const [clients, setClients] = useState([]);
    const [suggestions, setSuggestions] = useState([]);
    const [error, setError] = useState(null);
    const [lastUpdated, setLastUpdated] = useState(null);
    const [paused, setPaused] = useState(false);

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

    // Fetch once on mount (scheduled via setTimeout so setState happens in a callback,
    // not synchronously in the effect body — satisfies react-hooks/set-state-in-effect).
    useEffect(() => {
        const first = setTimeout(refresh, 0);
        return () => clearTimeout(first);
    }, [refresh]);

    // Poll while not paused. Flip "paused" → this effect cleans up the interval;
    // flip back → it creates a new one. No ref needed.
    useEffect(() => {
        if (paused) return;
        const timer = setInterval(refresh, REFRESH_MS);
        return () => clearInterval(timer);
    }, [paused, refresh]);

    async function onApply(id) {
        try {
            await applySuggestion(id);
        } catch (e) {
            setError(`Apply failed: ${e.message}`);
        }
        setPaused(false);
        refresh();
    }

    async function onDismiss(id) {
        try {
            await dismissSuggestion(id);
        } catch (e) {
            setError(`Dismiss failed: ${e.message}`);
        }
        setPaused(false);
        refresh();
    }

    return (
        <div className="app">
            <header className="header">
                <div>
                    <h1 className="title">Rate Limiter Dashboard</h1>
                    <div className="subtitle">
                        Live traffic, per-client limits and AI suggestions · {SUMMARY_MINUTES} min window
                    </div>
                </div>
                <div className="toolbar">
          <span className="pill">
            <span className={`dot ${paused ? 'paused' : 'live'}`} />
              {paused ? 'Paused' : lastUpdated ? `Updated ${lastUpdated.toLocaleTimeString()}` : 'Loading…'}
          </span>
                    <button className="btn" onClick={() => setPaused((p) => !p)}>
                        {paused ? 'Resume' : 'Pause'}
                    </button>
                </div>
            </header>

            {error && (
                <div className="error-banner">
                    <span>{error}</span>
                    <button className="btn" onClick={() => setError(null)}>Dismiss</button>
                </div>
            )}

            <MetricsChart summary={summary} />
            <ClientTable clients={clients} />
            <SuggestionsPanel suggestions={suggestions} onApply={onApply} onDismiss={onDismiss} />
        </div>
    );
}