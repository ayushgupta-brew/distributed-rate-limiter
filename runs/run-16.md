| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,264 | 3.98 | 23.08 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 19,484 | 2.78 | 5.39 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 119 | 2881 | 24,152 | 2.03 | 6.68 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 26,062 | 2.10 | 5.44 |
