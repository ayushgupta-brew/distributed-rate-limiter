| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,895 | 3.54 | 29.66 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 19,205 | 2.77 | 7.11 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 119 | 2881 | 24,442 | 2.05 | 6.17 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 26,254 | 2.12 | 3.87 |
