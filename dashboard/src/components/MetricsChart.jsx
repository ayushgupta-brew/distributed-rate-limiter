import {
    ResponsiveContainer, BarChart, Bar, XAxis, YAxis,
    Tooltip, Legend, CartesianGrid, PieChart, Pie, Cell,
} from 'recharts';

function formatMinute(ms) {
    return new Date(ms).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

const COLORS = { allowed: '#2ecc71', rejected: '#ff5c5c' };

export default function MetricsChart({ summary }) {
    if (!summary) {
        return (
            <div className="card">
                <div className="card-head">
                    <h2 className="card-title">Traffic</h2>
                </div>
                <div className="skeleton" />
            </div>
        );
    }

    const data = summary.perMinute.map((p) => ({
        label: formatMinute(p.minuteStartEpochMs),
        allowed: p.allowed,
        rejected: p.rejected,
    }));

    const donut = [
        { name: 'Allowed', value: summary.allowed },
        { name: 'Rejected', value: summary.rejected },
    ];
    const hasRejections = summary.rejected > 0;

    return (
        <>
            <div className="stats">
                <StatCard label="Allowed" value={summary.allowed} cls="allowed" foot="requests passed" />
                <StatCard label="Rejected" value={summary.rejected} cls="rejected" foot="HTTP 429 returned" />
                <StatCard label="Rejection rate" value={`${summary.rejectionPercent}%`} cls={hasRejections ? 'rejected' : 'allowed'} foot="of all requests" />
                <StatCard label="Active clients" value={summary.activeClients} cls="accent" foot="in this window" />
            </div>

            <div className="card">
                <div className="card-head">
                    <h2 className="card-title">Traffic over time</h2>
                    <span className="card-sub">last {summary.minutes} minutes · stacked allowed / rejected</span>
                </div>
                <ResponsiveContainer width="100%" height={260}>
                    <BarChart data={data} margin={{ top: 8, right: 12, left: -8, bottom: 4 }}>
                        <CartesianGrid strokeDasharray="3 3" stroke="#2a3140" vertical={false} />
                        <XAxis dataKey="label" tick={{ fontSize: 11, fill: '#8b94a7' }} interval="preserveStartEnd" axisLine={false} tickLine={false} />
                        <YAxis tick={{ fontSize: 11, fill: '#8b94a7' }} allowDecimals={false} axisLine={false} tickLine={false} />
                        <Tooltip
                            contentStyle={{ background: '#1e2430', border: '1px solid #2a3140', borderRadius: 8, fontSize: 12 }}
                            labelStyle={{ color: '#e6e9ef' }}
                            cursor={{ fill: 'rgba(79,140,255,.08)' }}
                        />
                        <Legend wrapperStyle={{ fontSize: 12 }} />
                        <Bar dataKey="allowed" name="Allowed" stackId="a" fill={COLORS.allowed} radius={[0, 0, 0, 0]} />
                        <Bar dataKey="rejected" name="Rejected" stackId="a" fill={COLORS.rejected} radius={[3, 3, 0, 0]} />
                    </BarChart>
                </ResponsiveContainer>
            </div>

            {summary.rejected > 0 && (
                <div className="card">
                    <div className="card-head">
                        <h2 className="card-title">Rejection split</h2>
                        <span className="card-sub">share of requests that hit the limit</span>
                    </div>
                    <div className="donut-wrap">
                        <ResponsiveContainer width={180} height={180}>
                            <PieChart>
                                <Pie data={donut} dataKey="value" nameKey="name" innerRadius={55} outerRadius={80} paddingAngle={2} stroke="none">
                                    <Cell fill={COLORS.allowed} />
                                    <Cell fill={COLORS.rejected} />
                                </Pie>
                                <Tooltip contentStyle={{ background: '#1e2430', border: '1px solid #2a3140', borderRadius: 8, fontSize: 12 }} />
                            </PieChart>
                        </ResponsiveContainer>
                        <div className="donut-legend">
                            <div className="legend-row"><span className="swatch" style={{ background: COLORS.allowed }} /> Allowed · {summary.allowed}</div>
                            <div className="legend-row"><span className="swatch" style={{ background: COLORS.rejected }} /> Rejected · {summary.rejected} ({summary.rejectionPercent}%)</div>
                        </div>
                    </div>
                </div>
            )}
        </>
    );
}

function StatCard({ label, value, cls, foot }) {
    return (
        <div className="stat">
            <div className="stat-label">{label}</div>
            <div className={`stat-value ${cls}`}>{value}</div>
            <div className="stat-foot">{foot}</div>
        </div>
    );
}