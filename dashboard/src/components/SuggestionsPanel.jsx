export default function SuggestionsPanel({ suggestions, onApply, onDismiss }) {
    return (
        <section style={box}>
            <h2 style={h2}>AI suggestions</h2>
            {suggestions.length === 0 ? (
                <p style={{ color: '#666' }}>No suggestions yet. The analyzer runs on a schedule.</p>
            ) : (
                <ul style={{ listStyle: 'none', padding: 0, margin: 0 }}>
                    {suggestions.map((s) => (
                        <li key={s.id} style={item}>
                            <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12 }}>
                                <div>
                                    <div style={{ fontSize: 12, color: '#666' }}>
                                        <code>{s.clientId}</code> · {new Date(Number(s.createdAt)).toLocaleString()}
                                    </div>
                                    <div style={{ marginTop: 4 }}>{s.text}</div>
                                </div>
                                <StatusBadge status={s.status} />
                            </div>
                            {s.status === 'PENDING' && (
                                <div style={{ marginTop: 8, display: 'flex', gap: 8 }}>
                                    <button style={btnPrimary} onClick={() => onApply(s.id)}>Apply</button>
                                    <button style={btn} onClick={() => onDismiss(s.id)}>Dismiss</button>
                                </div>
                            )}
                        </li>
                    ))}
                </ul>
            )}
        </section>
    );
}

function StatusBadge({ status }) {
    const color =
        status === 'APPLIED' ? '#2e7d32' :
            status === 'DISMISSED' ? '#9e9e9e' : '#ed6c02';
    return (
        <span style={{
            fontSize: 11, fontWeight: 600, color,
            border: `1px solid ${color}`, borderRadius: 999,
            padding: '2px 8px', whiteSpace: 'nowrap', height: 'fit-content',
        }}>
      {status}
    </span>
    );
}

const box = { border: '1px solid #e0e0e0', borderRadius: 8, padding: 16, marginBottom: 16 };
const h2 = { marginTop: 0, fontSize: 16 };
const item = { border: '1px solid #f0f0f0', borderRadius: 6, padding: 10, marginBottom: 8 };
const btn = { padding: '4px 10px', fontSize: 13, cursor: 'pointer' };
const btnPrimary = { ...btn, background: '#1976d2', color: '#fff', border: 'none', borderRadius: 4 };