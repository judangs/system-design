local run = redis.call('INFO', 'server'):match('run_id:(%x+)')
if not run or ARGV[1]:sub(1, #run + 1) ~= run .. ':' or redis.call('GET', KEYS[1]) ~= ARGV[1] then
    return 0
end
local time = redis.call('TIME')
local now = time[1] * 1000 + math.floor(time[2] / 1000)
local deadline = math.min(tonumber(ARGV[3]), now + 5000)
if deadline <= now then
    return 0
end
redis.call('SET', KEYS[2], ARGV[2], 'PXAT', deadline)
return 1
