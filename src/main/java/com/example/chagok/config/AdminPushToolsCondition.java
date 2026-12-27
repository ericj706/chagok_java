package com.example.chagok.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** 관리자 푸시 도구는 로컬에서 유지하고 운영에서는 명시적으로 활성화한다. */
public final class AdminPushToolsCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        Environment environment = context.getEnvironment();
        return environment.acceptsProfiles(Profiles.of("local"))
                || environment.getProperty("app.push.admin-tools.enabled", Boolean.class, false);
    }
}
