package com.gridticket.config;

import com.gridticket.auth.AuthSessionInterceptor;
import com.gridticket.auth.ChannelQuotaInterceptor;
import com.gridticket.auth.ChannelSignInterceptor;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuthSessionInterceptor authSessionInterceptor;
    private final ChannelSignInterceptor channelSignInterceptor;
    private final ChannelQuotaInterceptor channelQuotaInterceptor;

    public WebConfig(
            AuthSessionInterceptor authSessionInterceptor,
            ChannelSignInterceptor channelSignInterceptor,
            ChannelQuotaInterceptor channelQuotaInterceptor) {
        this.authSessionInterceptor = authSessionInterceptor;
        this.channelSignInterceptor = channelSignInterceptor;
        this.channelQuotaInterceptor = channelQuotaInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // Browsing (movies / cinemas / screenings / seat map) is public;
        // only ordering and "my orders" require login.
        registry.addInterceptor(authSessionInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/login", "/api/movies/**", "/api/cinema/**", "/api/screenings/**");
        registry.addInterceptor(channelSignInterceptor).addPathPatterns("/openapi/**");
        registry.addInterceptor(channelQuotaInterceptor).addPathPatterns("/openapi/**");
    }
}
