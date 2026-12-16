package com.gridticket.config;

import com.gridticket.auth.ChannelSignInterceptor;
import com.gridticket.auth.LoginInterceptor;
import com.gridticket.auth.RateLimitInterceptor;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final LoginInterceptor loginInterceptor;
    private final ChannelSignInterceptor channelSignInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;

    public WebConfig(
            LoginInterceptor loginInterceptor,
            ChannelSignInterceptor channelSignInterceptor,
            RateLimitInterceptor rateLimitInterceptor) {
        this.loginInterceptor = loginInterceptor;
        this.channelSignInterceptor = channelSignInterceptor;
        this.rateLimitInterceptor = rateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Browsing (movies / cinemas / screenings / seat map) is public;
        // only ordering, ticket tokens and "my orders" require login.
        registry.addInterceptor(loginInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/login", "/api/movies/**", "/api/cinema/**", "/api/screenings/**");
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/api/**")
                .addPathPatterns("/openapi/**")
                .excludePathPatterns("/api/login");
        registry.addInterceptor(channelSignInterceptor).addPathPatterns("/openapi/**");
    }
}
