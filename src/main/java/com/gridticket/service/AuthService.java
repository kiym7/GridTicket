package com.gridticket.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.domain.User;
import com.gridticket.mapper.UserMapper;
import com.gridticket.redis.RedisKeys;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService {

    private static final String MOCK_CODE = "1234";
    private static final Duration TOKEN_TTL = Duration.ofDays(7);

    private final UserMapper userMapper;
    private final StringRedisTemplate redis;

    public AuthService(UserMapper userMapper, StringRedisTemplate redis) {
        this.userMapper = userMapper;
        this.redis = redis;
    }

    public Map<String, Object> login(String phone, String code) {
        if (phone == null || phone.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "手机号不能为空");
        }
        if (!MOCK_CODE.equals(code)) {
            throw new BizException(ErrorCode.SIGN_INVALID, "验证码错误(演示环境固定为 1234)");
        }
        User user = userMapper.selectOne(Wrappers.<User>lambdaQuery().eq(User::getPhone, phone));
        if (user == null) {
            user = new User();
            user.setPhone(phone);
            user.setNickname("user" + phone.substring(Math.max(0, phone.length() - 4)));
            user.setLevel(0);
            userMapper.insert(user);
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        Map<String, String> hash = new HashMap<>();
        hash.put("userId", String.valueOf(user.getId()));
        hash.put("phone", phone);
        redis.opsForHash().putAll(RedisKeys.authSession(token), hash);
        redis.expire(RedisKeys.authSession(token), TOKEN_TTL);

        Map<String, Object> result = new HashMap<>();
        result.put("token", token);
        result.put("userId", user.getId());
        result.put("nickname", user.getNickname());
        return result;
    }
}
