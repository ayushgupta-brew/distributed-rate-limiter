export default function ClientTable({ clients }) {
    return (
        <section style={box}>
            <h2 style={h2}>Busiest clients (last 15 min)</h2>
            {clients.length === 0 ? (
                <p style={{ color: '#666' }}>No traffic yet.</p>
            ) : (
                <div style={{ overflowX: 'auto' }}>
                    <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 14 }}>
                        <thead>
                        <tr style={{ textAlign: 'left', borderBottom: '1px solid #e0e0e0' }}>
                            <th style={th}>Client</th>
                            <th style={th}>Allowed</th>
                            <th style={th}>Rejected</th>
                            <th style={th}>Rejection %</th>
                            <th style={th}>Algorithm</th>
                            <th style={th}>Limit</th>
                            <th style={th}>Window (s)</th>
                        </tr>
                        </thead>
                        <tbody>
                        {clients.map((c) => (
                            <tr key={c.client} style={{ borderBottom: '1px solid #f0f0f0' }}>
                                <td style={td}><code>{c.client}</code></td>
                                <td style={td}>{c.allowed}</td>
                                <td style={td}>{c.rejected}</td>
                                <td style={td}>{c.rejectionPercent}%</td>
                                <td style={td}>{c.rule.algorithm}</td>
                                <td style={td}>{c.rule.limit}</td>
                                <td style={td}>{c.rule.windowSeconds}</td>
                            </tr>
                        ))}
                        </tbody>
                    </table>
                </div>
            )}
        </section>
    );
}

const box = { border: '1px solid #e0e0e0', borderRadius: 8, padding: 16, marginBottom: 16 };
const h2 = { marginTop: 0, fontSize: 16 };
const th = { padding: '6px 8px', fontWeight: 600, color: '#555' };
const td = { padding: '6px 8px' };