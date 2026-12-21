-- Fixed window counter.
-- KEYS[1] = counter key
-- ARGV[1] = limit
-- ARGV[2] = window length in seconds
-- Returns: { allowed (1/0), remaining, retryAfterSeconds }

local limit  = tonumber(ARGV[1])
local window = tonumber(ARGV[2])

-- Count this request. INCR creates the key at 1 if it does not exist.
local current = redis.call('INCR', KEYS[1])

-- First request of a new window: start the countdown.
-- The TTL check is a safety net in case the key ever exists without an expiry.
local ttl = redis.call('TTL', KEYS[1])
if current == 1 or ttl < 0 then
  redis.call('EXPIRE', KEYS[1], window)
  ttl = window
end

if current > limit then
  -- Over the limit: blocked until the key expires.
  return { 0, 0, ttl }
end

return { 1, limit - current, 0 }