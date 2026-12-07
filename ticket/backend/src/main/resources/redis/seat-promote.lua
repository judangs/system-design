if redis.call('HGET', KEYS[1], 'token') ~= ARGV[1] then
    return 0
end
redis.call('HDEL', KEYS[1], 'token')
return redis.call('PEXPIREAT', KEYS[1], ARGV[2])
