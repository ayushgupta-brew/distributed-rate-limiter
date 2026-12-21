| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 11,586 | 3.73 | 21.36 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 18,117 | 3.11 | 5.71 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 132 | 2868 | 25,160 | 2.04 | 6.71 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 24,438 | 2.29 | 3.65 |
