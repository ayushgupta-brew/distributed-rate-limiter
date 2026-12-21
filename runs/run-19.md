| Algorithm | Threads | Requests | Limit | Allowed | Rejected | Throughput (req/s) | p50 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|---|---|
| Sliding window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 9,757 | 4.56 | 24.63 |
| Token bucket (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 17,289 | 3.09 | 7.74 |
| Naive GET+INCR (no Lua) | 60 (3 nodes x 20) | 3000 | 100 | 119 | 2881 | 21,744 | 2.36 | 6.48 |
| Fixed window (Lua) | 60 (3 nodes x 20) | 3000 | 100 | 100 | 2900 | 24,905 | 2.20 | 3.97 |
