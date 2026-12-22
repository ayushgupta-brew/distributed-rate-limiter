export default function SuggestionsPanel({ suggestions, onApply, onDismiss }) {
    return (
        <div className="card">
            <div className="card-head">
                <h2 className="card-title">AI suggestions</h2>
                <span className="card-sub">{suggestions.length} total</span>
            </div>

            {suggestions.length === 0 ? (
                <div className="empty">No suggestions yet. The analyzer writes them on a schedule.</div>
            ) : (
                <ul className="sug-list">
                    {suggestions.map((s) => (
                        <li key={s.id} className="sug">
                            <div className="sug-top">
                                <div>
                                    <div className="sug-meta">
                                        <span className="mono">{s.clientId}</span>
                                        <span>·</span>
                                        <span>{new Date(Number(s.createdAt)).toLocaleString()}</span>
                                    </div>
                                    <div className="sug-text">{s.text}</div>
                                </div>
                                <span className={`status ${s.status}`}>{s.status}</span>
                            </div>
                            {s.status === 'PENDING' && (
                                <div className="sug-actions">
                                    <button className="btn btn-primary" onClick={() => onApply(s.id)}>Apply</button>
                                    <button className="btn btn-danger" onClick={() => onDismiss(s.id)}>Dismiss</button>
                                </div>
                            )}
                        </li>
                    ))}
                </ul>
            )}
        </div>
    );
}