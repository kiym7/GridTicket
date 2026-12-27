package com.gridticket.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.gridticket.common.BizException;
import com.gridticket.common.ErrorCode;
import com.gridticket.common.Result;
import com.gridticket.domain.Cinema;
import com.gridticket.mapper.CinemaMapper;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/cinema")
public class CinemaController {

    private final CinemaMapper cinemaMapper;

    public CinemaController(CinemaMapper cinemaMapper) {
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
        if (y < -90 || y > 90 || x < -180 || x > 180) {
            throw new BizException(ErrorCode.BAD_REQUEST, "经纬度不合法");
        }
        double latDelta = radius / 111.0;
        double lngDelta =
                radius / (111.0 * Math.max(0.01, Math.cos(Math.toRadians(y))));
        BigDecimal minLat = BigDecimal.valueOf(Math.max(-90, y - latDelta));
        BigDecimal maxLat = BigDecimal.valueOf(Math.min(90, y + latDelta));
        BigDecimal minLng = BigDecimal.valueOf(Math.max(-180, x - lngDelta));
        BigDecimal maxLng = BigDecimal.valueOf(Math.min(180, x + lngDelta));

        List<Cinema> candidates =
                cinemaMapper.selectList(
                        Wrappers.<Cinema>lambdaQuery()
                                .eq(Cinema::getStatus, 1)
                                .between(Cinema::getLatitude, minLat, maxLat)
                                .between(Cinema::getLongitude, minLng, maxLng));

        List<Map<String, Object>> out = new ArrayList<>();
        for (Cinema c : candidates) {
            double distance =
                    haversineKm(
                            y,
                            x,
                            c.getLatitude().doubleValue(),
                            c.getLongitude().doubleValue());
            if (distance > radius) {
                continue;
            }
            Map<String, Object> m = new HashMap<>();
            m.put("id", c.getId());
            m.put("name", c.getName());
            m.put("address", c.getAddress());
            m.put("distanceKm", Math.round(distance * 100) / 100.0);
            out.add(m);
        }
        out.sort(Comparator.comparingDouble(m -> ((Number) m.get("distanceKm")).doubleValue()));
        if (out.size() > 20) {
            return Result.ok(new ArrayList<>(out.subList(0, 20)));
        }
        return Result.ok(out);
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a =
                Math.sin(dLat / 2) * Math.sin(dLat / 2)
                        + Math.cos(Math.toRadians(lat1))
                                * Math.cos(Math.toRadians(lat2))
                                * Math.sin(dLon / 2)
                                * Math.sin(dLon / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
