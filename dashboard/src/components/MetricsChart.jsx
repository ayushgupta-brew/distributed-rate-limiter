import {
    ResponsiveContainer, BarChart, Bar, XAxis, YAxis,
    Tooltip, Legend, CartesianGrid,
} from 'recharts';

function formatMinute(ms) {
    const d = new Date(ms);
    return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

export default function MetricsChart({ summary }) {
    if (!summary) {
        return <section style={box}><h2 style={h2}>Traffic</h2><p>Loading…</p></section>;
    }
    const data = summary.perMinute.map((p) => ({
        label: formatMinute(p.minuteStartEpochMs),
        allowed: p.allowed,
        rejected: p.rejected,
    }));

    return (
        <section style={box}>
            <h2 style={h2}>Traffic (last {summary.minutes} min)</h2>
            <div style={{ display: 'flex', gap: 24, marginBottom: 12, flexWrap: 'wrap' }}>
                <Stat label="Allowed" value={summary.allowed} color="#2e7d32" />
                <Stat label="Rejected" value={summary.rejected} color="#c62828" />
                <Stat label="Rejection %" value={`${summary.rejectionPercent}%`} />
                <Stat label="Active clients" value={summary.activeClients} />
            </div>
            <ResponsiveContainer width="100%" height={260}>
                <BarChart data={data} margin={{ top: 8, right: 16, left: 0, bottom: 8 }}>
                    <CartesianGrid strokeDasharray="3 3" vertical={false} />
                    <XAxis dataKey="label" tick={{ fontSize: 11 }} interval="preserveStartEnd" />
                    <YAxis tick={{ fontSize: 11 }} allowDecimals={false} />
                    <Tooltip />
                    <Legend />
                    <Bar dataKey="allowed" name="Allowed" stackId="a" fill="#2e7d32" />
                    <Bar dataKey="rejected" name="Rejected" stackId="a" fill="#c62828" />
                </BarChart>
            </ResponsiveContainer>
        </section>
    );
}

function Stat({ label, value, color }) {
    return (
        <div>
            <div style={{ fontSize: 12, color: '#666' }}>{label}</div>
            <div style={{ fontSize: 20, fontWeight: 600, color: color || '#111' }}>{value}</div>
        </div>
    );
}

const box = { border: '1px solid #e0e0e0', borderRadius: 8, padding: 16, marginBottom: 16 };
const h2 = { marginTop: 0, fontSize: 16 };