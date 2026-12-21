| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,627 | 3.85 | 19.93 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 18,711 | 2.87 | 7.20 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 126 | 2874 | 21,348 | 2.22 | 8.83 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 26,338 | 2.14 | 4.43 |
