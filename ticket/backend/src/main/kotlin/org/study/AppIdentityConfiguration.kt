package org.study

import jakarta.servlet.DispatcherType
import jakarta.servlet.Filter
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered

@Configuration(proxyBeanMethods = false)
class AppIdentityConfiguration {
    @Bean
    fun appIdHeaderFilter(@Value("\${ticket.app-id}") appId: String): FilterRegistrationBean<Filter> {
        val filter = Filter { request, response, chain ->
            (response as HttpServletResponse).setHeader("X-App-Id", appId)
            chain.doFilter(request, response)
        }
        return FilterRegistrationBean(filter).apply {
            setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR)
            order = Ordered.HIGHEST_PRECEDENCE
        }
    }
}
