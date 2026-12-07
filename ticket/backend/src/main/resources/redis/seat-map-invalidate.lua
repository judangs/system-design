local run = redis.call('INFO', 'server'):match('run_id:(%x+)')
if run then
    redis.call('SET', KEYS[1], run .. ':' .. ARGV[1], 'PX', 60000)
else
    redis.call('DEL', KEYS[1])
end
return redis.call('DEL', KEYS[2])
