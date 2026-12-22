import { useMemo, useState } from 'react';

const ALGO_CLASS = {
    FIXED_WINDOW: 'fixed',
    TOKEN_BUCKET: 'token',
    SLIDING_WINDOW: 'sliding',
};

export default function ClientTable({ clients }) {
    const [query, setQuery] = useState('');
    const [sort, setSort] = useState({ key: 'total', dir: 'desc' });

    const rows = useMemo(() => {
        const q = query.trim().toLowerCase();
        const filtered = q
            ? clients.filter((c) =>
                c.client.toLowerCase().includes(q) ||
                c.rule.algorithm.toLowerCase().includes(q))
            : clients;

        const sorted = [...filtered].sort((a, b) => {
            const get = (c) => {
                switch (sort.key) {
                    case 'client': return c.client;
                    case 'allowed': return c.allowed;
                    case 'rejected': return c.rejected;
                    case 'rate': return c.rejectionPercent;
                    case 'algorithm': return c.rule.algorithm;
                    case 'limit': return c.rule.limit;
                    default: return c.allowed + c.rejected;
                }
            };
            const av = get(a), bv = get(b);
            if (typeof av === 'string') return sort.dir === 'asc' ? av.localeCompare(bv) : bv.localeCompare(av);
            return sort.dir === 'asc' ? av - bv : bv - av;
        });
        return sorted;
    }, [clients, query, sort]);

    function toggleSort(key) {
        setSort((s) => ({ key, dir: s.key === key && s.dir === 'desc' ? 'asc' : 'desc' }));
    }

    return (
        <div className="card">
            <div className="card-head">
                <h2 className="card-title">Busiest clients</h2>
                <input
                    className="search"
                    placeholder="Filter by client or algorithm…"
                    value={query}
                    onChange={(e) => setQuery(e.target.value)}
                />
            </div>

            {clients.length === 0 ? (
                <div className="empty">No traffic yet. Send a request to /api/ping to see it here.</div>
            ) : (
                <div style={{ overflowX: 'auto' }}>
                    <table>
                        <thead>
                        <tr>
                            <th onClick={() => toggleSort('client')}>Client</th>
                            <th onClick={() => toggleSort('allowed')}>Allowed</th>
                            <th onClick={() => toggleSort('rejected')}>Rejected</th>
                            <th onClick={() => toggleSort('rate')}>Rejection %</th>
                            <th onClick={() => toggleSort('algorithm')}>Algorithm</th>
                            <th onClick={() => toggleSort('limit')}>Limit</th>
                            <th>Window</th>
                        </tr>
                        </thead>
                        <tbody>
                        {rows.map((c) => (
                            <tr key={c.client}>
                                <td className="mono">{c.client}</td>
                                <td>{c.allowed}</td>
                                <td>{c.rejected}</td>
                                <td>
                    <span className="rate-bar">
                      <span style={{ width: `${Math.min(100, c.rejectionPercent)}%` }} />
                    </span>
                                    {c.rejectionPercent}%
                                </td>
                                <td>
                    <span className={`badge ${ALGO_CLASS[c.rule.algorithm] || 'fixed'}`}>
                      {c.rule.algorithm.replace('_WINDOW', '').replace('_BUCKET', ' bucket')}
                    </span>
                                </td>
                                <td>{c.rule.limit}</td>
                                <td>{c.rule.windowSeconds}s</td>
                            </tr>
                        ))}
                        </tbody>
                    </table>
                </div>
            )}
        </div>
    );
}