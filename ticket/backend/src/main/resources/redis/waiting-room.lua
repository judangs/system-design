local operation = ARGV[1]
local user = ARGV[2]
local now = tonumber(ARGV[3])
local interval = tonumber(ARGV[4])
local batch = tonumber(ARGV[5])

local lastTick = tonumber(redis.call('HGET', KEYS[1], 'lastTickMillis'))
if not lastTick then
    if operation ~= 'init' then
        return {0, 0, 0}
    end
    lastTick = now
    redis.call('HSET', KEYS[1], 'lastTickMillis', now, 'serving', 0)
end

local ticket = tonumber(redis.call('HGET', KEYS[2], user) or '0')
if operation == 'poll' and ticket == 0 then
    return {0, 0, 0}
end

-- Settle elapsed ticks against tickets issued before this operation. Idle ticks cannot admit future joins.
local serving = tonumber(redis.call('HGET', KEYS[1], 'serving'))
local ticks = math.floor((now - lastTick) / interval)
if ticks > 0 then
    local issued = tonumber(redis.call('GET', KEYS[4]) or '0')
    serving = math.min(issued, serving + ticks * batch)
    redis.call('HSET', KEYS[1], 'serving', serving, 'lastTickMillis', lastTick + ticks * interval)
end

if operation ~= 'poll' then
    if ticket == 0 then
        ticket = redis.call('INCR', KEYS[4])
        redis.call('HSET', KEYS[2], user, ticket)
    end
    return {ticket, serving, 0}
end

local expires = 0
if ticket <= serving then
    expires = tonumber(redis.call('HGET', KEYS[3], user) or '0')
    if expires == 0 then
        expires = now + 120000
        redis.call('HSET', KEYS[3], user, expires)
    end
end
return {ticket, serving, expires}
