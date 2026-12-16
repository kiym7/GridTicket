package com.gridticket.controller;

import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.Cinema;
import com.gridticket.mapper.CinemaMapper;
import com.gridticket.redis.RedisKeys;

import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/cinema")
public class CinemaController {

    private final StringRedisTemplate redis;
    private final CinemaMapper cinemaMapper;

    public CinemaController(StringRedisTemplate redis, CinemaMapper cinemaMapper) {
        this.redis = redis;
        this.cinemaMapper = cinemaMapper;
    }

    @GetMapping("/nearby")
    public Result<List<Map<String, Object>>> nearby(
            @RequestParam double x,
            @RequestParam double y,
            @RequestParam(defaultValue = "20") double radius) {
        if (radius <= 0 || radius > 200) {
            throw new BizException(ErrorCode.BAD_REQUEST, "radius 需在 (0,200] km");
        }
        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redis.opsForGeo()
                        .search(
                                RedisKeys.CINEMA_GEO,
                                GeoReference.fromCoordinate(x, y),
                                new Distance(radius, Metrics.KILOMETERS),
                                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                                        .includeDistance()
                                        .sortAscending()
                                        .limit(20));
        List<Map<String, Object>> out = new ArrayList<>();
        if (results == null) {
            return Result.ok(out);
        }
        results.forEach(
                gr -> {
                    RedisGeoCommands.GeoLocation<String> loc = gr.getContent();
                    Cinema c = cinemaMapper.selectById(Long.parseLong(loc.getName()));
                    if (c != null) {
                        Map<String, Object> m = new HashMap<>();
                        m.put("id", c.getId());
                        m.put("name", c.getName());
                        m.put("address", c.getAddress());
                        m.put("distanceKm", Math.round(gr.getDistance().getValue() * 100) / 100.0);
                        out.add(m);
                    }
                });
        return Result.ok(out);
    }
}
