-- Redis persists queue state. Cache values from a previous process must still be treated as cold.
local run = redis.call('INFO', 'server'):match('run_id:(%x+)')
if not run then
    return {'', ''}
end
local prefix = run .. ':'
local generation = redis.call('GET', KEYS[1])
if not generation or generation:sub(1, #prefix) ~= prefix then
    generation = prefix .. ARGV[1]
    redis.call('SET', KEYS[1], generation, 'PX', 60000)
    redis.call('DEL', KEYS[2])
end
return {generation, redis.call('GET', KEYS[2]) or ''}
