package com.military.intelligence.config;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;

/**
 * Wraps the primary {@link DataSource} bean in {@link RlsEnforcingDataSource}
 * when {@code app.rls.enabled=true} (default) so every JPA/JDBC borrow
 * activates the current RLS role without leaking roles into the Hikari pool.
 */
@Configuration
public class RlsConfig {

    @Bean
    static BeanPostProcessor rlsDataSourcePostProcessor(Environment environment) {
        boolean rlsEnabled = environment.getProperty("app.rls.enabled", Boolean.class, true);
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                if (!rlsEnabled) {
                    return bean;
                }
                if (bean instanceof DataSource ds && !(bean instanceof RlsEnforcingDataSource)) {
                    return new RlsEnforcingDataSource(ds, true);
                }
                return bean;
            }
        };
    }
}
