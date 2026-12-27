package com.gridticket.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only view of the standalone channel simulator, used by the local ops panel.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
@Service
public class ChannelSimProxyService {

    private final RestClient client;

    public ChannelSimProxyService(
            @Value("${gridticket.channel-sim.base-url:http://localhost:8090}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(800);
        factory.setReadTimeout(1200);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public Map<String, Object> overview(int limit) {
        int n = Math.max(1, Math.min(limit, 100));
        try {
            Map<String, Object> health =
                    (Map<String, Object>) client.get().uri("/sim/health").retrieve().body(Map.class);
            Map<String, Object> callbacks =
                    (Map<String, Object>)
                            client.get().uri("/sim/callbacks").retrieve().body(Map.class);
            Map<String, Object> orders =
                    (Map<String, Object>) client.get().uri("/sim/orders").retrieve().body(Map.class);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("online", true);
            if (health != null) {
                out.putAll(health);
            }
            out.put("callbacks", limitList(callbacks, "callbacks", n));
            out.put("orders", limitList(orders, "orders", n));
            return out;
        } catch (Exception e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("online", false);
            out.put("error", e.getClass().getSimpleName());
            out.put("callbacks", List.of());
            out.put("orders", List.of());
            return out;
        }
    }

    private static List<?> limitList(Map<String, Object> response, String key, int limit) {
        if (response == null) {
            return List.of();
        }
        Object value = response.get(key);
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.size() <= limit ? list : list.subList(0, limit);
    }
}
