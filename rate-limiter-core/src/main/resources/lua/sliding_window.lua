-- Sliding window log.
-- KEYS[1] = sorted set key (member = request id, score = request time in ms)
-- ARGV[1] = limit
-- ARGV[2] = window length in seconds
-- ARGV[3] = unique id for this request
-- Returns: { allowed (1/0), remaining, retryAfterSeconds }

local limit    = tonumber(ARGV[1])
local windowMs = tonumber(ARGV[2]) * 1000
local member   = ARGV[3]

-- Redis's clock, in milliseconds.
local t   = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

-- 1) Forget requests that are older than the window.
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now - windowMs)

-- 2) Count what is left inside the window.
local count = redis.call('ZCARD', KEYS[1])

if count < limit then
  -- 3a) Room left: record this request.
  redis.call('ZADD', KEYS[1], now, member)
  redis.call('PEXPIRE', KEYS[1], windowMs)   -- clean up idle clients
  return { 1, limit - count - 1, 0 }
end

-- 3b) Full: the client can retry when the OLDEST request leaves the window.
local oldest  = redis.call('ZRANGE', KEYS[1], 0, 0, 'WITHSCORES')
local retryMs = windowMs - (now - tonumber(oldest[2]))
return { 0, 0, math.max(1, math.ceil(retryMs / 1000)) }